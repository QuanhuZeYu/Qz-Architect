package club.heiqi.qz_architect.blueprint.execution;

import java.util.Objects;

/**
 * 通用前提／资源探测结果（资源准备阶段的运行事实，不是业务生命周期）：
 * READY 携带可用资源租约，WAITING 携带等待原因，FAILED 携带失败原因。
 * 资源等待与背压等待用 {@link WorkAdvance.Wait} 分别诊断，不合并成一个模糊的「忙」。
 */
public final class ProbeResult implements AutoCloseable {

    private final WorkAdvance.Wait waiting;
    private final Throwable failure;
    private final AutoCloseable lease;
    private boolean leaseClosed;

    private ProbeResult(WorkAdvance.Wait waiting, Throwable failure, AutoCloseable lease) {
        this.waiting = waiting;
        this.failure = failure;
        this.lease = lease;
    }

    /** 探测通过并取得可用资源租约；lease 可为 null（本步无需持有资源）。 */
    public static ProbeResult ready(AutoCloseable lease) {
        return new ProbeResult(WorkAdvance.Wait.NONE, null, lease);
    }

    /** 前提暂不可用；reason 不能是 NONE（资源等待与背压等待分开诊断）。 */
    public static ProbeResult waiting(WorkAdvance.Wait reason) {
        Objects.requireNonNull(reason, "reason");
        if (reason == WorkAdvance.Wait.NONE) throw new IllegalArgumentException("Missing wait reason");
        return new ProbeResult(reason, null, null);
    }

    public static ProbeResult failed(Throwable failure) {
        return new ProbeResult(WorkAdvance.Wait.NONE, Objects.requireNonNull(failure, "failure"), null);
    }

    public boolean ready() { return failure == null && waiting == WorkAdvance.Wait.NONE; }

    public WorkAdvance.Wait waiting() { return waiting; }

    public Throwable failure() {
        if (failure == null) throw new IllegalStateException("Probe did not fail");
        return failure;
    }

    /** @return READY 时取得的资源租约；其余形态抛出。 */
    public AutoCloseable lease() {
        if (!ready()) throw new IllegalStateException("Probe has no lease: " + (failure != null ? "FAILED" : waiting));
        return lease;
    }

    /** 归还本探测持有的资源租约；幂等，未持租约时为空操作。 */
    @Override public void close() throws Exception {
        if (leaseClosed || lease == null) return;
        leaseClosed = true;
        lease.close();
    }
}
