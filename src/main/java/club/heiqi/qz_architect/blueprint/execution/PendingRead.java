package club.heiqi.qz_architect.blueprint.execution;

/**
 * 一个在途读取请求的句柄。cancel 是请求语义：它试图赢得完成竞争，但不能中断已在途的读取，
 * 也不能直接释放仍被使用的作业资源——完成责任仍恰一次交付（成功、失败或取消）。
 */
public interface PendingRead {
    /** 请求取消；与在途完成竞争，唯一胜者交付完成。 */
    void cancel();

    /** 完成是否已交付（成功、失败或取消任一）。 */
    boolean isDone();
}
