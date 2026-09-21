package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;

/**
 * 世界对齐 16³ 段网格：把一个 {@link PlacementBounds} 切成不重叠的立方段，并给出一趟遍历的<b>唯一</b>
 * 段序。
 *
 * <p><b>段键</b>：{@code (worldX >> 4, worldY >> 4, worldZ >> 4)}，段立方体每轴闭区间
 * {@code [16s, 16s+15]}。算术右移就是向下取整，与 {@code Math.floorDiv} 在 int 域内等价；<b>同一处不得
 * 混用两种写法</b>（{@code / 16} 是截断除法，负坐标会错）。边长 16 是本批的<b>编译期常量</b>：动态化必须
 * 同时改段键与枚举，本批不引入配置（Q5）。</p>
 *
 * <p><b>段序</b>：segZ 外层、segX 中层、同列 segY 由低到高（同列 = 同 (segX, segZ)）。这一序保证一个
 * 区块列的全部竖直段连续处理完，因而「完成本列最后使用后逐列 release 并移除 held」可以只做一次。</p>
 *
 * <p><b>本类是纯几何</b>：不读世界、不含 MC 类型，也不保留任何历史段集合；空交集不产出段。</p>
 */
public final class SegmentGrid {

    /** 段边长（编译期常量，见类注释）。 */
    public static final int EDGE = 16;

    /** 「尚无当前段」的段序号哨兵。 */
    public static final long ABSENT_SEGMENT = -1L;

    private final PlacementBounds bounds;
    private final int minSegX;
    private final int maxSegX;
    private final int minSegY;
    private final int maxSegY;
    private final int minSegZ;
    private final int maxSegZ;
    private final long countX;
    private final long countY;
    private final long countZ;
    private final long segmentCount;

    /**
     * @param bounds 已按作用域收缩过的世界范围（段只会被裁到它内部）
     */
    public SegmentGrid(PlacementBounds bounds) {
        this.bounds = Objects.requireNonNull(bounds, "bounds");
        minSegX = segmentCoordinate(bounds.minX());
        maxSegX = segmentCoordinate(bounds.maxX());
        minSegY = segmentCoordinate(bounds.minY());
        maxSegY = segmentCoordinate(bounds.maxY());
        minSegZ = segmentCoordinate(bounds.minZ());
        maxSegZ = segmentCoordinate(bounds.maxZ());
        countX = (long) maxSegX - (long) minSegX + 1L;
        countY = (long) maxSegY - (long) minSegY + 1L;
        countZ = (long) maxSegZ - (long) minSegZ + 1L;
        segmentCount = Math.multiplyExact(Math.multiplyExact(countZ, countX), countY);
    }

    /**
     * @param worldCoordinate 世界坐标
     * @return 该坐标所在的段号（算术右移，向下取整；见类注释的写法纪律）
     */
    public static int segmentCoordinate(int worldCoordinate) {
        return worldCoordinate >> 4;
    }

    /** @return 段网格覆盖的世界范围 */
    public PlacementBounds bounds() {
        return bounds;
    }

    /** @return 本网格内的段总数（全局段序号的上界，不随处理进度变化） */
    public long segmentCount() {
        return segmentCount;
    }

    /** @param index 全局段序号（0 基）
     *  @return 该段的段 X */
    public int segmentX(long index) {
        requireSegment(index);
        return minSegX + (int) (index / countY % countX);
    }

    /** @param index 全局段序号（0 基）
     *  @return 该段的段 Y */
    public int segmentY(long index) {
        requireSegment(index);
        return minSegY + (int) (index % countY);
    }

    /** @param index 全局段序号（0 基）
     *  @return 该段的段 Z */
    public int segmentZ(long index) {
        requireSegment(index);
        return minSegZ + (int) (index / (countX * countY));
    }

    /**
     * @return 该段与作用域的交集；空交集返回 null（<b>不伪造一个空段</b>）
     */
    public WorldSegment segment(long index) {
        return WorldSegment.clipped(segmentX(index), segmentY(index), segmentZ(index), bounds);
    }

    private void requireSegment(long index) {
        if (index < 0L || index >= segmentCount) {
            throw new IndexOutOfBoundsException("World segment index: " + index);
        }
    }
}
