package club.heiqi.qz_architect.blueprint.placement;

/**
 * 一次放置的作用域：沿某一条<b>变换后</b>轴截取的一段闭区间。
 *
 * <p>语义（阶段 B 计划 v2 的 D1/D2）：{@code axis} 是变换后（目标）轴，{@code start}/{@code end} 是
 * 变换后蓝图局部坐标。作用域只决定服务端的遍历范围与事务边界，不改
 * {@link club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor} 的既有坐标语义。</p>
 */
public final class PlacementScope {

    public static final int AXIS_X = 0;
    public static final int AXIS_Y = 1;
    public static final int AXIS_Z = 2;

    private final int axis;
    private final int start;
    private final int end;
    private final long sizeX;
    private final long sizeY;
    private final long sizeZ;

    private PlacementScope(int axis, int start, int end, long sizeX, long sizeY, long sizeZ) {
        this.axis = axis;
        this.start = start;
        this.end = end;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
    }

    /**
     * 覆盖整份变换后蓝图的满域。
     *
     * @param sizeX 变换后 X 尺寸
     * @param sizeY 变换后 Y 尺寸
     * @param sizeZ 变换后 Z 尺寸
     * @return 满域作用域
     */
    public static PlacementScope full(long sizeX, long sizeY, long sizeZ) {
        requirePositive(sizeX, sizeY, sizeZ);
        requireIntRange(sizeX, "x");
        return new PlacementScope(AXIS_X, 0, (int) sizeX - 1, sizeX, sizeY, sizeZ);
    }

    /**
     * 沿一条变换后轴截取闭区间的子域。
     *
     * @param axis  轴（{@link #AXIS_X} / {@link #AXIS_Y} / {@link #AXIS_Z}）
     * @param start 起始局部坐标（含）
     * @param end   结束局部坐标（含）
     * @param sizeX 变换后 X 尺寸
     * @param sizeY 变换后 Y 尺寸
     * @param sizeZ 变换后 Z 尺寸
     * @return 子域作用域
     */
    public static PlacementScope of(int axis, int start, int end, long sizeX, long sizeY, long sizeZ) {
        requirePositive(sizeX, sizeY, sizeZ);
        if (axis != AXIS_X && axis != AXIS_Y && axis != AXIS_Z) {
            throw new IllegalArgumentException("Placement scope axis must be 0, 1 or 2: " + axis);
        }
        long axisSize = axis == AXIS_X ? sizeX : (axis == AXIS_Y ? sizeY : sizeZ);
        requireIntRange(axisSize, "scope axis");
        if (start < 0 || end < start || end >= axisSize) {
            throw new IllegalArgumentException(
                "Placement scope range is outside the transformed blueprint: " + start + ".." + end
                    + " of " + axisSize);
        }
        return new PlacementScope(axis, start, end, sizeX, sizeY, sizeZ);
    }

    public int getAxis() {
        return axis;
    }

    public int getStart() {
        return start;
    }

    public int getEnd() {
        return end;
    }

    /** @return 该轴的全长（变换后尺寸） */
    public long axisSize() {
        return axis == AXIS_X ? sizeX : (axis == AXIS_Y ? sizeY : sizeZ);
    }

    /** @return 是否覆盖整份蓝图 */
    public boolean isFull() {
        return start == 0 && end == axisSize() - 1L;
    }

    /** @return 子域原点相对蓝图原点的 X 偏移（非作用轴为 0） */
    public long offsetX() {
        return axis == AXIS_X ? start : 0L;
    }

    /** @return 子域原点相对蓝图原点的 Y 偏移（非作用轴为 0） */
    public long offsetY() {
        return axis == AXIS_Y ? start : 0L;
    }

    /** @return 子域原点相对蓝图原点的 Z 偏移（非作用轴为 0） */
    public long offsetZ() {
        return axis == AXIS_Z ? start : 0L;
    }

    /** @return 子域 X 尺寸 */
    public long sizeX() {
        return axis == AXIS_X ? end - start + 1L : sizeX;
    }

    /** @return 子域 Y 尺寸 */
    public long sizeY() {
        return axis == AXIS_Y ? end - start + 1L : sizeY;
    }

    /** @return 子域 Z 尺寸 */
    public long sizeZ() {
        return axis == AXIS_Z ? end - start + 1L : sizeZ;
    }

    /** @return 子域体积（方块数） */
    public long volume() {
        return sizeX() * sizeY() * sizeZ();
    }

    /**
     * 判断变换后蓝图局部坐标是否落在子域内。
     *
     * @param localX 局部 X
     * @param localY 局部 Y
     * @param localZ 局部 Z
     * @return 是否在域内
     */
    public boolean contains(long localX, long localY, long localZ) {
        switch (axis) {
            case AXIS_X:
                return localX >= start && localX <= end;
            case AXIS_Y:
                return localY >= start && localY <= end;
            default:
                return localZ >= start && localZ <= end;
        }
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PlacementScope)) {
            return false;
        }
        PlacementScope that = (PlacementScope) other;
        return axis == that.axis && start == that.start && end == that.end
            && sizeX == that.sizeX && sizeY == that.sizeY && sizeZ == that.sizeZ;
    }

    @Override
    public int hashCode() {
        int result = axis;
        result = 31 * result + start;
        result = 31 * result + end;
        result = 31 * result + Long.hashCode(sizeX);
        result = 31 * result + Long.hashCode(sizeY);
        result = 31 * result + Long.hashCode(sizeZ);
        return result;
    }

    @Override
    public String toString() {
        return "PlacementScope{axis=" + axis + ", range=" + start + ".." + end
            + ", blueprint=" + sizeX + "x" + sizeY + "x" + sizeZ + "}";
    }

    private static void requirePositive(long sizeX, long sizeY, long sizeZ) {
        if (sizeX <= 0L || sizeY <= 0L || sizeZ <= 0L) {
            throw new IllegalArgumentException("Placement scope dimensions must be positive");
        }
    }

    private static void requireIntRange(long size, String axis) {
        if (size > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Placement scope " + axis + " size exceeds int range: " + size);
        }
    }
}
