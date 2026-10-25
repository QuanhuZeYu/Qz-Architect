package club.heiqi.qz_architect.client.placement;

import java.util.BitSet;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.ghost.GhostMesh;
import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.client.render.DirectGlGhostBackend;
import club.heiqi.qz_architect.client.render.PlacementScanContext;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/**
 * 一份授权逐格视图的标记几何；只消费状态与模型可见性，不读取世界。
 * 脏块索引在预算内归并到 CubicCell，旧显示列表在新列表成功前继续每帧绘制。
 * 本实例是 target.pollDirtyCell 的唯一消费者；所有 GL 调用与 release 均由渲染线程负责。
 */
@SideOnly(Side.CLIENT)
public final class ProjectionMarkerPreview {

    private static final long GENERATION = 1L;
    private static final float SURFACE_OFFSET = 0.002F;
    private static final float ALPHA = 0.90F;

    private final ProjectionTargetView target;
    private final BlueprintHeader header;
    private final DirectGlGhostBackend backend;
    private final BitSet dirtyMeshes;
    private final int meshCount;
    private final int originX;
    private final int originY;
    private final int originZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final int cellsX;
    private final int cellsZ;
    private int compileCursor;
    private PlacementGhostPreview renderedModels;
    private boolean released;

    public ProjectionMarkerPreview(ProjectionTargetView target) {
        this.target = Objects.requireNonNull(target, "target");
        ProjectionReadout readout = target.getReadout();
        ProjectionBox box = readout == null ? null : readout.getBox();
        originX = target.getMinX();
        originY = target.getMinY();
        originZ = target.getMinZ();
        if (box == null || target.isReleased() || target.getCellCount() == 0) {
            header = null;
            backend = null;
            meshCount = sizeX = sizeY = sizeZ = cellsX = cellsZ = 0;
        } else {
            // ProjectionBox 的 max 包含末格；局部 header 只承载空间批次，不生成蓝图内容。
            header = new BlueprintHeader(ContentId.parse("qz_architect:projection_markers"), "Projection markers",
                (long) box.getMaxX() - box.getMinX() + 1L,
                (long) box.getMaxY() - box.getMinY() + 1L,
                (long) box.getMaxZ() - box.getMinZ() + 1L);
            sizeX = Math.toIntExact(header.getSizeX());
            sizeY = Math.toIntExact(header.getSizeY());
            sizeZ = Math.toIntExact(header.getSizeZ());
            cellsX = Math.toIntExact(header.getCellCountX());
            cellsZ = Math.toIntExact(header.getCellCountZ());
            meshCount = Math.toIntExact(header.getCellCount());
            backend = new DirectGlGhostBackend(meshCount);
        }
        dirtyMeshes = new BitSet(meshCount);
        // 首次覆盖全部格，不能依赖视图创建后 dirty 是否曾被其它生命周期消费过。
        dirtyMeshes.set(0, meshCount);
    }

    public ProjectionTargetView target() {
        return target;
    }

    /**
     * 只在截止时间前开始下一次映射或 cell 编译；一个 cell 的网格/GL 编译不可抢占。
     * 映射最多使用剩余预算的一半，避免持续状态流使已有脏几何永远得不到编译机会。
     */
    public void advance(PlacementGhostPreview models, long deadlineNanos) {
        if (released) return;
        if (target.isReleased()) {
            release();
            return;
        }
        if (backend == null) return;
        syncModels(models);
        mapDirtyCells(deadlineNanos);
        while (System.nanoTime() - deadlineNanos < 0L) {
            int cell = dirtyMeshes.nextSetBit(compileCursor);
            if (cell < 0) cell = dirtyMeshes.nextSetBit(0);
            if (cell < 0) break;
            // 编译失败向编排层传播；dirty 与旧 GPU 几何都保留，不能冒充已更新。
            backend.compileMarkers(cell, mesh(cell), GENERATION);
            dirtyMeshes.clear(cell);
            compileCursor = cell + 1 == meshCount ? 0 : cell + 1;
        }
    }

    /** 把模型发布与权威状态先交接到本对象的脏位，再独立完成 GPU 替换。 */
    private void mapDirtyCells(long deadlineNanos) {
        long now = System.nanoTime();
        if (now - deadlineNanos >= 0L) return;
        long mappingDeadline = now + (deadlineNanos - now) / 2L;
        while (System.nanoTime() - mappingDeadline < 0L) {
            int modelCell = renderedModels == null ? -1 : renderedModels.pollGeometryDirtyCell();
            int index = target.pollDirtyCell();
            if (modelCell < 0 && index < 0) break;
            if (modelCell >= 0) dirtyMeshes.set(modelCell);
            if (index >= 0) dirtyMeshes.set(meshCellOf(index));
        }
    }

    private void syncModels(PlacementGhostPreview models) {
        PlacementGhostPreview nextModels = models != null && models.getAuthoritativeTargetView() == target ? models : null;
        if (nextModels != renderedModels) {
            renderedModels = nextModels;
            // 同一模型只消费成功发布的 cell；换源才需要重新判断整个域的模型可绘性。
            dirtyMeshes.set(0, meshCount);
        }
    }

    /** 渲染只提交已编译的可见 cell，不再轮转逐格探测或重建顶点。 */
    public void render(double renderX, double renderY, double renderZ) {
        if (!released && !target.isReleased() && backend != null) {
            backend.renderMarkers(header, originX, originY, originZ, renderX, renderY, renderZ, GENERATION);
        }
    }

    /** 本实例只释放自有 GPU/dirty 缓存，逐格事实视图由观察客户端持有。 */
    public void release() {
        if (released) return;
        if (backend != null) backend.dispose();
        dirtyMeshes.clear();
        renderedModels = null;
        released = true;
    }

    private int meshCellOf(int index) {
        int x = index % sizeX;
        int layer = index / sizeX;
        int z = layer % sizeZ;
        int y = layer / sizeZ;
        return (y / CubicCell.EDGE * cellsZ + z / CubicCell.EDGE) * cellsX + x / CubicCell.EDGE;
    }

    private GhostMesh mesh(int cell) {
        int minX = (int) header.getCellX(cell) * CubicCell.EDGE;
        int minY = (int) header.getCellY(cell) * CubicCell.EDGE;
        int minZ = (int) header.getCellZ(cell) * CubicCell.EDGE;
        int width = Math.min(CubicCell.EDGE, sizeX - minX);
        int height = Math.min(CubicCell.EDGE, sizeY - minY);
        int depth = Math.min(CubicCell.EDGE, sizeZ - minZ);
        GhostMesh.Builder mesh = GhostMesh.builder();
        for (int y = 0; y < height; y++) {
            for (int z = 0; z < depth; z++) {
                for (int x = 0; x < width; x++) {
                    int index = ((minY + y) * sizeZ + minZ + z) * sizeX + minX + x;
                    appendMarker(mesh, index, x, y, z);
                }
            }
        }
        return mesh.build();
    }

    private void appendMarker(GhostMesh.Builder mesh, int index, int x, int y, int z) {
        TargetRenderState state = target.stateAt(index);
        boolean modelAvailable = state == TargetRenderState.MISSING && renderedModels != null
            && renderedModels.hasCompiledModelAt(target.worldX(index), target.worldY(index), target.worldZ(index));
        ProjectionTargetView.RenderMode mode = target.renderMode(index, modelAvailable, true);
        if (mode == ProjectionTargetView.RenderMode.NONE || mode == ProjectionTargetView.RenderMode.MODEL) return;
        float[] color = PlacementScanContext.tintOf(state);
        if (state == TargetRenderState.UNSUPPORTED) {
            box(mesh, x, y, z, color);
        } else {
            // 缺少来源、模型失败或尚未初编时保留小叉；整格框仅表达 UNSUPPORTED。
            edge(mesh, x + 0.35F, y + 0.35F, z + 0.5F, x + 0.65F, y + 0.65F, z + 0.5F, color);
            edge(mesh, x + 0.35F, y + 0.65F, z + 0.5F, x + 0.65F, y + 0.35F, z + 0.5F, color);
        }
    }

    /** 每格只产生十二条边（二十四顶点），满足 GhostMesh 的四顶点对齐。 */
    private static void box(GhostMesh.Builder mesh, int x, int y, int z, float[] color) {
        float minX = x - SURFACE_OFFSET, maxX = x + 1.0F + SURFACE_OFFSET;
        float minY = y - SURFACE_OFFSET, maxY = y + 1.0F + SURFACE_OFFSET;
        float minZ = z - SURFACE_OFFSET, maxZ = z + 1.0F + SURFACE_OFFSET;
        for (int first = 0; first < 2; first++) {
            float atX = first == 0 ? minX : maxX;
            float atY = first == 0 ? minY : maxY;
            for (int second = 0; second < 2; second++) {
                float atZ = second == 0 ? minZ : maxZ;
                float otherY = second == 0 ? minY : maxY;
                edge(mesh, minX, atY, atZ, maxX, atY, atZ, color);
                edge(mesh, atX, minY, atZ, atX, maxY, atZ, color);
                edge(mesh, atX, otherY, minZ, atX, otherY, maxZ, color);
            }
        }
    }

    private static void edge(GhostMesh.Builder mesh, float x0, float y0, float z0,
        float x1, float y1, float z1, float[] color) {
        mesh.vertex(x0, y0, z0, 0.0F, 0.0F, color[0], color[1], color[2], ALPHA);
        mesh.vertex(x1, y1, z1, 0.0F, 0.0F, color[0], color[1], color[2], ALPHA);
    }
}
