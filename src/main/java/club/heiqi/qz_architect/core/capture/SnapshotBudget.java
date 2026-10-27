package club.heiqi.qz_architect.core.capture;

import java.util.LinkedHashMap;
import java.util.Map;
import club.heiqi.qz_architect.core.job.JobScheduler;

/** 全部捕获共享的快照字节余量。先预留再读世界，未交出、排队和处理中的资料均不逃出额度。
 * 字节数是平台声明的保守占用口径，不是 JVM heap 测量；后台页引用和编码工作区另有固定/片段上限。 */
public final class SnapshotBudget {
    private final JobScheduler scheduler;
    private final Map<JobScheduler.Job, Long> waiters = new LinkedHashMap<>();
    private static final int SESSION_LIMIT = 4;
    private final java.util.Set<JobScheduler.Job> sessions = new java.util.HashSet<>();
    private final java.util.Set<JobScheduler.Job> sessionWaiters = new java.util.LinkedHashSet<>();
    private long limit, used, peak;
    public SnapshotBudget(JobScheduler scheduler, long limit) { this.scheduler = scheduler; setLimit(limit); }
    public synchronized void setLimit(long bytes) {
        if (bytes < 512) throw new IllegalArgumentException("快照额度至少512 bytes");
        limit = bytes; wakeAvailable();
    }
    /** 登记等待和检查余量在同一把锁内，释放通知不会落在二者之间丢失。 */
    public synchronized long acquire(JobScheduler.Job job, long minimum) {
        return acquire(job,minimum,Long.MAX_VALUE);
    }
    /** 前瞻批次只取自身上限，给执行中和待准备的资料共同留在共享额度内。 */
    public synchronized long acquire(JobScheduler.Job job,long minimum,long maximum) {
        if(minimum<=0||maximum<minimum)throw new IllegalArgumentException("快照预留范围非法");
        long available=Math.min(maximum,Math.max(0,limit-used));
        if(available<minimum){waiters.put(job,minimum);return 0;}
        waiters.remove(job);used+=available;peak=Math.max(peak,used);return available;
    }
    public synchronized void release(long bytes) {
        if (bytes < 0 || bytes > used) throw new IllegalStateException("快照额度释放不匹配");
        used -= bytes; wakeAvailable();
    }
    /** 快照释放后仍驻留的页引用、缓存和文件句柄由会话许可约束。
     * 首次采集前取得，直到整个后台会话关闭才释放；未取得者仅保留请求元数据。 */
    public synchronized boolean acquireSession(JobScheduler.Job job) {
        if (sessions.contains(job)) return true;
        if (sessions.size() >= SESSION_LIMIT) { sessionWaiters.add(job); return false; }
        sessionWaiters.remove(job); sessions.add(job); return true;
    }
    public synchronized void releaseSession(JobScheduler.Job job) {
        // 取消未获许可的作业也经过统一收尾，必须按持有者身份释放。
        sessionWaiters.remove(job);
        if (!sessions.remove(job)) return;
        for (JobScheduler.Job waiting : sessionWaiters) scheduler.wake(waiting);
    }
    public synchronized int sessions() { return sessions.size(); }
    public int sessionLimit() { return SESSION_LIMIT; }
    public synchronized int sessionWaiting() { return sessionWaiters.size(); }
    public synchronized void forget(JobScheduler.Job job) { waiters.remove(job); sessionWaiters.remove(job); }
    private void wakeAvailable() {
        long available = Math.max(0, limit - used);
        java.util.Iterator<Map.Entry<JobScheduler.Job, Long>> it = waiters.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<JobScheduler.Job, Long> entry = it.next();
            // 动态降低额度后仍安排一次推进，让作业重新判断单格是否超过新额度。
            if (available >= Math.min(entry.getValue(), limit)) { scheduler.wake(entry.getKey()); it.remove(); }
        }
    }
    public synchronized long limit() { return limit; }
    public synchronized long used() { return used; }
    public synchronized long peak() { return peak; }
    public synchronized int waiting() { return waiters.size(); }
}
