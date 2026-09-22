package club.heiqi.qz_architect.blueprint.job;

/** 订阅句柄：取消订阅只停止事件投递，不取消任务、不释放任何作业资源或责任。 */
public interface EventSubscription {
    void cancel();
    boolean isCancelled();
}
