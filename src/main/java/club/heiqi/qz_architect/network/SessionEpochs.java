package club.heiqi.qz_architect.network;

/**
 * 会话代号持有者：连接换代（重连、换世界、玩家登出/登入）之后，上一会话排队进主线程的任务必须作废。
 *
 * <p>上游 {@code NetReceiveContext} 不提供会话标识，因此换代由业务仓在连接生命周期事件上显式推进；
 * 入站任务在接收时捕获当前代号，执行前比对。</p>
 *
 * <p>捕获发生在网络线程、换代发生在主线程，因此当前代号必须 volatile；换代只由主线程推进。</p>
 */
public final class SessionEpochs {
    private volatile ConnectionEpoch current = ConnectionEpoch.of(0L);

    public ConnectionEpoch current() { return current; }

    /** 新会话建立；返回新代号，使旧代号立刻失效。 */
    public ConnectionEpoch advance() {
        current = current.next();
        return current;
    }

    /** 只有本会话的代号有效：null 与非本会话代号一律不得通过。 */
    public boolean isCurrent(ConnectionEpoch epoch) { return epoch != null && current.equals(epoch); }
}
