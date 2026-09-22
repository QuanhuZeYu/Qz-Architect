package club.heiqi.qz_architect.blueprint.execution;

/**
 * 异步读取的完成回调。回调只投递 owner 邮箱、在绑定 owner 执行域内被调用，不在 IO／worker 线程执行。
 * 每个请求恰好交付一次（成功、失败或取消，见 {@link ReadTicket}）；回调异常不得改变读取账本。
 */
@FunctionalInterface
public interface ReadCompletion<T> {
    void complete(ReadResult<T> result);
}
