package club.heiqi.qz_architect.blueprint.job;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import club.heiqi.qz_architect.blueprint.job.JobState.Lifecycle;
import club.heiqi.qz_architect.blueprint.job.JobState.TerminalIntent;
import club.heiqi.qz_architect.blueprint.job.JobState.Waiting;

/**
 * 聚合状态的 owner 写端。迁移检查复用原生命周期责任，但业务阶段与未决责任共同发布。
 * 失败、取消、成功均先 DRAINING；清理失败保留责任和诊断，不能 finally 抹除后发布终态。
 */
public final class JobLifecycle<P extends Enum<P>> {
    private final Thread owner;
    private volatile JobState<P> state;

    public JobLifecycle(P initialPhase) {
        this(JobId.create(), initialPhase, Thread.currentThread());
    }
    public JobLifecycle(JobId id, P initialPhase, Thread owner) {
        this.owner = Objects.requireNonNull(owner, "owner");
        state = new JobState<P>(Objects.requireNonNull(id, "id"), 0L, 0L, Lifecycle.CREATED,
            Objects.requireNonNull(initialPhase, "initialPhase"), null, Waiting.NONE, null, null,
            Collections.<String>emptySet(), false, false, false, false);
    }

    public JobState<P> state() { return state; }
    public boolean isTerminal() { return state.isTerminal(); }
    public boolean isPaused() { return state.lifecycle() == Lifecycle.PAUSED; }

    public void start() {
        requireOwner();
        if (state.lifecycle() != Lifecycle.CREATED) throw new IllegalStateException("Job cannot start: " + state.lifecycle());
        publish(Lifecycle.RUNNING, state.phase(), state.terminalIntent(), Waiting.NONE, state.firstFailure(),
            state.cleanupDiagnostic(), state.responsibilities(), state.cancelRequested(), false, false,
            state.terminationLocked(), state.generation());
    }

    public void phase(P phase) {
        requireActive();
        Objects.requireNonNull(phase, "phase");
        if (state.lifecycle() == Lifecycle.PAUSED) throw new IllegalStateException("Paused job cannot advance its phase");
        publish(state.lifecycle(), phase, state.terminalIntent(), Waiting.NONE, state.firstFailure(),
            state.cleanupDiagnostic(), state.responsibilities(), state.cancelRequested(), state.pauseRequested(),
            state.resumeRequested(), state.terminationLocked(), state.generation());
    }

    public void waiting(Waiting waiting) {
        requireActive();
        publish(state.lifecycle(), state.phase(), state.terminalIntent(), Objects.requireNonNull(waiting, "waiting"),
            state.firstFailure(), state.cleanupDiagnostic(), state.responsibilities(), state.cancelRequested(),
            state.pauseRequested(), state.resumeRequested(), state.terminationLocked(), state.generation());
    }

    public ControlReceipt requestControl(JobControl control) {
        requireOwner();
        Objects.requireNonNull(control, "control");
        if (state.isTerminal()) return ControlReceipt.TERMINAL;
        boolean cancel = state.cancelRequested();
        boolean pause = state.pauseRequested();
        boolean resume = state.resumeRequested();
        switch (control) {
            case CANCEL:
                if (state.terminationLocked()) return ControlReceipt.NOT_ALLOWED;
                if (cancel) return state.lifecycle() == Lifecycle.DRAINING ? ControlReceipt.ALREADY_SATISFIED : ControlReceipt.QUEUED;
                cancel = true;
                break;
            case PAUSE:
                if (state.lifecycle() == Lifecycle.PAUSED) return ControlReceipt.ALREADY_SATISFIED;
                if (state.lifecycle() != Lifecycle.RUNNING || cancel) return ControlReceipt.NOT_ALLOWED;
                pause = true;
                resume = false;
                break;
            case RESUME:
                if (state.lifecycle() == Lifecycle.RUNNING && !pause) return ControlReceipt.ALREADY_SATISFIED;
                if ((state.lifecycle() != Lifecycle.PAUSED && !pause) || cancel) return ControlReceipt.NOT_ALLOWED;
                resume = state.lifecycle() == Lifecycle.PAUSED;
                pause = false;
                break;
            default: throw new AssertionError(control);
        }
        publish(state.lifecycle(), state.phase(), state.terminalIntent(), state.waiting(), state.firstFailure(),
            state.cleanupDiagnostic(), state.responsibilities(), cancel, pause, resume,
            state.terminationLocked(), state.generation());
        return ControlReceipt.QUEUED;
    }

    /** 在可保留有界状态的位置受理暂停；恢复后由执行器重新请求资源并复检。 */
    public void acceptControls(boolean pauseSafe) {
        requireOwner();
        if (state.isTerminal()) return;
        if (state.cancelRequested() && (state.lifecycle() != Lifecycle.DRAINING
            || state.terminalIntent() == TerminalIntent.SUCCEEDED)) {
            beginDrain(TerminalIntent.CANCELLED, null);
        } else if (state.lifecycle() == Lifecycle.RUNNING && state.pauseRequested() && pauseSafe) {
            publish(Lifecycle.PAUSED, state.phase(), null, state.waiting(), state.firstFailure(), state.cleanupDiagnostic(),
                state.responsibilities(), false, false, false, state.terminationLocked(), state.generation());
        } else if (state.lifecycle() == Lifecycle.PAUSED && state.resumeRequested()) {
            publish(Lifecycle.RUNNING, state.phase(), null, Waiting.NONE, state.firstFailure(), state.cleanupDiagnostic(),
                state.responsibilities(), false, false, false, state.terminationLocked(), state.generation());
        }
    }

    /** 进入不可逆发布前锁定取消；未发布的临时物仍须由已有责任持有。 */
    public void lockTermination() {
        requireActive();
        if (state.cancelRequested()) throw new IllegalStateException("Cancellation must be settled before publication");
        publish(state.lifecycle(), state.phase(), state.terminalIntent(), state.waiting(), state.firstFailure(),
            state.cleanupDiagnostic(), state.responsibilities(), false, false, false, true, state.generation());
    }

    public void retainResponsibility(String identity) {
        requireActive();
        if (identity == null || identity.isEmpty()) throw new IllegalArgumentException("Missing responsibility identity");
        Set<String> pending = new LinkedHashSet<String>(state.responsibilities());
        if (!pending.add(identity)) throw new IllegalStateException("Responsibility already retained: " + identity);
        replaceResponsibilities(pending);
    }

    /** 成功清理或可靠持久交接之后调用；重复释放幂等，不会释放别人的责任。 */
    public void releaseResponsibility(String identity) {
        requireOwner();
        Set<String> pending = new LinkedHashSet<String>(state.responsibilities());
        if (pending.remove(identity)) replaceResponsibilities(pending);
    }

    public void beginDrain(TerminalIntent intent, String diagnostic) {
        requireActive();
        Objects.requireNonNull(intent, "intent");
        String failure = state.firstFailure();
        if (intent == TerminalIntent.FAILED && failure == null) {
            if (diagnostic == null || diagnostic.isEmpty()) throw new IllegalArgumentException("Failure needs a diagnostic");
            failure = diagnostic;
        }
        TerminalIntent chosen = failure != null ? TerminalIntent.FAILED
            : state.terminalIntent() == TerminalIntent.CANCELLED || intent == TerminalIntent.CANCELLED
                ? TerminalIntent.CANCELLED : intent;
        long generation = state.lifecycle() == Lifecycle.DRAINING ? state.generation() : Math.addExact(state.generation(), 1L);
        publish(Lifecycle.DRAINING, state.phase(), chosen, Waiting.NONE, failure, state.cleanupDiagnostic(),
            state.responsibilities(), state.cancelRequested() || intent == TerminalIntent.CANCELLED, false, false,
            state.terminationLocked(), generation);
    }

    public void cleanupFailed(String diagnostic) {
        requireActive();
        if (state.lifecycle() != Lifecycle.DRAINING) throw new IllegalStateException("Cleanup failure outside DRAINING");
        publish(state.lifecycle(), state.phase(), state.terminalIntent(), state.waiting(), state.firstFailure(),
            Objects.requireNonNull(diagnostic, "diagnostic"), state.responsibilities(), state.cancelRequested(), false,
            false, state.terminationLocked(), state.generation());
    }

    public void completeDrain() {
        requireActive();
        if (state.lifecycle() != Lifecycle.DRAINING || !state.responsibilities().isEmpty()) {
            throw new IllegalStateException("Cannot terminate with unsettled responsibility: " + state.responsibilities());
        }
        Lifecycle terminal;
        switch (state.terminalIntent()) {
            case SUCCEEDED: terminal = Lifecycle.SUCCEEDED; break;
            case FAILED: terminal = Lifecycle.FAILED; break;
            case CANCELLED: terminal = Lifecycle.CANCELLED; break;
            default: throw new AssertionError(state.terminalIntent());
        }
        publish(terminal, state.phase(), state.terminalIntent(), Waiting.NONE, state.firstFailure(), state.cleanupDiagnostic(),
            state.responsibilities(), state.cancelRequested(), false, false, true, state.generation());
    }

    /** 语义规则或来源变更使尚未提交的准备结果失效；已收费责任仍由原作业收敛。 */
    public void invalidatePreparation() {
        requireActive();
        publish(state.lifecycle(), state.phase(), state.terminalIntent(), state.waiting(), state.firstFailure(),
            state.cleanupDiagnostic(), state.responsibilities(), state.cancelRequested(), state.pauseRequested(),
            state.resumeRequested(), state.terminationLocked(), Math.addExact(state.generation(), 1L));
    }

    private void replaceResponsibilities(Set<String> pending) {
        publish(state.lifecycle(), state.phase(), state.terminalIntent(), state.waiting(), state.firstFailure(),
            state.cleanupDiagnostic(), pending, state.cancelRequested(), state.pauseRequested(), state.resumeRequested(),
            state.terminationLocked(), state.generation());
    }
    private void publish(Lifecycle lifecycle, P phase, TerminalIntent intent, Waiting waiting, String failure,
        String cleanup, Set<String> pending, boolean cancel, boolean pause, boolean resume, boolean locked, long generation) {
        state = new JobState<P>(state.id(), Math.addExact(state.revision(), 1L), generation, lifecycle, phase, intent,
            waiting, failure, cleanup, pending, cancel, pause, resume, locked);
    }
    private void requireOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Job mutation must run on its bound owner");
    }
    private void requireActive() {
        requireOwner();
        if (state.isTerminal()) throw new IllegalStateException("Job is already terminal: " + state.lifecycle());
    }
}
