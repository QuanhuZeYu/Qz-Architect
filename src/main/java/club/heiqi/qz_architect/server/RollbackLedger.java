package club.heiqi.qz_architect.server;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.placement.PagedRecordStore;
import club.heiqi.qz_architect.integration.minecraft.BlockIdentityResolver;
import net.minecraft.block.Block;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;

/**
 * 放置回滚依据的<b>有界存储</b>：整页溢出到临时文件，内存占用与作用域体积解耦。
 *
 * <p><b>"有界"的准确含义（不要读成"占用很小"）</b>：解耦的是<b>记录本体</b>——驻留量由
 * {@code 驻留页数 × 每页记录数 × 单条字节数} 决定，与记录总数无关（见
 * {@link #residentBytesUpperBound(int)}，可复算）。但<b>单条字节数里含整份 TE NBT，而它不受
 * 任何解码限额约束</b>（限额只管蓝图里的 TE 载荷）。因此实际上界随世界里的 TE 大小浮动：
 * 单条 TE 数十 KB 时驻留可达数十 MB。索引表另计（两张按页下标的数组，约 12 字节/页）。</p>
 *
 * <p><b>为什么必须溢出</b>：回滚依据是"每格原始状态"，<b>必须为整个作用域保留</b>（它是回滚链条
 * 的唯一数据来源，不像解码产物那样用过即可丢）。逐格一个对象在巨构下是最主要的驻留内存
 * （设计稿 2.9），因此这里用 {@link PagedRecordStore} 分页 + 溢出。</p>
 *
 * <p><b>访问模式与既有语义一致</b>：现有实现对该列表的每一次使用都是<b>整段顺序遍历</b>
 * （快照顺序追加；回滚 / 最终化 / 校验 / 通知各自从头或从尾扫一遍；停机回滚扫两遍 + 通知一遍），
 * 因此"按索引顺序读"就是全部需求——不需要随机访问，也不需要把整份留在内存。</p>
 *
 * <p><b>临时文件的生命周期</b>：溢出文件是<b>进程内临时件</b>（作业结束即删），不是持久账本；
 * "重启后续建 / 孤账本回滚"属段账本与提交点语义（设计稿 2.5.1），本类不提供、也不承诺。</p>
 *
 * <p><b>编码</b>：坐标 3×int + 方块注册名 + metadata + 可选 TE NBT（用原版 NBT 写出，与既有
 * {@code OriginalBlockState} 的捕获/还原语义一致）。方块按<b>注册名</b>记录而不是对象引用——
 * 溢出到字节后不存在"同一个 Block 实例"这回事，注册名是跨溢出边界唯一稳定的身份。</p>
 */
public final class RollbackLedger implements AutoCloseable {

    /** 每页记录数：一页 ≈ 页大小 × 单条字节数，取值需与 {@link #MAX_RESIDENT_PAGES} 一起看。 */
    private static final int PAGE_SIZE = 256;

    /** 内存中最多驻留的页数；与 {@link #PAGE_SIZE} 相乘即本账本的内存上界。 */
    private static final int MAX_RESIDENT_PAGES = 4;

    /**
     * 按下标存放"每页字节长度"的可增长数组。
     *
     * <p>0 表示"该页从未写过"——页长不可能为 0（每页至少一条记录、每条至少几字节），
     * 因此用它作哨兵不需要额外的存在标记数组。</p>
     *
     * <p>用可变对象而不是裸数组：扩容必须能把新数组交回给调用方，而 {@code final} 局部数组
     * 做不到（写这个方法的第一版就踩了——扩容后没回写，读回时仍看旧数组、长度恒为 0）。</p>
     */
    private static final class PageLengths {

        private int[] lengths = new int[16];

        private void set(long pageIndex, int length) {
            if (pageIndex >= lengths.length) {
                long capacity = lengths.length;
                while (capacity <= pageIndex) {
                    capacity = capacity > (Long.MAX_VALUE / 2) ? Long.MAX_VALUE : capacity * 2;
                }
                int target = (int) Math.min(capacity, Integer.MAX_VALUE - 8);
                int[] grown = new int[target];
                System.arraycopy(lengths, 0, grown, 0, lengths.length);
                lengths = grown;
            }
            lengths[(int) pageIndex] = length;
        }

        private int get(long pageIndex) {
            return pageIndex < lengths.length ? lengths[(int) pageIndex] : 0;
        }
    }

    /**
     * 单条记录除 TE NBT 之外的固定开销：3×int 坐标 + 注册名（writeUTF，约 30 B）+ metadata + 标记。
     */
    private static final int RECORD_FIXED_OVERHEAD_BYTES = 50;

    /** 溢出临时件的前缀 / 后缀；启动清理按它识别"上一次运行留下的孤儿件"。 */
    private static final String SPILL_PREFIX = "rollback-ledger-";
    private static final String SPILL_SUFFIX = ".tmp";

    /**
     * 清理上一次运行残留的溢出临时件。
     *
     * <p><b>为什么需要</b>：临时件只在 {@link #close()} 里删除，而崩溃 / 强杀不会走到那里；
     * 它的体积与作用域同阶（现上限下一次失败放置约 600 MB 级），留着就是纯垃圾。
     * 同一目录里的 {@code rollback-notices.nbt} 有坏文件隔离机制，这里对应的是"启动清扫"。</p>
     *
     * <p><b>安全性</b>：进程内账本全部是"作业建立到终结"的短生命周期对象，服务端启动时
     * 不可能有活跃账本，因此凡是匹配前缀的都可安全删除；删除失败只记 WARN，不影响启动
     * （文件锁等 Windows 常见情形不该挡住开服）。</p>
     *
     * @param worldDirectory 世界存档目录
     * @return 实际删除的文件数
     */
    public static int cleanOrphanedSpillFiles(Path worldDirectory) {
        if (worldDirectory == null) {
            return 0;
        }
        Path directory = worldDirectory.resolve("qz_architect");
        if (!Files.isDirectory(directory)) {
            return 0;
        }
        int removed = 0;
        try (java.util.stream.Stream<Path> files = Files.list(directory)) {
            java.util.Iterator<Path> iterator = files.iterator();
            while (iterator.hasNext()) {
                Path candidate = iterator.next();
                String name = candidate.getFileName().toString();
                if (!name.startsWith(SPILL_PREFIX) || !name.endsWith(SPILL_SUFFIX)) {
                    continue;
                }
                try {
                    if (Files.deleteIfExists(candidate)) {
                        removed++;
                    }
                } catch (IOException failure) {
                    QzArchitect.LOG.warn("Could not delete an orphaned rollback ledger " + candidate, failure);
                }
            }
        } catch (IOException failure) {
            QzArchitect.LOG.warn("Could not scan for orphaned rollback ledgers under " + directory, failure);
        }
        if (removed > 0) {
            QzArchitect.LOG.info("Removed {} orphaned rollback ledger file(s) left by a previous run", removed);
        }
        return removed;
    }

    private final Path spillFile;
    private final PagedRecordStore<Record> store;
    private final BlockIdentityResolver blockIdentity;

    /**
     * @param worldDirectory 世界存档目录（溢出文件落在其下的 {@code qz_architect/}）
     * @param blockIdentity  方块身份解析（平台侧查注册表；用例可注入合成名实现，见端口说明）
     * @throws IOException 溢出文件无法创建
     */
    public RollbackLedger(Path worldDirectory, BlockIdentityResolver blockIdentity) throws IOException {
        this.blockIdentity = Objects.requireNonNull(blockIdentity, "blockIdentity");
        Path directory = worldDirectory.resolve("qz_architect");
        Files.createDirectories(directory);
        spillFile = Files.createTempFile(directory, SPILL_PREFIX, SPILL_SUFFIX);
        final RandomAccessFile file = new RandomAccessFile(spillFile.toFile(), "rw");
        // 页长由本载体自己记账：页是变长的（每条记录的字节数不定），只有写下它的那一刻知道长度。
        // 用**按下标增长的 int 数组**而不是 HashMap：页索引条目数与"记录数 / 页大小"同阶，
        // 而记录数可以极大——按新立的"内存门槛须给可复算证据"口径实算，两张 HashMap 在字节墙上限
        // （2.15e9 格）下约 768 MB，换成每页 4 字节的数组后约 32 MB。索引不该先于数据撞墙。
        final PageLengths pageLengths = new PageLengths();
        store = new PagedRecordStore<Record>(PAGE_SIZE, MAX_RESIDENT_PAGES, new PagedRecordStore.PageSink() {

            @Override
            public long append(long pageIndex, byte[] page) throws IOException {
                synchronized (file) {
                    long offset = file.length();
                    file.seek(offset);
                    file.write(page);
                    pageLengths.set(pageIndex, page.length);
                    return offset;
                }
            }

            @Override
            public byte[] read(long pageIndex, long offset) throws IOException {
                synchronized (file) {
                    int length = pageLengths.get(pageIndex);
                    if (length == 0) {
                        throw new IOException("Rollback ledger page " + pageIndex + " has no recorded length");
                    }
                    byte[] page = new byte[length];
                    file.seek(offset);
                    file.readFully(page);
                    return page;
                }
            }

            @Override
            public void close() throws IOException {
                file.close();
            }
        }, new PagedRecordStore.Codec<Record>() {

            @Override
            public byte[] encode(Record record) throws IOException {
                return record.encode();
            }

            @Override
            public Record decode(byte[] data) throws IOException {
                return Record.decode(data, blockIdentity);
            }
        });
    }

    /**
     * 记录一格的原始状态。
     *
     * @param world 世界
     * @param x     世界 X
     * @param y     世界 Y
     * @param z     世界 Z
     * @throws IOException 溢出写失败（<b>必须传播</b>：静默丢记录会让回滚还原不回去）
     */
    public void capture(WorldServer world, int x, int y, int z) throws IOException {
        store.add(Record.capture(world, x, y, z, blockIdentity));
    }

    /**
     * 本账本的内存上界（字节），<b>可复算</b>——按本仓新立的"内存门槛须给可复算证据"口径。
     *
     * <p>算式 = {@code 驻留页数 × 每页记录数 × (单条固定开销 + 单条 TE NBT 字节数)}
     * ＋ 两张按下标索引表的开销。其中<b>单条 TE NBT 不受解码限额约束</b>（那些限额只管蓝图里的
     * TE 载荷，不管世界里实际 TE 的大小），因此这个值<b>不是常数</b>：GTNH 下单个 TE NBT
     * 数十 KB 很常见。</p>
     *
     * <p>实算（{@code temp} 复算脚本，页 256 / 驻留 4 页）：单条 TE 0/1 KiB/4 KiB/16 KiB/40 KiB
     * 分别对应驻留上界约 0/1/4/16/40 MB。调用方据此判断本账本的量级，而不是相信一个"很小"的印象。</p>
     *
     * @param maxTileEntityNbtBytes 单条记录里 TE NBT 的字节上界估计
     * @return 驻留记录本体的字节上界（不含索引表；索引表约 12 字节/页）
     */
    public static long residentBytesUpperBound(int maxTileEntityNbtBytes) {
        if (maxTileEntityNbtBytes < 0) {
            throw new IllegalArgumentException("maxTileEntityNbtBytes must not be negative");
        }
        long perRecord = RECORD_FIXED_OVERHEAD_BYTES + maxTileEntityNbtBytes;
        return (long) MAX_RESIDENT_PAGES * PAGE_SIZE * perRecord;
    }

    /**
     * @param index 记录下标
     * @return 该格原始状态
     * @throws IOException 回读溢出页失败
     */
    public Record get(long index) throws IOException {
        return store.get(index);
    }

    /** @return 已记录格数 */
    public long size() {
        return store.size();
    }

    /** @return 当前驻留内存的页数（诊断用） */
    public int getResidentPageCount() {
        return store.getResidentPageCount();
    }

    /** @return 溢出文件路径（诊断用） */
    public Path getSpillFile() {
        return spillFile;
    }

    @Override
    public void close() throws IOException {
        try {
            store.close();
        } finally {
            // 临时件用完即删：它不是持久账本，留着只会积累垃圾文件
            Files.deleteIfExists(spillFile);
        }
    }

    /**
     * 一格的原始状态：坐标 + 方块注册名 + metadata + 可选 TE NBT。
     *
     * <p>与既有 {@code OriginalBlockState} 的还原语义逐条对齐（先在位则 {@code setBlock} 判存在、
     * 再恢复 metadata 与 TE、最后校验），差别只在"方块按注册名持久化"。</p>
     */
    public static final class Record {

        private final int x;
        private final int y;
        private final int z;
        private final Block block;
        private final String blockName;
        private final int metadata;
        private final NBTTagCompound tileEntityNbt;

        private Record(int x, int y, int z, Block block, String blockName, int metadata, NBTTagCompound nbt) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.block = block;
            this.blockName = blockName;
            this.metadata = metadata;
            this.tileEntityNbt = nbt;
        }

        private static Record capture(
            WorldServer world,
            int x,
            int y,
            int z,
            BlockIdentityResolver blockIdentity) {
            Block block = world.getBlock(x, y, z);
            String name = blockIdentity.nameOf(block);
            if (name == null) {
                throw new IllegalStateException("Block has no registry name at " + x + ", " + y + ", " + z);
            }
            int metadata = world.getBlockMetadata(x, y, z);
            TileEntity tileEntity = world.getTileEntity(x, y, z);
            NBTTagCompound nbt = null;
            if (tileEntity != null) {
                nbt = new NBTTagCompound();
                tileEntity.writeToNBT(nbt);
            }
            return new Record(x, y, z, block, name.toString(), metadata, nbt);
        }

        /**
         * 编码为字节（页溢出用）。
         *
         * <p>包内可见而非 private：{@code decode} 的失败语义（注册名解不出必须抛，不得静默变空气）
         * 是数据安全防线，需要能被直接测到——见 {@code RollbackLedgerTest}。完整的编码↔解码往返
         * 需要真实方块注册表（纯 JUnit JVM 里 {@code Block.blockRegistry} 为空且注册要经 FML
         * {@code GameData}），故那一条只能由实机覆盖。</p>
         */
        byte[] encode() throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream output = new DataOutputStream(bytes);
            output.writeInt(x);
            output.writeInt(y);
            output.writeInt(z);
            output.writeUTF(blockName);
            output.writeInt(metadata);
            if (tileEntityNbt == null) {
                output.writeBoolean(false);
            } else {
                output.writeBoolean(true);
                CompressedStreamTools.write(tileEntityNbt, output);
            }
            output.flush();
            return bytes.toByteArray();
        }

        static Record decode(byte[] data, BlockIdentityResolver blockIdentity) throws IOException {
            DataInputStream input = new DataInputStream(new ByteArrayInputStream(data));
            int x = input.readInt();
            int y = input.readInt();
            int z = input.readInt();
            String blockName = input.readUTF();
            int metadata = input.readInt();
            NBTTagCompound nbt = input.readBoolean() ? CompressedStreamTools.read(input) : null;
            Block block = resolveBlock(blockName, x, y, z, blockIdentity);
            return new Record(x, y, z, block, blockName, metadata, nbt);
        }

        /**
         * 按注册名解出方块。
         *
         * <p><b>不能靠 {@code instanceof Block} 判失败</b>：{@code Block.blockRegistry} 是 FML 的
         * {@code FMLControlledNamespacedRegistry}，其 {@code getObject(name)} 在名字不存在时返回
         * {@code optionalDefaultObject}——<b>对方块而言就是空气</b>。所以"解不出"不会表现为类型不符，
         * 而会表现为<b>静默拿到空气</b>：那一格会被"还原"成空气，且 {@code restoreBlock} 拿到空气后
         * 照样返回 true（报告成功）。这是回滚报告与实际结果不一致，属数据安全类缺陷。</p>
         *
         * <p>因此先 {@code containsKey} 判存在（与 {@code LegacyBlockStateAdapter} 的既有写法一致），
         * 解不出即抛——回滚无法进行必须如实上报，绝不能悄悄把方块换成空气。</p>
         */
        private static Block resolveBlock(
            String blockName,
            int x,
            int y,
            int z,
            BlockIdentityResolver blockIdentity) {
            if (!blockIdentity.knows(blockName)) {
                throw new IllegalStateException(
                    "Rollback ledger cannot resolve block " + blockName + " at " + x + ", " + y + ", " + z);
            }
            Block resolved = blockIdentity.blockOf(blockName);
            if (resolved == null) {
                throw new IllegalStateException(
                    "Rollback ledger resolved " + blockName + " to a non-block at " + x + ", " + y + ", " + z);
            }
            return resolved;
        }

        /** @return 该格是否与记录一致（方块 + metadata + TE 有无）。 */
        public boolean matchesStable(WorldServer world) {
            return world.getChunkProvider().chunkExists(x >> 4, z >> 4)
                && world.getBlock(x, y, z) == block
                && world.getBlockMetadata(x, y, z) == metadata
                && (world.getTileEntity(x, y, z) != null) == (tileEntityNbt != null);
        }

        /** 还原方块本体（与既有回滚第一段同义）。 */
        public boolean restoreBlock(WorldServer world) {
            if (!world.getChunkProvider().chunkExists(x >> 4, z >> 4)) {
                return false;
            }
            if (world.getBlock(x, y, z) != block) {
                boolean changed = world.setBlock(x, y, z, block, metadata, 0);
                if (!changed && world.getBlock(x, y, z) != block) {
                    return false;
                }
            }
            return world.getBlock(x, y, z) == block;
        }

        /** 还原 metadata 与 TE（与既有回滚第二段同义）。 */
        public boolean restoreData(WorldServer world) {
            if (!world.getChunkProvider().chunkExists(x >> 4, z >> 4) || world.getBlock(x, y, z) != block) {
                return false;
            }
            if (world.getBlockMetadata(x, y, z) != metadata) {
                world.setBlockMetadataWithNotify(x, y, z, metadata, 0);
            }
            TileEntity current = world.getTileEntity(x, y, z);
            if (tileEntityNbt == null) {
                if (current != null) {
                    world.removeTileEntity(x, y, z);
                }
            } else {
                NBTTagCompound copy = (NBTTagCompound) tileEntityNbt.copy();
                if (current == null) {
                    current = TileEntity.createAndLoadEntity(copy);
                    if (current == null) {
                        return false;
                    }
                    world.setTileEntity(x, y, z, current);
                } else {
                    current.readFromNBT(copy);
                    current.validate();
                }
                current.markDirty();
            }
            return matchesExact(world);
        }

        private boolean matchesExact(WorldServer world) {
            if (!world.getChunkProvider().chunkExists(x >> 4, z >> 4)
                || world.getBlock(x, y, z) != block
                || world.getBlockMetadata(x, y, z) != metadata) {
                return false;
            }
            TileEntity current = world.getTileEntity(x, y, z);
            if (tileEntityNbt == null) {
                return current == null;
            }
            if (current == null) {
                return false;
            }
            NBTTagCompound currentNbt = new NBTTagCompound();
            current.writeToNBT(currentNbt);
            return tileEntityNbt.equals(currentNbt);
        }

        /** @return 坐标（日志用） */
        public String coordinates() {
            return x + ", " + y + ", " + z;
        }

        /** @return 世界 X */
        public int getX() {
            return x;
        }

        /** @return 世界 Y */
        public int getY() {
            return y;
        }

        /** @return 世界 Z */
        public int getZ() {
            return z;
        }
    }

}
