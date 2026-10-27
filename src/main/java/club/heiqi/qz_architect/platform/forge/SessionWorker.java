package club.heiqi.qz_architect.platform.forge;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 会话内的单一后台 owner；普通任务有界，关闭尾任务独占预留位置，不回退到宿主执行。 */
final class SessionWorker extends ThreadPoolExecutor {
    private final Semaphore slots;
    private final String purpose;
    private final Runnable drained;

    SessionWorker(String name, String purpose, int pending, Runnable drained) {
        super(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(pending + 1), runnable -> {
            Thread thread = new Thread(runnable, name); thread.setDaemon(false); return thread;
        }, new AbortPolicy());
        this.purpose = purpose; this.slots = new Semaphore(pending); this.drained = drained;
    }

    @Override public synchronized void execute(Runnable action) {
        if (isShutdown() || !slots.tryAcquire()) throw new RejectedExecutionException(busyMessage());
        try {
            super.execute(() -> { try { action.run(); } finally { slots.release(); } });
        } catch (RuntimeException | Error failure) { slots.release(); throw failure; }
    }

    String busyMessage() { return purpose + "任务队列已满或已关闭，请稍后重试"; }

    /** 与接纳普通任务互斥；预留位置保证缓存等资源仍由本 owner 在所有在途工作之后释放。 */
    synchronized void finish(Runnable cleanup) {
        if (isShutdown()) return;
        super.execute(() -> { try { cleanup.run(); } finally { drained.run(); } });
        super.shutdown();
    }

    @Override public void shutdown() { finish(() -> {}); }
}
