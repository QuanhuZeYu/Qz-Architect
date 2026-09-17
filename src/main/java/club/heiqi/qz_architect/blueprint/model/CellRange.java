package club.heiqi.qz_architect.blueprint.model;

/**
 * 一个 {@link CubicCell} 内的局部<b>半开</b>范围 {@code [min, max)}（cell-local 坐标）。
 *
 * <p>既有网格化与模型编译路径默认遍历 cell 的全部有效范围（{@code 0..validSize}，末列 cell 可能
 * 不足 16）。放置作用域（{@link club.heiqi.qz_architect.blueprint.placement.PlacementScope}）会把
 * 遍历范围沿作用轴收窄，因此「遍历哪一段」必须是显式参数，而不是让每条路径各自从 0 起算——
 * 否则作用域内的扫描、可表达性判定与冲突读数和作用域外混在一起，客户端读数会与服务端事务边界不一致。</p>
 */
public final class CellRange {

    private final int minX;
    private final int minY;
    private final int minZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;

    private CellRange(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
    }

    /**
     * 构造半开范围。
     *
     * @param minX 起始 X（含）
     * @param minY 起始 Y（含）
     * @param minZ 起始 Z（含）
     * @param maxX 结束 X（不含）
     * @param maxY 结束 Y（不含）
     * @param maxZ 结束 Z（不含）
     * @return 范围
     */
    public static CellRange of(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        requireAxis("x", minX, maxX);
        requireAxis("y", minY, maxY);
        requireAxis("z", minZ, maxZ);
        return new CellRange(minX, minY, minZ, maxX, maxY, maxZ);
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

    /** @return X 的结束坐标（不含） */
    public int maxX() {
        return maxX;
    }

    /** @return Y 的结束坐标（不含） */
    public int maxY() {
        return maxY;
    }

    /** @return Z 的结束坐标（不含） */
    public int maxZ() {
        return maxZ;
    }

    public int widthX() {
        return maxX - minX;
    }

    public int widthY() {
        return maxY - minY;
    }

    public int widthZ() {
        return maxZ - minZ;
    }

    /** @return 范围内格数 */
    public long volume() {
        return (long) widthX() * widthY() * widthZ();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof CellRange)) {
            return false;
        }
        CellRange that = (CellRange) other;
        return minX == that.minX && minY == that.minY && minZ == that.minZ
            && maxX == that.maxX && maxY == that.maxY && maxZ == that.maxZ;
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
        return "CellRange{" + minX + ".." + maxX + ", " + minY + ".." + maxY
            + ", " + minZ + ".." + maxZ + '}';
    }

    private static void requireAxis(String axis, int min, int max) {
        if (min < 0 || max > CubicCell.EDGE || min >= max) {
            throw new IllegalArgumentException(
                "Cell range " + axis + " must be a non-empty sub-range of 0.." + CubicCell.EDGE
                    + ": " + min + ".." + max);
        }
    }
}
