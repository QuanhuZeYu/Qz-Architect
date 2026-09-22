package club.heiqi.qz_architect.blueprint.job;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 唯一权威状态聚合。业务阶段是本值的字段，不再另存可独立推进的 phase。
 * owner 每次发布全新不可变值；任何线程可观察 revision，不能由观察者迁移状态。
 */
public final class JobState<P extends Enum<P>> {
    public enum Lifecycle { CREATED, RUNNING, PAUSED, DRAINING, SUCCEEDED, FAILED, CANCELLED;
        public boolean isTerminal() { return this == SUCCEEDED || this == FAILED || this == CANCELLED; }
    }
    public enum TerminalIntent { SUCCEEDED, FAILED, CANCELLED }
    public enum Waiting { NONE, RESOURCES, BACKPRESSURE, IO }

    private final JobId id;
    private final long revision;
    private final long generation;
    private final Lifecycle lifecycle;
    private final P phase;
    private final TerminalIntent intent;
    private final Waiting waiting;
    private final String firstFailure;
    private final String cleanupDiagnostic;
    private final Set<String> responsibilities;
    private final boolean cancelRequested;
    private final boolean pauseRequested;
    private final boolean resumeRequested;
    private final boolean terminationLocked;

    JobState(JobId id, long revision, long generation, Lifecycle lifecycle, P phase, TerminalIntent intent,
        Waiting waiting, String firstFailure, String cleanupDiagnostic, Set<String> responsibilities,
        boolean cancelRequested, boolean pauseRequested, boolean resumeRequested, boolean terminationLocked) {
        this.id = id;
        this.revision = revision;
        this.generation = generation;
        this.lifecycle = lifecycle;
        this.phase = phase;
        this.intent = intent;
        this.waiting = waiting;
        this.firstFailure = firstFailure;
        this.cleanupDiagnostic = cleanupDiagnostic;
        this.responsibilities = Collections.unmodifiableSet(new LinkedHashSet<String>(responsibilities));
        this.cancelRequested = cancelRequested;
        this.pauseRequested = pauseRequested;
        this.resumeRequested = resumeRequested;
        this.terminationLocked = terminationLocked;
    }

    public JobId id() { return id; }
    public long revision() { return revision; }
    public long generation() { return generation; }
    public Lifecycle lifecycle() { return lifecycle; }
    public P phase() { return phase; }
    public TerminalIntent terminalIntent() { return intent; }
    public Waiting waiting() { return waiting; }
    public String firstFailure() { return firstFailure; }
    public String cleanupDiagnostic() { return cleanupDiagnostic; }
    public Set<String> responsibilities() { return responsibilities; }
    public boolean cancelRequested() { return cancelRequested; }
    boolean pauseRequested() { return pauseRequested; }
    boolean resumeRequested() { return resumeRequested; }
    public boolean terminationLocked() { return terminationLocked; }
    public boolean isTerminal() { return lifecycle.isTerminal(); }
}
