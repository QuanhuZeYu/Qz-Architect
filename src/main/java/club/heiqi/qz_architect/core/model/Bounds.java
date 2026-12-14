package club.heiqi.qz_architect.core.model;

/** 局部格位闭区间。每轴尺寸装入 int，完整编号装入 long，不按体积分配。 */
public final class Bounds {

    public static final Bounds EMPTY = new Bounds(0, 0, 0, -1, -1, -1);

    public final int minX, minY, minZ, maxX, maxY, maxZ;
    private final long volume;

    public Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
        volume = Math.multiplyExact((long) sizeX() * sizeZ(), sizeY());
    }

    public boolean isEmpty() {
        return minX > maxX || minY > maxY || minZ > maxZ;
    }

    public int sizeX() {
        return isEmpty() ? 0 : Math.toIntExact((long) maxX - minX + 1);
    }

    public int sizeY() {
        return isEmpty() ? 0 : Math.toIntExact((long) maxY - minY + 1);
    }

    public int sizeZ() {
        return isEmpty() ? 0 : Math.toIntExact((long) maxZ - minZ + 1);
    }

    public long volume() {
        return volume;
    }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    /** 逐层编号，层内沿用道路截面的 X 快轴。 */
    public long index(int x, int y, int z) {
        if (!contains(x, y, z)) {
            throw new IllegalArgumentException("格位超出建模范围");
        }
        return ((long) (y - minY) * sizeZ() + (z - minZ)) * sizeX() + (x - minX);
    }

    Bounds union(Bounds other) {
        if (isEmpty()) {
            return other;
        }
        if (other.isEmpty()) {
            return this;
        }
        return new Bounds(Math.min(minX, other.minX), Math.min(minY, other.minY), Math.min(minZ, other.minZ),
            Math.max(maxX, other.maxX), Math.max(maxY, other.maxY), Math.max(maxZ, other.maxZ));
    }

    Bounds intersect(Bounds other) {
        Bounds overlap = new Bounds(Math.max(minX, other.minX), Math.max(minY, other.minY), Math.max(minZ, other.minZ),
            Math.min(maxX, other.maxX), Math.min(maxY, other.maxY), Math.min(maxZ, other.maxZ));
        return overlap.isEmpty() ? EMPTY : overlap;
    }
}
