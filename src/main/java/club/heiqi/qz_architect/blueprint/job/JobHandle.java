package club.heiqi.qz_architect.blueprint.job;

/**
 * 查询／控制能力面。snapshot 可从任意线程读取最近已发布的不可变快照并以 revision 识别水位；
 * requestControl 与 subscribe 在绑定 owner 上执行，只登记或排队，不阻塞等待后台结果。
 * 请求已排队不代表世界动作已中止。此面不含推进能力——驱动器不能从这里取得。
 */
public interface JobHandle {
    JobId id();
    JobSnapshot snapshot();
    ControlReceipt requestControl(JobControl control);
    EventSubscription subscribe(JobObserver observer);
}
