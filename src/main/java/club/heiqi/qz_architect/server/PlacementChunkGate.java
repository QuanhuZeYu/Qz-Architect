package club.heiqi.qz_architect.server;

import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.MinecraftChunkSupplyPlatform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import net.minecraft.world.WorldServer;

/**
 * 放置作业的区块闸门：作业每要碰一个区块列，先问这一层「现在能不能读」。
 *
 * <p><b>为什么放置侧必须有它</b>：1.7.10 的玩家视距只有十几个区块，而一份 501×92×501 的投影覆盖
 * 1024 个区块列（实机存档里那份就是这个尺寸，玩家周围当时只加载了 625 列）。旧实现在受理点与每 tick
 * 各扫一遍整个选区，任一列不在内存就整次拒绝——「巨构必然放不下」不是玩家的操作问题，是判据的问题。
 * 捕获侧早已把同一件事交给 {@link ChunkSupply}（缺列不是失败，而是「还没轮到」），本类就是把那份语义
 * 接到放置侧的唯一落点（用户 2026-09-19 裁定 ②：创建侧与放置侧共用同一份区块可用性语义）。</p>
 *
 * <h3>持有策略：足迹整体驻留，作业收口时一次性释放</h3>
 *
 * <p>放置的线性序是 Y 外层、Z 中层、X 内层（见 {@code ScopedPlacementCursor}），同一个区块列在每个
 * Y 层都要再碰一次，而一次建造要完整走五个相位。捕获侧「一格用完就释放」的策略在这个访问序下会退化成
 * 「标记卸载 → 从盘重读」的往返：上面那份投影 1024 列 × 92 层 = 94,208 次重读，而每次重读都是一次
 * region 文件解析。所以本闸门的策略是<b>首次触碰即登记、一直持有到作业收口</b>，每个列最多加载一次。
 * 代价是驻留量等于足迹本身（实机那份约 1024 列），收益是建造不被区块 IO 拖垮；用户工程偏好里内存占用
 * 排在运行效率之后，且「巨构不设尺寸上限」是既定裁定，因此这里选前者。</p>
 *
 * <p>与之配套，供给层的 {@code maxResidentChunks} 在本路径上不能低于足迹：它的语义是「预取上限」，而放置
 * 的工作集就是足迹本身，配置值低于足迹只会让作业锁死在「等配额」上直到超时（那不是限流，是假失败）。
 * 见 {@link ChunkSupplyLimits#withResidentCeiling(int)}。</p>
 *
 * <h3>为什么每次触碰都要复检</h3>
 *
 * <p>{@link ChunkSupply} 的结论是「当下可用性」，但一列被判 READY 之后供给层不会再复检它，而原版仍会
 * 把这一列卸掉：<b>自动存档每 900 tick（45 s）就把「没有玩家在看」的已加载列标记卸载</b>
 * （{@code MinecraftServer.saveAllWorlds(true)} → {@code WorldServer.saveAllChunks} 末尾对每个未被
 * 玩家观看的已加载列调 {@code unloadChunksIfNotNearSpawn} → {@code unloadQueuedChunks} 每 tick 真卸
 * 最多 100 列）；玩家走开、跨维度传送同样会。所以 {@link #ready} 在放行前用 {@code platform.loaded}
 * 复检一次，发现掉了就把它退回重新登记。</p>
 *
 * <p><b>复检防的不是「读到空气」（第 92 路审查订正）</b>：服务端读一个已卸载的区块会<b>惰性同步加载</b>
 * 它——{@code ChunkProviderServer.provideChunk} 在 {@code loadChunkOnProvideRequest}（默认 true）下
 * 走 {@code loadChunk}（读盘或当场生成），{@code defaultEmptyChunk} 只在 {@code findingSpawnPoint}
 * 或该开关关掉时返回，<b>而且不写进 loadedChunkHashMap</b>。「读到空气」是客户端形状
 * （{@code ChunkProviderClient.provideChunk} 给的是共享的 {@code blankChunk}），不是服务端这里。
 * 复检的真实价值有两条：①<b>惰性加载绕不过节流</b>——不先复检的话，逐格读世界会在一次 tick 里同步
 * 读盘/生成任意多列，{@code chunksPerTick} 这个「每 tick 愿意顿多久」的旋钮当场失效；②本作业的
 * 「谁加载的」记账（{@code ours}）会失真，而释放时的<b>不污染纪律</b>正是靠它。</p>
 */
final class PlacementChunkGate {

    private final ChunkSupplyPlatform platform;
    private final ChunkSupply supply;
    /** 足迹列数：作为供给层的驻留下限（见类注释），构造后不变。 */
    private final int columns;
    /** 本作业已登记的列；迭代顺序 ＝ 触碰顺序，失败归因取第一个。 */
    private final Map<Long, ChunkSupply.Demand> held = new LinkedHashMap<Long, ChunkSupply.Demand>();
    private boolean released;

    private PlacementChunkGate(ChunkSupplyPlatform platform, ChunkSupply supply, int columns) {
        this.platform = platform;
        this.supply = supply;
        this.columns = columns;
    }

    /** @return 覆盖 {@code bounds} 足迹的闸门（建造与移除只碰一份范围）。 */
    static PlacementChunkGate open(WorldServer world, PlacementBounds bounds) {
        return open(world, bounds, bounds);
    }

    /**
     * @return 覆盖两份足迹<b>并集</b>的闸门（搬运要同时读源格、写目标格）
     *
     * <p>并集外框可能远大于两次操作各自真正触碰的列，但这不构成浪费：登记是按需的
     * （{@link #ready} 首次触碰才登记），外框只是「允许登记的范围」。外框本身也不占内存——供给层只用它
     * 算出读数里的总列数。</p>
     */
    static PlacementChunkGate open(WorldServer world, PlacementBounds first, PlacementBounds second) {
        int minChunkX = Math.min(first.minChunkX(), second.minChunkX());
        int maxChunkX = Math.max(first.maxChunkX(), second.maxChunkX());
        int minChunkZ = Math.min(first.minChunkZ(), second.minChunkZ());
        int maxChunkZ = Math.max(first.maxChunkZ(), second.maxChunkZ());
        ChunkSupplyPlatform platform = new MinecraftChunkSupplyPlatform(world);
        ChunkSupply supply = new ChunkSupply(
            platform, minChunkX, maxChunkX, minChunkZ, maxChunkZ, System::currentTimeMillis);
        long width = (long) maxChunkX - (long) minChunkX + 1L;
        long depth = (long) maxChunkZ - (long) minChunkZ + 1L;
        long total = width * depth;
        int columns = total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
        int configured = ServerPlacementConfig.getMaxResidentChunks();
        if (columns > configured) {
            // 这一条必须留痕（第 92 路审查 I4）：放置路径按足迹整体驻留，配置的持有限额在本路径不生效
            // （见 withResidentCeiling）。不静默改掉运维设的值——巨构的驻留量等于足迹，运维要能在日志里
            // 看到自己那个旋钮被绕过了、绕过了多少。
            QzArchitect.LOG.warn(
                "Blueprint placement footprint is {} chunk column(s), above maxResidentChunks={};"
                    + " placement keeps its whole footprint resident, so that limit does not apply here",
                Integer.valueOf(columns), Integer.valueOf(configured));
        }
        return new PlacementChunkGate(platform, supply, columns);
    }

    /**
     * 推进供给层一次。
     *
     * <p><b>每 server tick 只能调一次</b>：{@code chunksPerTick} 是按 tick 计的限额，重复调用等于把限额
     * 放大（与捕获侧同口径，见 {@code ServerBlueprintCaptureManager} 的每 tick 一次注释）。</p>
     */
    void advance() {
        if (released) {
            return;
        }
        supply.advance(ChunkSupplyLimits.fromConfig().withResidentCeiling(columns));
    }

    /** @return 已登记列里第一个失败的原因映射出的状态码；没有失败时 null。 */
    Status failureStatus() {
        ChunkSupply.Demand failed = firstFailure();
        return failed == null ? null : statusOf(failed.failure());
    }

    /** @return 第一个失败列的世界 X（区块中心）；无失败时为 0。 */
    int failureX() {
        ChunkSupply.Demand failed = firstFailure();
        return failed == null ? 0 : failed.chunkX() * 16 + 8;
    }

    /** @return 第一个失败列的世界 Z（区块中心）；无失败时为 0。 */
    int failureZ() {
        ChunkSupply.Demand failed = firstFailure();
        return failed == null ? 0 : failed.chunkZ() * 16 + 8;
    }

    /**
     * 放行一个坐标：这一列现在真的读得到吗？
     *
     * @return true ＝ 可以读世界；false ＝ 本 tick 让出（还没轮到，或刚发现掉线并已退回重新登记）
     */
    boolean ready(int blockX, int blockZ) {
        int chunkX = blockX >> 4;
        int chunkZ = blockZ >> 4;
        Long key = Long.valueOf(ChunkSupply.keyOf(chunkX, chunkZ));
        ChunkSupply.Demand demand = held.get(key);
        if (demand == null) {
            demand = supply.demand(chunkX, chunkZ);
            held.put(key, demand);
        }
        if (demand.conclusion() != ChunkSupply.Conclusion.READY) {
            // PENDING：还没轮到，下一 tick 继续；FAILED：交给 failureStatus() 让作业收口
            return false;
        }
        if (platform.loaded(chunkX, chunkZ)) {
            return true;
        }
        // 结论过期（见类注释）：退回重新登记。release 把「已就绪」留在读数里，随后的 demand 把可用性
        // 判回 PENDING，下一次 advance 会真正再 load 一次。
        supply.release(chunkX, chunkZ);
        held.put(key, supply.demand(chunkX, chunkZ));
        return false;
    }

    /**
     * 释放全部登记。<b>幂等</b>，作业的每个终态出口都可以调。
     *
     * <p>释放即标记卸载，且只对本作业真正加载过的列生效（世界原本加载的列一概不碰）——那是供给层的
     * 不污染纪律，本类只负责把「作业结束了」如实告诉它。</p>
     */
    void releaseAll() {
        if (released) {
            return;
        }
        released = true;
        for (ChunkSupply.Demand demand : held.values()) {
            supply.release(demand.chunkX(), demand.chunkZ());
        }
        held.clear();
    }

    private ChunkSupply.Demand firstFailure() {
        for (ChunkSupply.Demand demand : held.values()) {
            if (demand.conclusion() == ChunkSupply.Conclusion.FAILED) {
                return demand;
            }
        }
        return null;
    }

    /**
     * 供给层的原因 → 协议状态码。
     *
     * <p><b>为什么这里另有一份而不与捕获侧共用</b>：两个协议各有自己的 {@code Status} 枚举，捕获侧的
     * 映射长在 {@code ServerBlueprintCaptureManager.CaptureJob} 上、返回的是捕获协议的枚举常量，类型上
     * 无法共用。共用的是<b>语义</b>（裁定 ②）：两边都对同一个原因给出同一档细分码。{@code default}
     * 抛异常是这条同步的守卫——供给层新增一个失败原因时，两侧都会当场炸成可解释的终态而不是静默降级。</p>
     */
    private static Status statusOf(ChunkSupply.Failure failure) {
        switch (failure) {
            case PROVIDER_UNAVAILABLE:
                // 契约防御分支：经仓内唯一实现不可达（见 ChunkSupplyPlatform 类注释）
                return Status.CHUNK_UNLOADED;
            case READ_FAILED:
                return Status.CHUNK_READ_FAILED;
            case TIMEOUT:
                return Status.CHUNK_LOAD_TIMEOUT;
            case BUDGET_EXCEEDED:
                return Status.CHUNK_BUDGET_EXCEEDED;
            default:
                throw new IllegalStateException("Unhandled chunk supply failure: " + failure);
        }
    }
}
