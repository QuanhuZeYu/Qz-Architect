package club.heiqi.qz_architect.blueprint.execution;

import java.io.IOException;
import java.util.Objects;

/**
 * 共用惰性片推进：只持有当前片与序号，资源等待立即让出，阶段边界交还外部公平调度器。
 * 不拥有 JobLifecycle，不替作业收费、结算、取消或发布；失败和取消后的清理由作业 DRAINING 负责。
 */
public final class BlueprintWorkRunner {
    private final WorkPlan plan;
    private final WorkOperation operation;
    private final long sliceCount;
    private long nextOrdinal;
    private WorkSlice current;
    private boolean entered;
    private boolean releasing;
    private boolean advancing;

    public BlueprintWorkRunner(WorkPlan plan, WorkOperation operation) {
        this.plan = Objects.requireNonNull(plan, "plan");
        this.operation = Objects.requireNonNull(operation, "operation");
        this.sliceCount = plan.sliceCount();
        if (sliceCount < 0) throw new IllegalArgumentException("Negative slice count");
    }

    public long completedSlices() { return nextOrdinal; }

    public WorkAdvance advance(ExecutionBudget budget) {
        Objects.requireNonNull(budget, "budget");
        if (advancing) throw new IllegalStateException("Work runner cannot be reentered");
        advancing = true;
        try {
            while (budget.hasTimeLeft()) {
                if (current == null) {
                    if (nextOrdinal == sliceCount) return WorkAdvance.planComplete();
                    current = Objects.requireNonNull(plan.slice(nextOrdinal), "slice");
                    if (current.ordinal() != nextOrdinal) throw new IllegalStateException("Plan changed slice order");
                }
                if (!entered) {
                    operation.enter(current);
                    entered = true;
                }
                if (releasing) {
                    operation.release(current);
                    nextOrdinal++;
                    current = null;
                    entered = false;
                    releasing = false;
                    return nextOrdinal == sliceCount ? WorkAdvance.planComplete() : WorkAdvance.sliceComplete();
                }
                WorkAdvance ready = Objects.requireNonNull(operation.prepare(current), "resource result");
                if (ready.kind() == WorkAdvance.Kind.WAITING || ready.kind() == WorkAdvance.Kind.FAILED) return ready;
                if (ready.kind() != WorkAdvance.Kind.ADVANCED) {
                    throw new IllegalStateException("Invalid resource preparation result: " + ready.kind());
                }
                if (!budget.hasTimeLeft()) return WorkAdvance.waiting(WorkAdvance.Wait.BUDGET);
                WorkAdvance result = Objects.requireNonNull(operation.advance(current, budget), "operation result");
                if (result.kind() == WorkAdvance.Kind.SLICE_COMPLETE) {
                    releasing = true;
                } else if (result.kind() != WorkAdvance.Kind.ADVANCED) {
                    if (result.kind() == WorkAdvance.Kind.PLAN_COMPLETE) {
                        throw new IllegalStateException("Only the plan can complete the slice sequence");
                    }
                    return result;
                }
            }
            return WorkAdvance.waiting(WorkAdvance.Wait.BUDGET);
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            return WorkAdvance.failed(failure);
        } finally {
            advancing = false;
        }
    }
}
