package club.heiqi.qz_architect.blueprint.execution;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * cell 异步读取的串行所有者实现：组合既有 {@link CellSource}（含索引定位读取），由单一读取
 * 所有者串行消费请求——共享 seek 句柄不并发（§6.5 文件读写／索引阶段）。完成后把
 * {@link ReadResult} 投递 owner 邮箱，由 owner 交付回调。
 *
 * <p><b>挂 IO 域的前提已具备</b>：{@code IndexedBlueprint} 的三所有者分离（索引构建 / 只读定位
 * 读取 / 缓存所有者）落地后，ready 之后的 {@code getCell} 线程安全；本类的「单一读取所有者」约束
 * 仍然成立——它是共享 seek 句柄的串行要求（§6.5 文件读写／索引阶段），与来源是否线程安全无关。
 * 本类因此可直接作为 IO 执行域（SERIAL_IO）的推进任务挂载，配合 {@link CellReadSequence} 的
 * 有界预取即 §6.7 的异步预取衔接。</p>
 */
public final class SerialCellReadPort implements CellReadPort {

    private final CellSource source;
    private final OwnerMailbox mailbox;
    private final long cellCount;
    private final ArrayDeque<Work> queue = new ArrayDeque<Work>();
    /**
     * 推进权：同一端口同一时刻至多一个在途推进。owner 的同步入口与 IO 域的异步入口共用它，
     * 因此「owner 每 tick 请求一次」与「IO 域正在读」不会并发碰共享 seek 句柄（§6.5）。
     */
    private final AtomicBoolean advancing = new AtomicBoolean();

    public SerialCellReadPort(CellSource source, OwnerMailbox mailbox) {
        this.source = Objects.requireNonNull(source, "source");
        this.mailbox = Objects.requireNonNull(mailbox, "mailbox");
        this.cellCount = source.getCellCount();
    }

    @Override
    public PendingRead request(long cellIndex, ReadCompletion<CubicCell> completion) {
        return request(cellIndex, mailbox, completion);
    }

    // 共用串行读取所有者；独立消费窗口使用自己的 owner 邮箱，避免一种背压饿死另一种读取。
    PendingRead request(long cellIndex, OwnerMailbox delivery, ReadCompletion<CubicCell> completion) {
        ReadTicket<CubicCell> ticket = new ReadTicket<CubicCell>(delivery, completion);
        if (cellIndex < 0 || cellIndex >= cellCount) {
            ticket.fail(new IndexOutOfBoundsException("Cell " + cellIndex));
            return ticket;
        }
        synchronized (queue) {
            queue.addLast(new Work(cellIndex, ticket));
        }
        return ticket;
    }

    /** @return true = 本次取得推进权；false = 已有在途推进（调用方本 tick 不必重复请求） */
    public boolean beginAdvance() {
        return advancing.compareAndSet(false, true);
    }

    /** 归还推进权：提交被拒时由调用方归还，动作完成时由执行域归还。 */
    public void endAdvance() {
        advancing.set(false);
    }

    /**
     * 由单一读取所有者在自己的执行域推进；已取消的请求跳过读取，不产生值。
     *
     * <p>它用于 owner 线程的同步路径（内存/测试夹具）。生产的磁盘来源应经 {@link #advanceBounded(int)}
     * 挂到串行 IO 域——owner 的协作预算不能跨线程驱动，见 {@code ReadPump}。</p>
     */
    public int advance(ExecutionBudget budget) {
        Objects.requireNonNull(budget, "budget");
        if (!beginAdvance()) {
            return 0;
        }
        try {
            int served = 0;
            while (budget.hasTimeLeft()) {
                Work work = poll();
                if (work == null) break;
                if (serve(work)) served++;
            }
            return served;
        } finally {
            endAdvance();
        }
    }

    /**
     * 按<b>读取次数上界</b>推进（串行 IO 域入口）。
     *
     * <p>为什么不是 {@link ExecutionBudget}：协作预算属于 owner 域，把 owner 的 deadline 交给工作线程
     * 等于让 worker 依赖 owner 的时钟（§6.5「阶段线程属性」）。IO 域用自己的上限——每次推进至多读
     * {@code maxReads} 个请求，随后归还推进权并回队列尾，owner 下一 tick 再请求。</p>
     *
     * <p>无论成败都在出口归还推进权；已取消的请求计入循环但不计入返回值。</p>
     */
    public int advanceBounded(int maxReads) {
        // 守卫必须在 try 内：本方法承诺「无论成败都在出口归还推进权」，把参数校验放在 try 之前
        // 会让非法上界变成一次「永不归还」——端口此后 beginAdvance 恒 false，消费方静默停住。
        try {
            if (maxReads < 1) {
                throw new IllegalArgumentException("Read bound must be positive: " + maxReads);
            }
            int served = 0;
            while (served < maxReads) {
                Work work = poll();
                if (work == null) break;
                if (serve(work)) served++;
            }
            return served;
        } finally {
            endAdvance();
        }
    }

    /** @return 是否有在途推进（租约/来源释放前的顺序判据，见 {@link #discardPending()}） */
    public boolean isAdvancing() {
        return advancing.get();
    }

    /**
     * 丢弃<b>尚未开始</b>的请求：不再读取来源，登记按取消交付。
     *
     * <p>收敛路径用它在归还来源租约<b>之前</b>切断「已排队但还没读」的读取（§6.6「取消先关闭新派发
     * 入口」）。<b>已经开始的</b>那一次读取不能中断（取消是请求语义），因此调用方还须用
     * {@link #isAdvancing()} 判断是否仍有在途读取，并把租约归还责任留到它结束之后。</p>
     *
     * @return 被丢弃的请求数
     */
    public int discardPending() {
        int discarded = 0;
        Work work;
        while ((work = poll()) != null) {
            work.ticket.cancel();
            discarded++;
        }
        return discarded;
    }

    private Work poll() {
        synchronized (queue) {
            return queue.pollFirst();
        }
    }

    /** @return 该请求是否被记入推进数（已取消的请求不读世界、不产生值） */
    private boolean serve(Work work) {
        if (work.ticket.isDone()) {
            return false;
        }
        try {
            work.ticket.succeed(source.getCell(work.cellIndex));
        } catch (Exception failure) {
            work.ticket.fail(failure);
        }
        return true;
    }

    private static final class Work {
        private final long cellIndex;
        private final ReadTicket<CubicCell> ticket;

        Work(long cellIndex, ReadTicket<CubicCell> ticket) {
            this.cellIndex = cellIndex;
            this.ticket = ticket;
        }
    }
}
