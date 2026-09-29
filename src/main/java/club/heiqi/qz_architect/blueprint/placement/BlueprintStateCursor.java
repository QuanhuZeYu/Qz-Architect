package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.capture.CaptureCell;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;

/** Random and canonical linear access over the logical blueprint AABB, excluding cell padding. */
public final class BlueprintStateCursor {

    private final CellSource blueprint;
    private final BlueprintHeader header;
    private final long volume;

    public BlueprintStateCursor(CellSource blueprint) {
        this.blueprint = Objects.requireNonNull(blueprint, "blueprint");
        header = blueprint.getHeader();
        try {
            volume = Math.multiplyExact(Math.multiplyExact(header.getSizeX(), header.getSizeZ()), header.getSizeY());
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Blueprint logical volume exceeds long range", exception);
        }
    }

    public long getVolume() {
        return volume;
    }

    public long localX(long linearIndex) {
        requireLinearIndex(linearIndex);
        return linearIndex % header.getSizeX();
    }

    public long localZ(long linearIndex) {
        requireLinearIndex(linearIndex);
        return linearIndex / header.getSizeX() % header.getSizeZ();
    }

    public long localY(long linearIndex) {
        requireLinearIndex(linearIndex);
        return linearIndex / header.getSizeX() / header.getSizeZ();
    }

    /** @throws java.io.IOException 来源按需读取失败 */
    public BlueprintState getState(long linearIndex) throws java.io.IOException {
        return getState(localX(linearIndex), localY(linearIndex), localZ(linearIndex));
    }

    /** @throws java.io.IOException 来源按需读取失败 */
    public BlueprintState getState(long localX, long localY, long localZ) throws java.io.IOException {
        return cellAt(localX, localY, localZ).getState(
            (int) (localX % CubicCell.EDGE),
            (int) (localY % CubicCell.EDGE),
            (int) (localZ % CubicCell.EDGE));
    }

    /** @throws java.io.IOException 来源按需读取失败 */
    public ComponentData[] getComponents(long linearIndex) throws java.io.IOException {
        return getComponents(localX(linearIndex), localY(linearIndex), localZ(linearIndex));
    }

    /** @throws java.io.IOException 来源按需读取失败 */
    public ComponentData[] getComponents(long localX, long localY, long localZ) throws java.io.IOException {
        CubicCell cell = cellAt(localX, localY, localZ);
        return cell.getComponents(CubicCell.localIndex(
            (int) (localX % CubicCell.EDGE),
            (int) (localY % CubicCell.EDGE),
            (int) (localZ % CubicCell.EDGE)));
    }

    public BlueprintContent getContent(long linearIndex) throws java.io.IOException {
        return getContent(localX(linearIndex), localY(linearIndex), localZ(linearIndex));
    }

    /**
     * @return 该逻辑格的显式捕获记录；普通 cell 数据权威时返回 null
     * @throws java.io.IOException 来源按需读取失败
     */
    public CaptureCell getCaptureCell(long linearIndex) throws java.io.IOException {
        return getCaptureCell(localX(linearIndex), localY(linearIndex), localZ(linearIndex));
    }

    /** @throws java.io.IOException 来源按需读取失败 */
    public CaptureCell getCaptureCell(long localX, long localY, long localZ) throws java.io.IOException {
        CubicCell cell = cellAt(localX, localY, localZ);
        return cell.getCaptureCell(CubicCell.localIndex(
            (int) (localX % CubicCell.EDGE), (int) (localY % CubicCell.EDGE), (int) (localZ % CubicCell.EDGE)));
    }

    public BlueprintContent getContent(long x, long y, long z) throws java.io.IOException {
        // 单次 cellAt 提取状态与组件：原实现经 getState＋getComponents 各走一次 cellAt，
        // 同一位置重复解码/缓存查找（安装流水的格消费点高频调用）。
        CubicCell cell = cellAt(x, y, z);
        int localX = (int) (x % CubicCell.EDGE);
        int localY = (int) (y % CubicCell.EDGE);
        int localZ = (int) (z % CubicCell.EDGE);
        return new BlueprintContent(cell.getState(localX, localY, localZ),
            cell.getComponents(CubicCell.localIndex(localX, localY, localZ)));
    }

    /**
     * @return 该逻辑格所属的 cell 线性序号（与 {@link #getState} 的读取映射一致；纯几何查询，无 IO）
     *
     * <p><b>不要假设它沿线性格序单调</b>：线性格序 x→z→y 在 16³ 边界回绕，序号会反复回退
     * （例：sizeX=32、sizeZ=16 时为 0,1,0,1…）。按序预取供给（{@code CellPrefetchFeed}）只保证
     * <b>cell 单调消费</b>，因此消费方必须按 cell 序推进（见 {@code BudgetComputation} 的扫描游标），
     * 不能按格序推进后拿本方法去问「下一格就绪了没」——那会在换行处永远等不到已淘汰的 cell。</p>
     */
    public long cellIndexOf(long linearIndex) {
        return cellIndexOf(localX(linearIndex), localY(linearIndex), localZ(linearIndex));
    }

    private long cellIndexOf(long localX, long localY, long localZ) {
        long cellX = localX / CubicCell.EDGE;
        long cellY = localY / CubicCell.EDGE;
        long cellZ = localZ / CubicCell.EDGE;
        return (cellY * header.getCellCountZ() + cellZ) * header.getCellCountX() + cellX;
    }

    private CubicCell cellAt(long localX, long localY, long localZ) throws java.io.IOException {
        requireCoordinate(localX, header.getSizeX(), "x");
        requireCoordinate(localY, header.getSizeY(), "y");
        requireCoordinate(localZ, header.getSizeZ(), "z");
        return blueprint.getCell(cellIndexOf(localX, localY, localZ));
    }

    private void requireLinearIndex(long linearIndex) {
        if (linearIndex < 0 || linearIndex >= volume) {
            throw new IndexOutOfBoundsException("Blueprint linear index: " + linearIndex);
        }
    }

    private static void requireCoordinate(long coordinate, long size, String axis) {
        if (coordinate < 0 || coordinate >= size) {
            throw new IndexOutOfBoundsException("Blueprint local " + axis + " coordinate: " + coordinate);
        }
    }
}
