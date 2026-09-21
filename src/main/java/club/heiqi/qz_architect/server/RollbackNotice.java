package club.heiqi.qz_architect.server;

import java.util.Objects;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;

/**
 * <b>一次作业的跨会话结果告知</b>（Q17 泛化后的唯一载体）。
 *
 * <p>它回答的问题不再是"回滚做了没有"，而是"这次作业对世界做了什么处置、结果算不算数"：服务端停机或作业被
 * 接管时，发起它的玩家此刻往往已经离线，只写日志的话玩家下次进世界只会看到地形变了样却不知道原因。因此这
 * 条记录必须<b>跨会话保留</b>，在玩家下次登录时按名字匹配告知并删除（读写链见
 * {@link club.heiqi.qz_architect.integration.minecraft.RollbackNoticeStore}）。</p>
 *
 * <p><b>三种世界处置结论（{@link Kind}）加一个"无处置"存在标记</b>：回滚完成 / 回滚不完整 /
 * 中断未回滚，另有 {@link Kind#NONE} 表示"本次没有任何世界处置事件"（只携持久化健康事实，不硬套中断）。
 * MOVE / REMOVE 中止时确有还原发生，前两类对它们是真话；BUILD 自 2B 起失败与停机<b>一律保留现场、
 * 不回滚</b>，停机走 {@link Kind#INTERRUPTED_NOT_ROLLED_BACK}，而"作业已结束（成功或失败）、未回滚
 * 世界，只是终态保存不可靠"走 {@link Kind#NONE}。<b>不</b>为旧 {@code incomplete} 布尔做兼容读——
 * 旧字节在当前格式里没有 kind，直接按缺必需字段跳过。</p>
 *
 * <p><b>字段契约</b>：{@link #getRestoredBlocks()} 对回滚两类是"尝试还原的格数"，对中断未回滚是"已确认装入
 * 世界并保留的格数"——它<b>不</b>声称这些格被还原过，完整性一律由 {@link Kind} 表达，不再用裸布尔。玩家 /
 * 维度 / 作用域 / 时间保留；{@link #getOperation()} 与 {@link #getPhase()} 是这次运行的真实操作与终态相位
 * （{@link RunPhase#isTerminal()} 必须为真）；{@link #getStorageFailure()} 是独立的持久化健康事实（可空），
 * 用于"作业已结束、未发生世界回滚，但终态保存不可靠"这类没有世界处置事件的告知——此时
 * {@link Kind#NONE}，不硬套中断（该产生点同时覆盖成功与失败两种终态，因此措辞不得断言"安装已完成"）。</p>
 */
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
        /** 回滚完整完成。 */
        ROLLBACK_COMPLETE(1),
        /** 回滚未完整完成。 */
        ROLLBACK_INCOMPLETE(2),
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

    /**
     * @return 是否回滚未完整完成。
     *
     * <p>保留这个布尔是为了让 MOVE / REMOVE 的"已还原 / 不完整"判定不移位；它<b>只</b>对
     * {@link Kind#ROLLBACK_INCOMPLETE} 为真，中断未回滚与无处置事件都不算"回滚不完整"。</p>
     */
    public boolean isIncomplete() {
        return kind == Kind.ROLLBACK_INCOMPLETE;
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
