package club.heiqi.qz_architect.blueprint.execution;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 读取请求的标准登记：成功、失败与取消的完成候选都投递 owner 邮箱，由 owner settle——
 * <b>恰一次</b>交付（胜者把 {@link ReadResult} 交给回调），IO／worker 线程绝不直接执行回调。
 *
 * <p>竞争败者的值不泄漏：未赢得交付的成功值若实现 {@link AutoCloseable}（携带资源租约），
 * 由本登记在竞争失败时立即归还；这是「迟到结果仍须关闭自己持有的字节缓冲／文件租约」（§6.6）
 * 的落地。取消是请求语义：它试图赢得竞争，但不能中断已在途的读取。</p>
 */
public final class ReadTicket<T> implements PendingRead {

    private final OwnerMailbox mailbox;
    private final ReadCompletion<T> completion;
    private final AtomicBoolean settled = new AtomicBoolean();

    public ReadTicket(OwnerMailbox mailbox, ReadCompletion<T> completion) {
        this.mailbox = Objects.requireNonNull(mailbox, "mailbox");
        this.completion = Objects.requireNonNull(completion, "completion");
    }

    /** 提交成功候选；由 owner 邮箱交付，回调消费值及其租约。 */
    public void succeed(T value) {
        settle(ReadResult.succeeded(value));
    }

    public void fail(Throwable failure) {
        settle(ReadResult.<T>failed(failure));
    }

    @Override public void cancel() {
        settle(ReadResult.<T>cancelled());
    }

    @Override public boolean isDone() {
        return settled.get();
    }

    private void settle(final ReadResult<T> result) {
        mailbox.post(new Runnable() {
            @Override public void run() {
                if (settled.compareAndSet(false, true)) {
                    completion.complete(result);
                } else if (result.kind() == ReadResult.Kind.SUCCEEDED) {
                    releaseQuietly(result.value());
                }
            }
        });
    }

    private static void releaseQuietly(Object value) {
        if (value instanceof AutoCloseable) {
            try {
                ((AutoCloseable) value).close();
            } catch (Exception ignored) {
                // 败者值的归还失败不覆盖既有完成事实；其删除责任有持久兜底。
            }
        }
    }
}
