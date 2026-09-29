package club.heiqi.qz_architect.blueprint.projection;

import java.util.Objects;

/**
 * 一条库存转移责任的不可变快照：重启重放与展示只读它，不回头猜世界。
 *
 * <p>计数恒满足 charged = delivered + noEffect + unknown + 未交付；returnAmount 只在责任终结后
 * 等于已证明的无效果数，unclaimedReturn 是其中尚未入账回投影容器的部分。</p>
 */
public final class SettlementRecord {

    /**
     * 来源适配器 ID、其契约代与写入时的有效目标代；存档原样保存，不以新规则重解释。
     *
     * <p>契约代以适配器声明的契约版本字符串保存（不同适配器的版本形如 "none"、"1.2"），只做相等比较。</p>
     */
    public static final class Origin {
        private final String adapterId;
        private final String contract;
        private final long targetGeneration;

        public Origin(String adapterId, String contract, long targetGeneration) {
            this.adapterId = Objects.requireNonNull(adapterId, "adapterId");
            this.contract = Objects.requireNonNull(contract, "contract");
            if (adapterId.isEmpty()) throw new IllegalArgumentException("Origin adapter id must not be empty");
            if (targetGeneration < 0L) throw new IllegalArgumentException("Target generation must be non-negative");
            this.targetGeneration = targetGeneration;
        }

        public String adapterId() { return adapterId; }
        public String contract() { return contract; }
        public long targetGeneration() { return targetGeneration; }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Origin)) return false;
            Origin that = (Origin) other;
            return targetGeneration == that.targetGeneration && adapterId.equals(that.adapterId)
                && contract.equals(that.contract);
        }

        @Override
        public int hashCode() {
            return Objects.hash(adapterId, contract, Long.valueOf(targetGeneration));
        }

        @Override
        public String toString() {
            return adapterId + "@" + contract + "#" + targetGeneration;
        }
    }

    private final long projectionId;
    private final TransferKey key;
    private final InventoryAction action;
    private final MaterialIdentity identity;
    private final Origin origin;
    private final long chargedCount;
    private final long deliveredCount;
    private final long noEffectCount;
    private final long unknownCount;
    private final SettlementState state;
    private final String cause;
    private final long returnAmount;
    private final long unclaimedReturn;

    SettlementRecord(long projectionId, TransferKey key, InventoryAction action, MaterialIdentity identity,
        Origin origin, long chargedCount, long deliveredCount, long noEffectCount, long unknownCount,
        SettlementState state, String cause, long returnAmount, long unclaimedReturn) {
        this.projectionId = projectionId;
        this.key = Objects.requireNonNull(key, "key");
        this.action = Objects.requireNonNull(action, "action");
        this.identity = Objects.requireNonNull(identity, "identity");
        this.origin = Objects.requireNonNull(origin, "origin");
        this.chargedCount = chargedCount;
        this.deliveredCount = deliveredCount;
        this.noEffectCount = noEffectCount;
        this.unknownCount = unknownCount;
        this.state = Objects.requireNonNull(state, "state");
        this.cause = Objects.requireNonNull(cause, "cause");
        this.returnAmount = returnAmount;
        this.unclaimedReturn = unclaimedReturn;
    }

    public long projectionId() { return projectionId; }
    public TransferKey key() { return key; }
    public InventoryAction action() { return action; }
    public MaterialIdentity identity() { return identity; }
    public Origin origin() { return origin; }
    public long chargedCount() { return chargedCount; }
    public long deliveredCount() { return deliveredCount; }
    public long noEffectCount() { return noEffectCount; }
    public long unknownCount() { return unknownCount; }
    /** 尚未得到任何回执的单位（未交付）。 */
    public long outstandingCount() { return chargedCount - deliveredCount - noEffectCount - unknownCount; }
    public SettlementState state() { return state; }
    /** 进入未知的原因；从未未知时为空串。 */
    public String cause() { return cause; }
    public long returnAmount() { return returnAmount; }
    public long unclaimedReturn() { return unclaimedReturn; }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof SettlementRecord)) return false;
        SettlementRecord that = (SettlementRecord) other;
        return projectionId == that.projectionId && chargedCount == that.chargedCount
            && deliveredCount == that.deliveredCount && noEffectCount == that.noEffectCount
            && unknownCount == that.unknownCount && returnAmount == that.returnAmount
            && unclaimedReturn == that.unclaimedReturn && key.equals(that.key) && action == that.action
            && identity.equals(that.identity) && origin.equals(that.origin) && state == that.state
            && cause.equals(that.cause);
    }

    @Override
    public int hashCode() {
        return Objects.hash(Long.valueOf(projectionId), key, action, identity, origin, state);
    }

    @Override
    public String toString() {
        return "SettlementRecord{" + projectionId + "/" + key + " " + action + " " + state + " charged=" + chargedCount
            + " delivered=" + deliveredCount + " noEffect=" + noEffectCount + " unknown=" + unknownCount
            + " return=" + unclaimedReturn + "/" + returnAmount + "}";
    }
}
