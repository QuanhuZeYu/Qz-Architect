package club.heiqi.qz_architect.client.placement;

/** 一份授权投影的逐格显示统计；不代表服务端执行或结算结果。 */
public final class ProjectionGhostStats {

    public static final ProjectionGhostStats EMPTY = new ProjectionGhostStats(0L, 0L, 0L, 0L, 0L, 0L, 0L);

    private final long total;
    private final long satisfied;
    private final long missing;
    private final long contentPending;
    private final long unobserved;
    private final long unsupported;
    private final long ignored;

    public ProjectionGhostStats(long total, long satisfied, long missing, long contentPending,
        long unobserved, long unsupported, long ignored) {
        if (total < 0L || satisfied < 0L || missing < 0L || contentPending < 0L
            || unobserved < 0L || unsupported < 0L || ignored < 0L) {
            throw new IllegalArgumentException("Projection ghost counts must not be negative");
        }
        this.total = total;
        this.satisfied = satisfied;
        this.missing = missing;
        this.contentPending = contentPending;
        this.unobserved = unobserved;
        this.unsupported = unsupported;
        this.ignored = ignored;
    }

    public long getTotal() { return total; }
    public long getTotalCells() { return total; }
    public long getSatisfied() { return satisfied; }
    public long getMissing() { return missing; }
    public long getContentPending() { return contentPending; }
    public long getUnobserved() { return unobserved; }
    public long getUnsupported() { return unsupported; }
    public long getIgnored() { return ignored; }

    /** IGNORED 不属于有效目标分母。 */
    public long getEffectiveTotal() {
        return total - ignored;
    }
}
