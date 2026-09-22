package club.heiqi.qz_architect.blueprint.execution;

import java.util.ArrayDeque;
import java.util.Objects;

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

    public SerialCellReadPort(CellSource source, OwnerMailbox mailbox) {
        this.source = Objects.requireNonNull(source, "source");
        this.mailbox = Objects.requireNonNull(mailbox, "mailbox");
        this.cellCount = source.getCellCount();
    }

    @Override
    public PendingRead request(long cellIndex, ReadCompletion<CubicCell> completion) {
        ReadTicket<CubicCell> ticket = new ReadTicket<CubicCell>(mailbox, completion);
        if (cellIndex < 0 || cellIndex >= cellCount) {
            ticket.fail(new IndexOutOfBoundsException("Cell " + cellIndex));
            return ticket;
        }
        synchronized (queue) {
            queue.addLast(new Work(cellIndex, ticket));
        }
        return ticket;
    }

    /** 由单一读取所有者在自己的执行域推进；已取消的请求跳过读取，不产生值。 */
    public int advance(ExecutionBudget budget) {
        Objects.requireNonNull(budget, "budget");
        int served = 0;
        while (budget.hasTimeLeft()) {
            Work work;
            synchronized (queue) {
                work = queue.pollFirst();
            }
            if (work == null) break;
            if (work.ticket.isDone()) continue;
            try {
                work.ticket.succeed(source.getCell(work.cellIndex));
            } catch (Exception failure) {
                work.ticket.fail(failure);
            }
            served++;
        }
        return served;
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
