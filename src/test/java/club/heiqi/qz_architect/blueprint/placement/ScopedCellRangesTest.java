package club.heiqi.qz_architect.blueprint.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellRange;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * 作用域 → cell 网格的映射。
 *
 * <p>期望值按 cell 索引约定（X 内层、Z 中层、Y 外层，末端 cell 不足 16）逐例算过：
 * 这张表是「客户端预览与服务端事务边界同域」的唯一依据，算错就会让面板读数覆盖服务端不会写的格。</p>
 */
public class ScopedCellRangesTest {

    @Test
    public void fullScopeKeepsEveryCellAtItsValidSize() {
        BlueprintHeader header = header(17, 33, 1);
        ScopedCellRanges ranges = ScopedCellRanges.of(
            PlacementScope.full(header.getSizeX(), header.getSizeY(), header.getSizeZ()), header);

        assertEquals(17L * 33L, ranges.volume());
        assertEquals(6L, header.getCellCount());
        assertEquals(CellRange.of(0, 0, 0, 16, 16, 1), ranges.range(0));
        assertEquals(CellRange.of(0, 0, 0, 1, 16, 1), ranges.range(1));
        assertEquals(CellRange.of(0, 0, 0, 16, 16, 1), ranges.range(2));
        assertEquals(CellRange.of(0, 0, 0, 16, 1, 1), ranges.range(4));
        assertEquals(CellRange.of(0, 0, 0, 1, 1, 1), ranges.range(5));
        assertTrue(ranges.isInScope(0));
        assertTrue(ranges.isInScope(5));
    }

    @Test
    public void layerScopeKeepsOnlyCellsOnThatAxisSlice() {
        BlueprintHeader header = header(32, 32, 32);
        ScopedCellRanges ranges = ScopedCellRanges.of(
            PlacementScope.of(PlacementScope.AXIS_Y, 16, 16, 32, 32, 32), header);

        assertEquals(32L * 32L, ranges.volume());
        // 层 16 落在 cellY = 1：cellY = 0 的四个 cell 整体在域外。
        for (int cell = 0; cell < 4; cell++) {
            assertNull(ranges.range(cell));
        }
        for (int cell = 4; cell < 8; cell++) {
            assertEquals(CellRange.of(0, 0, 0, 16, 1, 16), ranges.range(cell));
        }
    }

    @Test
    public void layerScopeNarrowsTheRangeInsideABoundaryCell() {
        BlueprintHeader header = header(17, 17, 17);
        ScopedCellRanges y = ScopedCellRanges.of(
            PlacementScope.of(PlacementScope.AXIS_Y, 10, 10, 17, 17, 17), header);

        assertEquals(17L * 17L, y.volume());
        assertEquals(CellRange.of(0, 10, 0, 16, 11, 16), y.range(0));
        assertEquals(CellRange.of(0, 10, 0, 1, 11, 16), y.range(1));
        assertEquals(CellRange.of(0, 10, 0, 16, 11, 1), y.range(2));
        assertEquals(CellRange.of(0, 10, 0, 1, 11, 1), y.range(3));
        for (int cell = 4; cell < 8; cell++) {
            assertNull(y.range(cell));
        }

        ScopedCellRanges lastY = ScopedCellRanges.of(
            PlacementScope.of(PlacementScope.AXIS_Y, 16, 16, 17, 17, 17), header);
        assertEquals(17L * 17L, lastY.volume());
        assertFalse(lastY.isInScope(0));
        assertTrue(lastY.isInScope(4));
        assertEquals(CellRange.of(0, 0, 0, 16, 1, 16), lastY.range(4));
        assertEquals(CellRange.of(0, 0, 0, 1, 1, 16), lastY.range(5));
    }

    @Test
    public void layerScopeSpansMultipleCellsInOneRange() {
        // 区间作用域（协议支持 start..end，界面目前只给单层）会跨多个 cell：每段各自取交集。
        BlueprintHeader header = header(4, 48, 4);
        ScopedCellRanges ranges = ScopedCellRanges.of(
            PlacementScope.of(PlacementScope.AXIS_Y, 5, 40, 4, 48, 4), header);

        assertEquals((40L - 5L + 1L) * 4L * 4L, ranges.volume());
        assertEquals(CellRange.of(0, 5, 0, 4, 16, 4), ranges.range(0));
        assertEquals(CellRange.of(0, 0, 0, 4, 16, 4), ranges.range(1));
        assertEquals(CellRange.of(0, 0, 0, 4, 9, 4), ranges.range(2));

        // 沿 Z 轴的区间同样跨 cell：层 30..32 落在 cellZ=1 的局部 14..16 与 cellZ=2 的局部 0..1。
        BlueprintHeader zHeader = header(4, 4, 33);
        ScopedCellRanges z = ScopedCellRanges.of(
            PlacementScope.of(PlacementScope.AXIS_Z, 30, 32, 4, 4, 33), zHeader);
        assertNull(z.range(0));
        assertEquals(CellRange.of(0, 0, 14, 4, 4, 16), z.range(1));
        assertEquals(CellRange.of(0, 0, 0, 4, 4, 1), z.range(2));
    }

    @Test
    public void layerScopeWorksOnXAndZAxes() {
        BlueprintHeader header = header(17, 17, 17);
        ScopedCellRanges x = ScopedCellRanges.of(
            PlacementScope.of(PlacementScope.AXIS_X, 16, 16, 17, 17, 17), header);
        assertNull(x.range(0));
        assertEquals(CellRange.of(0, 0, 0, 1, 16, 16), x.range(1));
        assertEquals(17L * 17L, x.volume());

        ScopedCellRanges z = ScopedCellRanges.of(
            PlacementScope.of(PlacementScope.AXIS_Z, 3, 4, 17, 17, 17), header);
        assertEquals(CellRange.of(0, 0, 3, 1, 16, 5), z.range(1));
        assertNull(z.range(2));
        assertEquals(17L * 17L * 2L, z.volume());
    }

    @Test
    public void rangeAndMappingRejectInvalidSpans() {
        assertThrows(IllegalArgumentException.class, () -> CellRange.of(0, 0, 0, 0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> CellRange.of(0, 0, 0, 17, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> CellRange.of(-1, 0, 0, 1, 1, 1));

        BlueprintHeader header = header(16, 16, 16);
        assertThrows(IllegalArgumentException.class, () -> ScopedCellRanges.of(
            PlacementScope.of(PlacementScope.AXIS_Y, 0, 0, 32, 16, 16), header));
    }

    /**
     * 「客户端域 == 作用域」这条不变量本身。
     *
     * <p>逐 cell 的字面期望只能钉住算得出来的那几个用例；这里改成性质断言：把各 cell 的局部范围映射回
     * 蓝图局部坐标后，必须<b>无重叠、无空洞</b>，且恰好等于按作用域定义直接枚举的格集合——服务端
     * {@code ScopedPlacementCursor} 遍历的正是后者，因此这条断言就是「预览读数与服务端事务边界同域」的
     * 直接证据。</p>
     */
    @Test
    public void cellRangesCoverExactlyTheScopeWithoutOverlapOrGaps() {
        assertScopeCoverage(17, 33, 17, PlacementScope.AXIS_X, 0, 16);
        assertScopeCoverage(17, 33, 17, PlacementScope.AXIS_X, 16, 16);
        assertScopeCoverage(17, 33, 17, PlacementScope.AXIS_Y, 0, 32);
        assertScopeCoverage(17, 33, 17, PlacementScope.AXIS_Z, 16, 16);
        assertScopeCoverage(48, 4, 4, PlacementScope.AXIS_X, 5, 40);
        assertScopeCoverage(4, 4, 33, PlacementScope.AXIS_Z, 30, 32);
    }

    private static void assertScopeCoverage(
        long sizeX, long sizeY, long sizeZ, int axis, int start, int end) {
        BlueprintHeader header = header(sizeX, sizeY, sizeZ);
        ScopedCellRanges ranges = ScopedCellRanges.of(
            PlacementScope.of(axis, start, end, sizeX, sizeY, sizeZ), header);

        Set<Long> covered = new HashSet<Long>();
        for (long cell = 0L; cell < header.getCellCount(); cell++) {
            CellRange range = ranges.range(cell);
            if (range == null) {
                continue;
            }
            long cellStartX = header.getCellX(cell) * CubicCell.EDGE;
            long cellStartY = header.getCellY(cell) * CubicCell.EDGE;
            long cellStartZ = header.getCellZ(cell) * CubicCell.EDGE;
            for (int y = range.minY(); y < range.maxY(); y++) {
                for (int z = range.minZ(); z < range.maxZ(); z++) {
                    for (int x = range.minX(); x < range.maxX(); x++) {
                        long localX = cellStartX + x;
                        long localY = cellStartY + y;
                        long localZ = cellStartZ + z;
                        assertTrue("cell 范围重叠于 " + localX + "," + localY + "," + localZ,
                            covered.add(Long.valueOf(index(localX, localY, localZ, sizeX, sizeZ))));
                    }
                }
            }
        }

        Set<Long> expected = new HashSet<Long>();
        for (long y = 0L; y < sizeY; y++) {
            for (long z = 0L; z < sizeZ; z++) {
                for (long x = 0L; x < sizeX; x++) {
                    if (axis == PlacementScope.AXIS_X && (x < start || x > end)) {
                        continue;
                    }
                    if (axis == PlacementScope.AXIS_Y && (y < start || y > end)) {
                        continue;
                    }
                    if (axis == PlacementScope.AXIS_Z && (z < start || z > end)) {
                        continue;
                    }
                    expected.add(Long.valueOf(index(x, y, z, sizeX, sizeZ)));
                }
            }
        }
        assertEquals("作用域 " + axis + " " + start + ".." + end + " 于 " + sizeX + "x" + sizeY + "x" + sizeZ,
            expected, covered);
    }

    /** 蓝图局部坐标 → 线性索引（X 内层、Z 中层、Y 外层）。 */
    private static long index(long x, long y, long z, long sizeX, long sizeZ) {
        return (y * sizeZ + z) * sizeX + x;
    }

    private static BlueprintHeader header(long sizeX, long sizeY, long sizeZ) {
        return new BlueprintHeader(ContentId.parse("test:scoped"), "Scoped", sizeX, sizeY, sizeZ);
    }
}
