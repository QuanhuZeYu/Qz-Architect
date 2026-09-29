package club.heiqi.qz_architect.blueprint.placement;

/** 被观察的世界格坐标；只是坐标值，世界由观察端口绑定。 */
public final class ObservedWorldCell {
    private final int x;
    private final int y;
    private final int z;

    public ObservedWorldCell(int x, int y, int z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public int x() { return x; }
    public int y() { return y; }
    public int z() { return z; }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ObservedWorldCell)) return false;
        ObservedWorldCell that = (ObservedWorldCell) other;
        return x == that.x && y == that.y && z == that.z;
    }

    @Override
    public int hashCode() {
        return (x * 31 + y) * 31 + z;
    }

    @Override
    public String toString() {
        return "(" + x + "," + y + "," + z + ")";
    }
}
