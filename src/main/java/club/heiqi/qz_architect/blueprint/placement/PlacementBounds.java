package club.heiqi.qz_architect.blueprint.placement;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;

/** Inclusive world-space AABB for a translation-only placement session. */
public final class PlacementBounds {

    public static final int MIN_WORLD_XZ = -30_000_000;
    public static final int MAX_WORLD_XZ = 29_999_999;
    public static final int MIN_WORLD_Y = 0;
    public static final int MAX_WORLD_Y = 255;

    private final int minX;
    private final int minY;
    private final int minZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;

    private PlacementBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
    }

    public static PlacementBounds at(int originX, int originY, int originZ, BlueprintHeader header) {
        if (header == null) {
            throw new NullPointerException("header");
        }
        return at(originX, originY, originZ, header.getSizeX(), header.getSizeY(), header.getSizeZ());
    }

    public static PlacementBounds at(
        int originX,
        int originY,
        int originZ,
        long sizeX,
        long sizeY,
        long sizeZ) {
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) {
            throw new IllegalArgumentException("Placement dimensions must be positive");
        }
        long endX = (long) originX + sizeX - 1L;
        long endY = (long) originY + sizeY - 1L;
        long endZ = (long) originZ + sizeZ - 1L;
        requireWorldAxis(originX, endX, MIN_WORLD_XZ, MAX_WORLD_XZ, "x");
        requireWorldAxis(originY, endY, MIN_WORLD_Y, MAX_WORLD_Y, "y");
        requireWorldAxis(originZ, endZ, MIN_WORLD_XZ, MAX_WORLD_XZ, "z");
        return new PlacementBounds(originX, originY, originZ, (int) endX, (int) endY, (int) endZ);
    }

    public static PlacementBounds inFrontOf(
        double playerX,
        double playerY,
        double playerZ,
        float playerYaw,
        BlueprintHeader header) {
        if (header == null) {
            throw new NullPointerException("header");
        }
        double yawRadians = Math.toRadians(playerYaw);
        double forwardX = -Math.sin(yawRadians);
        double forwardZ = Math.cos(yawRadians);
        double halfX = header.getSizeX() / 2.0D;
        double halfZ = header.getSizeZ() / 2.0D;
        double projectedHalf = Math.abs(forwardX) * halfX + Math.abs(forwardZ) * halfZ;
        double centerDistance = 3.0D + projectedHalf;
        long originX = floorToLong(playerX + forwardX * centerDistance - halfX);
        long originY = floorToLong(playerY);
        long originZ = floorToLong(playerZ + forwardZ * centerDistance - halfZ);
        return at(toInt(originX, "x"), toInt(originY, "y"), toInt(originZ, "z"), header);
    }

    public PlacementBounds move(int deltaX, int deltaY, int deltaZ) {
        long nextX = (long) minX + deltaX;
        long nextY = (long) minY + deltaY;
        long nextZ = (long) minZ + deltaZ;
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

    public int minChunkX() {
        return minX >> 4;
    }

    public int maxChunkX() {
        return maxX >> 4;
    }

    public int minChunkZ() {
        return minZ >> 4;
    }

    public int maxChunkZ() {
        return maxZ >> 4;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PlacementBounds)) {
            return false;
        }
        PlacementBounds that = (PlacementBounds) other;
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

    private static void requireWorldAxis(long start, long end, int minimum, int maximum, String axis) {
        if (start < minimum || start > maximum || end < start || end > maximum) {
            throw new IllegalArgumentException("Placement " + axis + " bounds are outside the buildable world");
        }
    }

    private static long floorToLong(double value) {
        if (!Double.isFinite(value) || value < Long.MIN_VALUE || value > Long.MAX_VALUE) {
            throw new IllegalArgumentException("Placement coordinate is not finite or exceeds long range");
        }
        return (long) Math.floor(value);
    }

    private static int toInt(long value, String axis) {
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Placement " + axis + " origin exceeds int range");
        }
        return (int) value;
    }
}
