package club.heiqi.qz_architect.core.capture;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.storage.ContentWriteSession;

/** 每作业最多两个在途写批，共享字节额度并串行执行后台写入。取消后 I/O 推进至安全边界，由后台关闭并清理。 */
public final class CaptureJob implements JobScheduler.Job {

    public interface Source extends java.io.Closeable {

        SnapshotBatch collect(long deadline, long availableBytes) throws IOException;

        String progress();

        default long completedCells() {
            return 0;
        }

        default long totalCells() {
            return 0;
        }

        default long capturedEntities() {
            return 0;
        }

        default long startedUnits() {
            return 0;
        }

        boolean finished();
    }

    public interface Interpreter {

        void accept(SnapshotBatch batch, ContentAssembler assembler) throws IOException;
    }

    public interface WriterFactory {

        ContentWriteSession open() throws IOException;
    }

    public interface Listener {

        void changed(CaptureJob job, Throwable failure);
    }

    public enum State {
        CAPTURING,
        WRITING,
        PUBLISHING,
        COMPLETE,
        CANCELLED,
        FAILED
    }

    public enum Waiting {

        NONE("无"),
        CAPTURING("采集"),
        TIME_BUDGET("时间预算"),
        BACKGROUND("后台排队/处理"),
        FINALIZING("后台收尾/发布"),
        SESSION("共享后台会话许可"),
        SNAPSHOT("共享快照额度"),
        CELL_SNAPSHOT("单格快照等待共享额度");

        private final String diagnostic;

        Waiting(String diagnostic) {
            this.diagnostic = diagnostic;
        }
    }

    public final CaptureRequest request;
    private final Source source;
    private final Interpreter interpreter;
    private final WriterFactory factory;
    private final BlueprintLibrary library;
    private final Path temporary;
    private final ExecutorService executor;
    private final JobScheduler scheduler;
    private final Listener listener;
    private final SnapshotBudget budget;
    private static final int MAX_SEGMENTS = 256;
    private final long startedAt = System.nanoTime();
    private volatile long elapsedNanos, collectNanos, maxCollectNanos, backgroundNanos, finalizeNanos, maxFinalizeNanos,
        finalizeSteps;
    private volatile long finalizeRevision;
    private volatile String finalizeProgress = "";
    private long notifiedFinalizeRevision;
    private volatile long collectedSegments;
    private volatile int segmentPeak, pendingPeak;
    private long overlappedCollects;
    private long minimumBytes = 512;
    private final AtomicLong snapshotBytes = new AtomicLong();
    private volatile long snapshotPeak;
    private volatile Waiting waiting = Waiting.NONE;
    private static final long PROGRESS_INTERVAL_NANOS = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(100);
    private volatile long completedCells, totalCells, capturedEntities, startedUnits, completedUnits;
    private long notifiedStartedUnits, notifiedCompletedUnits;
    private long notifiedCells, notifiedTotal, notifiedEntities, notifiedAt;
    private Waiting notifiedWaiting = Waiting.NONE;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private ContentWriteSession writer;
    private BlueprintLibrary.Publication publication;
    private final java.util.function.LongSupplier backgroundBudget;
    private boolean assemblyFinished;
    private volatile ContentAssembler assembler;
    // 宿主管理队列，写入与收尾共用同一个串行 worker。
    private static final int MAX_PENDING_BATCHES = 2;
    private final ArrayDeque<Future<BlueprintIdentity>> pending = new ArrayDeque<>(MAX_PENDING_BATCHES);
    private Future<BlueprintIdentity> finalizing;
    private final AtomicInteger activeTasks = new AtomicInteger();
    private final AtomicBoolean backgroundFinished = new AtomicBoolean();
    private final java.util.concurrent.CompletableFuture<Void> closedCompletion = new java.util.concurrent.CompletableFuture<>();
    private boolean sourceClosed;
    private volatile String sourceProgress;
    private volatile Throwable failure;
    private volatile boolean rejectedCleanup;
    private final AtomicBoolean rejectionCleaned = new AtomicBoolean();
    private boolean finishing;
    private volatile State state = State.CAPTURING;
    private volatile BlueprintIdentity identity;
    private long batches;

    public CaptureJob(CaptureRequest request, Source source, Interpreter interpreter, WriterFactory factory,
        BlueprintLibrary library, Path temporary, ExecutorService executor, JobScheduler scheduler,
        SnapshotBudget budget, Listener listener, java.util.function.LongSupplier backgroundBudget) {
        this.request = request;
        this.source = source;
        this.interpreter = interpreter;
        this.factory = factory;
        this.library = library;
        this.temporary = temporary;
        this.executor = executor;
        this.scheduler = scheduler;
        this.budget = budget;
        this.listener = listener;
        this.backgroundBudget = backgroundBudget;
        sampleProgress();
    }

    public State state() {
        return state;
    }

    public long batches() {
        return batches;
    }

    public long completedCells() {
        return completedCells;
    }

    public long totalCells() {
        return totalCells;
    }

    public long capturedEntities() {
        return capturedEntities;
    }

    public long startedUnits() {
        return startedUnits;
    }

    public long completedUnits() {
        return completedUnits;
    }

    public Waiting waiting() {
        return waiting;
    }

    private void sampleProgress() {
        if (sourceClosed) return;
        // Source 由宿主访问，后台与客户端通过缓存读取进度事实。
        completedCells = source.completedCells();
        totalCells = source.totalCells();
        capturedEntities = source.capturedEntities();
        startedUnits = source.startedUnits();
        sourceProgress = source.progress();
    }

    /** 宿主每轮发布进度；WAIT 期间继续发布节流窗口内积累的变化。 */
    public void publishProgress() {
        boolean countsChanged = completedCells != notifiedCells || totalCells != notifiedTotal
            || capturedEntities != notifiedEntities
            || startedUnits != notifiedStartedUnits
            || completedUnits != notifiedCompletedUnits
            || finalizeRevision != notifiedFinalizeRevision;
        boolean waitingChanged = waiting != notifiedWaiting;
        if (!countsChanged && !waitingChanged) return;
        long now = System.nanoTime();
        if (!waitingChanged && !terminal() && now - notifiedAt < PROGRESS_INTERVAL_NANOS) return;
        notifiedCells = completedCells;
        notifiedTotal = totalCells;
        notifiedEntities = capturedEntities;
        notifiedStartedUnits = startedUnits;
        notifiedCompletedUnits = completedUnits;
        notifiedFinalizeRevision = finalizeRevision;
        notifiedWaiting = waiting;
        notifiedAt = now;
        listener.changed(this, null);
    }

    public BlueprintIdentity identity() {
        return identity;
    }

    public String failureMessage() {
        return failure == null ? "" : failure.toString();
    }

    public String finalizeProgress() {
        return finalizeProgress;
    }

    public boolean terminal() {
        return state == State.COMPLETE || state == State.CANCELLED || state == State.FAILED;
    }

    public void cancel() {
        cancelled.set(true);
        budget.forget(this);
        scheduler.wake(this);
    }

    /** 文件收尾完成信号，涵盖执行器拒绝后转交公共线程池的清理。 */
    public java.util.concurrent.CompletableFuture<Void> closedCompletion() {
        return closedCompletion;
    }

    public String status() {
        return state + "，批次="
            + batches
            + "，采集="
            + sourceProgress
            + "，等待="
            + waiting.diagnostic
            + "，单元前沿="
            + completedUnits
            + "/"
            + startedUnits
            + "，采集段="
            + collectedSegments
            + "，每批段峰值="
            + segmentPeak
            + "，快照bytes="
            + snapshotBytes.get()
            + "，快照峰值bytes="
            + snapshotPeak
            + "，在途写批峰值="
            + pendingPeak
            + "，交叠采集次数="
            + overlappedCollects
            + "，共享预留bytes="
            + budget.used()
            + "/"
            + budget.limit()
            + "，共享预留峰值bytes="
            + budget.peak()
            + "，后台页引用bytes="
            + (assembler == null ? 0 : assembler.pageReferenceBytes())
            + "，后台会话="
            + budget.sessions()
            + "/"
            + budget.sessionLimit()
            + "，会话等待作业="
            + budget.sessionWaiting()
            + "，额度等待作业="
            + budget.waiting()
            + "，蓝图="
            + identity
            + "，错误="
            + failureMessage()
            + "，总耗时ns="
            + (terminal() ? elapsedNanos : System.nanoTime() - startedAt)
            + "，采集累计ns="
            + collectNanos
            + "，最长采集ns="
            + maxCollectNanos
            + "，后台处理累计ns="
            + backgroundNanos
            + "，尾阶段="
            + finalizeProgress
            + "，尾片="
            + finalizeSteps
            + "，尾累计ns="
            + finalizeNanos
            + "，最长尾片ns="
            + maxFinalizeNanos;
    }

    public static final class SnapshotSpaceException extends IOException {

        public SnapshotSpaceException(String message) {
            super(message);
        }
    }

    private void stage(State next) {
        if (state == next) return;
        if (next == State.COMPLETE || next == State.CANCELLED || next == State.FAILED)
            elapsedNanos = System.nanoTime() - startedAt;
        state = next;
        listener.changed(this, null);
    }

    private SnapshotBatch collect(long deadline, long availableBytes) throws IOException {
        long start = System.nanoTime();
        try {
            return source.collect(deadline, availableBytes);
        } finally {
            long elapsed = System.nanoTime() - start;
            collectNanos += elapsed;
            maxCollectNanos = Math.max(maxCollectNanos, elapsed);
        }
    }

    private Future<BlueprintIdentity> submit(Callable<BlueprintIdentity> action) {
        java.util.concurrent.FutureTask<BlueprintIdentity> task = new java.util.concurrent.FutureTask<BlueprintIdentity>(
            () -> {
                // 后台在下一排队批启动前发布失败并标记取消。
                long start = System.nanoTime();
                try {
                    return action.call();
                } catch (Exception | Error error) {
                    recordCleanupFailure(error);
                    cancelled.set(true);
                    throw error;
                } finally {
                    backgroundNanos += System.nanoTime() - start;
                }
            }) {

            @Override
            protected void done() {
                activeTasks.decrementAndGet();
                if (rejectedCleanup) cleanupRejected();
                scheduler.wake(CaptureJob.this);
            }
        };
        // 交出任务前登记活动计数；执行器拒绝时由宿主回收计数与快照额度。
        activeTasks.incrementAndGet();
        try {
            executor.execute(task);
        } catch (RuntimeException error) {
            activeTasks.decrementAndGet();
            throw error;
        }
        return task;
    }

    private void receive(Future<BlueprintIdentity> task) {
        try {
            BlueprintIdentity result = task.get();
            if (result != null) identity = result;
        } catch (InterruptedException error) {
            Thread.currentThread()
                .interrupt();
            recordCleanupFailure(error);
            cancelled.set(true);
        } catch (ExecutionException error) {
            recordCleanupFailure(error.getCause());
            cancelled.set(true);
        } catch (CancellationException error) {
            recordCleanupFailure(error);
            cancelled.set(true);
        }
    }

    private void closeSource() {
        if (sourceClosed) return;
        sampleProgress();
        sourceClosed = true;
        try {
            source.close();
        } catch (IOException | RuntimeException error) {
            recordCleanupFailure(error);
            cancelled.set(true);
        }
    }

    private void reserveSnapshot(long bytes) {
        snapshotPeak = Math.max(snapshotPeak, snapshotBytes.addAndGet(bytes));
    }

    private void releaseSnapshot(long bytes) {
        snapshotBytes.addAndGet(-bytes);
        budget.release(bytes);
    }

    @Override
    public JobStep advance(long deadline) {
        try {
            return advanceStep(deadline);
        } finally {
            // collect 返回 null 时也可能已推进实体扫描，进度统一在此采样。
            sampleProgress();
            publishProgress();
        }
    }

    private JobStep advanceStep(long deadline) {
        if (terminal()) return JobStep.DONE;
        // 按提交序回收已结束批次，首批处理期间仍可采集第二批。
        while (!pending.isEmpty() && pending.peekFirst()
            .isDone()) receive(pending.removeFirst());
        if (finishing) {
            if (rejectedCleanup) {
                cleanupRejected();
                return terminal() ? JobStep.DONE : JobStep.WAIT;
            }
            if (finalizing != null && finalizing.isDone()) {
                receive(finalizing);
                finalizing = null;
                waiting = Waiting.NONE;
                stage(identity != null ? State.COMPLETE : failure != null ? State.FAILED : State.CANCELLED);
                listener.changed(this, failure);
                return JobStep.DONE;
            }
            waiting = Waiting.FINALIZING;
            return JobStep.WAIT;
        }
        if (System.nanoTime() >= deadline) return JobStep.CONTINUE;
        try {
            if (cancelled.get() || sourceClosed || source.finished()) {
                budget.forget(this);
                closeSource();
                // 普通结束先回收全部写批，stop 通过同一串行队列衔接收尾。
                if (!pending.isEmpty()) {
                    waiting = Waiting.BACKGROUND;
                    return JobStep.WAIT;
                }
                finishing = true;
                waiting = Waiting.FINALIZING;
                finalizing = startFinalizing();
                return JobStep.WAIT;
            }
            if (pending.size() >= MAX_PENDING_BATCHES) {
                waiting = Waiting.BACKGROUND;
                return JobStep.WAIT;
            }
            if (!budget.acquireSession(this)) {
                waiting = Waiting.SESSION;
                return JobStep.WAIT;
            }
            waiting = Waiting.CAPTURING;
            long limit = budget.limit();
            minimumBytes = Math.min(minimumBytes, limit);
            // 普通批给交叠批保留余量；单格确需更大快照时允许占用完整动态额度。
            long reserved = budget.acquire(this, minimumBytes, Math.max(minimumBytes, limit / 2));
            if (reserved == 0) {
                waiting = Waiting.SNAPSHOT;
                return JobStep.WAIT;
            }
            reserveSnapshot(reserved);
            if (cancelled.get()) {
                releaseSnapshot(reserved);
                return JobStep.CONTINUE;
            }
            SnapshotBatch batch;
            if (activeTasks.get() > 0) overlappedCollects++;
            try {
                batch = collect(deadline, reserved);
            } catch (SnapshotSpaceException e) {
                releaseSnapshot(reserved);
                if (reserved >= budget.limit()) throw e;
                // 单格快照需要更大额度时释放本次预留，登记等待完整额度后重读。
                minimumBytes = budget.limit();
                waiting = Waiting.CELL_SNAPSHOT;
                long retry = budget.acquire(this, minimumBytes);
                if (retry != 0) {
                    reserveSnapshot(retry);
                    releaseSnapshot(retry);
                    return JobStep.CONTINUE;
                }
                return JobStep.WAIT;
            } catch (IOException | RuntimeException e) {
                releaseSnapshot(reserved);
                throw e;
            }
            if (batch == null) {
                releaseSnapshot(reserved);
                waiting = Waiting.TIME_BUDGET;
                return JobStep.CONTINUE;
            }
            long occupied;
            try {
                occupied = batch.occupiedBytes();
                if (occupied <= 0 || occupied > reserved) throw new IllegalStateException("平台快照超过预留额度");
            } catch (RuntimeException error) {
                try {
                    batch.release();
                } catch (RuntimeException cleanup) {
                    error.addSuppressed(cleanup);
                } finally {
                    releaseSnapshot(reserved);
                }
                throw error;
            }
            java.util.List<SnapshotBatch> segments = new java.util.ArrayList<>();
            segments.add(batch);
            try {
                // 页组织存储，段数约束单个后台任务；同一宿主轮次可连续填满两个批位。
                while (segments.size() < MAX_SEGMENTS && !cancelled.get()
                    && !source.finished()
                    && occupied < reserved
                    && System.nanoTime() < deadline) {
                    SnapshotBatch next;
                    try {
                        next = collect(deadline, reserved - occupied);
                    } catch (SnapshotSpaceException space) {
                        break;
                    }
                    if (next == null) break;
                    segments.add(next);
                    long bytes = next.occupiedBytes();
                    if (bytes <= 0 || bytes > reserved - occupied) throw new IllegalStateException("平台快照超过剩余预留额度");
                    occupied = Math.addExact(occupied, bytes);
                }
                collectedSegments = Math.addExact(collectedSegments, segments.size());
                segmentPeak = Math.max(segmentPeak, segments.size());
            } catch (IOException | RuntimeException error) {
                try {
                    releaseSegments(segments);
                } catch (RuntimeException cleanup) {
                    error.addSuppressed(cleanup);
                } finally {
                    releaseSnapshot(reserved);
                }
                throw error;
            }
            final long held = occupied;
            releaseSnapshot(reserved - occupied);
            minimumBytes = 512;
            waiting = Waiting.BACKGROUND;
            if (cancelled.get()) {
                releaseBatch(segments, held);
                return JobStep.CONTINUE;
            }
            try {
                batches = Math.incrementExact(batches);
                stage(State.WRITING);
                pending.addLast(submit(() -> {
                    try {
                        if (!cancelled.get()) {
                            if (writer == null) {
                                writer = factory.open();
                                assembler = new ContentAssembler(writer);
                            }
                            for (SnapshotBatch segment : segments) {
                                if (cancelled.get()) break;
                                interpreter.accept(segment, assembler);
                                completedUnits = Math.max(completedUnits, segment.completedUnits());
                            }
                        }
                        return null;
                    } catch (IOException | RuntimeException | Error error) {
                        // 先发布失败并取消，再释放额度，使唤醒后的宿主直接进入收尾。
                        recordCleanupFailure(error);
                        cancelled.set(true);
                        throw error;
                    } finally {
                        releaseBatch(segments, held);
                    }
                }));
                pendingPeak = Math.max(pendingPeak, pending.size());
            } catch (RuntimeException e) {
                releaseBatch(segments, held);
                throw e;
            }
            return JobStep.CONTINUE;
        } catch (IOException | RuntimeException e) {
            recordCleanupFailure(e);
            cancelled.set(true);
            if (e instanceof java.util.concurrent.RejectedExecutionException) {
                rejectCleanup();
                return terminal() ? JobStep.DONE : JobStep.WAIT;
            }
            return JobStep.CONTINUE;
        }
    }

    private void releaseBatch(java.util.List<SnapshotBatch> segments, long held) {
        try {
            releaseSegments(segments);
        } catch (RuntimeException | Error error) {
            recordCleanupFailure(error);
            cancelled.set(true);
            throw error;
        } finally {
            releaseSnapshot(held);
        }
    }

    private static void releaseSegments(java.util.List<SnapshotBatch> segments) {
        RuntimeException failure = null;
        for (SnapshotBatch segment : segments) try {
            segment.release();
        } catch (RuntimeException error) {
            if (failure == null) failure = error;
            else failure.addSuppressed(error);
        }
        segments.clear();
        if (failure != null) throw failure;
    }

    /** 先在宿主关闭 Source，再发布拒绝状态；最后一个已接纳任务与宿主复查竞争唯一清理者。 */
    private void rejectCleanup() {
        cancelled.set(true);
        budget.forget(this);
        closeSource();
        finishing = true;
        waiting = Waiting.FINALIZING;
        rejectedCleanup = true;
        cleanupRejected();
    }

    private void cleanupRejected() {
        // done 回调通过原子计数判断清理时机，Future 队列归宿主管理。
        if (activeTasks.get() != 0 || !rejectionCleaned.compareAndSet(false, true)) return;
        // 全部任务退出后，唯一清理者将封口 I/O 转交公共线程池。
        ForkJoinPool.commonPool()
            .execute(() -> {
                try {
                    cleanupBackground();
                } catch (IOException | RuntimeException | Error error) {
                    recordCleanupFailure(error);
                } finally {
                    waiting = Waiting.NONE;
                    try {
                        stage(identity != null ? State.COMPLETE : State.FAILED);
                        listener.changed(this, failure);
                    } finally {
                        scheduler.wake(this);
                    }
                }
            });
    }

    private synchronized void recordCleanupFailure(Throwable error) {
        if (failure == null) failure = error;
        else if (failure != error) {
            for (Throwable suppressed : failure.getSuppressed()) if (suppressed == error) return;
            failure.addSuppressed(error);
        }
    }

    private Future<BlueprintIdentity> startFinalizing() {
        java.util.concurrent.CompletableFuture<BlueprintIdentity> result = new java.util.concurrent.CompletableFuture<>();
        class Slice implements Runnable {

            @Override
            public void run() {
                long started = System.nanoTime();
                try {
                    if (finishBackground(System.nanoTime() + Math.max(1, backgroundBudget.getAsLong())))
                        result.complete(identity);
                    else executor.execute(this); // 排到共享工作者尾部，让其它捕获继续交付。
                } catch (Throwable error) {
                    if (publication != null && publication.publishedIdentity() != null)
                        identity = publication.publishedIdentity();
                    recordCleanupFailure(error);
                    cancelled.set(true);
                    try {
                        cleanupBackground();
                    } catch (IOException | RuntimeException cleanup) {
                        recordCleanupFailure(cleanup);
                    }
                    result.completeExceptionally(error);
                    if (error instanceof Error) throw (Error) error;
                } finally {
                    long elapsed = System.nanoTime() - started;
                    finalizeSteps++;
                    finalizeNanos += elapsed;
                    maxFinalizeNanos = Math.max(maxFinalizeNanos, elapsed);
                    scheduler.wake(CaptureJob.this);
                }
            }
        }
        result.whenComplete((value, error) -> scheduler.wake(this));
        try {
            executor.execute(new Slice());
        } catch (java.util.concurrent.RejectedExecutionException error) {
            recordCleanupFailure(error);
            cancelled.set(true);
            rejectCleanup();
            result.completeExceptionally(error);
        }
        return result;
    }

    private boolean finishBackground(long deadline) throws IOException {
        if (cancelled.get()) {
            cleanupBackground();
            return true;
        }
        if (writer == null) throw new IOException("捕获未产生空间页");
        if (!assemblyFinished) {
            assembler.finish();
            assemblyFinished = true;
        }
        Path body = writer.finish(deadline, () -> !cancelled.get());
        finalizeProgress = writer.finishProgress();
        finalizeRevision = writer.finishRevision();
        if (cancelled.get()) {
            cleanupBackground();
            return true;
        }
        if (body == null) return false;
        if (publication == null) {
            stage(State.PUBLISHING);
            publication = library.beginPublish(body, request);
        }
        BlueprintIdentity published = publication.advance(deadline, () -> !cancelled.get());
        finalizeProgress = publication.progress();
        finalizeRevision = writer.finishRevision() + publication.revision();
        if (published != null) {
            identity = published;
            cleanupBackground();
            return true;
        }
        if (cancelled.get()) {
            cleanupBackground();
            return true;
        }
        return false;
    }

    private void cleanupBackground() throws IOException {
        if (!backgroundFinished.compareAndSet(false, true)) return;
        IOException failure = null;
        try {
            if (publication != null) try {
                publication.close();
            } catch (IOException | RuntimeException error) {
                failure = error instanceof IOException ? (IOException) error : new IOException("捕获发布收尾失败", error);
            } finally {
                publication = null;
            }
            if (writer != null) try {
                writer.close();
            } catch (IOException | RuntimeException error) {
                IOException close = error instanceof IOException ? (IOException) error
                    : new IOException("捕获写入收尾失败", error);
                if (failure == null) failure = close;
                else failure.addSuppressed(close);
            } finally {
                writer = null;
            }
            try {
                if (assembler != null) assembler.discard();
            } catch (RuntimeException error) {
                IOException close = new IOException("捕获组装资料释放失败", error);
                if (failure == null) failure = close;
                else failure.addSuppressed(close);
            } finally {
                assembler = null;
            }
            try {
                deleteTemporary(temporary);
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
            if (failure != null) throw failure;
        } finally {
            try {
                budget.releaseSession(this);
            } finally {
                closedCompletion.complete(null);
            }
        }
    }

    public static void deleteTemporary(Path directory) throws IOException {
        if (!Files.exists(directory)) return;
        try (DirectoryStream<Path> children = Files.newDirectoryStream(directory)) {
            for (Path child : children) {
                if (Files.isDirectory(child)) deleteTemporary(child);
                else Files.delete(child);
            }
        }
        Files.delete(directory);
    }

    /** 服务器退出时由宿主关闭 Source，后台在途任务结束后接续清理。 */
    public void stop() throws IOException {
        cancel();
        closeSource();
        if (!finishing && !terminal()) {
            finishing = true;
            waiting = Waiting.FINALIZING;
            try {
                // 收尾排在两个写批之后，共用串行队列保证资源交接顺序。
                finalizing = startFinalizing();
            } catch (java.util.concurrent.RejectedExecutionException error) {
                recordCleanupFailure(error);
                rejectCleanup();
            }
        }
    }
}
