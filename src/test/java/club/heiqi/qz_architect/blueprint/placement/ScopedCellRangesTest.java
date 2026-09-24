package club.heiqi.qz_architect.blueprint.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CellRange;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor;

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
        // 非作用轴更小也必须拒绝：否则 volume() 取作用域、range() 按 header 铺开，两边对不上。
        assertThrows(IllegalArgumentException.class, () -> ScopedCellRanges.of(
            PlacementScope.of(PlacementScope.AXIS_Y, 0, 0, 8, 16, 8), header));
    }

    /**
     * 「客户端域 == 服务端域」的交叉断言。
     *
     * <p>服务端遍历用的是 {@link ScopedPlacementCursor}（域内索引 → 域内坐标 → 源 cursor），客户端预览用的是
     * {@link ScopedCellRanges}（作用域 → 每 cell 局部范围）。两条路径必须落在同一组格上：这里把两边各自展开
     * 成蓝图局部坐标集合逐一比对——它是「预览读数与服务端事务边界同域」最直接的证据。</p>
     */
    @Test
    public void clientCellRangesCoverExactlyTheServerCursorDomain() throws Exception {
        long sizeX = 17L;
        long sizeY = 33L;
        long sizeZ = 17L;
        Blueprint blueprint = emptyBlueprint(sizeX, sizeY, sizeZ);
        TransformedPlacementCursor source = new TransformedPlacementCursor(
            blueprint, OrthogonalTransform.identity(), club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport.rules());
        PlacementScope scope = PlacementScope.of(
            PlacementScope.AXIS_Y, 10, 10, sizeX, sizeY, sizeZ);
        ScopedPlacementCursor serverCursor = new ScopedPlacementCursor(source, scope);
        ScopedCellRanges clientRanges = ScopedCellRanges.of(scope, blueprint.getHeader());

        assertEquals(sizeX * sizeZ, serverCursor.getVolume());
        Set<Long> serverDomain = new HashSet<Long>();
        for (long index = 0L; index < serverCursor.getVolume(); index++) {
            // 同时走一遍服务端的取槽位路径：域内索引必须都能映射回源蓝图（空蓝图处处可表达）。
            assertTrue(serverCursor.get(index).isSupported());
            serverDomain.add(Long.valueOf(index(
                scope.offsetX() + serverCursor.domainX(index),
                scope.offsetY() + serverCursor.domainY(index),
                scope.offsetZ() + serverCursor.domainZ(index),
                sizeX, sizeZ)));
        }

        Set<Long> clientDomain = new HashSet<Long>();
        for (long cell = 0L; cell < blueprint.getHeader().getCellCount(); cell++) {
            CellRange range = clientRanges.range(cell);
            if (range == null) {
                continue;
            }
            long cellStartX = blueprint.getHeader().getCellX(cell) * CubicCell.EDGE;
            long cellStartY = blueprint.getHeader().getCellY(cell) * CubicCell.EDGE;
            long cellStartZ = blueprint.getHeader().getCellZ(cell) * CubicCell.EDGE;
            for (int y = range.minY(); y < range.maxY(); y++) {
                for (int z = range.minZ(); z < range.maxZ(); z++) {
                    for (int x = range.minX(); x < range.maxX(); x++) {
                        clientDomain.add(Long.valueOf(index(
                            cellStartX + x, cellStartY + y, cellStartZ + z, sizeX, sizeZ)));
                    }
                }
            }
        }
        assertEquals(serverDomain, clientDomain);
        assertEquals(sizeX * sizeZ, clientDomain.size());
    }

    @Test
    public void scopedCursorExposesAirFactThroughSourceIndex() throws Exception {
        Blueprint blueprint = emptyBlueprint(4, 2, 3);
        TransformedPlacementCursor source = new TransformedPlacementCursor(
            blueprint, OrthogonalTransform.identity(), club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport.rules());
        ScopedPlacementCursor cursor = new ScopedPlacementCursor(
            source, PlacementScope.of(PlacementScope.AXIS_Y, 1, 1, 4, 2, 3));

        assertTrue(cursor.isEmpty(0L));
        assertTrue(cursor.isEmpty(cursor.getVolume() - 1L));
        assertThrows(IndexOutOfBoundsException.class, () -> cursor.isEmpty(cursor.getVolume()));
    }

    /** 作用域描述的是一段子体积：偏移、尺寸与体积是服务端事务 bounds 的输入。 */
    @Test
    public void scopeOffsetsAndSizesDescribeTheSubVolume() {
        PlacementScope scope = PlacementScope.of(PlacementScope.AXIS_Y, 5, 40, 4, 48, 4);

        assertFalse(scope.isFull());
        assertEquals(0L, scope.offsetX());
        assertEquals(5L, scope.offsetY());
        assertEquals(0L, scope.offsetZ());
        assertEquals(4L, scope.sizeX());
        assertEquals(36L, scope.sizeY());
        assertEquals(4L, scope.sizeZ());
        assertEquals(36L * 4L * 4L, scope.volume());
        assertTrue(scope.contains(0, 5, 0));
        assertTrue(scope.contains(3, 40, 3));
        assertFalse(scope.contains(0, 4, 0));
        assertFalse(scope.contains(0, 41, 0));

        PlacementScope full = PlacementScope.full(4, 48, 4);
        assertTrue(full.isFull());
        assertEquals(4L * 48L * 4L, full.volume());

        assertThrows(IllegalArgumentException.class,
            () -> PlacementScope.of(PlacementScope.AXIS_Y, 0, 48, 4, 48, 4));
        assertThrows(IllegalArgumentException.class,
            () -> PlacementScope.of(3, 0, 0, 4, 48, 4));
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

    /** 覆盖全部派生 cell 的空蓝图（跨 16 边界的尺寸需要多个 cell）。 */
    private static Blueprint emptyBlueprint(long sizeX, long sizeY, long sizeZ) {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:cross"), "Cross", sizeX, sizeY, sizeZ);
        Blueprint.Builder builder = Blueprint.builder(header);
        for (long cell = 0L; cell < header.getCellCount(); cell++) {
            builder.append(emptyCell());
        }
        return builder.build();
    }

    private static CubicCell emptyCell() {
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 1);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(0);
        }
        return new CubicCell(new BlueprintState[] { BlueprintState.empty() }, ids.freeze());
    }

    private static BlueprintHeader header(long sizeX, long sizeY, long sizeZ) {
        return new BlueprintHeader(ContentId.parse("test:scoped"), "Scoped", sizeX, sizeY, sizeZ);
    }
}
