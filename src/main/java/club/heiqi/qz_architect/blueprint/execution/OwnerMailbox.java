package club.heiqi.qz_architect.blueprint.execution;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * owner 邮箱：其他线程的宿主入口与后台回执只投递消息，owner 在自己的执行域排空后本地执行。
 * 投递方永不阻塞、永不执行回调；回调重入投递是合法的（排空循环自然继续消费）。
 *
 * <p>有界性来源：消息只是受控内部线程的完成回执与宿主入口的投递，数量受既有预留槽位与
 * 在途请求约束（见 {@code StageExecutor} 的完成槽预留），不是无界生产者队列。</p>
 */
public final class OwnerMailbox {

    private final Thread owner;
    private final ArrayDeque<Runnable> messages = new ArrayDeque<Runnable>();
    private final AtomicInteger queued = new AtomicInteger();

    public OwnerMailbox() {
        this(Thread.currentThread());
    }

    public OwnerMailbox(Thread owner) {
        this.owner = Objects.requireNonNull(owner, "owner");
    }

    /** 任意线程可投递；只入队，不执行。 */
    public void post(Runnable message) {
        Objects.requireNonNull(message, "message");
        synchronized (messages) {
            messages.addLast(message);
            queued.incrementAndGet();
        }
    }

    /** 当前待排空的消息数（观测用，不是同步屏障）。 */
    public int queued() {
        return queued.get();
    }

    /**
     * 排空至多 limit 条消息并本地执行；只允许绑定 owner 调用。
     * 消息内部抛出的异常不阻断后续消息（单条消息失败不吞掉其余回执）。
     */
    public int drain(int limit) {
        requireOwner();
        if (limit < 1) throw new IllegalArgumentException("Drain limit must be positive");
        int executed = 0;
        while (executed < limit) {
            Runnable message;
            synchronized (messages) {
                message = messages.pollFirst();
            }
            if (message == null) break;
            queued.decrementAndGet();
            try {
                message.run();
            } catch (RuntimeException | LinkageError failure) {
                // 单条消息的回调失败不阻断其余回执；它不改变任何读取账本。
            }
            executed++;
        }
        return executed;
    }

    private void requireOwner() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("Mailbox must be drained on its bound owner");
        }
    }
}
