package club.heiqi.qz_architect.blueprint.projection;

import java.util.Objects;

/**
 * 一笔已证明无效果的返还：每个转移键最多一笔，数额在责任终结时一次确定。
 *
 * <p>返还物只回到投影容器 B，不是玩家供入，永不计入累计供入 S。</p>
 */
public final class ReclaimRecord {
    private final TransferKey key;
    private final MaterialIdentity identity;
    private final long amount;
    private final long unclaimed;

    ReclaimRecord(TransferKey key, MaterialIdentity identity, long amount, long unclaimed) {
        this.key = Objects.requireNonNull(key, "key");
        this.identity = Objects.requireNonNull(identity, "identity");
        this.amount = amount;
        this.unclaimed = unclaimed;
    }

    public TransferKey key() { return key; }
    public MaterialIdentity identity() { return identity; }
    public long amount() { return amount; }
    /** 尚未入账回容器的数量；入账是整笔一次，因此只会是 amount 或 0。 */
    public long unclaimed() { return unclaimed; }
    public boolean isCredited() { return unclaimed == 0L; }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ReclaimRecord)) return false;
        ReclaimRecord that = (ReclaimRecord) other;
        return amount == that.amount && unclaimed == that.unclaimed && key.equals(that.key)
            && identity.equals(that.identity);
    }

    @Override
    public int hashCode() {
        return Objects.hash(key, identity, Long.valueOf(amount), Long.valueOf(unclaimed));
    }

    @Override
    public String toString() {
        return "ReclaimRecord{" + key + " " + unclaimed + "/" + amount + "}";
    }
}
