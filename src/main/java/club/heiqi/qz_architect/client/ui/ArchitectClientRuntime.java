package club.heiqi.qz_architect.client.ui;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;

/** Minecraft 事件与页面共享的客户端域；后台只投递，状态和响应式结算均归客户端线程。 */
public final class ArchitectClientRuntime {
    private static final ArrayBlockingQueue<Runnable> PENDING = new ArrayBlockingQueue<>(256);
    private static final ArrayBlockingQueue<Runnable> COMPLETIONS = new ArrayBlockingQueue<>(64);
    private static final ThreadLocal<Boolean> ENTERED = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static volatile Thread clientThread;
    private static final ReactiveDomain DOMAIN = new ReactiveDomain(ArchitectClientRuntime::dispatch);

    private ArchitectClientRuntime() { }

    public static void initialize() {
        Thread current = Thread.currentThread();
        if (clientThread != null && clientThread != current) throw new IllegalStateException("客户端域已归属另一线程");
        clientThread = current;
    }

    public static ReactiveDomain domain() { return DOMAIN; }

    /** 后台 I/O 完成后递交独立操作；生命周期有效性由调用方的会话令牌决定。 */
    public static void post(Runnable action) {
        Objects.requireNonNull(action, "action");
        if (Thread.currentThread() == clientThread) DOMAIN.enqueue(action);
        else offer(() -> DOMAIN.enqueue(action));
    }

    /**
     * 已受理后台事务的唯一终态使用独立有界邮箱；后台可背压，客户端线程绝不等待。
     * 普通外部请求仍用 post 并受拒绝门禁，避免拥塞吞掉已落盘事务的完成通知。
     */
    public static void postCompletion(Runnable action) {
        Objects.requireNonNull(action, "action");
        if (Thread.currentThread() == clientThread) { DOMAIN.enqueue(action); return; }
        try { COMPLETIONS.put(() -> DOMAIN.enqueue(action)); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RejectedExecutionException("后台完成通知已被中断", interrupted);
        }
    }

    public static void execute(Runnable action) {
        Objects.requireNonNull(action, "action");
        if (Thread.currentThread() == clientThread) DOMAIN.execute(action);
        else offer(() -> DOMAIN.execute(action));
    }

    private static void offer(Runnable action) {
        // 先由宿主接受工作，再进入 Core 队列；拒绝不得留下 scheduled=true 的半接收操作。
        if (!PENDING.offer(action)) throw new RejectedExecutionException("建筑师客户端任务队列已满");
    }

    static boolean entered() { return ENTERED.get().booleanValue(); }

    /** 只在创建会话/信号时使用；帧内读取 ClientState 不创建容器。 */
    public static <T> T create(Supplier<T> factory) {
        if (clientThread == null) initialize();
        requireClientThread();
        Object[] result = new Object[1];
        execute(() -> result[0] = factory.get());
        @SuppressWarnings("unchecked") T value = (T) result[0];
        return value;
    }

    public static void tick() {
        requireClientThread();
        // 队列本身有界；同 tick 仅推进进入时已有的工作，避免生产者延长本帧。
        int completions = COMPLETIONS.size();
        int pending = PENDING.size();
        drain(COMPLETIONS, completions);
        drain(PENDING, pending);
    }

    private static void drain(ArrayBlockingQueue<Runnable> queue, int count) {
        for (int i = 0; i < count; i++) {
            Runnable task = queue.poll();
            if (task == null) break;
            task.run();
        }
    }

    private static void dispatch(Runnable action) {
        requireClientThread();
        boolean previous = ENTERED.get().booleanValue();
        ENTERED.set(Boolean.TRUE);
        try { action.run(); }
        finally { ENTERED.set(Boolean.valueOf(previous)); }
    }

    private static void requireClientThread() {
        if (Thread.currentThread() != clientThread) throw new IllegalStateException("必须在客户端线程访问 UI 域");
    }
}
