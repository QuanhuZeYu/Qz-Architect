package club.heiqi.qz_architect.blueprint.placement;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;

/** 闭区间整数几何范围。数值表示采用 int；宿主可建造域由 WorldDomain 单独校验。 */
public final class RegionBounds {

    private final int minX;
    private final int minY;
    private final int minZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;

    private RegionBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
    }

    public static RegionBounds at(int originX, int originY, int originZ, BlueprintHeader header) {
        if (header == null) {
            throw new NullPointerException("header");
        }
        return at(originX, originY, originZ, header.getSizeX(), header.getSizeY(), header.getSizeZ());
    }

    public static RegionBounds at(
        int originX,
        int originY,
        int originZ,
        long sizeX,
        long sizeY,
        long sizeZ) {
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) {
            throw new IllegalArgumentException("Placement dimensions must be positive");
        }
        return new RegionBounds(originX, originY, originZ,
            endpoint(originX, sizeX, "x"), endpoint(originY, sizeY, "y"), endpoint(originZ, sizeZ, "z"));
    }

    public RegionBounds move(long deltaX, long deltaY, long deltaZ) {
        long nextX = translate(minX, deltaX);
        long nextY = translate(minY, deltaY);
        long nextZ = translate(minZ, deltaZ);
        return at(
            toInt(nextX, "x"),
            toInt(nextY, "y"),
            toInt(nextZ, "z"),
            sizeX(),
            sizeY(),
            sizeZ());
    }

    public int minX() {
        return minX;
    }

    public int minY() {
        return minY;
    }

    public int minZ() {
        return minZ;
    }

    public int maxX() {
        return maxX;
    }

    public int maxY() {
        return maxY;
    }

    public int maxZ() {
        return maxZ;
    }

    public long sizeX() {
        return (long) maxX - minX + 1L;
    }

    public long sizeY() {
        return (long) maxY - minY + 1L;
    }

    public long sizeZ() {
        return (long) maxZ - minZ + 1L;
    }

    public double centerX() {
        return ((double) minX + maxX + 1.0D) / 2.0D;
    }

    public double centerY() {
        return ((double) minY + maxY + 1.0D) / 2.0D;
    }

    public double centerZ() {
        return ((double) minZ + maxZ + 1.0D) / 2.0D;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof RegionBounds)) {
            return false;
        }
        RegionBounds that = (RegionBounds) other;
        return minX == that.minX
            && minY == that.minY
            && minZ == that.minZ
            && maxX == that.maxX
            && maxY == that.maxY
            && maxZ == that.maxZ;
    }

    @Override
    public int hashCode() {
        int result = minX;
        result = 31 * result + minY;
        result = 31 * result + minZ;
        result = 31 * result + maxX;
        result = 31 * result + maxY;
        result = 31 * result + maxZ;
        return result;
    }

    @Override
    public String toString() {
        return minX + ", " + minY + ", " + minZ + " -> " + maxX + ", " + maxY + ", " + maxZ;
    }

    private static long translate(int value, long delta) {
        try {
            return Math.addExact((long) value, delta);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Region translation overflow", overflow);
        }
    }

    private static int endpoint(int start, long size, String axis) {
        try {
            return toInt(Math.addExact((long) start, size - 1L), axis);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Region " + axis + " endpoint overflow", overflow);
        }
    }

    private static int toInt(long value, String axis) {
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Region " + axis + " coordinate exceeds int range");
        }
        return (int) value;
    }
}
