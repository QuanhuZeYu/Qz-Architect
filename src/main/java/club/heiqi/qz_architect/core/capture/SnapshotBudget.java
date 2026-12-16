package club.heiqi.qz_architect.core.capture;

import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.core.job.JobScheduler;

/**
 * 捕获和施工共享快照字节额度，读取前预留，覆盖采集、排队和处理阶段。
 * 字节数采用平台声明的保守占用估算；后台页引用和编码工作区分别受固定或片段上限约束。
 */
public final class SnapshotBudget {

    private final JobScheduler scheduler;
    private final long prefetchBytes;
    private final Map<JobScheduler.Job, Long> waiters = new LinkedHashMap<>();
    private static final int SESSION_LIMIT = 4;
    private final java.util.Set<JobScheduler.Job> sessions = new java.util.HashSet<>();
    private final java.util.Set<JobScheduler.Job> sessionWaiters = new java.util.LinkedHashSet<>();
    private long limit, used, peak;

    public SnapshotBudget(JobScheduler scheduler, long limit) {
        this(scheduler, limit, Long.MAX_VALUE);
    }

    /** 单次按最低需求准入，额外预读单独限量。共享上限只约束同时在途的资料，不预分配内存。 */
    public SnapshotBudget(JobScheduler scheduler, long limit, long prefetchBytes) {
        if (prefetchBytes < 0) throw new IllegalArgumentException("预读额度不能为负");
        this.scheduler = scheduler;
        this.prefetchBytes = prefetchBytes;
        setLimit(limit);
    }

    public synchronized void setLimit(long bytes) {
        if (bytes < 512) throw new IllegalArgumentException("快照额度至少512 bytes");
        limit = bytes;
        wakeAvailable();
    }

    /** 同锁检查余量并登记等待，使额度释放后的唤醒覆盖本次等待。 */
    public synchronized long acquire(JobScheduler.Job job, long minimum) {
        return acquire(job, minimum, Long.MAX_VALUE);
    }

    /** 按批次上限预留，执行中与待准备的资料共同占用共享额度。 */
    public synchronized long acquire(JobScheduler.Job job, long minimum, long maximum) {
        if (minimum <= 0 || maximum < minimum) throw new IllegalArgumentException("快照预留范围非法");
        // 只限制可选的预读量。单格需要较大工作区时仍可等待其他批次归还后一次取得。
        long target = minimum + Math.min(prefetchBytes, maximum - minimum);
        long available = Math.min(target, Math.max(0, limit - used));
        if (available < minimum) {
            waiters.put(job, minimum);
            return 0;
        }
        waiters.remove(job);
        used += available;
        peak = Math.max(peak, used);
        return available;
    }

    public synchronized void release(long bytes) {
        if (bytes < 0 || bytes > used) throw new IllegalStateException("快照额度释放不匹配");
        used -= bytes;
        wakeAvailable();
    }

    /**
     * 快照释放后仍驻留的页引用、缓存和文件句柄由会话许可约束。
     * 首次采集前取得，整个后台会话关闭后释放；等待许可的作业仅保留请求元数据。
     */
    public synchronized boolean acquireSession(JobScheduler.Job job) {
        if (sessions.contains(job)) return true;
        if (sessions.size() >= SESSION_LIMIT) {
            sessionWaiters.add(job);
            return false;
        }
        sessionWaiters.remove(job);
        sessions.add(job);
        return true;
    }

    public synchronized void releaseSession(JobScheduler.Job job) {
        // 统一收尾先移除等待，再由实际持有者归还会话许可。
        sessionWaiters.remove(job);
        if (!sessions.remove(job)) return;
        for (JobScheduler.Job waiting : sessionWaiters) scheduler.wake(waiting);
    }

    public synchronized int sessions() {
        return sessions.size();
    }

    public int sessionLimit() {
        return SESSION_LIMIT;
    }

    public synchronized int sessionWaiting() {
        return sessionWaiters.size();
    }

    public synchronized void forget(JobScheduler.Job job) {
        waiters.remove(job);
        sessionWaiters.remove(job);
    }

    private void wakeAvailable() {
        long available = Math.max(0, limit - used);
        java.util.Iterator<Map.Entry<JobScheduler.Job, Long>> it = waiters.entrySet()
            .iterator();
        while (it.hasNext()) {
            Map.Entry<JobScheduler.Job, Long> entry = it.next();
            // 动态降低额度后仍安排一次推进，让作业重新判断单格是否超过新额度。
            if (available >= Math.min(entry.getValue(), limit)) {
                scheduler.wake(entry.getKey());
                it.remove();
            }
        }
    }

    public synchronized long limit() {
        return limit;
    }

    public synchronized long used() {
        return used;
    }

    public synchronized long peak() {
        return peak;
    }

    public synchronized int waiting() {
        return waiters.size();
    }
}
