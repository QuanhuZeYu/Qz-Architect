package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.execution.WorkPlan;
import club.heiqi.qz_architect.blueprint.execution.WorkSlice;

/** BUILD 继续由 LayerSliceGrid 决定层序、薄片/单格及有限组归属；计划仅翻译几何工作域。 */
public final class PlacementWorkPlan implements WorkPlan {
    private final LayerSliceGrid grid;
    public PlacementWorkPlan(LayerSliceGrid grid) { this.grid = Objects.requireNonNull(grid, "grid"); }
    @Override public long sliceCount() { return grid.sliceCount(); }
    @Override public WorkSlice slice(long ordinal) {
        WorldSegment segment = grid.slice(ordinal);
        return new WorkSlice(ordinal, segment.minWorldX(), segment.minWorldY(), segment.minWorldZ(),
            segment.maxWorldX(), segment.maxWorldY(), segment.maxWorldZ());
    }
}
