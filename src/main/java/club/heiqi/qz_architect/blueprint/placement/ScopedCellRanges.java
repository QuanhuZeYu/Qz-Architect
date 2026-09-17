package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellRange;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * 把 {@link PlacementScope} 映射到 {@link BlueprintHeader} 的 16³ cell 网格上。
 *
 * <p>作用域是「服务端实际会遍历与写入的范围」（{@link ScopedPlacementCursor} 只走域内槽位）。
 * 客户端预览的冲突扫描、可表达性判定与读数必须落在同一个域内，否则本地预检读数与服务端事务边界
 * 各说各话——这正是本类存在的理由：作用域 → cell 局部范围的映射只有这一处实现。</p>
 *
 * <p>作用域只沿一条轴截取，因此域外 cell 整体跳过，域内 cell 只有作用轴上的范围被收窄；
 * 其余两轴仍按 header 尺寸裁到 cell 的 {@code validSize}（末列 cell 可能不足 16）。</p>
 */
public final class ScopedCellRanges {

    private final PlacementScope scope;
    private final BlueprintHeader header;

    private ScopedCellRanges(PlacementScope scope, BlueprintHeader header) {
        this.scope = scope;
        this.header = header;
    }

    /**
     * @param scope  作用域；尺寸必须不超过 header 的尺寸（同源尺寸）
     * @param header 变换后蓝图的 header
     * @return 映射
     */
    public static ScopedCellRanges of(PlacementScope scope, BlueprintHeader header) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(header, "header");
        if (scope.sizeX() > header.getSizeX() || scope.sizeY() > header.getSizeY()
            || scope.sizeZ() > header.getSizeZ()) {
            throw new IllegalArgumentException(
                "Placement scope " + scope + " is larger than the blueprint " + header);
        }
        return new ScopedCellRanges(scope, header);
    }

    public PlacementScope getScope() {
        return scope;
    }

    /**
     * 取某 cell 在作用域内的局部范围。
     *
     * <p>每次调用即时计算（O(1)），不维护按 cell 的缓存表：扫描与编译本就按 cell 轮转推进，
     * 只在域变化时重建本对象即可。</p>
     *
     * @param cellIndex header 的 cell 线性索引
     * @return 范围；该 cell 完全在域外时返回 {@code null}
     */
    public CellRange range(long cellIndex) {
        long cellX = header.getCellX(cellIndex);
        long cellY = header.getCellY(cellIndex);
        long cellZ = header.getCellZ(cellIndex);
        int validX = validSize(header.getSizeX(), cellX * CubicCell.EDGE);
        int validY = validSize(header.getSizeY(), cellY * CubicCell.EDGE);
        int validZ = validSize(header.getSizeZ(), cellZ * CubicCell.EDGE);
        int minX = 0;
        int maxX = validX;
        int minY = 0;
        int maxY = validY;
        int minZ = 0;
        int maxZ = validZ;
        switch (scope.getAxis()) {
            case PlacementScope.AXIS_X:
                minX = localMin(scope.getStart(), cellX);
                maxX = localMax(scope.getEnd(), cellX, validX);
                break;
            case PlacementScope.AXIS_Y:
                minY = localMin(scope.getStart(), cellY);
                maxY = localMax(scope.getEnd(), cellY, validY);
                break;
            default:
                minZ = localMin(scope.getStart(), cellZ);
                maxZ = localMax(scope.getEnd(), cellZ, validZ);
                break;
        }
        if (minX >= maxX || minY >= maxY || minZ >= maxZ) {
            return null;
        }
        return CellRange.of(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * @param cellIndex header 的 cell 线性索引
     * @return 该 cell 是否与作用域相交
     */
    public boolean isInScope(long cellIndex) {
        return range(cellIndex) != null;
    }

    /** @return 作用域内格数（作用域与 header 同源尺寸，故等于作用域体积） */
    public long volume() {
        return scope.volume();
    }

    private static int localMin(int scopeStart, long cellCoordinate) {
        long local = (long) scopeStart - cellCoordinate * CubicCell.EDGE;
        return local <= 0L ? 0 : (int) local;
    }

    private static int localMax(int scopeEnd, long cellCoordinate, int validSize) {
        long local = (long) scopeEnd + 1L - cellCoordinate * CubicCell.EDGE;
        return local >= validSize ? validSize : (int) Math.max(0L, local);
    }

    private static int validSize(long total, long start) {
        return (int) Math.min(CubicCell.EDGE, total - start);
    }
}
