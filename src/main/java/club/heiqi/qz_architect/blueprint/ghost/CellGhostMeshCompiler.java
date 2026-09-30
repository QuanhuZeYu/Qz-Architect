package club.heiqi.qz_architect.blueprint.ghost;

import java.util.BitSet;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.capture.CaptureCell;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CellRange;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/** 编译一个逻辑 CubicCell，并保留未支持状态的位置。 */
public final class CellGhostMeshCompiler {

    private final Blueprint blueprint;
    private final BlueprintHeader header;
    private final GhostStateView states = new BlueprintView();

    public CellGhostMeshCompiler(Blueprint blueprint) {
        this.blueprint = Objects.requireNonNull(blueprint, "blueprint");
        header = blueprint.getHeader();
    }

    /** 编译整个 cell 的有效范围（无作用域裁剪时的入口）。 */
    public Result compile(long cellIndex, GhostModelResolver resolver) {
        return compile(cellIndex, resolver, fullRange(cellIndex));
    }

    /**
     * 编译 cell 的指定局部范围。
     *
     * <p>范围来自放置作用域（见 {@link club.heiqi.qz_architect.blueprint.placement.ScopedCellRanges}）：
     * 域内 cell 只有作用轴上的范围被收窄，域外格既不进网格也不进不可表达计数——客户端预览因此与
     * 服务端实际遍历的槽位同域。</p>
     *
     * @param cellIndex cell 线性索引
     * @param resolver  模型解析器
     * @param range     cell-local 半开范围
     * @return 编译结果
     */
    public Result compile(long cellIndex, GhostModelResolver resolver, CellRange range) {
        return compile(cellIndex, resolver, range, null);
    }

    /** 编译 cell 的可见局部位置；mask 为空表示范围内所有位置都可见。 */
    public Result compile(long cellIndex, GhostModelResolver resolver, CellRange range, BitSet visibleMask) {
        Objects.requireNonNull(resolver, "resolver");
        Objects.requireNonNull(range, "range");
        long cellX = header.getCellX(cellIndex);
        long cellY = header.getCellY(cellIndex);
        long cellZ = header.getCellZ(cellIndex);
        long startX = cellX * CubicCell.EDGE;
        long startY = cellY * CubicCell.EDGE;
        long startZ = cellZ * CubicCell.EDGE;
        CubicCell cell = blueprint.getCell(cellIndex);
        GhostMesh.Builder mesh = GhostMesh.builder();
        BitSet unsupported = new BitSet(CubicCell.VOLUME);
        BitSet modeledPositions = new BitSet(CubicCell.VOLUME);

        for (int y = range.minY(); y < range.maxY(); y++) {
            for (int z = range.minZ(); z < range.maxZ(); z++) {
                for (int x = range.minX(); x < range.maxX(); x++) {
                    int localIndex = CubicCell.localIndex(x, y, z);
                    if (visibleMask != null && !visibleMask.get(localIndex)) {
                        continue;
                    }
                    // 明确忽略与未观察的位置不参与全息：与服务端放置门禁同口径（设计 §5.2）。
                    // 忽略位置的原状态仍占调色板，不在这里拦就会被渲染成一个"可安装的方块"，
                    // 与服务端拒绝安装它直接矛盾；未观察位置则不能伪装成空气被"画成什么都没有"。
                    CaptureCell capture = cell.getCaptureCell(localIndex);
                    if (capture != null && capture.kind() != CaptureCell.Kind.OBSERVED) {
                        continue;
                    }
                    BlueprintState state = cell.getState(x, y, z);
                    if (state.isEmpty()) {
                        continue;
                    }
                    GhostModelContext context = new GhostModelContext(states, state, startX + x, startY + y, startZ + z);
                    int before = mesh.getVertexCount();
                    if (!resolver.append(context, mesh)) {
                        unsupported.set(localIndex);
                    } else if (mesh.getVertexCount() > before) {
                        modeledPositions.set(localIndex);
                    }
                }
            }
        }
        return new Result(mesh.build(), unsupported, modeledPositions, range);
    }

    /** cell 的全部有效范围（末列 cell 可能不足 16）。 */
    private CellRange fullRange(long cellIndex) {
        return CellRange.of(0, 0, 0,
            validSize(header.getSizeX(), header.getCellX(cellIndex) * CubicCell.EDGE),
            validSize(header.getSizeY(), header.getCellY(cellIndex) * CubicCell.EDGE),
            validSize(header.getSizeZ(), header.getCellZ(cellIndex) * CubicCell.EDGE));
    }

    private static int validSize(long total, long start) {
        return (int) Math.min(CubicCell.EDGE, total - start);
    }

    public static final class Result {

        private final GhostMesh mesh;
        private final BitSet unsupported;
        private final BitSet modeledPositions;
        private final CellRange range;

        private Result(GhostMesh mesh, BitSet unsupported, BitSet modeledPositions, CellRange range) {
            this.mesh = mesh;
            this.unsupported = (BitSet) unsupported.clone();
            this.modeledPositions = (BitSet) modeledPositions.clone();
            this.range = range;
        }

        public GhostMesh getMesh() {
            return mesh;
        }

        /** 实际产出几何的目标格；成功但空模型仍须保留 marker。 */
        public BitSet getModeledPositions() { return (BitSet) modeledPositions.clone(); }

        public BitSet getUnsupported() {
            return (BitSet) unsupported.clone();
        }

        public int getUnsupportedCount() {
            return unsupported.cardinality();
        }

        /** @return 本次编译的范围（作用域裁剪后的 cell-local 半开范围） */
        public CellRange getRange() {
            return range;
        }
    }

    private final class BlueprintView implements GhostStateView {

        @Override
        public club.heiqi.qz_architect.blueprint.model.BlueprintContent content(long localX, long localY, long localZ) {
            if (localX < 0 || localX >= header.getSizeX()
                || localY < 0 || localY >= header.getSizeY()
                || localZ < 0 || localZ >= header.getSizeZ()) {
                return new club.heiqi.qz_architect.blueprint.model.BlueprintContent(BlueprintState.empty(),
                    new club.heiqi.qz_architect.blueprint.model.ComponentData[0]);
            }
            long cellX = localX / CubicCell.EDGE;
            long cellY = localY / CubicCell.EDGE;
            long cellZ = localZ / CubicCell.EDGE;
            long index = (cellY * header.getCellCountZ() + cellZ) * header.getCellCountX() + cellX;
            CubicCell cell = blueprint.getCell(index);
            int localIndex = CubicCell.localIndex((int) (localX % CubicCell.EDGE),
                (int) (localY % CubicCell.EDGE), (int) (localZ % CubicCell.EDGE));
            return new club.heiqi.qz_architect.blueprint.model.BlueprintContent(
                cell.getPaletteState(cell.getPaletteId(localIndex)), cell.getComponents(localIndex));
        }
    }
}
