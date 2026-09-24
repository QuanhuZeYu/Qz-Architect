package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;

/** 调度器消费的单元准入视图；启动前只依据计划成本判断，不执行任何宿主副作用。 */
public final class WorkUnit {
    private final WorkUnitPlan plan;

    public WorkUnit(WorkUnitPlan plan) {
        this.plan = Objects.requireNonNull(plan, "plan");
    }

    public WorkUnitPlan plan() { return plan; }

    /** 不可拆宿主操作即使超过预算也必须完整启动并收口。 */
    public boolean canStart(long remainingNanos) {
        if (remainingNanos < 0L) return false;
        return plan.indivisible() || remainingNanos >= plan.estimatedCostNanos();
    }
}
