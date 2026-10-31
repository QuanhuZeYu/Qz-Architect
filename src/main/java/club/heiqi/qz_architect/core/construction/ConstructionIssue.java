package club.heiqi.qz_architect.core.construction;

/** 未完成项按真实内容与原因聚合，位置保留首例；用途是定位能力漂移和现场条件。 */
public final class ConstructionIssue {

    public final ConstructionData.Status status;
    public final String identity, reason;
    public final long count, x, y, z;

    ConstructionIssue(ConstructionData.Status status, String identity, String reason, long count, long x, long y,
        long z) {
        this.status = status;
        this.identity = identity;
        this.reason = reason;
        this.count = count;
        this.x = x;
        this.y = y;
        this.z = z;
    }
}
