package club.heiqi.qz_architect.blueprint.capture;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.execution.ExecutionBudget;
import club.heiqi.qz_architect.blueprint.execution.OwnerMailbox;
import club.heiqi.qz_architect.blueprint.execution.PendingRead;
import club.heiqi.qz_architect.blueprint.execution.ReadCompletion;
import club.heiqi.qz_architect.blueprint.execution.ReadTicket;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;

/**
 * 组合既有 {@link LocalContentSource} 的活观察实现：请求由单一观察所有者在自己的执行域
 * 逐个同步观察（一次一个位置，与 {@code CellCapture} 的逐位置契约一致），封闭为不可变
 * {@link ObservationResult} 后把完成投递 owner 邮箱。观察源的同步契约不变，也不在读取内
 * 偷偷提交任务并 join（§6.7）。
 */
public final class LocalCaptureReadPort implements CaptureReadPort {

    private final LocalContentSource source;
    private final OwnerMailbox mailbox;
    private final SourceManifest expectedSource;
    private final ArrayDeque<Work> queue = new ArrayDeque<Work>();

    public LocalCaptureReadPort(LocalContentSource source, OwnerMailbox mailbox) {
        this(source, mailbox, null);
    }

    /** 可选地锁定一次捕获的来源代，防止观察过程中混入新环境。 */
    public LocalCaptureReadPort(LocalContentSource source, OwnerMailbox mailbox, SourceManifest expectedSource) {
        this.source = Objects.requireNonNull(source, "source");
        this.mailbox = Objects.requireNonNull(mailbox, "mailbox");
        this.expectedSource = expectedSource;
    }

    @Override
    public PendingRead request(long x, long y, long z, RegionBounds scope,
        ReadCompletion<ObservationResult> completion) {
        Objects.requireNonNull(scope, "scope");
        ReadTicket<ObservationResult> ticket = new ReadTicket<ObservationResult>(mailbox, completion);
        if (x < scope.minX() || x > scope.maxX() || y < scope.minY() || y > scope.maxY()
            || z < scope.minZ() || z > scope.maxZ()) {
            ticket.fail(new IllegalArgumentException("Observation position is outside the read-only scope"));
            return ticket;
        }
        synchronized (queue) {
            queue.addLast(new Work(x, y, z, ticket));
        }
        return ticket;
    }

    /** 由单一观察所有者在自己的执行域推进；已取消的请求跳过观察，不产生值。 */
    public int advance(ExecutionBudget budget) {
        Objects.requireNonNull(budget, "budget");
        int observed = 0;
        while (budget.hasTimeLeft()) {
            Work work;
            synchronized (queue) {
                work = queue.pollFirst();
            }
            if (work == null) break;
            if (work.ticket.isDone()) continue;
            try {
                BlueprintContent content = source.readContent(work.x, work.y, work.z);
                if (expectedSource != null && !expectedSource.equals(content.source())) {
                    throw new IllegalStateException("Observation source generation changed during capture");
                }
                work.ticket.succeed(new ObservationResult(work.x, work.y, work.z, content, null));
            } catch (IOException | RuntimeException | LinkageError failure) {
                work.ticket.fail(failure);
            }
            observed++;
        }
        return observed;
    }

    private static final class Work {
        private final long x;
        private final long y;
        private final long z;
        private final ReadTicket<ObservationResult> ticket;

        Work(long x, long y, long z, ReadTicket<ObservationResult> ticket) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.ticket = ticket;
        }
    }
}
