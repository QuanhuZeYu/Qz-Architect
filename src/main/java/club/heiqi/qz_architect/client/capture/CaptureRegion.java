package club.heiqi.qz_architect.client.capture;

/** Inclusive world-space cuboid used only by the transient client capture session. */
public final class CaptureRegion {

    private final int minX;
    private final int minY;
    private final int minZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;

    private CaptureRegion(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
    }

    public static CaptureRegion between(int firstX, int firstY, int firstZ, int secondX, int secondY, int secondZ) {
        return new CaptureRegion(
            Math.min(firstX, secondX),
            Math.min(firstY, secondY),
            Math.min(firstZ, secondZ),
            Math.max(firstX, secondX),
            Math.max(firstY, secondY),
            Math.max(firstZ, secondZ));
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

    public int worldX(long localX) {
        return worldCoordinate(localX, sizeX(), minX, "x");
    }

    public int worldY(long localY) {
        return worldCoordinate(localY, sizeY(), minY, "y");
    }

    public int worldZ(long localZ) {
        return worldCoordinate(localZ, sizeZ(), minZ, "z");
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

    private static int worldCoordinate(long local, long size, int minimum, String axis) {
        if (local < 0 || local >= size) {
            throw new IndexOutOfBoundsException("Local " + axis + " coordinate: " + local);
        }
        long world = (long) minimum + local;
        if (world < Integer.MIN_VALUE || world > Integer.MAX_VALUE) {
            throw new ArithmeticException("World " + axis + " coordinate exceeds int range");
        }
        return (int) world;
    }

}
