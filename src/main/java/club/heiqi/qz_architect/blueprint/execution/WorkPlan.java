package club.heiqi.qz_architect.blueprint.execution;

/** 本次运行冻结的惰性几何计划；不得预建全域片表，片序消费只由执行器负责。 */
public interface WorkPlan {
    long sliceCount();
    WorkSlice slice(long ordinal);
}
