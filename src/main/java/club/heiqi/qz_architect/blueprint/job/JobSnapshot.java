package club.heiqi.qz_architect.blueprint.job;

import java.util.Objects;

/**
 * 作业最近一次发布的不可变观察快照；任意线程可读，经 revision 识别水位。
 * 业务阶段只是展示名：旧内部阶段与协议读数经显式映射迁移，枚举 ordinal 不作为 wire 稳定码。
 * 观察者与外部调用者都消费本值，不能借它迁移状态。
 */
public final class JobSnapshot {
    private final JobId id;
    private final long revision;
    private final long generation;
    private final JobState.Lifecycle lifecycle;
    private final JobState.TerminalIntent terminalIntent;
    private final JobState.Waiting waiting;
    private final String phase;
    private final String firstFailure;
    private final String cleanupDiagnostic;
    private final int pendingResponsibilities;
    private final boolean cancelRequested;
    private final boolean pauseRequested;
    private final boolean terminationLocked;

    private JobSnapshot(JobId id, long revision, long generation, JobState.Lifecycle lifecycle,
        JobState.TerminalIntent terminalIntent, JobState.Waiting waiting, String phase, String firstFailure,
        String cleanupDiagnostic, int pendingResponsibilities, boolean cancelRequested, boolean pauseRequested,
        boolean terminationLocked) {
        this.id = id;
        this.revision = revision;
        this.generation = generation;
        this.lifecycle = lifecycle;
        this.terminalIntent = terminalIntent;
        this.waiting = waiting;
        this.phase = phase;
        this.firstFailure = firstFailure;
        this.cleanupDiagnostic = cleanupDiagnostic;
        this.pendingResponsibilities = pendingResponsibilities;
        this.cancelRequested = cancelRequested;
        this.pauseRequested = pauseRequested;
        this.terminationLocked = terminationLocked;
    }

    /** 从唯一权威状态聚合映射公共观察值；不复制可变性，不暴露业务阶段枚举类型。 */
    public static JobSnapshot of(JobState<?> state) {
        Objects.requireNonNull(state, "state");
        return new JobSnapshot(state.id(), state.revision(), state.generation(), state.lifecycle(),
            state.terminalIntent(), state.waiting(), String.valueOf(state.phase()), state.firstFailure(),
            state.cleanupDiagnostic(), state.responsibilities().size(), state.cancelRequested(),
            state.pauseRequested(), state.terminationLocked());
    }

    public JobId id() { return id; }
    public long revision() { return revision; }
    public long generation() { return generation; }
    public JobState.Lifecycle lifecycle() { return lifecycle; }
    public boolean isTerminal() { return lifecycle.isTerminal(); }
    public JobState.TerminalIntent terminalIntent() { return terminalIntent; }
    public JobState.Waiting waiting() { return waiting; }
    /** 业务阶段展示名；wire 稳定码须经显式映射，不读 ordinal。 */
    public String phase() { return phase; }
    public String firstFailure() { return firstFailure; }
    public String cleanupDiagnostic() { return cleanupDiagnostic; }
    public int pendingResponsibilities() { return pendingResponsibilities; }
    public boolean cancelRequested() { return cancelRequested; }
    public boolean pauseRequested() { return pauseRequested; }
    public boolean terminationLocked() { return terminationLocked; }

    @Override public String toString() {
        return "JobSnapshot{" + id + " r" + revision + " " + lifecycle + "/" + phase + "}";
    }
}
