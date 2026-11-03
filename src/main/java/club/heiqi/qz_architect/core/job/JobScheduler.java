package club.heiqi.qz_architect.core.job;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/** 宿主维护公平就绪队列，在同一截止时间内连续推进；后台通过合并唤醒通知交回执行权。 */
public final class JobScheduler {

    /** advance 由宿主执行；截止时间为协作软预算，单次世界或第三方调用执行至返回。 */
    public interface Job {

        JobStep advance(long deadline);
    }

    private final ArrayDeque<Job> ready = new ArrayDeque<>();
    private final Set<Job> queued = new HashSet<>();
    private final Set<Job> active = new HashSet<>();
    private final ConcurrentLinkedQueue<Job> wakes = new ConcurrentLinkedQueue<>();
    private final Set<Job> signalled = ConcurrentHashMap.newKeySet();
    private long steps, busyNanos, maxAdvanceNanos, maxStepNanos;

    public void add(Job job) {
        active.add(job);
        enqueue(job);
    }

    public void wake(Job job) {
        if (signalled.add(job)) wakes.add(job);
    }

    private void enqueue(Job job) {
        if (active.contains(job) && queued.add(job)) ready.addLast(job);
    }

    public void advance(long deadline) {
        long start = System.nanoTime();
        try {
            advanceReady(deadline);
        } finally {
            long elapsed = System.nanoTime() - start;
            busyNanos += elapsed;
            maxAdvanceNanos = Math.max(maxAdvanceNanos, elapsed);
        }
    }

    public String describe() {
        return "推进次数=" + steps + "，调度累计ns=" + busyNanos + "，最长调度ns=" + maxAdvanceNanos + "，最长单步ns=" + maxStepNanos;
    }

    private void advanceReady(long deadline) {
        while (System.nanoTime() < deadline) {
            // 每轮最多接收一个通知，给已就绪工作保留推进机会。
            Job wake = wakes.poll();
            if (wake != null) {
                signalled.remove(wake);
                enqueue(wake);
            }
            Job job = ready.pollFirst();
            if (job == null) {
                if (wake != null) continue;
                return;
            }
            queued.remove(job);
            long start = System.nanoTime();
            JobStep step;
            try {
                // 就绪作业共享当前剩余时间；单作业仍连续消费完整预算，多个作业不会被首项独占。
                long now = System.nanoTime();
                long slice = now + Math.max(1, (deadline - now) / (ready.size() + 1L));
                step = job.advance(Math.min(deadline, slice));
            } finally {
                steps++;
                maxStepNanos = Math.max(maxStepNanos, System.nanoTime() - start);
            }
            if (step == JobStep.DONE) active.remove(job);
            else if (step == JobStep.CONTINUE) enqueue(job);
        }
    }
}
