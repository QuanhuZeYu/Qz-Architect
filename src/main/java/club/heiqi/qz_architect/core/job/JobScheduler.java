package club.heiqi.qz_architect.core.job;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;

/** 宿主线程维护队列；后台只投递唤醒。一次机会只选择一个作业。 */
public final class JobScheduler {
    public interface Job { JobStep advance(long deadline); }
    private final ArrayDeque<Job> ready = new ArrayDeque<>();
    private final Set<Job> queued = new HashSet<>();
    private final Set<Job> active = new HashSet<>();
    private final ConcurrentLinkedQueue<Job> wakes = new ConcurrentLinkedQueue<>();
    public void add(Job job) { active.add(job); enqueue(job); }
    public void wake(Job job) { wakes.add(job); }
    private void enqueue(Job job) { if (active.contains(job) && queued.add(job)) ready.addLast(job); }
    public void advance(long deadline) {
        Job wake;
        while ((wake = wakes.poll()) != null) enqueue(wake);
        Job job = ready.pollFirst();
        if (job == null) return;
        queued.remove(job);
        JobStep step = job.advance(deadline);
        if (step == JobStep.DONE) active.remove(job);
        else if (step == JobStep.CONTINUE) enqueue(job);
    }
}
