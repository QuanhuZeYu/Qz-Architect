package club.heiqi.qz_architect.network;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import club.heiqi.qz_architect.QzArchitect;

/**
 * 网络任务的 tick 所有权：双端各持有一份，只有所属端的 tick 调用 drain。
 * 可靠任务不合并；可丢读数按业务身份只保留最新一份。关闭或换代立即释放队列和延迟任务，
 * 不启动常驻线程，也不允许调度失败后在 Netty / 定时器线程直接执行业务。
 */
final class ArchitectNetworkScheduler {

    private static final int MAX_TASKS = 4096;
    private static final int MAX_CALLBACK_TASKS = 512;
    private static final long MAX_QUEUED_BYTES = 64L * 1024L * 1024L;
    private static final int MAX_DELAYED = 512;
    private static final int MAX_READINGS = 256;
    private static final int TASKS_PER_TICK = 1024;

    private final ArrayDeque<Task> reliable = new ArrayDeque<Task>();
    private final PriorityQueue<Delayed> delayed = new PriorityQueue<Delayed>();
    private final Map<Object, Runnable> readings = new LinkedHashMap<Object, Runnable>();
    private long generation;
    private long queuedBytes;
    private long order;
    private boolean active;
    private Thread owner;

    synchronized long reset(boolean open) {
        generation++;
        active = open;
        reliable.clear();
        delayed.clear();
        readings.clear();
        queuedBytes = 0L;
        return generation;
    }

    synchronized long generation() { return generation; }

    synchronized boolean isCurrent(long epoch) { return active && epoch == generation; }

    synchronized boolean offer(long epoch, int bytes, Runnable action) {
        if (!isCurrent(epoch)) return false;
        if (bytes < 0 || reliable.size() >= MAX_TASKS || bytes > MAX_QUEUED_BYTES - queuedBytes) return false;
        reliable.addLast(new Task(bytes, action));
        queuedBytes += bytes;
        return true;
    }

    synchronized void reading(long epoch, Object key, Runnable action) {
        if (!isCurrent(epoch)) return;
        if (!readings.containsKey(key) && readings.size() >= MAX_READINGS) return;
        readings.put(key, action);
    }

    void schedule(long delayMillis, Runnable action) { schedule(generation(), delayMillis, action); }

    synchronized void schedule(long epoch, long delayMillis, Runnable action) {
        if (!isCurrent(epoch)) throw new RejectedExecutionException("Architect connection is closed");
        if (delayMillis < 0L) {
            throw new IllegalArgumentException("Architect network delay is outside its supported range");
        }
        if (delayed.size() >= MAX_DELAYED) throw new RejectedExecutionException("Architect delay queue is full");
        long boundedDelay = Math.min(delayMillis, Long.MAX_VALUE / 2L / 1_000_000L);
        delayed.add(new Delayed(System.nanoTime() + boundedDelay * 1_000_000L, order++, action));
    }

    Executor executor() { return executor(generation()); }

    Executor executor(final long epoch) { return action -> dispatch(epoch, action); }

    synchronized void postCallback(long epoch, Runnable action) {
        if (!isCurrent(epoch)) return;
        if (reliable.size() >= MAX_TASKS + MAX_CALLBACK_TASKS) {
            throw new RejectedExecutionException("Architect main-thread callback queue is full");
        }
        reliable.addLast(new Task(0, action));
    }

    void executeOrRun(Runnable action) {
        dispatch(generation(), action);
    }

    private void dispatch(long epoch, Runnable action) {
        final boolean inline;
        synchronized (this) {
            // 锁内只判归属和排队。回调可能进入 CLIENT / SERVER，绝不能持 scheduler monitor 调用。
            if (!isCurrent(epoch)) return;
            inline = Thread.currentThread() == owner;
            if (!inline) {
                // 有界控制余量供 worker 的进度/终态回主线程；不占用字节入站额度。
                if (reliable.size() >= MAX_TASKS + MAX_CALLBACK_TASKS) {
                    throw new RejectedExecutionException("Architect main-thread callback queue is full");
                }
                reliable.addLast(new Task(0, action));
            }
        }
        if (inline) action.run();
    }

    void drain() {
        final long epoch;
        final int count;
        final List<Runnable> due = new ArrayList<Runnable>();
        final List<Runnable> latest;
        synchronized (this) {
            owner = Thread.currentThread();
            if (!active) return;
            epoch = generation;
            count = Math.min(TASKS_PER_TICK, reliable.size());
            long now = System.nanoTime();
            while (!delayed.isEmpty() && delayed.peek().dueNanos - now <= 0L) {
                due.add(delayed.remove().action);
            }
            latest = new ArrayList<Runnable>(readings.values());
            readings.clear();
        }
        for (int index = 0; index < count && isCurrent(epoch); index++) {
            final Task task;
            synchronized (this) {
                if (!isCurrent(epoch)) break;
                task = reliable.pollFirst();
                if (task == null) break;
                queuedBytes -= task.bytes;
            }
            run(task.action);
        }
        for (Runnable action : due) {
            if (!isCurrent(epoch)) break;
            run(action);
        }
        for (Runnable action : latest) {
            if (!isCurrent(epoch)) break;
            run(action);
        }
    }

    synchronized String snapshot() {
        return "tasks=" + reliable.size() + ",taskBytes=" + queuedBytes + ",delayed=" + delayed.size()
            + ",pendingReadings=" + readings.size();
    }

    private static void run(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Architect 主线程网络任务失败", failure);
        }
    }

    private static final class Task {
        private final int bytes;
        private final Runnable action;
        private Task(int bytes, Runnable action) { this.bytes = bytes; this.action = action; }
    }

    private static final class Delayed implements Comparable<Delayed> {
        private final long dueNanos;
        private final long order;
        private final Runnable action;
        private Delayed(long dueNanos, long order, Runnable action) {
            this.dueNanos = dueNanos;
            this.order = order;
            this.action = action;
        }
        @Override
        public int compareTo(Delayed other) {
            int byTime = Long.compare(dueNanos, other.dueNanos);
            return byTime != 0 ? byTime : Long.compare(order, other.order);
        }
    }
}
