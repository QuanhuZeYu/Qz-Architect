package club.heiqi.qz_architect.blueprint.execution;

/** 调度器分配的协作预算；执行器和操作共用实例，不自行重置截止时间。 */
public interface ExecutionBudget {
    boolean hasTimeLeft();
}
