package club.heiqi.qz_architect.blueprint.projection;

import java.util.Objects;

/**
 * 一次已收费库存转移的责任状态机。
 *
 * <p>charged = delivered + noEffect + unknown 始终成立。只有 noEffect 可以由
 * {@link #takeRefundable()} 产生 DELIVERY 退款；RECLAIM 由外层返回物账单独立记录。</p>
 */
public final class InventoryTransfer {
    private final TransferKey key;
    private final long chargedCount;
    private long deliveredCount;
    private long noEffectCount;
    private long unknownCount;
    private long refundedNoEffectCount;
    private SettlementState state;

    private InventoryTransfer(TransferKey key, long chargedCount) {
        this.key = Objects.requireNonNull(key, "key");
        if (chargedCount <= 0L) throw new IllegalArgumentException("Charged count must be positive");
        this.chargedCount = chargedCount;
        this.state = SettlementState.RESERVED;
    }

    public static InventoryTransfer reserved(TransferKey key, long chargedCount) {
        return new InventoryTransfer(key, chargedCount);
    }
    public TransferKey key() { return key; }
    public TransferKey getKey() { return key; }
    public long chargedCount() { return chargedCount; }
    public long getChargedCount() { return chargedCount; }
    public long deliveredCount() { return deliveredCount; }
    public long getDeliveredCount() { return deliveredCount; }
    public long noEffectCount() { return noEffectCount; }
    public long getNoEffectCount() { return noEffectCount; }
    public long unknownCount() { return unknownCount; }
    public long getUnknownCount() { return unknownCount; }
    public long accountedCount() { return deliveredCount + noEffectCount + unknownCount; }
    public long getAccountedCount() { return accountedCount(); }
    public SettlementState settlementState() { return state; }
    public SettlementState getSettlementState() { return state; }

    public void beginAttempt() {
        if (state != SettlementState.RESERVED) throw new IllegalStateException("Inventory transfer is not RESERVED");
        state = SettlementState.ATTEMPTING;
    }

    public void confirmDelivered(long count) {
        requireAttempting();
        addReceipt(count, "delivered");
        deliveredCount += count;
        finishIfSettled();
    }

    public void confirmNoEffect(long count) {
        requireAttempting();
        addReceipt(count, "no-effect");
        noEffectCount += count;
        finishIfSettled();
    }

    /** 记录无法立即证明效果的单位；这些单位进入持久 SETTLING。 */
    public void confirmUnknown(long count) {
        requireAttempting();
        addReceipt(count, "unknown");
        unknownCount += count;
        state = SettlementState.SETTLING;
    }

    /** 将先前未知的一部分明确结算为已交付。 */
    public void resolveUnknownDelivered(long count) {
        requireSettling();
        resolveUnknown(count, "delivered");
        deliveredCount += count;
        finishIfSettled();
    }

    /** 将先前未知的一部分明确结算为无效果，之后才可退款。 */
    public void resolveUnknownNoEffect(long count) {
        requireSettling();
        resolveUnknown(count, "no-effect");
        noEffectCount += count;
        finishIfSettled();
    }

    /** 仅 RESERVED 可以取消；已收费但尚未尝试的责任整体按无效果返还。 */
    public void cancel() {
        if (state != SettlementState.RESERVED) throw new IllegalStateException("Only RESERVED transfer can be cancelled");
        noEffectCount = chargedCount;
        state = SettlementState.CANCELLED;
    }

    public long takeRefundable() {
        if (!isResolved()) return 0L;
        long refundable = noEffectCount - refundedNoEffectCount;
        refundedNoEffectCount = noEffectCount;
        return refundable;
    }

    public boolean isResolved() {
        return state == SettlementState.SETTLED || state == SettlementState.CANCELLED;
    }

    private void requireAttempting() {
        if (state != SettlementState.ATTEMPTING) throw new IllegalStateException("Inventory transfer is not ATTEMPTING");
    }
    private void requireSettling() {
        if (state != SettlementState.SETTLING) throw new IllegalStateException("Inventory transfer is not SETTLING");
    }
    private void addReceipt(long count, String kind) {
        if (count <= 0L) throw new IllegalArgumentException("Inventory " + kind + " receipt must be positive");
        long accounted = accountedCount();
        if (count > chargedCount - accounted) {
            throw new IllegalArgumentException("Inventory " + kind + " receipt exceeds charged count");
        }
    }
    private void resolveUnknown(long count, String kind) {
        if (count <= 0L) throw new IllegalArgumentException("Unknown " + kind + " resolution must be positive");
        if (count > unknownCount) throw new IllegalArgumentException("Unknown resolution exceeds unknown count");
        unknownCount -= count;
    }
    private void finishIfSettled() {
        if (unknownCount == 0L && accountedCount() == chargedCount) state = SettlementState.SETTLED;
        else if (unknownCount > 0L) state = SettlementState.SETTLING;
    }
}
