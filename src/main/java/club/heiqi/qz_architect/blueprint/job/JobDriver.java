package club.heiqi.qz_architect.blueprint.job;

import club.heiqi.qz_architect.blueprint.execution.ExecutionBudget;
import club.heiqi.qz_architect.blueprint.execution.WorkAdvance;

/**
 * 内部推进能力面：只供可信调度装配使用，不从 {@link JobHandle} 暴露。
 * 驱动器只推进受约束的作业操作并如实报告推进事实；不能替业务作业判成功或发布终态。
 * 外部线程不能直接 advance；调度装配在绑定 owner 上驱动。
 */
public interface JobDriver {
    WorkAdvance advance(ExecutionBudget budget);
}
