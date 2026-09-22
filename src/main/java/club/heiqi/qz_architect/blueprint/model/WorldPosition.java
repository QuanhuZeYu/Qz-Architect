package club.heiqi.qz_architect.blueprint.model;

/** 绑定宿主会话内的整数世界位置，不隐含维度。 */
public final class WorldPosition {
    private final long x;
    private final long y;
    private final long z;

    public WorldPosition(long x, long y, long z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }
    public long x() { return x; }
    public long y() { return y; }
    public long z() { return z; }
    public WorldPosition offset(RelativeOffset offset) {
        return new WorldPosition(Math.addExact(x, offset.x()), Math.addExact(y, offset.y()), Math.addExact(z, offset.z()));
    }
    @Override public boolean equals(Object other) {
        if (!(other instanceof WorldPosition)) return false;
        WorldPosition that = (WorldPosition) other;
        return x == that.x && y == that.y && z == that.z;
    }
    @Override public int hashCode() {
        return 31 * (31 * Long.hashCode(x) + Long.hashCode(y)) + Long.hashCode(z);
    }
    @Override public String toString() { return "(" + x + "," + y + "," + z + ")"; }
}
