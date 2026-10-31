package club.heiqi.qz_architect.core.job;

/** CONTINUE表示仍有可推进工作；WAIT须先登记后续唤醒；DONE结束本次调度责任。 */
public enum JobStep {
    CONTINUE,
    WAIT,
    DONE
}
