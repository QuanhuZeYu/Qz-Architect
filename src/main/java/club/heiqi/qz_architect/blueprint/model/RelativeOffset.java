package club.heiqi.qz_architect.blueprint.model;

/** 关系声明中的有符号整数偏移，不是绝对位置。 */
public final class RelativeOffset {
    private final long x;
    private final long y;
    private final long z;

    public RelativeOffset(long x, long y, long z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }
    public long x() { return x; }
    public long y() { return y; }
    public long z() { return z; }
    @Override public boolean equals(Object other) {
        if (!(other instanceof RelativeOffset)) return false;
        RelativeOffset that = (RelativeOffset) other;
        return x == that.x && y == that.y && z == that.z;
    }
    @Override public int hashCode() {
        return 31 * (31 * Long.hashCode(x) + Long.hashCode(y)) + Long.hashCode(z);
    }
    @Override public String toString() { return "(" + x + "," + y + "," + z + ")"; }
}
