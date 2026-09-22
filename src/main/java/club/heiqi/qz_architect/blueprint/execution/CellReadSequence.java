package club.heiqi.qz_architect.blueprint.execution;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * cell 按序读取的有界预取序列（§6.6 重排窗口 / §6.7 异步读取边界）：按期望序号向
 * {@link CellReadPort} 预发读取，乱序到达的结果进入重排窗口，<b>只按序提交当前期望的序号</b>
 * 给消费方；已发出未提交数达到窗口上界即停止预取（背压），消费方按序取走一个才补发一个。
 *
 * <p><b>为什么需要它</b>：「读取／变换后续目标、准备有限后续工作」的流水重叠要求读走在消费前面，
 * 但提交顺序不得乱（§6.4 禁止为并行破坏层序、安装顺序）。窗口把在途读取限制在有限范围——
 * 既不「缓存全部蓝图后再排序」，也不让 IO 被无界请求淹没。</p>
 *
 * <p><b>提交契约</b>：每个序号恰提交一次、严格升序，成功、失败、取消都按位提交——消费方按位
 * 决定去留，单格失败不吞掉后续格的交付。完成回调经 owner 邮箱投递（{@link CellReadPort} 契约），
 * 提交与补发因此都发生在 owner 执行域；回调抛出的异常不改变读取账本（后续格照常交付）。</p>
 *
 * <p><b>取消</b>：{@link #cancel()} 停止补发并请求取消全部在途读取（取消是请求语义，不能中断
 * 已在途的读取，见 {@link PendingRead}）；重排窗口中尚未提交的值不再交付。cell 是封闭后的
 * 不可变值（§6.7），没有可归还的值租约——来源租约由 IO 侧持有并在其完成回执处收敛。取消幂等。</p>
 */
public final class CellReadSequence {

    /**
     * 按序提交的消费面：第 {@code index} 号结果（恰一次、严格升序）。带序号是为了让消费方按位
     * 落地（预取供给的就绪缓存、逐位失败携带），不必自己数回调次数。
     */
    public interface IndexedCompletion {

        void complete(long index, ReadResult<CubicCell> result);
    }

    private final CellReadPort port;
    private final long cellCount;
    private final int window;
    private final IndexedCompletion sink;

    private final Map<Long, ReadResult<CubicCell>> buffered = new HashMap<Long, ReadResult<CubicCell>>();
    private final Map<Long, PendingRead> pending = new HashMap<Long, PendingRead>();
    private long nextExpected;
    private long nextToIssue;
    private boolean cancelled;
    private boolean pumping;

    private CellReadSequence(CellReadPort port, long cellCount, int window, IndexedCompletion sink) {
        this.port = port;
        this.cellCount = cellCount;
        this.window = window;
        this.sink = sink;
    }

    /**
     * 启动一次按序读取：立即预发窗口内的第一批读取。
     *
     * @param port           cell 异步读取边界（完成回调经 owner 邮箱投递）
     * @param cellCount      待读 cell 总数（0 = 空序列：立即完成，零回调）
     * @param prefetchWindow 预取窗口上界（已发出未提交数的上限；至少 1）
     * @param sink           按序接收逐格结果的消费方（恰一次/格，严格升序，携带序号）
     * @return 序列句柄（可观测、可取消）
     */
    public static CellReadSequence start(CellReadPort port, long cellCount, int prefetchWindow,
        IndexedCompletion sink) {
        Objects.requireNonNull(port, "port");
        Objects.requireNonNull(sink, "sink");
        if (cellCount < 0L) {
            throw new IllegalArgumentException("Cell count must not be negative: " + cellCount);
        }
        if (prefetchWindow < 1) {
            throw new IllegalArgumentException("Prefetch window must be positive: " + prefetchWindow);
        }
        CellReadSequence sequence = new CellReadSequence(port, cellCount, prefetchWindow, sink);
        sequence.pump();
        return sequence;
    }

    /** @return 下一个待提交的序号（已发出未提交 = {@link #outstanding()} 的依据） */
    public synchronized long nextExpected() {
        return nextExpected;
    }

    /** @return 已发出未提交的请求数（在途＋重排缓冲；恒不超过预取窗口） */
    public synchronized long outstanding() {
        return nextToIssue - nextExpected;
    }

    /** @return 是否已把全部 cell 按序提交完毕（空序列立即为 true） */
    public synchronized boolean isDone() {
        return nextExpected == cellCount;
    }

    /**
     * 请求取消：停止补发，取消全部在途读取（请求语义），重排窗口中未提交的值不再交付。
     * 幂等；取消后 sink 不再被调用。
     */
    public void cancel() {
        List<PendingRead> handles;
        synchronized (this) {
            if (cancelled) {
                return;
            }
            cancelled = true;
            handles = new ArrayList<PendingRead>(pending.values());
            pending.clear();
            // 未提交的值直接丢弃：cell 是封闭不可变值，无值租约可归还（见类注释）。
            buffered.clear();
        }
        for (PendingRead handle : handles) {
            handle.cancel();
        }
    }

    /** 回执入口（owner 邮箱域）：首到为准，重复/迟到回执（违约端口）忽略。 */
    private void arrived(long index, ReadResult<CubicCell> result) {
        synchronized (this) {
            if (cancelled || index < nextExpected || buffered.containsKey(index)) {
                return;
            }
            pending.remove(index);
            buffered.put(index, result);
        }
        pump();
    }

    /**
     * 推进提交与补发：先把连续就绪的期望序号提交给消费方，再在窗口有余量时补发一个读取。
     * 重入（端口在 request 内同步回执）只记录事实，由外层循环继续推进，不嵌套提交。
     */
    private void pump() {
        synchronized (this) {
            if (pumping) {
                return;
            }
            pumping = true;
        }
        try {
            while (true) {
                ReadResult<CubicCell> next;
                long submitted = -1L;
                long toIssue = -1L;
                synchronized (this) {
                    if (cancelled) {
                        return;
                    }
                    next = buffered.remove(Long.valueOf(nextExpected));
                    if (next != null) {
                        submitted = nextExpected;
                        nextExpected++;
                    } else if (nextToIssue < cellCount && nextToIssue - nextExpected < window) {
                        toIssue = nextToIssue++;
                    }
                }
                if (next != null) {
                    // 回调异常不改变读取账本：后续格照常按序交付（与 OwnerMailbox 同一容错口径）
                    try {
                        sink.complete(submitted, next);
                    } catch (RuntimeException | LinkageError ignored) {
                        // 消费方回调失败不吞掉其余交付。
                    }
                    continue;
                }
                if (toIssue >= 0L) {
                    issue(toIssue);
                    continue;
                }
                return;
            }
        } finally {
            synchronized (this) {
                pumping = false;
            }
        }
    }

    private void issue(final long index) {
        PendingRead handle = Objects.requireNonNull(port.request(index, new ReadCompletion<CubicCell>() {

            @Override
            public void complete(ReadResult<CubicCell> result) {
                arrived(index, result);
            }
        }), "port must return a pending read");
        synchronized (this) {
            if (cancelled) {
                // 取消与首发竞争：句柄晚一步到手也要补一次取消请求
                handle.cancel();
            } else if (index >= nextExpected && !buffered.containsKey(index)) {
                pending.put(index, handle);
            }
        }
    }
}
