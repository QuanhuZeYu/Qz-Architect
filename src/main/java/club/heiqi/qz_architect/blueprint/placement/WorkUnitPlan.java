package club.heiqi.qz_architect.blueprint.placement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 单个 Segment 内的确定性放置单元计划；不访问世界，也不保存可变宿主对象。 */
public final class WorkUnitPlan {
    private final WorldSegment segment;
    private final List<PlacementActionPlan.Action> actions;
    private final long estimatedCostNanos;
    private final boolean indivisible;

    private WorkUnitPlan(WorldSegment segment, List<PlacementActionPlan.Action> actions,
            long estimatedCostNanos, boolean indivisible) {
        this.segment = Objects.requireNonNull(segment, "segment");
        if (estimatedCostNanos < 0L) throw new IllegalArgumentException("Negative WorkUnit cost");
        this.actions = Collections.unmodifiableList(new ArrayList<PlacementActionPlan.Action>(actions));
        this.estimatedCostNanos = estimatedCostNanos;
        this.indivisible = indivisible;
    }

    public static WorkUnitPlan of(WorldSegment segment, List<PlacementActionPlan.Action> actions,
            long estimatedCostNanos, boolean indivisible) {
        Objects.requireNonNull(actions, "actions");
        for (PlacementActionPlan.Action action : actions) {
            if (action == null) throw new NullPointerException("actions contains null");
        }
        return new WorkUnitPlan(segment, actions, estimatedCostNanos, indivisible);
    }

    public WorldSegment segment() { return segment; }
    public List<PlacementActionPlan.Action> actions() { return actions; }
    public long estimatedCostNanos() { return estimatedCostNanos; }
    public boolean indivisible() { return indivisible; }
}
