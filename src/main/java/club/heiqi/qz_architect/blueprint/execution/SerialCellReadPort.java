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
 * <p>既有的 {@code IndexedBlueprint} 当前要求主线程串行使用，因此在索引构建、只读定位读取
 * 与缓存所有者分离（§6.7）之前，推进者必须是该来源认可的单一执行域；分离完成后本类可直接
 * 挂到 IO 域推进。</p>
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
