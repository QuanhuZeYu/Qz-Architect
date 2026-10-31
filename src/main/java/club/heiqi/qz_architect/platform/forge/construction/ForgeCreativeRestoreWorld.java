package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;

import club.heiqi.qz_architect.core.construction.ConstructionFailure;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Map;
import java.util.UUID;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import cpw.mods.fml.relauncher.ReflectionHelper;

/**
 * 宿主直接写区块存储恢复原始快照；setBlock 的 onBlockAdded/breakBlock 回调归常规放置流程。
 * 初始 TE 与格位一同安装，方块齐备后重装最终 TE，随后发布邻居更新并单列局部异常。
 */
final class ForgeCreativeRestoreWorld implements CreativeRestoreJob.WorldAccess {

    private static final Method RELIGHT_COLUMN = ReflectionHelper.findMethod(
        Chunk.class,
        null,
        new String[] { "relightBlock", "func_76615_h" },
        int.class,
        int.class,
        int.class);
    private final Thread host = Thread.currentThread();
    private final WorldServer world;
    private final ForgeConstructionChunks chunks;
    private final ForgeConstructionChunks lightChunks;
    // 当前世界对齐的 16³ 单元独占工作集；预算退出时保留游标和区块占用，刷新完成后释放。
    private final BitSet updates = new BitSet(4096), lights = new BitSet(4096);
    private final int[] columnTops = new int[256];
    private Chunk chunk;
    private ExtendedBlockStorage section;
    private int baseX, baseY, baseZ;
    private boolean closed, modified, relightAll, lightWindow, flushing, shuttingDown, preparingWindow;
    private int flushPhase, flushColumn, flushLight, flushUpdate;
    private java.util.function.Consumer<Throwable> itemProblem;

    void onProblem(java.util.function.Consumer<Throwable> listener) {
        itemProblem = java.util.Objects.requireNonNull(listener);
    }

    ForgeCreativeRestoreWorld(InstanceFacts facts, WorldServer world) {
        if (world == null || world.isRemote || world.provider.dimensionId != facts.dimension)
            throw new IllegalArgumentException("创造恢复世界与实例不符");
        this.world = world;
        chunks = new ForgeConstructionChunks(world);
        lightChunks = new ForgeConstructionChunks(world);
    }

    int height() {
        return world.getHeight();
    }

    private void requireHost() throws IOException {
        if (Thread.currentThread() != host) throw new ConstructionFailure("创造恢复世界操作必须在服务器线程");
        if (closed) throw new ConstructionFailure("创造恢复世界端口已关闭");
        if (world.captureBlockSnapshots) throw new IOException("世界正在捕获其他操作，不能恢复原始数据");
    }

    static Block block(String identity) throws IOException {
        Block block = (Block) Block.blockRegistry.getObject(identity);
        if (block == null || !identity.equals(Block.blockRegistry.getNameForObject(block)))
            throw new IOException("方块注册身份不可用：" + identity);
        return block;
    }

    boolean prepare(int stage, int x, int y, int z, long deadline) throws IOException {
        requireHost();
        if (stage == 6) return true;
        try {
            if (chunk != null && (baseX != (x & ~15) || baseY != (y & ~15) || baseZ != (z & ~15))) {
                if (!hasEffects()) finishFlush();
                else if (!flush(deadline)) return false;
            }
            preparingWindow = true;
            if (chunk == null) {
                if (!chunks.retainRegions(
                    java.util.Collections.singletonList(new int[] { x >> 4, z >> 4, x >> 4, z >> 4 }),
                    deadline)) return false;
                acquireUnit(x, y, z);
            } else if (baseX != (x & ~15) || baseY != (y & ~15) || baseZ != (z & ~15))
                throw new ConstructionFailure("恢复动作跨单元前尚未提交更新");
            if ((stage == 0 || stage == 1 || stage == 3 || stage == 4) && !lightWindow) {
                if (!lightChunks.retainRegions(
                    java.util.Collections.singletonList(
                        new int[] { (baseX - 18) >> 4, (baseZ - 18) >> 4, (baseX + 33) >> 4, (baseZ + 33) >> 4 }),
                    deadline)) return false;
                lightWindow = true;
            }
            preparingWindow = false;
            return true;
        } catch (ForgeConstructionChunks.CapacityGap gap) {
            throw new CreativeRestoreJob.CapabilityGap(gap.getMessage(), gap);
        }
    }

    void apply(int stage, int x, int y, int z, String identity, int metadata, NBTTagCompound tag) throws IOException {
        requireHost();
        if (stage == 6) {
            if (tag == null) {
                // MalisisDoors 等提供者的上半部工厂可返回 null，TE 需求由具体 metadata 的工厂结果确定。
                // 工厂在预检阶段确认来源需求；所需资料缺失时在写入前失败，初始 TE 采用完整来源构造。
                if (block(identity).createTileEntity(world, metadata) != null) throw new IOException(
                    "原始TE资料缺失：" + identity + " metadata=" + metadata + " @ " + x + "," + y + "," + z);
            } else preflight(identity, metadata, tag, x, y, z);
            return;
        }
        acquireUnit(x, y, z);
        if (stage == 0 || stage == 1 || stage == 3 || stage == 4) ensureLightWindow();
        if (stage == 3) {
            relightAll = true;
            return;
        }
        if (stage == 2) {
            chunk.setChunkModified();
            spawn(tag);
            return;
        }
        Block block = block(identity);
        if (stage == 0) {
            // 初始 TE 与格位一同安装，取消时已完成箱体保有库存；全部方块完成后重装最终 TE。
            TileEntity initial = restoredTile(tag, x, y, z);
            queueUpdate(x, y, z, true);
            modified = true;
            chunk.setChunkModified();
            world.removeTileEntity(x, y, z);
            if (section == null) {
                section = chunk.getBlockStorageArray()[y >> 4];
                if (section == null) section = createSection();
            }
            section.func_150818_a(x & 15, y & 15, z & 15, block);
            section.setExtBlockMetadata(x & 15, y & 15, z & 15, metadata);
            if (initial != null) {
                world.setTileEntity(x, y, z, initial);
                initial.markDirty();
            }
        } else if (stage == 1) {
            TileEntity tile = restoredTile(tag, x, y, z);
            queueUpdate(x, y, z, true);
            modified = true;
            chunk.setChunkModified();
            world.setTileEntity(x, y, z, tile);
            tile.markDirty();
        } else if (stage == 4) {
            queueUpdate(x, y, z, false);
            world.notifyBlocksOfNeighborChange(x, y, z, block);
        } else throw new IOException("未知创造恢复阶段");
    }

    /** 两次 TE 安装共用缺省规则；显式空库存也是蓝图事实，现场仅补未声明的库存。 */
    private TileEntity restoredTile(NBTTagCompound tag, int x, int y, int z) throws IOException {
        if (tag == null) return null;
        TileEntity tile = TileEntity.createAndLoadEntity(tag);
        if (tile == null) throw new CreativeRestoreJob.CapabilityGap("TE类型无法构造：" + tag.getString("id"));
        if (!(tile instanceof IInventory) || tag.hasKey("Items") || tag.hasKey("Inventory")) return tile;
        // 类型预检不加载现场；正式应用已持有目标区块，写入前按最新现场重新校验。
        if (!world.getChunkProvider().chunkExists(x >> 4, z >> 4)) return tile;
        TileEntity previous = world.getTileEntity(x, y, z);
        if (!(previous instanceof IInventory)) return tile;
        IInventory source = (IInventory) previous, target = (IInventory) tile;
        String context = " blockEntity=" + tag.getString("id") + " @ " + x + "," + y + "," + z;
        try {
            int slots = source.getSizeInventory();
            if (previous.getClass() != tile.getClass() || slots != target.getSizeInventory())
                throw new CreativeRestoreJob.CapabilityGap("缺省库存与目标TE类别或槽数不兼容" + context);
            for (int slot = 0; slot < slots; slot++) {
                ItemStack stack = source.getStackInSlot(slot);
                target.setInventorySlotContents(slot, stack == null ? null : stack.copy());
            }
            // 宿主 setter 可能截断堆叠；只修改未安装的新 TE，完整回读通过后才允许移除现场。
            for (int slot = 0; slot < slots; slot++)
                if (!ItemStack.areItemStacksEqual(source.getStackInSlot(slot), target.getStackInSlot(slot)))
                    throw new CreativeRestoreJob.CapabilityGap("目标TE无法精确保留缺省库存 slot=" + slot + context);
        } catch (RuntimeException failure) {
            throw new CreativeRestoreJob.CapabilityGap("缺省库存无法安全保留" + context, failure);
        }
        return tile;
    }

    private void spawn(NBTTagCompound tag) throws IOException {
        // Riding/Leash 关系需要完整恢复能力；此入口遇到关系来源时报告失败。
        if (tag.hasKey("Riding") || tag.hasKey("Leash")) throw new IOException("实体关系来源尚无完整恢复能力");
        UUID id = UUID.randomUUID();
        tag.setLong("UUIDMost", id.getMostSignificantBits());
        tag.setLong("UUIDLeast", id.getLeastSignificantBits());
        tag.removeTag("PersistentIDMSB");
        tag.removeTag("PersistentIDLSB");
        Entity entity = EntityList.createEntityFromNBT(tag, world);
        if (entity == null) throw new IOException("实体类型不可用：" + tag.getString("id"));
        // readFromNBT 按 Pos 重建位置，悬挂实体按 Tile 锚点重建包围盒；生成时沿用该结果。
        if (!world.spawnEntityInWorld(entity))
            throw new IOException("平台未接受恢复实体：" + tag.getString("id"));
    }

    private void acquireUnit(int x, int y, int z) throws IOException {
        int nextX = x & ~15, nextY = y & ~15, nextZ = z & ~15;
        if (flushing) throw new IOException("创造恢复上一单元尚未刷新完成");
        if (chunk != null && baseX == nextX && baseY == nextY && baseZ == nextZ) return;
        if (chunk != null) throw new IOException("创造恢复跨单元前尚有待提交更新");
        if (!chunks.holds(x, z)) throw new IOException("恢复动作区块尚未准备完成");
        baseX = nextX;
        baseY = nextY;
        baseZ = nextZ;
        chunk = world.getChunkFromChunkCoords(x >> 4, z >> 4);
        section = y >= 0 && y < world.getHeight() ? chunk.getBlockStorageArray()[y >> 4] : null;
    }

    private ExtendedBlockStorage createSection() {
        ExtendedBlockStorage created = new ExtendedBlockStorage(baseY, !world.provider.hasNoSky);
        // null section 的天光来自高度图；安装存储前复制每格既有天光，保持其余空气亮度。
        if (!world.provider.hasNoSky)
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = 0; y < 16; y++)
                created.setExtSkylightValue(x, y, z, chunk.getSavedLightValue(EnumSkyBlock.Sky, x, baseY + y, z));
        chunk.getBlockStorageArray()[baseY >> 4] = created;
        return created;
    }

    private void queueUpdate(int x, int y, int z, boolean column) {
        int local = (x & 15) | ((z & 15) << 4) | ((y & 15) << 8);
        updates.set(local);
        lights.set(local);
        if (column) {
            int index = local & 255;
            columnTops[index] = Math.max(columnTops[index], y + 1);
        }
    }

    /** 两类光传播保留原版删光再回填；列入口还访问四邻列，因此窗口覆盖单元外18格。 */
    private void ensureLightWindow() throws IOException {
        if (!lightWindow) throw new IOException("恢复动作光照窗口尚未准备完成");
    }

    private void updateLight(int x, int y, int z) throws IOException {
        // func_147451_t 合并两类结果为 OR；此处分别核验天光与方块光的处理结果。
        if (!world.doChunksNearChunkExist(x, y, z, 17)) throw new IOException("创造恢复光照邻区块不完整");
        if (!world.provider.hasNoSky && !world.updateLightByType(EnumSkyBlock.Sky, x, y, z))
            throw new IOException("创造恢复天光更新未执行");
        if (!world.updateLightByType(EnumSkyBlock.Block, x, y, z)) throw new IOException("创造恢复方块光更新未执行");
    }

    /**
     * relightBlock 从 max(变更前高度,最高变动格+1) 下扫，维护高度图及变更前后高度间的直射天光。
     * generateSkylightMap 会留下封顶下方的原有正天光；此处配合分类传播处理残留天光与方块光。
     */
    private void relightColumn(int index, int top) throws IOException {
        int x = index & 15, z = index >> 4, previous = chunk.heightMap[index];
        // 原版入口以 &255 读取旧高度；保留真实扫描起点，再将256归到255，顶格另行传播。
        top = Math.max(top, previous);
        if (previous == 256) chunk.heightMap[index] = 255;
        chunk.precipitationHeightMap[index] = -999;
        try {
            RELIGHT_COLUMN.invoke(chunk, x, top, z);
        } catch (IllegalAccessException error) {
            chunk.heightMap[index] = previous;
            throw new IOException("原版列光照入口不可用", error);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Error) throw (Error) cause;
            throw new IOException("原版列光照修复失败 @ " + (baseX + x) + "," + (baseZ + z), cause);
        }
        if (previous == 256 && !world.provider.hasNoSky) {
            if (!world.updateLightByType(EnumSkyBlock.Sky, baseX + x, 255, baseZ + z))
                throw new IOException("创造恢复顶层天光更新未执行");
        }
    }

    private static IOException collect(IOException previous, Exception error) {
        IOException failure = error instanceof IOException ? (IOException) error : new IOException("创造恢复批次刷新失败", error);
        if (previous == null) return failure;
        previous.addSuppressed(failure);
        return previous;
    }

    private boolean hasEffects() {
        return modified || relightAll || flushing || !lights.isEmpty() || !updates.isEmpty();
    }

    /** 预算结束时保留当前单元和区块占用；返回 true 后宿主才可安装下一批 cell。 */
    @Override
    public boolean flush(long deadline) throws IOException {
        requireHost();
        if (chunk == null) return true;
        // 前一单元可能已在 prepare 内刷完；新窗口尚未写入时保留加载前沿，避免 finally 将其逐片清空。
        if (preparingWindow && !hasEffects()) return true;
        if (!flushing) {
            flushing = true;
            if (modified) chunk.setChunkModified();
        }
        boolean attempted = false;
        while (true) {
            if (flushPhase == 0) {
                if (!relightAll && lights.isEmpty()) {
                    flushPhase = 2;
                    continue;
                }
                if (flushColumn < columnTops.length) {
                    int index = flushColumn, top = relightAll ? chunk.getTopFilledSegment() + 16 : columnTops[index];
                    if (top == 0) {
                        flushColumn++;
                        continue;
                    }
                    if (attempted && System.nanoTime() >= deadline) return false;
                    attempted = true;
                    flushColumn++;
                    try {
                        relightColumn(index, top);
                    } catch (IOException | RuntimeException error) {
                        itemProblem.accept(new IOException("列光照更新失败，继续后续内容 @ "
                            + (baseX + (index & 15)) + "," + (baseZ + (index >> 4)), error));
                    }
                    continue;
                }
                chunk.heightMapMinimum = Integer.MAX_VALUE;
                for (int height : chunk.heightMap) chunk.heightMapMinimum = Math.min(chunk.heightMapMinimum, height);
                flushPhase = 1;
            } else if (flushPhase == 1) {
                int cell = lights.nextSetBit(flushLight);
                if (cell < 0) {
                    flushPhase = 2;
                    continue;
                }
                if (attempted && System.nanoTime() >= deadline) return false;
                attempted = true;
                flushLight = cell + 1;
                // 逐格按原版流程删光再回填，处理光源删除与遮挡变化；phase4 同样执行。
                try {
                    updateLight(baseX + (cell & 15), baseY + (cell >> 8), baseZ + ((cell >> 4) & 15));
                } catch (IOException | RuntimeException error) {
                    itemProblem.accept(new IOException("单格世界更新失败，继续后续内容 @ "
                        + (baseX + (cell & 15)) + "," + (baseY + (cell >> 8)) + "," + (baseZ + ((cell >> 4) & 15)), error));
                }
            } else {
                if (shuttingDown) {
                    finishFlush();
                    return true;
                }
                int cell = updates.nextSetBit(flushUpdate);
                if (cell < 0) {
                    finishFlush();
                    return true;
                }
                if (attempted && System.nanoTime() >= deadline) return false;
                attempted = true;
                flushUpdate = cell + 1;
                // Forge 按配置阈值发送 section，并逐变动格发送 TE；此处登记全部变动格。
                try {
                    world.markBlockForUpdate(baseX + (cell & 15), baseY + (cell >> 8), baseZ + ((cell >> 4) & 15));
                } catch (RuntimeException error) {
                    itemProblem.accept(new IOException("单格世界更新失败，继续后续内容 @ "
                        + (baseX + (cell & 15)) + "," + (baseY + (cell >> 8)) + "," + (baseZ + ((cell >> 4) & 15)), error));
                }
            }
        }
    }

    private void finishFlush() throws IOException {
        IOException failure = null;
        chunk = null;
        section = null;
        updates.clear();
        lights.clear();
        Arrays.fill(columnTops, 0);
        modified = false;
        relightAll = false;
        lightWindow = false;
        flushing = false;
        preparingWindow = false;
        flushPhase = 0;
        flushColumn = 0;
        flushLight = 0;
        flushUpdate = 0;
        try {
            chunks.close();
        } catch (RuntimeException error) {
            failure = collect(failure, error);
        }
        try {
            lightChunks.close();
        } catch (RuntimeException error) {
            failure = collect(failure, error);
        }
        if (failure != null) throw new ConstructionFailure("创造复原区块资源释放失败", failure);
    }

    private void preflight(String identity, int metadata, NBTTagCompound tag, int x, int y, int z) throws IOException {
        String id = tag.getString("id");
        boolean entity = identity.equals("entity");
        Class<?> type;
        if (entity) type = EntityList.stringToClassMapping.get(id);
        else {
            Map<?, ?> mappings = ReflectionHelper
                .getPrivateValue(TileEntity.class, null, "nameToClassMap", "field_145855_i");
            type = (Class<?>) mappings.get(id);
        }
        if (type == null || Modifier.isAbstract(type.getModifiers())) throw new IOException("来源类型未注册或不可实例化：" + id);
        try {
            if (entity) type.getConstructor(net.minecraft.world.World.class);
            else type.getConstructor();
        } catch (NoSuchMethodException error) {
            throw new IOException("来源类型缺少平台构造入口：" + id, error);
        }
        if (!entity && !identity.equals("tile")) {
            // 注册ID只证明可构造；目标方块工厂才裁决该metadata能绑定的实际TE类型。
            Block target = block(identity);
            if (!target.hasTileEntity(metadata))
                throw new CreativeRestoreJob.CapabilityGap("目标方块没有TE能力：" + identity + " metadata=" + metadata);
            TileEntity expected = target.createTileEntity(world, metadata);
            if (expected == null || expected.getClass() != type) throw new CreativeRestoreJob.CapabilityGap(
                "来源TE与目标方块类型不符：" + id
                    + " -> "
                    + identity
                    + " metadata="
                    + metadata
                    + " expected="
                    + (expected == null ? "none"
                        : expected.getClass()
                            .getName())
                    + " actual="
                    + type.getName());
            restoredTile(tag, x, y, z);
        }
    }

    @Override
    public void close() throws IOException {
        if (Thread.currentThread() != host) throw new IllegalStateException("创造恢复关闭必须在服务器线程");
        if (closed) return;
        IOException failure = null;
        try {
            if (modified || flushing || relightAll || !lights.isEmpty() || !updates.isEmpty())
                failure = new IOException("创造恢复仍有待提交的当前单元更新");
        } finally {
            closed = true;
            try {
                finishFlush();
            } catch (IOException error) {
                failure = collect(failure, error);
            }
        }
        if (failure != null) throw failure;
    }

    /**
     * FMLServerStopping 之后没有下一次宿主 tick。仅提交已经修改的当前16³单元；不继续动作或全图扫描。
     * 光照传播是同步宿主调用，最终保存必须等待它完成；退出时省去网络更新，finally 始终释放票据。
     */
    @Override
    public void shutdown() throws IOException {
        if (Thread.currentThread() != host) throw new IllegalStateException("创造恢复停机必须在服务器线程");
        if (closed) return;
        shuttingDown = true;
        IOException failure = null;
        try {
            if (chunk != null && modified) chunk.setChunkModified();
            flush(Long.MAX_VALUE);
        } catch (IOException | RuntimeException error) {
            failure = collect(failure, error);
        } finally {
            closed = true;
            try {
                finishFlush();
            } catch (IOException error) {
                failure = collect(failure, error);
            }
        }
        if (failure != null) throw failure;
    }
}
