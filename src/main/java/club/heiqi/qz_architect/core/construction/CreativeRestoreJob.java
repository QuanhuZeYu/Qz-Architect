package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Diagnostic;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Stage;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.State;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;

/**
 * 创造恢复负责调度与资源生命周期，平台负责来源解释及活跃世界对象。
 * 两批资料共用一个后台所有者：宿主执行 A 时准备 B，A 提交后优先确认 A。
 * stop 请求取消，后台清理结束后发布终态，已写世界保留实际结果。
 */
public final class CreativeRestoreJob implements JobScheduler.Job {

    public interface Operation {

        /** 准备阶段尚无世界写入；返回 false 保留动作，下一次宿主机会继续。 */
        default boolean prepare(long deadline) throws IOException {
            return true;
        }

        void apply() throws IOException;

        /** 0方块、1最终TE、2实体、3光照、4通知、6类型预检。 */
        default int phase() {
            return -1;
        }
    }

    /**
     * 本批所有 apply 和世界 flush 完成后，由原后台所有者分片确认。
     * 返回 true 前释放本批资料，核心随后归还剩余的快照额度。
     */
    public interface Completion {

        /** 仅供宿主应用的临时峰值，已计入 Next.bytes；世界提交后不再用于确认，缺省保留整批。 */
        default long hostWorkspaceBytes() {
            return 0;
        }

        boolean complete(long workNanos) throws IOException;
    }

    /** 仅用于尚未发生宿主写入的预期能力缺口；写入期间的异常不能降格成该结果。 */
    public static final class CapabilityGap extends IOException {

        public CapabilityGap(String message) {
            super(message);
        }

        public CapabilityGap(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static final class Next {

        public final List<Operation> operations;
        public final long minimum, bytes;
        public final boolean exhausted, blockedOnAck;
        public final Completion completion;

        /**
         * 普通空片保持 preparing 额度；minimum 超过 available 时，后台先释放计账 partial，
         * 核心归还预留并按新 minimum 整份申请，使多个会话能交回额度后扩容。
         * 非空批的 minimum 仅提示下一批的首次申请，实际准备仍按本次取得的额度准入。
         * blockedOnAck 表示阶段屏障，后台交回执行权，等待宿主确认后续读。
         */
        public Next(List<Operation> operations, long minimum, boolean exhausted, long bytes, boolean blockedOnAck,
            Completion completion) {
            this.operations = Objects.requireNonNull(operations);
            this.minimum = minimum;
            this.exhausted = exhausted;
            this.bytes = bytes;
            this.blockedOnAck = blockedOnAck;
            this.completion = completion;
        }
    }

    public interface Backend {

        long prepare(long available) throws IOException;

        /**
         * 与所有 Completion、close 共用串行后台槽，同阶段可前瞻，跨阶段等待旧批确认。
         * 非空 Next 的资料与结果提交归本批 Completion 负责。
         */
        Next next(long available, long limit, long workNanos) throws IOException;

        Stage stage();

        /** 后台收尾完成后读取的终态效率数据。 */
        default String diagnostics() {
            return "";
        }

        /** 动作总量随流式发现增长，错误在此汇总计数，具体上下文归平台日志记录。 */
        long total();

        long errors();

        Diagnostic firstProblem();

        void problem(Throwable error);

        void cancel();

        void close() throws IOException;
    }

    public interface WorldAccess {

        /** 宿主在截止时间内提交已执行的世界动作，返回 false 时暂停接收新动作，下次继续提交。 */
        boolean flush(long deadline) throws IOException;

        void close() throws IOException;

        default void shutdown() throws IOException {
            close();
        }
    }

    /** 逐项预留覆盖准备至确认；仅宿主临时峰值可在世界提交后归还。 */
    private static final class Batch {

        long held, minimum = 512, blockedAt = -1, readAt;
        List<Operation> operations = Collections.emptyList();
        Completion completion;
        int cursor;
        RestoreWorkerLane.Ticket<Next> reading;
        RestoreWorkerLane.Ticket<Boolean> acknowledging;

        void clear() {
            operations = Collections.emptyList();
            completion = null;
            reading = null;
            acknowledging = null;
        }
    }

    public final UUID instance;
    private final Backend backend;
    private final WorldAccess world;
    private final JobScheduler scheduler;
    private final SnapshotBudget budget;
    private final Consumer<CreativeRestoreJob> listener;
    private final ConstructionMeasurement measurement;
    private final LongSupplier readBudget;
    private final RestoreWorkerLane lane;
    private final Thread host = Thread.currentThread();
    private final CompletableFuture<Void> closedCompletion = new CompletableFuture<>();
    private volatile State state = State.RUNNING;
    private volatile boolean stopped, detached;
    private volatile long completed, total;
    private volatile Stage stage = Stage.PREPARING;
    private volatile Throwable failure;
    private Batch active, preparing, acknowledging;
    private RestoreWorkerLane.Ticket<Long> opening;
    private RestoreWorkerLane.Ticket<Void> cleanup;
    private long openingHeld, confirmed, reportedErrors, prefetchBatches, hostWhileBackgroundSteps;
    private long nextMinimum = 512;
    private int pipelinePeakSlots;
    private boolean prepared, exhausted, closing, worldDirty, flushing;

    public CreativeRestoreJob(UUID instance, Backend backend, WorldAccess world, ExecutorService worker,
        JobScheduler scheduler, SnapshotBudget budget, Consumer<CreativeRestoreJob> listener,
        ConstructionMeasurement measurement, LongSupplier readBudget) {
        this.instance = Objects.requireNonNull(instance);
        this.backend = Objects.requireNonNull(backend);
        this.world = Objects.requireNonNull(world);
        this.scheduler = Objects.requireNonNull(scheduler);
        this.budget = Objects.requireNonNull(budget);
        this.listener = Objects.requireNonNull(listener);
        this.measurement = Objects.requireNonNull(measurement);
        this.readBudget = Objects.requireNonNull(readBudget);
        lane = new RestoreWorkerLane(Objects.requireNonNull(worker), measurement, () -> scheduler.wake(this));
    }

    public State state() {
        return state;
    }

    /** 进度单位是已尝试的世界动作，包含更新和核验；total 随来源读取累计。 */
    public long completed() {
        return completed;
    }

    public long total() {
        return total;
    }

    public boolean settled() {
        return closedCompletion.isDone();
    }

    public ConstructionStatus status() {
        List<Diagnostic> diagnostics = new ArrayList<>(2);
        Diagnostic first = backend.firstProblem();
        if (first != null) diagnostics.add(first);
        if (failure != null) diagnostics.add(Diagnostic.exception(Diagnostic.Kind.FAILURE, "", failure));
        return new ConstructionStatus(
            instance,
            ConstructionStatus.Mode.CREATIVE,
            state,
            state == State.STOPPING ? Stage.CLOSING : stage,
            completed,
            total,
            ConstructionStatus.Statistics.creative(backend.errors()),
            diagnostics);
    }

    public Throwable failure() {
        return failure;
    }

    /** 宿主等待后台时仍观察热开关与流式来源进度。 */
    public void refreshMeasurement() {
        measurement.stamp();
        if (state == State.RUNNING && !detached && !closing && backgroundPending()) {
            Stage progress = backend.stage();
            long errors = backend.errors();
            if (progress != stage || reportedErrors != errors) {
                stage = progress;
                reportedErrors = errors;
                listener.accept(this);
            }
        }
    }

    public void stop() {
        if (!state.canStop()) return;
        stopped = true;
        state = State.STOPPING;
        stage = Stage.CLOSING;
        backend.cancel();
        listener.accept(this);
        scheduler.wake(this);
    }

    private long workNanos() {
        return Math.max(1, readBudget.getAsLong());
    }

    @Override
    public JobStep advance(long deadline) {
        if (Thread.currentThread() != host) throw new IllegalStateException("创造恢复只能在服务器宿主线程推进");
        long started = measurement.stamp();
        try {
            long beforeCompleted = completed, beforeTotal = total;
            Stage beforeStage = stage;
            State beforeState = state;
            JobStep step;
            do {
                step = advanceOne(deadline);
            } while (step == JobStep.CONTINUE && System.nanoTime() < deadline);
            long errors = backend.errors();
            if (!settled() && !detached
                && (beforeCompleted != completed || beforeTotal != total
                    || beforeStage != stage
                    || beforeState != state
                    || reportedErrors != errors)) {
                reportedErrors = errors;
                listener.accept(this);
            }
            return step;
        } finally {
            try {
                if ((!stopped && failure == null) || !backgroundPending()) flushWorld(deadline);
            } finally {
                measurement.host(started);
                if (settled()) measurement.finish(state.name(), diagnostics());
            }
        }
    }

    private boolean flushWorld(long deadline) {
        if (!worldDirty) {
            flushing = false;
            return true;
        }
        if (!state.busy() || closing || detached) {
            worldDirty = false;
            flushing = false;
            return true;
        }
        flushing = true;
        if (System.nanoTime() >= deadline) return false;
        try {
            if (!world.flush(deadline)) return false;
            worldDirty = false;
            flushing = false;
            return true;
        } catch (IOException | RuntimeException error) {
            worldDirty = false;
            flushing = false;
            record(new IOException("批量世界更新提交失败", error));
            backend.cancel();
            scheduler.wake(this);
            return false;
        }
    }

    private <T> T receive(RestoreWorkerLane.Ticket<T> ticket) throws InterruptedException, ExecutionException {
        lane.accepted(ticket);
        return ticket.result.get();
    }

    private void receiveBackground() throws InterruptedException, ExecutionException {
        if (opening != null && opening.result.isDone()) {
            RestoreWorkerLane.Ticket<Long> ticket = opening;
            opening = null;
            total = receive(ticket);
            prepared = true;
            budget.release(openingHeld);
            openingHeld = 0;
        }
        if (acknowledging != null && acknowledging.acknowledging != null
            && acknowledging.acknowledging.result.isDone()) {
            Batch batch = acknowledging;
            RestoreWorkerLane.Ticket<Boolean> ticket = batch.acknowledging;
            batch.acknowledging = null;
            receive(ticket);
            acknowledging = null;
            release(batch);
            confirmed++;
        }
        if (preparing != null && preparing.reading != null && preparing.reading.result.isDone()) {
            Batch batch = preparing;
            RestoreWorkerLane.Ticket<Next> ticket = batch.reading;
            batch.reading = null;
            Next next = receive(ticket);
            total = backend.total();
            stage = backend.stage();
            batch.minimum = Math.max(1, next.minimum);
            if (!next.operations.isEmpty()) {
                if (next.completion == null || next.bytes < 0 || next.bytes > batch.held)
                    throw new IllegalStateException("创造恢复批次交接额度或确认责任非法");
                batch.operations = next.operations;
                batch.completion = next.completion;
                nextMinimum = batch.minimum;
                if (next.bytes < batch.held) {
                    budget.release(batch.held - next.bytes);
                    batch.held = next.bytes;
                }
            } else if (next.exhausted) {
                exhausted = true;
                preparing = null;
                release(batch);
            } else if (next.blockedOnAck) batch.blockedAt = batch.readAt;
            else if (batch.minimum > batch.held) {
                // 后台已释放未发布的 prepared，仅保留固定单条解码工作区，额度可整份重申请。
                budget.release(batch.held);
                batch.held = 0;
            }
        }
    }

    private JobStep advanceOne(long deadline) {
        if (settled() || detached) return JobStep.DONE;
        try {
            if (cleanup != null) {
                if (!cleanup.result.isDone()) return JobStep.WAIT;
                RestoreWorkerLane.Ticket<Void> ticket = cleanup;
                cleanup = null;
                receive(ticket);
                return finish();
            }
            receiveBackground();
            if (stopped || failure != null) {
                // 先等单一后台所有权退出，再按宿主截止时间提交已发生的世界副作用。
                if (backgroundPending()) return JobStep.WAIT;
                if (worldDirty && !flushWorld(deadline)) return JobStep.CONTINUE;
                return beginClose();
            }
            if (System.nanoTime() >= deadline) return JobStep.CONTINUE;
            if (!budget.acquireSession(this)) return JobStep.WAIT;
            if (!prepared) {
                if (opening == null) {
                    long limit = budget.limit();
                    openingHeld = budget.acquire(this, Math.min(512, limit), Math.max(512, limit / 2));
                    if (openingHeld == 0) return JobStep.WAIT;
                    final long available = openingHeld;
                    opening = lane.submit(() -> backend.prepare(available), value -> false, 0, false, false);
                }
                return opening.result.isDone() ? JobStep.CONTINUE : JobStep.WAIT;
            }
            if (flushing && !flushWorld(deadline)) return JobStep.CONTINUE;
            if (active != null && active.cursor == active.operations.size()) {
                if (worldDirty && !flushWorld(deadline)) return JobStep.CONTINUE;
                if (acknowledging == null) {
                    Batch batch = active;
                    long workspace = batch.completion.hostWorkspaceBytes();
                    if (workspace < 0 || workspace > batch.held) throw new IllegalStateException("恢复批次宿主工作区超出预留");
                    active = null;
                    acknowledging = batch;
                    batch.operations = Collections.emptyList();
                    // 写入与刷新都已结束。确认持有的逐项资料仍计费，下一批不必等确认回到宿主才开始申请。
                    if (workspace > 0) {
                        budget.release(workspace);
                        batch.held -= workspace;
                    }
                    // Executor 提交建立宿主 applied 标记到 Completion 的 happens-before。
                    batch.acknowledging = lane
                        .submit(() -> batch.completion.complete(workNanos()), done -> !done, 1, true, false);
                }
            }
            if (active == null && preparing != null && !preparing.operations.isEmpty()) {
                active = preparing;
                preparing = null;
            }
            // 两槽按空位补预读，确认中的 A 与执行中的 B 共同占满批次槽位。
            fillPreparation();
            if (System.nanoTime() >= deadline) return JobStep.CONTINUE;
            if (active != null && active.cursor < active.operations.size()) {
                Operation operation = active.operations.get(active.cursor);
                try {
                    if (!operation.prepare(deadline)) return JobStep.CONTINUE;
                } catch (ConstructionFailure failure) {
                    throw failure;
                } catch (CapabilityGap gap) {
                    active.cursor++;
                    completed = Math.incrementExact(completed);
                    backend.problem(gap);
                    return JobStep.CONTINUE;
                } catch (IOException | RuntimeException error) {
                    active.cursor++;
                    completed = Math.incrementExact(completed);
                    backend.problem(new IOException("恢复动作准备失败，继续后续项目 phase=" + operation.phase(), error));
                    return JobStep.CONTINUE;
                }
                active.cursor++;
                long started = measurement.stamp();
                boolean success = false;
                if (backgroundPending()) hostWhileBackgroundSteps++;
                try {
                    worldDirty = true;
                    operation.apply();
                    success = true;
                } catch (ConstructionFailure failure) {
                    throw failure;
                } catch (IOException | RuntimeException error) {
                    backend.problem(new IOException("恢复动作异常，保留已执行部分并继续后续项目 phase=" + operation.phase(), error));
                } finally {
                    completed = Math.incrementExact(completed);
                    measurement.operation(started, operation.phase(), success);
                }
                return JobStep.CONTINUE;
            }
            if (exhausted && active == null && preparing == null && acknowledging == null) return beginClose();
            // 已就绪批次在本次宿主循环继续接收，WAIT 等待后台完成或额度通知。
            if (backgroundReady()) return JobStep.CONTINUE;
            return JobStep.WAIT;
        } catch (InterruptedException error) {
            Thread.currentThread()
                .interrupt();
            record(error);
        } catch (CancellationException error) {
            if (!stopped) record(error);
            if (closing) return finish();
        } catch (ExecutionException error) {
            if (!(stopped && error.getCause() instanceof CancellationException)) record(error.getCause());
            if (closing) return finish();
        } catch (RuntimeException error) {
            record(error);
            if (closing) return finish();
        }
        backend.cancel();
        return JobStep.CONTINUE;
    }

    private void fillPreparation() {
        if (exhausted) return;
        int slots = (active == null ? 0 : 1) + (acknowledging == null ? 0 : 1) + (preparing == null ? 0 : 1);
        if (preparing == null && slots < 2) {
            preparing = new Batch();
            // 大工作区每次从半额试探会多等一轮宿主唤醒。降低上限时仍由下方按实时 limit 裁剪。
            preparing.minimum = nextMinimum;
            if (active != null) prefetchBatches++;
            slots++;
            pipelinePeakSlots = Math.max(pipelinePeakSlots, slots);
        }
        if (preparing == null || preparing.reading != null || !preparing.operations.isEmpty()) return;
        Batch batch = preparing;
        if (batch.blockedAt == confirmed) return;
        batch.blockedAt = -1;
        long limit = budget.limit(), minimum = Math.min(batch.minimum, limit);
        long target = Math.max(minimum, Math.max(512, limit / 2));
        if (batch.held < minimum) {
            // 本作业的活动批已经占满余量时，逐格登记等待没有意义；提交后必定再次补位。
            if (active != null && minimum - batch.held > limit - active.held) return;
            long extra = budget
                .acquire(this, minimum - batch.held, Math.max(minimum - batch.held, target - batch.held));
            if (extra == 0) return;
            batch.held += extra;
        }
        final long available = batch.held;
        batch.readAt = confirmed;
        batch.reading = lane.submit(
            () -> backend.next(available, budget.limit(), workNanos()),
            next -> !next.exhausted && !next.blockedOnAck && next.operations.isEmpty() && next.minimum <= available,
            1,
            false,
            false);
    }

    private boolean backgroundPending() {
        return opening != null && !opening.result.isDone()
            || preparing != null && preparing.reading != null && !preparing.reading.result.isDone()
            || acknowledging != null && acknowledging.acknowledging != null
                && !acknowledging.acknowledging.result.isDone()
            || cleanup != null && !cleanup.result.isDone();
    }

    private boolean backgroundReady() {
        return opening != null && opening.result.isDone()
            || preparing != null && preparing.reading != null && preparing.reading.result.isDone()
            || acknowledging != null && acknowledging.acknowledging != null
                && acknowledging.acknowledging.result.isDone();
    }

    private JobStep beginClose() {
        if (closing) return JobStep.WAIT;
        closing = true;
        state = State.STOPPING;
        stage = Stage.CLOSING;
        listener.accept(this);
        budget.forget(this);
        try {
            world.close();
        } catch (IOException | RuntimeException error) {
            record(error);
        }
        cleanup = lane.submit(() -> {
            backend.close();
            return null;
        }, value -> false, 2, false, true);
        return cleanup.result.isDone() ? JobStep.CONTINUE : JobStep.WAIT;
    }

    private JobStep finish() {
        releaseAll();
        budget.forget(this);
        budget.releaseSession(this);
        if (failure == null && !stopped && completed != total) record(new IOException("恢复清单未完整执行"));
        state = failure != null ? State.FAILED
            : stopped ? State.CANCELLED : backend.errors() > 0 ? State.COMPLETE_WITH_ERRORS : State.COMPLETE;
        stage = Stage.FINISHED;
        complete();
        listener.accept(this);
        return JobStep.DONE;
    }

    private boolean hostClosed, detachedCleanup;

    /** 常规会话关闭仍有宿主机会；调用方继续 closeHost(deadline)，不能先停止宿主驱动。 */
    public CompletableFuture<Void> close() {
        if (Thread.currentThread() != host) throw new IllegalStateException("创造恢复关闭必须在宿主线程");
        if (detached || settled()) return closedCompletion;
        detached = true;
        stopped = true;
        state = State.STOPPING;
        stage = Stage.CLOSING;
        backend.cancel();
        budget.forget(this);
        return closedCompletion;
    }

    public boolean closeHost(long deadline) {
        if (Thread.currentThread() != host) throw new IllegalStateException("创造恢复关闭推进必须在宿主线程");
        close();
        if (hostClosed || settled()) return true;
        if (System.nanoTime() >= deadline) return false;
        long started = measurement.stamp();
        try {
            if (!world.flush(deadline)) return false;
        } catch (IOException | RuntimeException error) {
            record(new IOException("关闭时提交世界更新失败", error));
        } finally {
            measurement.host(started);
        }
        try {
            world.close();
        } catch (IOException | RuntimeException error) {
            record(error);
        }
        hostClosed = true;
        worldDirty = false;
        flushing = false;
        startDetachedCleanup();
        return true;
    }

    /** 最终宿主停止没有下一tick，只收尾已有单元，后台文件仍通过原所有者排尾。 */
    public CompletableFuture<Void> shutdown() {
        if (Thread.currentThread() != host) throw new IllegalStateException("创造恢复停机必须在宿主线程");
        close();
        if (hostClosed || settled()) return closedCompletion;
        long started = measurement.stamp();
        try {
            world.shutdown();
        } catch (IOException | RuntimeException error) {
            record(error);
        } finally {
            measurement.host(started);
        }
        hostClosed = true;
        worldDirty = false;
        flushing = false;
        startDetachedCleanup();
        return closedCompletion;
    }

    private void startDetachedCleanup() {
        if (detachedCleanup) return;
        detachedCleanup = true;
        List<RestoreWorkerLane.Ticket<?>> tickets = new ArrayList<>();
        if (opening != null) tickets.add(opening);
        if (preparing != null && preparing.reading != null) tickets.add(preparing.reading);
        if (acknowledging != null && acknowledging.acknowledging != null) tickets.add(acknowledging.acknowledging);
        if (cleanup != null) tickets.add(cleanup);
        CompletableFuture<?>[] futures = new CompletableFuture<?>[tickets.size()];
        for (int i = 0; i < tickets.size(); i++) futures[i] = tickets.get(i).result;
        boolean alreadyClosing = closing;
        closing = true;
        CompletableFuture.allOf(futures)
            .whenComplete((ignored, error) -> {
                for (RestoreWorkerLane.Ticket<?> ticket : tickets) {
                    lane.accepted(ticket);
                    try {
                        ticket.result.join();
                    } catch (java.util.concurrent.CompletionException failed) {
                        if (!(failed.getCause() instanceof CancellationException)) record(failed.getCause());
                    } catch (CancellationException cancelled) {/* stop 的预期结果。 */}
                }
                if (alreadyClosing) {
                    finishDetached();
                    return;
                }
                RestoreWorkerLane.Ticket<Void> tail = lane.submit(() -> {
                    backend.close();
                    return null;
                }, value -> false, 2, false, true);
                tail.result.whenComplete((value, failed) -> {
                    lane.accepted(tail);
                    if (failed != null) record(failed);
                    finishDetached();
                });
            });
    }

    private void finishDetached() {
        releaseAll();
        budget.forget(this);
        budget.releaseSession(this);
        state = failure == null ? State.CANCELLED : State.FAILED;
        stage = Stage.FINISHED;
        try {
            measurement.finish(state.name(), diagnostics());
        } finally {
            complete();
        }
    }

    private void complete() {
        if (failure == null) closedCompletion.complete(null);
        else closedCompletion.completeExceptionally(failure);
    }

    private void release(Batch batch) {
        batch.clear();
        if (batch.held != 0) {
            budget.release(batch.held);
            batch.held = 0;
        }
    }

    private void releaseAll() {
        if (active != null) {
            release(active);
            active = null;
        }
        if (preparing != null) {
            release(preparing);
            preparing = null;
        }
        if (acknowledging != null) {
            release(acknowledging);
            acknowledging = null;
        }
        if (openingHeld != 0) {
            budget.release(openingHeld);
            openingHeld = 0;
        }
        opening = null;
        cleanup = null;
    }

    private String diagnostics() {
        return backend.diagnostics() + " pipelinePeakSlots="
            + pipelinePeakSlots
            + " prefetchBatches="
            + prefetchBatches
            + " hostWhileBackgroundSteps="
            + hostWhileBackgroundSteps;
    }

    private synchronized void record(Throwable error) {
        if (failure == null) failure = error;
        else if (failure != error) failure.addSuppressed(error);
        if (state.busy()) {
            state = State.STOPPING;
            stage = Stage.CLOSING;
        }
    }
}
