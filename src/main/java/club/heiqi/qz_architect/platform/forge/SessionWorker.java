package club.heiqi.qz_architect.platform.forge;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 会话内任务由单一后台工作者执行；普通任务有界，关闭尾任务独占预留位置，队满时报告拒绝。 */
final class SessionWorker extends ThreadPoolExecutor {

    private final Semaphore slots;
    private final String purpose;
    private final Runnable drained;

    SessionWorker(String name, String purpose, int pending, Runnable drained) {
        super(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(pending + 1), runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(false);
            return thread;
        }, new AbortPolicy());
        this.purpose = purpose;
        this.slots = new Semaphore(pending);
        this.drained = drained;
    }

    @Override
    public synchronized void execute(Runnable action) {
        if (isShutdown() || !slots.tryAcquire()) throw new RejectedExecutionException(busyMessage());
        try {
            super.execute(() -> {
                try {
                    action.run();
                } finally {
                    slots.release();
                }
            });
        } catch (RuntimeException | Error failure) {
            slots.release();
            throw failure;
        }
    }

    /** 一个逻辑任务只占一个位置，续片排到队尾；关闭或异常由同一工作者释放用途。 */
    synchronized void executeSlices(java.util.function.BooleanSupplier step, Runnable cleanup) {
        if (isShutdown() || !slots.tryAcquire()) throw new RejectedExecutionException(busyMessage());
        class Task implements Runnable {

            @Override
            public void run() {
                boolean continued = false;
                try {
                    if (!step.getAsBoolean()) continued = continueSlice(this);
                } finally {
                    if (!continued) try {
                        cleanup.run();
                    } finally {
                        slots.release();
                    }
                }
            }
        }
        try {
            super.execute(new Task());
        } catch (RuntimeException | Error error) {
            slots.release();
            throw error;
        }
    }

    private synchronized boolean continueSlice(Runnable task) {
        if (isShutdown()) return false;
        super.execute(task);
        return true;
    }

    String busyMessage() {
        return purpose + "任务队列已满或已关闭，请稍后重试";
    }

    /** 关闭与普通任务接纳互斥；预留尾任务由本工作者在在途任务结束后释放缓存等资源。 */
    synchronized void finish(Runnable cleanup) {
        if (isShutdown()) return;
        super.execute(() -> {
            try {
                cleanup.run();
            } finally {
                drained.run();
            }
        });
        super.shutdown();
    }

    @Override
    public void shutdown() {
        finish(() -> {});
    }
}
