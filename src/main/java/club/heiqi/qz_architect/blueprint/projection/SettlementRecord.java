package club.heiqi.qz_architect.blueprint.projection;

import java.util.Objects;

/**
 * 一条库存转移责任的不可变快照：重启重放与展示只读它，不回头猜世界。
 *
 * <p>计数恒满足 charged = delivered + noEffect + unknown + 未交付；returnAmount 只在责任终结后
 * 等于已证明的无效果数，unclaimedReturn 是其中尚未入账回投影容器的部分。合法返回物另成一条线：
 * legalReturnAmount 只在终结后等于 delivered × perUnit。</p>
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

    /**
     * 扣款时与原供料一起冻结的合法返回物（如倒出水后的空桶）：每个已交付单位返回 perUnit 个。
     *
     * <p>只在责任终结时按已交付数一次形成；证明无效果的单位退的是原供料，不产生返回物。</p>
     */
    public static final class LegalReturn {
        private static final LegalReturn NONE = new LegalReturn(null, 0L);
        private final MaterialIdentity identity;
        private final long perUnit;

        private LegalReturn(MaterialIdentity identity, long perUnit) {
            this.identity = identity;
            this.perUnit = perUnit;
        }

        public static LegalReturn none() { return NONE; }

        public static LegalReturn of(MaterialIdentity identity, long perUnit) {
            Objects.requireNonNull(identity, "identity");
            if (perUnit <= 0L) throw new IllegalArgumentException("Legal return per unit must be positive: " + perUnit);
            return new LegalReturn(identity, perUnit);
        }

        public boolean isPresent() { return identity != null; }
        /** 返回物身份；{@link #none()} 时为 null。 */
        public MaterialIdentity identity() { return identity; }
        public long perUnit() { return perUnit; }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof LegalReturn)) return false;
            LegalReturn that = (LegalReturn) other;
            return perUnit == that.perUnit && Objects.equals(identity, that.identity);
        }

        @Override
        public int hashCode() {
            return Objects.hash(identity, Long.valueOf(perUnit));
        }

        @Override
        public String toString() {
            return isPresent() ? identity + "x" + perUnit : "none";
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
    private final LegalReturn legalReturn;
    private final long legalReturnAmount;
    private final long unclaimedLegalReturn;

    SettlementRecord(long projectionId, TransferKey key, InventoryAction action, MaterialIdentity identity,
        Origin origin, long chargedCount, long deliveredCount, long noEffectCount, long unknownCount,
        SettlementState state, String cause, long returnAmount, long unclaimedReturn) {
        this(projectionId, key, action, identity, origin, chargedCount, deliveredCount, noEffectCount, unknownCount,
            state, cause, returnAmount, unclaimedReturn, LegalReturn.none(), 0L, 0L);
    }

    SettlementRecord(long projectionId, TransferKey key, InventoryAction action, MaterialIdentity identity,
        Origin origin, long chargedCount, long deliveredCount, long noEffectCount, long unknownCount,
        SettlementState state, String cause, long returnAmount, long unclaimedReturn, LegalReturn legalReturn,
        long legalReturnAmount, long unclaimedLegalReturn) {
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
        this.legalReturn = Objects.requireNonNull(legalReturn, "legalReturn");
        this.legalReturnAmount = legalReturnAmount;
        this.unclaimedLegalReturn = unclaimedLegalReturn;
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
    public LegalReturn legalReturn() { return legalReturn; }
    /** 终结时按已交付数形成的返回物数量；未终结或没有返回物时为 0。 */
    public long legalReturnAmount() { return legalReturnAmount; }
    /** 尚未入账回投影容器的返回物；整笔一次入账，只会是 legalReturnAmount 或 0。 */
    public long unclaimedLegalReturn() { return unclaimedLegalReturn; }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof SettlementRecord)) return false;
        SettlementRecord that = (SettlementRecord) other;
        return projectionId == that.projectionId && chargedCount == that.chargedCount
            && deliveredCount == that.deliveredCount && noEffectCount == that.noEffectCount
            && unknownCount == that.unknownCount && returnAmount == that.returnAmount
            && unclaimedReturn == that.unclaimedReturn && legalReturnAmount == that.legalReturnAmount
            && unclaimedLegalReturn == that.unclaimedLegalReturn && legalReturn.equals(that.legalReturn)
            && key.equals(that.key) && action == that.action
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
            + " return=" + unclaimedReturn + "/" + returnAmount
            + " legal=" + legalReturn + " " + unclaimedLegalReturn + "/" + legalReturnAmount + "}";
    }
}
