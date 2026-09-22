package club.heiqi.qz_architect.blueprint.model;

/** 蓝图局部非负整数位置。 */
public final class LocalPosition {
    private final long x;
    private final long y;
    private final long z;

    public LocalPosition(long x, long y, long z) {
        if (x < 0 || y < 0 || z < 0) throw new IllegalArgumentException("Local position must be non-negative");
        this.x = x;
        this.y = y;
        this.z = z;
    }
    public long x() { return x; }
    public long y() { return y; }
    public long z() { return z; }
    @Override public boolean equals(Object other) {
        if (!(other instanceof LocalPosition)) return false;
        LocalPosition that = (LocalPosition) other;
        return x == that.x && y == that.y && z == that.z;
    }
    @Override public int hashCode() {
        return 31 * (31 * Long.hashCode(x) + Long.hashCode(y)) + Long.hashCode(z);
    }
    @Override public String toString() { return "(" + x + "," + y + "," + z + ")"; }
}
