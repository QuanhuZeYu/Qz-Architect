package club.heiqi.qz_architect.platform.forge;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 会话用途按声明并行度执行；接纳数量有界，全部已接纳任务退出后才清理用途。 */
final class SessionWorker extends ThreadPoolExecutor {

    private final Semaphore slots;
    private final String purpose;
    private final Runnable drained;
    private Runnable cleanup = () -> {};

    SessionWorker(String name, String purpose, int pending, Runnable drained) {
        this(name, purpose, pending, 1, drained);
    }

    SessionWorker(String name, String purpose, int pending, int parallelism, Runnable drained) {
        super(parallelism, parallelism, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(pending + 1), runnable -> {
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

    /** 关闭与接纳互斥；终止屏障确保多个工作者全部退出后再释放共享用途。 */
    synchronized void finish(Runnable cleanup) {
        if (isShutdown()) return;
        this.cleanup = cleanup;
        super.shutdown();
    }

    @Override
    protected void terminated() {
        // 空线程池可能在宿主调用shutdown时立即终止；文件清理始终留在后台执行。
        java.util.concurrent.ForkJoinPool.commonPool().execute(() -> {
            try { cleanup.run(); }
            finally { drained.run(); }
        });
        super.terminated();
    }

    @Override
    public void shutdown() {
        finish(() -> {});
    }
}
