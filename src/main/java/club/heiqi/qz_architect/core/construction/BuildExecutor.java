package club.heiqi.qz_architect.core.construction;

import java.io.IOException;

/** 单项执行与材料结算；宿主局部异常只结束该项，流水继续消费后续来源。 */
final class BuildExecutor {

    interface Listener {
        void blocked(ConstructionData.Status status, BuildJob.Work item, String reason);
        void problem(BuildJob.Work item, Throwable error);
    }

    private final ConstructionCapability.Source source;
    private final BuildJob.Materials materials;
    private final ConstructionExecution execution;
    private final RoundProgress progress;
    private final ConstructionMeasurement measurement;
    private final Listener listener;
    long placedActions, satisfiedOnCheck, usedMaterials, returnedMaterials, uncertainMaterials;

    BuildExecutor(ConstructionCapability.Source source, BuildJob.Materials materials, ConstructionExecution execution,
        RoundProgress progress, ConstructionMeasurement measurement, Listener listener) {
        this.source = source;
        this.materials = materials;
        this.execution = execution;
        this.progress = progress;
        this.measurement = measurement;
        this.listener = listener;
    }

    boolean advance(BuildJob.Work item, long deadline) {
        if (execution.done(item)) { progress.complete(item.ordinal); return true; }
        if (item.capability == null) {
            listener.blocked(ConstructionData.Status.UNSUPPORTED, item, "尚无内容安装解释");
            return true;
        }
        ConstructionData.Actual current;
        try {
            if (!source.prepare(item.target, deadline)) return false;
            current = source.read(item.target);
        } catch (ConstructionFailure failure) {
            throw failure;
        } catch (IOException | RuntimeException error) {
            listener.problem(item, new IOException("施工现场读取失败，继续后续项目", error));
            return true;
        }
        ConstructionCapability.Plan plan;
        try { plan = execution.plan(item, current); }
        catch (ConstructionFailure failure) { throw failure; }
        catch (RuntimeException error) {
            listener.problem(item, new IOException("内容安装规划失败，继续后续项目", error));
            return true;
        }
        if (plan.result.status == ConstructionData.Status.SATISFIED) {
            // 事前满足或目标无需动作只推进本轮；静态记录只由执行回执写入。
            progress.complete(item.ordinal);
            satisfiedOnCheck = Math.incrementExact(satisfiedOnCheck);
            return true;
        }
        if (plan.action == null) {
            listener.blocked(plan.result.status, item, plan.result.reason);
            return true;
        }
        if (!materials.available(plan.action)) {
            listener.blocked(ConstructionData.Status.NEEDED, item, "材料不足");
            return true;
        }
        long debit = quantity(plan.action.materials), started = measurement.stamp();
        boolean complete = false;
        try {
            materials.debit(plan.action);
            uncertainMaterials = Math.addExact(uncertainMaterials, debit);
            ConstructionCapability.Outcome outcome;
            try { outcome = source.execute(plan.action); }
            catch (ConstructionFailure failure) { throw failure; }
            catch (IOException | RuntimeException error) {
                if (item.completion != null) item.completion.uncertain();
                listener.problem(item, new IOException("安装动作异常，保留预扣并继续后续项目", error));
                return true;
            }
            if (item.completion != null && (outcome.disposition == ConstructionCapability.Disposition.UNKNOWN
                || outcome.disposition == ConstructionCapability.Disposition.APPLIED && !outcome.completed))
                item.completion.uncertain();
            if (outcome.disposition == ConstructionCapability.Disposition.UNKNOWN) {
                listener.problem(item, new IOException("安装动作回执不完整，保留预扣并继续后续项目：" + outcome.reason));
                return true;
            }
            materials.settle(plan.action, outcome);
            account(plan.action, outcome);
            complete = outcome.completed;
            if (complete) {
                execution.executed(item);
                progress.complete(item.ordinal);
                placedActions = Math.incrementExact(placedActions);
            } else listener.blocked(ConstructionData.Status.CONFLICT, item, outcome.reason);
            if (outcome.problem != null) listener.problem(item, outcome.problem);
        } finally {
            measurement.operation(started, plan.action.operation == ConstructionCapability.Operation.ENTITY ? 2 : 0,
                complete, plan.action.placements.size(), item.target);
        }
        return true;
    }

    private static long quantity(Iterable<ConstructionData.Material> items) {
        long total = 0;
        for (ConstructionData.Material item : items) total = Math.addExact(total, item.count);
        return total;
    }

    private void account(ConstructionCapability.Action action, ConstructionCapability.Outcome outcome) {
        long debit = quantity(action.materials), used = quantity(outcome.used);
        uncertainMaterials = Math.subtractExact(uncertainMaterials, debit);
        usedMaterials = Math.addExact(usedMaterials, used);
        returnedMaterials = Math.addExact(returnedMaterials,
            Math.addExact(Math.subtractExact(debit, used), quantity(outcome.returned)));
    }
}
