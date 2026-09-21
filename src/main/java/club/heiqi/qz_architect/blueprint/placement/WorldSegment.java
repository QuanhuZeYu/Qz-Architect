package club.heiqi.qz_architect.blueprint.placement;

/**
 * 一个世界对齐 16³ 段与作用域的交集：给出<b>格序</b>与绝对世界坐标。
 *
 * <p><b>格序</b>：y 外层、z 中层、x 内层（所以同一列里自下而上）。段内分两趟——非液体一趟、液体一趟
 * （由执行器用平台能力分类，核心不写 MC 方块类名单）；<b>液体分类不在本类</b>，本类只提供一趟的几何序。</p>
 *
 * <p>本类是纯几何、零平台依赖；交叉后为空时 {@link #clipped} 返回 null。</p>
 */
public final class WorldSegment {

    private final int segX;
    private final int segY;
    private final int segZ;
    private final int minX;
    private final int minY;
    private final int minZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;
    private final long sizeX;
    private final long sizeY;
    private final long sizeZ;
    private final long cellCount;

    private WorldSegment(int segX, int segY, int segZ, PlacementBounds bounds) {
        this.segX = segX;
        this.segY = segY;
        this.segZ = segZ;
        int segmentMinX = segX << 4;
        int segmentMinY = segY << 4;
        int segmentMinZ = segZ << 4;
        minX = Math.max(segmentMinX, bounds.minX());
        minY = Math.max(segmentMinY, bounds.minY());
        minZ = Math.max(segmentMinZ, bounds.minZ());
        maxX = Math.min(segmentMinX + SegmentGrid.EDGE - 1, bounds.maxX());
        maxY = Math.min(segmentMinY + SegmentGrid.EDGE - 1, bounds.maxY());
        maxZ = Math.min(segmentMinZ + SegmentGrid.EDGE - 1, bounds.maxZ());
        sizeX = (long) maxX - minX + 1L;
        sizeY = (long) maxY - minY + 1L;
        sizeZ = (long) maxZ - minZ + 1L;
        cellCount = Math.multiplyExact(Math.multiplyExact(sizeX, sizeZ), sizeY);
    }

    /**
     * @return 该段与作用域的交集；空交集返回 null（不伪造首段）
     */
    public static WorldSegment clipped(int segX, int segY, int segZ, PlacementBounds bounds) {
        WorldSegment segment = new WorldSegment(segX, segY, segZ, bounds);
        if (segment.minX > bounds.maxX() || segment.minY > bounds.maxY() || segment.minZ > bounds.maxZ()) {
            return null;
        }
        if (segment.maxX < bounds.minX() || segment.maxY < bounds.minY() || segment.maxZ < bounds.minZ()) {
            return null;
        }
        return segment;
    }

    public int segX() {
        return segX;
    }

    public int segY() {
        return segY;
    }

    public int segZ() {
        return segZ;
    }

    public int minWorldX() {
        return minX;
    }

    public int minWorldY() {
        return minY;
    }

    public int minWorldZ() {
        return minZ;
    }

    public int maxWorldX() {
        return maxX;
    }

    public int maxWorldY() {
        return maxY;
    }

    public int maxWorldZ() {
        return maxZ;
    }

    /** @return 交集格数（&le; 16³，与已处理段数无关） */
    public long cellCount() {
        return cellCount;
    }

    /** @return 该段是否与另一段共用同一个区块列（同 segX 且同 segZ） */
    public boolean sharesColumnWith(WorldSegment other) {
        return other != null && segX == other.segX && segZ == other.segZ;
    }

    /** @param index 段内格序号（y/z/x 升序）
     *  @return 世界 X */
    public int worldX(long index) {
        requireCell(index);
        return minX + (int) (index % sizeX);
    }

    /** @param index 段内格序号（y/z/x 升序）
     *  @return 世界 Z */
    public int worldZ(long index) {
        requireCell(index);
        return minZ + (int) (index / sizeX % sizeZ);
    }

    /** @param index 段内格序号（y/z/x 升序）
     *  @return 世界 Y */
    public int worldY(long index) {
        requireCell(index);
        return minY + (int) (index / sizeX / sizeZ);
    }

    private void requireCell(long index) {
        if (index < 0L || index >= cellCount) {
            throw new IndexOutOfBoundsException("World segment cell index: " + index);
        }
    }
}
