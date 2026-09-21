package club.heiqi.qz_architect.server;

import java.util.Objects;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;

/** BUILD 保现场的跨会话结果告知；世界搬运和清扫恢复种类已删除，旧码不复用。 */
public final class RollbackNotice {

    /**
     * 世界处置结论。
     *
     * <p>{@link #NONE} 不是第四种存储，而是"本次没有任何世界处置事件"的显式存在标记：它只与
     * {@link #getStorageFailure()} 一起出现（纯持久化健康告知）。NBT 里 kind 码<b>始终</b>显式写出，因此
     * 缺字段的旧载体不会被猜成某一类。</p>
     */
    public enum Kind {
        /** 本次没有世界处置事件（只携持久化健康事实）。 */
        NONE(0),
        // 旧世界恢复码 1/2 删除，不复用。
        /** 被中断且未回滚（BUILD 停机：已写入的现场全部保留）。 */
        INTERRUPTED_NOT_ROLLED_BACK(3);

        private final int code;

        Kind(int code) {
            this.code = code;
        }

        /** @return 跨格式显式码（NBT 编解码的唯一依据） */
        public int getCode() {
            return code;
        }

        /**
         * @param code 显式码
         * @return 对应处置
         * @throws IllegalArgumentException 未知码（调用方据此拒收该条，不得回退猜测）
         */
        public static Kind fromCode(int code) {
            for (Kind kind : values()) {
                if (kind.code == code) {
                    return kind;
                }
            }
            throw new IllegalArgumentException("Unknown job result disposition kind: " + code);
        }
    }

    private final String playerName;
    private final int dimensionId;
    private final int minX;
    private final int minY;
    private final int minZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;
    private final long restoredBlocks;
    private final Kind kind;
    private final Operation operation;
    private final RunPhase phase;
    private final String storageFailure;
    private final long timestampMillis;

    /**
     * @param playerName        受影响玩家名（离线玩家按名字匹配）
     * @param dimensionId       维度
     * @param minX              作用域 AABB（与事务边界同义）
     * @param minY              作用域 AABB
     * @param minZ              作用域 AABB
     * @param maxX              作用域 AABB
     * @param maxY              作用域 AABB
     * @param maxZ              作用域 AABB
     * @param restoredBlocks    回滚两类 = 尝试还原的格数；中断未回滚 = 已确认装入并保留的格数；非负
     * @param kind              世界处置结论（{@link Kind#NONE} 表示无世界处置事件）
     * @param operation         本次运行的真实操作
     * @param phase             本次运行的终态相位（必须已终态）
     * @param storageFailure    持久化不可靠事实（可空；非空时必须非空串）
     * @param timestampMillis   记录时间
     */
    public RollbackNotice(
        String playerName,
        int dimensionId,
        int minX,
        int minY,
        int minZ,
        int maxX,
        int maxY,
        int maxZ,
        long restoredBlocks,
        Kind kind,
        Operation operation,
        RunPhase phase,
        String storageFailure,
        long timestampMillis) {
        this.playerName = Objects.requireNonNull(playerName, "playerName");
        if (playerName.isEmpty()) {
            throw new IllegalArgumentException("Notice needs a player name");
        }
        if (restoredBlocks < 0L) {
            throw new IllegalArgumentException("Block count must be non-negative");
        }
        this.kind = Objects.requireNonNull(kind, "kind");
        this.operation = Objects.requireNonNull(operation, "operation");
        this.phase = Objects.requireNonNull(phase, "phase");
        if (!phase.isTerminal()) {
            throw new IllegalArgumentException("Notice phase must be terminal: " + phase);
        }
        if (storageFailure != null && storageFailure.isEmpty()) {
            throw new IllegalArgumentException("Storage failure detail must not be empty when present");
        }
        this.storageFailure = storageFailure;
        this.dimensionId = dimensionId;
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
        this.restoredBlocks = restoredBlocks;
        this.timestampMillis = timestampMillis;
    }

    /** @return 受影响玩家名（离线玩家按名字匹配；本仓目前只有 owner 能放置） */
    public String getPlayerName() {
        return playerName;
    }

    public int getDimensionId() {
        return dimensionId;
    }

    public int getMinX() {
        return minX;
    }

    public int getMinY() {
        return minY;
    }

    public int getMinZ() {
        return minZ;
    }

    public int getMaxX() {
        return maxX;
    }

    public int getMaxY() {
        return maxY;
    }

    public int getMaxZ() {
        return maxZ;
    }

    /**
     * @return 回滚两类 = 尝试还原的格数；中断未回滚 = 已确认装入并保留的格数。它<b>不</b>表达"已还原"，
     *         完整性/中断事实一律看 {@link #getKind()}。
     */
    public long getRestoredBlocks() {
        return restoredBlocks;
    }

    /** @return 世界处置结论 */
    public Kind getKind() {
        return kind;
    }

    /** @return 是否被中断且未回滚（BUILD 停机：现场保留） */
    public boolean isInterruptedNotRolledBack() {
        return kind == Kind.INTERRUPTED_NOT_ROLLED_BACK;
    }

    /** @return 本次运行的真实操作 */
    public Operation getOperation() {
        return operation;
    }

    /** @return 本次运行的终态相位 */
    public RunPhase getPhase() {
        return phase;
    }

    /** @return 持久化不可靠事实；{@code null} 表示没有存储故障 */
    public String getStorageFailure() {
        return storageFailure;
    }

    public long getTimestampMillis() {
        return timestampMillis;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof RollbackNotice)) {
            return false;
        }
        RollbackNotice that = (RollbackNotice) other;
        return dimensionId == that.dimensionId
            && minX == that.minX
            && minY == that.minY
            && minZ == that.minZ
            && maxX == that.maxX
            && maxY == that.maxY
            && maxZ == that.maxZ
            && restoredBlocks == that.restoredBlocks
            && kind == that.kind
            && operation == that.operation
            && phase == that.phase
            && timestampMillis == that.timestampMillis
            && playerName.equals(that.playerName)
            && (storageFailure == null
                ? that.storageFailure == null
                : storageFailure.equals(that.storageFailure));
    }

    @Override
    public int hashCode() {
        int result = playerName.hashCode();
        result = 31 * result + dimensionId;
        result = 31 * result + minX;
        result = 31 * result + minY;
        result = 31 * result + minZ;
        result = 31 * result + maxX;
        result = 31 * result + maxY;
        result = 31 * result + maxZ;
        result = 31 * result + Long.hashCode(restoredBlocks);
        result = 31 * result + kind.hashCode();
        result = 31 * result + operation.hashCode();
        result = 31 * result + phase.hashCode();
        result = 31 * result + (storageFailure == null ? 0 : storageFailure.hashCode());
        result = 31 * result + Long.hashCode(timestampMillis);
        return result;
    }

    @Override
    public String toString() {
        return "RollbackNotice{player=" + playerName + ", dimension=" + dimensionId
            + ", range=(" + minX + "," + minY + "," + minZ + ")-(" + maxX + "," + maxY + "," + maxZ
            + "), blocks=" + restoredBlocks + ", kind=" + kind + ", operation=" + operation
            + ", phase=" + phase + ", storageFailure=" + storageFailure + "}";
    }
}
