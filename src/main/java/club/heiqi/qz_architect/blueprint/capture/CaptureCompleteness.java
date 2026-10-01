package club.heiqi.qz_architect.blueprint.capture;

import java.util.Objects;

/** 一次捕获覆盖范围的不可变统计；缺读和明确忽略永远不是空气。 */
public final class CaptureCompleteness {
    public enum Status { COMPLETE, INCOMPLETE }

    private final long total;
    private final long observed;
    private final long unobserved;
    private final long ignored;
    private final Status status;

    private CaptureCompleteness(long total, long observed, long unobserved, long ignored) {
        if (total < 0L || observed < 0L || unobserved < 0L || ignored < 0L) {
            throw new IllegalArgumentException("Completeness counts must not be negative");
        }
        if (observed > total || unobserved > total - observed
            || ignored != total - observed - unobserved) {
            throw new IllegalArgumentException("Completeness counts must add up to total");
        }
        this.total = total;
        this.observed = observed;
        this.unobserved = unobserved;
        this.ignored = ignored;
        this.status = unobserved == 0L && ignored == 0L ? Status.COMPLETE : Status.INCOMPLETE;
    }

    public static CaptureCompleteness complete(long total) {
        return new CaptureCompleteness(total, total, 0L, 0L);
    }
    public static CaptureCompleteness partial(long total, long observed, long unobserved, long ignored) {
        return new CaptureCompleteness(total, observed, unobserved, ignored);
    }

    public Status status() { return status; }
    public long total() { return total; }
    public long observed() { return observed; }
    public long unobserved() { return unobserved; }
    public long ignored() { return ignored; }
    public boolean isComplete() { return status == Status.COMPLETE; }
    public Status getStatus() { return status; }
    public long getTotal() { return total; }
    public long getObserved() { return observed; }
    public long getUnobserved() { return unobserved; }
    public long getIgnored() { return ignored; }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof CaptureCompleteness)) return false;
        CaptureCompleteness that = (CaptureCompleteness) other;
        return total == that.total && observed == that.observed && unobserved == that.unobserved
            && ignored == that.ignored;
    }
    @Override public int hashCode() { return Objects.hash(total, observed, unobserved, ignored); }
}
