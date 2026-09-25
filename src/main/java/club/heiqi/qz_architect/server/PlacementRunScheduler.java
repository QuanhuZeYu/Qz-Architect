package club.heiqi.qz_architect.server;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.placement.WorkUnit;

/**
 * 只在 owner 线程运行的 PlacementRun 公平调度器。
 *
 * <p>调度器只负责准入和轮转；世界访问、材料结算和生命周期收口仍由 Run 的 step 完成。</p>
 */
public final class PlacementRunScheduler {
    public interface Run {
        WorkUnit peekNextWorkUnit();
        boolean paused();
        boolean waitingForResource();
        boolean terminal();
        StepResult step(long nowNanos, long remainingNanos);
        String id();
    }

    public static final class StepResult {
        private final long elapsedNanos;
        private final boolean completed;
        private StepResult(long elapsedNanos, boolean completed) {
            if (elapsedNanos < 0L) throw new IllegalArgumentException("Negative elapsed time");
            this.elapsedNanos = elapsedNanos;
            this.completed = completed;
        }
        public static StepResult completed(long elapsedNanos) { return new StepResult(elapsedNanos, true); }
        public static StepResult yielded(long elapsedNanos) { return new StepResult(elapsedNanos, false); }
        public long elapsedNanos() { return elapsedNanos; }
        public boolean completed() { return completed; }
    }

    private final Deque<Run> queue = new ArrayDeque<Run>();
    private final List<String> invocations = new ArrayList<String>();
    private boolean lastTickOverBudget;

    public PlacementRunScheduler(Collection<? extends Run> runs) {
        Objects.requireNonNull(runs, "runs");
        for (Run run : runs) {
            if (run != null) queue.addLast(run);
        }
    }

    /** 每 tick 最多启动一个完整 WorkUnit，避免单个 Run 占满公平轮转。 */
    public void tick(long nowNanos, long runBudgetNanos) {
        if (nowNanos < 0L || runBudgetNanos < 0L) throw new IllegalArgumentException("Negative scheduler time");
        lastTickOverBudget = false;
        int candidates = queue.size();
        while (candidates-- > 0 && !queue.isEmpty()) {
            Run run = queue.removeFirst();
            queue.addLast(run);
            if (run.terminal() || run.paused() || run.waitingForResource()) continue;
            WorkUnit unit = run.peekNextWorkUnit();
            if (unit == null || !unit.canStart(runBudgetNanos)) continue;
            StepResult result = run.step(nowNanos, runBudgetNanos);
            invocations.add(run.id());
            if (result.elapsedNanos() > runBudgetNanos) lastTickOverBudget = true;
            return;
        }
    }

    public boolean lastTickOverBudget() { return lastTickOverBudget; }
    public List<String> invocations() { return Collections.unmodifiableList(new ArrayList<String>(invocations)); }
}
