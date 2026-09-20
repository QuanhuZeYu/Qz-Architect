package club.heiqi.qz_architect.server;

import club.heiqi.qz_architect.integration.ServerPlacementConfig;

/**
 * 供给层一次推进所需的限额快照。
 *
 * <p><b>为什么是快照而不是字段</b>：限额的运行态真源是 {@link ServerPlacementConfig} 的 volatile 字段，
 * 由 {@code /qz_architect config set} 即时改写（「不存在需重启才生效的键」）。供给层每次推进取一份新快照，
 * 于是「改配置」对正在跑的那次捕获立即生效——把限额缓存进长期存活对象会把已生效的运行态改动静默地
 * 变回「需重启」，这正是 {@code ServerPlacementConfig} 类注释明令禁止的用法。</p>
 */
public final class ChunkSupplyLimits {

    private final int chunksPerTick;
    private final int maxResidentChunks;
    private final long chunkLoadTimeoutMillis;
    private final int chunkLoadRetries;
    private final long maxGeneratedChunks;

    public ChunkSupplyLimits(
        int chunksPerTick,
        int maxResidentChunks,
        long chunkLoadTimeoutMillis,
        int chunkLoadRetries,
        long maxGeneratedChunks) {
        this.chunksPerTick = chunksPerTick;
        this.maxResidentChunks = maxResidentChunks;
        this.chunkLoadTimeoutMillis = chunkLoadTimeoutMillis;
        this.chunkLoadRetries = chunkLoadRetries;
        this.maxGeneratedChunks = maxGeneratedChunks;
    }

    /** @return 按当下运行态配置构造的快照 */
    public static ChunkSupplyLimits fromConfig() {
        return new ChunkSupplyLimits(
            ServerPlacementConfig.getChunksPerTick(),
            ServerPlacementConfig.getMaxResidentChunks(),
            ServerPlacementConfig.getChunkLoadTimeoutMillis(),
            ServerPlacementConfig.getChunkLoadRetries(),
            ServerPlacementConfig.getMaxGeneratedChunks());
    }

    /** @return 每 tick 最多<b>新发起</b>的区块准备次数（同步阻塞，所以这是服务端顿卡的直接旋钮） */
    public int chunksPerTick() {
        return chunksPerTick;
    }

    /** @return 本作业最多同时持有的「自己加载的」区块数（逻辑记账，不含世界原本加载的） */
    public int maxResidentChunks() {
        return maxResidentChunks;
    }

    /** @return 单条需求从提出到必须给出结论的上限（毫秒） */
    public long chunkLoadTimeoutMillis() {
        return chunkLoadTimeoutMillis;
    }

    /** @return 单条需求在「加载后仍不可读 / 抛异常」后允许的重试次数（首次尝试之外） */
    public int chunkLoadRetries() {
        return chunkLoadRetries;
    }

    /** @return 本次捕获允许新生成的最大区块数（裁定 ① 的「限额」落点） */
    public long maxGeneratedChunks() {
        return maxGeneratedChunks;
    }

    /**
     * @param minimum 驻留下限（区块列数）
     * @return 与该快照相同、但持有限额不低于 {@code minimum} 的一份新快照
     *
     * <p><b>为什么需要它</b>：{@code maxResidentChunks} 的语义是「预取上限」——创建侧按格让出，任何
     * 时刻同时持有的列数都是常数，于是这个键永远不会卡住作业。放置侧不同：它的线性序按 Y 外层推进，
     * 同一个区块列在每个 Y 层都要再碰一次，所以足迹必须整体驻留（见 {@code PlacementChunkGate}）。
     * 此时若配置值低于足迹，{@link ChunkSupply#advance} 会在满载后一直让位，作业被锁死在「等配额」上
     * 直到超时——那不是服主要的限流，而是一次假失败。真正的规模闸门是足迹本身，而足迹由蓝图尺寸决定。</p>
     *
     * <p>下限用<b>足迹列数</b>而不是「已登记列数」：登记是按需的，用后者会让上限随推进膨胀，等于没有上限。</p>
     *
     * <p><b>后果要说清</b>（第 92 路审查 I4）：下限等于足迹之后，这个键在放置路径上<b>恒不生效</b>——
     * 已登记列数永远不超过足迹列数，而足迹列数就是上限，于是「满载让位」那条分支不可能命中。也就是说
     * 放置路径没有驻留上限，真正的规模闸门是足迹本身（由蓝图尺寸决定）。这是取舍的结果而不是疏漏：
     * 另一条路（下限取配置值）在巨构上必然把作业锁死，而「巨构不设尺寸上限」是既定裁定。作业启动时
     * 足迹超过配置值会留一条 WARN，好让运维知道自己那个旋钮在这里没生效。</p>
     */
    public ChunkSupplyLimits withResidentCeiling(int minimum) {
        if (minimum <= maxResidentChunks) {
            return this;
        }
        return new ChunkSupplyLimits(
            chunksPerTick, minimum, chunkLoadTimeoutMillis, chunkLoadRetries, maxGeneratedChunks);
    }
}
