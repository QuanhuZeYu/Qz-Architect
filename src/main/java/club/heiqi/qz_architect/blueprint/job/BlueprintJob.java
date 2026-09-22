package club.heiqi.qz_architect.blueprint.job;

import club.heiqi.qz_architect.blueprint.execution.ExecutionBudget;
import club.heiqi.qz_architect.blueprint.execution.WorkAdvance;

/**
 * 业务作业接入可信装配的契约：作业拥有业务状态与唯一生命周期，只经此面被推进和观察。
 * 装配只推进、受理控制与发布快照；不替作业判成功、不替作业收费结算或发布终态。
 * 作业接纳的来源租约归作业自己收敛释放。
 */
public interface BlueprintJob {
    /** 唯一权威状态聚合的写端；迁移只发生在绑定 owner 上。 */
    JobLifecycle<?> lifecycle();

    /** 消费调度预算推进一次；返回推进事实，不新建与业务生命周期竞争的控制面。 */
    WorkAdvance advance(ExecutionBudget budget);
}
