package club.heiqi.qz_architect.blueprint.job;

/**
 * 作业事件观察者：只消费已发布快照，不迁移状态、不重入推进。
 * 回调异常不属于作业账本——分发隔离后继续服务其他观察者，不改变提交结果与账本状态。
 */
public interface JobObserver {
    void onState(JobSnapshot snapshot);
}
