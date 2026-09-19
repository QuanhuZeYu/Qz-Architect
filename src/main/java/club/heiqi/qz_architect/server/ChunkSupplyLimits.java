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
}
