package club.heiqi.qz_architect.blueprint.execution;

/** 当前计划坐标系中的不可变闭区间工作域；资源映射和有限依赖闭包仍由宿主操作解析。 */
public final class WorkSlice {
    private final long ordinal;
    private final long minX, minY, minZ, maxX, maxY, maxZ;

    public WorkSlice(long ordinal, long minX, long minY, long minZ, long maxX, long maxY, long maxZ) {
        if (ordinal < 0 || minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("Invalid work slice");
        }
        this.ordinal = ordinal;
        this.minX = minX; this.minY = minY; this.minZ = minZ;
        this.maxX = maxX; this.maxY = maxY; this.maxZ = maxZ;
    }
    public long ordinal() { return ordinal; }
    public long minX() { return minX; }
    public long minY() { return minY; }
    public long minZ() { return minZ; }
    public long maxX() { return maxX; }
    public long maxY() { return maxY; }
    public long maxZ() { return maxZ; }
}
