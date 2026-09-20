package club.heiqi.qz_architect.integration.minecraft;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

import club.heiqi.qz_architect.server.ChunkSupplyPlatform;
import net.minecraft.server.management.PlayerManager;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.chunk.storage.IChunkLoader;
import net.minecraft.world.gen.ChunkProviderServer;

/**
 * 供给层端口的 1.7.10 实现：<b>区块可用性唯一的 MC 触点</b>。
 *
 * <p>四件事都在这里收口：内存判据（{@code ChunkProviderServer.chunkExists}）、磁盘判据
 * （{@code AnvilChunkLoader.chunkExists}）、加载/生成（{@code loadChunk}）、标记卸载
 * （{@code unloadChunksIfNotNearSpawn}）。供给层本身不 import 任何 MC 类型，于是纯 JVM 用例可以
 * 推着真实状态机跑完「就绪 / 让出 / 失败」三类结论。</p>
 *
 * <p><b>为什么 {@link #generated} 要先查文件</b>：{@code AnvilChunkLoader.chunkExists} 内部走
 * {@code RegionFileCache.createOrLoadRegionFile}，而后者会 {@code mkdirs()} 并 {@code new RegionFile(file)}
 * ——对一个只读探测来说那是写盘副作用，会在存档里留下空的 {@code r.x.z.mca}。先判文件是否存在即可把
 * 副作用挡在外面；判不出来按「未生成」返回是安全的（只会让调用方走「加载」路径，而原版那条路径本来
 * 就是「已生成则读、未生成则生成」）。</p>
 *
 * <p><b>一条必须知道的原版机制（第 77 路 F4）</b>：{@code loadChunk} 的读盘异常<b>不会</b>以
 * {@link java.io.IOException} 冒到这里——{@code ChunkProviderServer.safeLoadChunk} 把它 catch 成 null，
 * {@code originalLoadChunk} 随后转而调用 {@code provideChunk} <b>当场生成新地形</b>并覆盖保存。两个后果：
 * ① 本实现的 {@link #load} 从不抛 IOException，供给层的 {@code READ_FAILED} 真正覆盖的只有「生成期抛异常」
 * 与「调用返回后区块仍不可读」；② 供给层报 READY 的含义是「这个区块现在读得到」，<b>不等于</b>
 * 「读到的是磁盘上原本那一份」——磁盘上已生成但读不出来的区块会被静默重新生成。这是原版行为、不是本层
 * 引入的，但创建侧若要区分「世界原状」与「重新生成的地形」，得自己另找判据（例如比较生成计数突变）。</p>
 *
 * <p><b>两条尚未实测、但会影响本层行为的原版事实（第 78 路登记，均为推断）</b>：
 * ① {@code ChunkProviderServer.unloadQueuedChunks} 对每个待卸载区块无条件走 {@code safeSaveChunk}
 * （没有 {@code isModified} 判定），所以本层「读完即标记卸载」的频次会放大「无改动区块被反复落盘」
 * 的代价——这是原版行为、不是本层引入的，但本层让它发生得更频繁。
 * ② 原版在玩家传送维度 / 位置的路径上会调用 {@code unloadAllChunks()}（第 78 路实测指向
 * {@code PlayerManager:92}），它会把本作业正持有的列一并标记卸载；本层下一次 {@code load()} 会撤销
 * 标记，代价是那一轮多一次读盘。两条都登记在此，以免后续把现象读成供给层的缺陷。</p>
 *
 * <p><b>为什么不做 region 文件存在性缓存</b>：本次捕获自己就会生成区块、从而新建 region 文件，
 * 静态缓存必须有失效通道才不会给出错判；而每次 {@code File.isFile()} 只是一次 stat，供给层也只在
 * 单个未就绪区块上调用它（每 tick 至多 {@code chunksPerTick} 次），不值得为此引入缓存与其失效纪律。</p>
 */
public final class MinecraftChunkSupplyPlatform implements ChunkSupplyPlatform {

    /**
     * 跨作业的共享持有记账：世界 → （区块列键 → 持有计数 + 是否由租约加载过）。
     *
     * <p><b>为什么是静态表</b>：本类每个作业一份实例（作业各持一个 {@link ChunkSupplyPlatform}），而"同一列
     * 被多个作业共用"这件事必须跨实例才看得见。表用弱键挂在世界上，条目在最后一个持有者释放时立刻删除，
     * 因此其规模只与"当前被多个作业同时持有的列数"同阶，不随世界大小增长。</p>
     *
     * <p>线程纪律：区块操作只在服务端主线程发生，这里仍加锁是因为世界可能被多条线程观测；表的读写都很短。</p>
     */
    private static final Map<WorldServer, Map<Long, Lease>> LEASES =
        new WeakHashMap<WorldServer, Map<Long, Lease>>();

    /** 一列的共享持有状态。 */
    private static final class Lease {

        private int holders;
        /** 任一持有者真正加载过这一列；决定最后一个持有者释放时是否允许标记卸载。 */
        private boolean loadedByLease;
    }

    private final WorldServer world;

    public MinecraftChunkSupplyPlatform(WorldServer world) {
        this.world = world;
    }

    /**
     * {@inheritDoc}
     *
     * <p>这里读的 {@code World.chunkProvider} 只在世界构造期赋值、全树无置空点，因此本判据在实践中恒为
     * true（第 77 路 F8）。保留它而不是返回常量，是为了让端口契约在别的世界实现下仍然成立。</p>
     */
    @Override
    public boolean providerAvailable() {
        return world.getChunkProvider() != null;
    }

    @Override
    public boolean loaded(int chunkX, int chunkZ) {
        // 只查内存哈希表（ChunkProviderServer.chunkExists 的全部实现），因此可以被逐格推进路径
        // 高频调用。这里刻意走 IChunkProvider 接口：查「在不在内存」是接口承诺的能力，不该假设实现类型
        IChunkProvider provider = world.getChunkProvider();
        return provider != null && provider.chunkExists(chunkX, chunkZ);
    }

    @Override
    public boolean generated(int chunkX, int chunkZ) {
        ChunkProviderServer server = serverProvider();
        if (server == null || !(server.currentChunkLoader instanceof AnvilChunkLoader)) {
            // 非 Anvil（例如自研或转换期加载器）没有「磁盘上有没有」这个查询，按未生成处理
            return false;
        }
        AnvilChunkLoader anvil = (AnvilChunkLoader) server.currentChunkLoader;
        if (!regionFile(anvil, chunkX, chunkZ).isFile()) {
            return false;
        }
        return anvil.chunkExists(world, chunkX, chunkZ);
    }

    @Override
    public void load(int chunkX, int chunkZ) {
        IChunkProvider provider = world.getChunkProvider();
        if (provider == null) {
            throw new IllegalStateException("Chunk provider is unavailable");
        }
        // 同步：已生成走读盘，未生成走 provideChunk 当场生成并级联邻居；且 loadChunk 会撤销待卸载标记
        provider.loadChunk(chunkX, chunkZ);
    }

    @Override
    public void retain(int chunkX, int chunkZ, boolean loadedByThisHolder) {
        synchronized (LEASES) {
            Map<Long, Lease> columns = LEASES.get(world);
            if (columns == null) {
                columns = new HashMap<Long, Lease>();
                LEASES.put(world, columns);
            }
            Long key = Long.valueOf(keyOf(chunkX, chunkZ));
            Lease lease = columns.get(key);
            if (lease == null) {
                lease = new Lease();
                columns.put(key, lease);
            }
            lease.holders++;
            if (loadedByThisHolder) {
                lease.loadedByLease = true;
            }
        }
    }

    @Override
    public boolean releaseRetained(int chunkX, int chunkZ) {
        synchronized (LEASES) {
            Map<Long, Lease> columns = LEASES.get(world);
            if (columns == null) {
                return false;
            }
            Long key = Long.valueOf(keyOf(chunkX, chunkZ));
            Lease lease = columns.get(key);
            if (lease == null) {
                return false;
            }
            if (lease.holders > 0) {
                lease.holders--;
            }
            if (lease.holders > 0) {
                return false;
            }
            // 最后一个持有者走了：条目立刻删除，表只与"当前被多方持有的列数"同阶
            columns.remove(key);
            if (columns.isEmpty()) {
                LEASES.remove(world);
            }
            return lease.loadedByLease;
        }
    }

    @Override
    public void markUnload(int chunkX, int chunkZ) {
        ChunkProviderServer server = serverProvider();
        if (server == null) {
            // 非 ChunkProviderServer 的世界没有「标记卸载」这个入口；不标记比乱标记安全
            return;
        }
        // F4：历史加载归属 ≠ 现在没人用。玩家在作业运行期间走近这一列时，原版自动存档都会放过它
        //（WorldServer.saveAllChunks 只在 !func_152621_a 时才排队卸载），作业收尾没有理由更激进。
        PlayerManager manager = world.getPlayerManager();
        if (manager != null && manager.func_152621_a(chunkX, chunkZ)) {
            return;
        }
        // 强制加载票据（chunkloader / 传送门 / 锚等）持有这一列时同样不能卸：那不是本作业的列
        if (world.getPersistentChunks().containsKey(new ChunkCoordIntPair(chunkX, chunkZ))) {
            return;
        }
        // 只是标记；真正卸载在原版每 tick 的 unloadQueuedChunks，且 spawn 128 格内不会被卸
        server.unloadChunksIfNotNearSpawn(chunkX, chunkZ);
    }

    @Override
    public int residentChunks() {
        ChunkProviderServer server = serverProvider();
        return server == null ? 0 : server.loadedChunks.size();
    }

    /**
     * @return 世界的提供者，仅当它确实是 {@code ChunkProviderServer} 时给出；否则 null
     *
     * <p>「磁盘判据 / 标记卸载 / 驻留观测」这三件事是 {@code ChunkProviderServer} 独有的能力，
     * 只能按类型取；取不到时各自退化成「未生成 / 不标记 / 0」——都是安全方向（不写盘、不污染、
     * 只影响观测），不会把「类型不认识」变成一次错误的写入。</p>
     */
    private ChunkProviderServer serverProvider() {
        IChunkProvider provider = world.getChunkProvider();
        return provider instanceof ChunkProviderServer ? (ChunkProviderServer) provider : null;
    }

    /** 区块列键：与 {@code ChunkSupply} 的口径一致（X 高 32 位、Z 低 32 位），跨两侧对齐。 */
    private static long keyOf(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }

    private static File regionFile(AnvilChunkLoader loader, int chunkX, int chunkZ) {
        File regionDirectory = new File(loader.chunkSaveLocation, "region");
        return new File(regionDirectory, "r." + (chunkX >> 5) + "." + (chunkZ >> 5) + ".mca");
    }
}
