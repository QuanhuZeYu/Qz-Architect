package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.function.LongSupplier;

import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Diagnostic;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Stage;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.State;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;

/**
 * 生存建造按既定顺序流式施工，两批资料共享后台所有者和快照额度。
 * 事前准入、预扣、执行与结算在同一宿主机会完成；单项问题继续，停止只清理资料。
 */
public final class BuildJob implements JobScheduler.Job {

    public enum CloseReason {
        NONE,
        COMPLETED,
        PARTIAL,
        STOPPED,
        FAILED
    }

    /** 已准入的完成页视图；宿主访问不产生磁盘 I/O，批次释放时归还页。 */
    public interface Completion extends AutoCloseable {
        boolean done();
        void complete();
        /** 记录动作已触达但剩余量需现场核对，不把未知记为完成。 */
        default void uncertain() {}
        default boolean uncertainState() { return false; }
        @Override
        void close();
    }

    public static final class Work {

        public final long ordinal, bytes;
        public final ConstructionData.Target target;
        public final ContentRecord content;
        public final ConstructionCapability capability;
        public final Completion completion;

        public Work(long ordinal, ConstructionData.Target target, ContentRecord content,
            ConstructionCapability capability, long bytes) {
            this(ordinal, target, content, capability, bytes, null);
        }

        public Work(long ordinal, ConstructionData.Target target, ContentRecord content,
            ConstructionCapability capability, long bytes, Completion completion) {
            this.completion = completion;
            this.ordinal = ordinal;
            this.target = Objects.requireNonNull(target);
            this.content = Objects.requireNonNull(content);
            this.capability = capability;
            this.bytes = bytes;
        }
    }

    public static final class Segment {

        public final List<Work> rows;
        public final long bytes, minimum, total, skipped, references;
        public final boolean exhausted;

        public Segment(List<Work> rows, long bytes, long minimum, boolean exhausted, long total, long skipped,
            long references) {
            this.rows = Collections.unmodifiableList(rows);
            this.bytes = bytes;
            this.minimum = minimum;
            this.exhausted = exhausted;
            this.total = total;
            this.skipped = skipped;
            this.references = references;
        }
    }

    /** 单一后台拥有来源；资料发布后由宿主持有至批末，后台只准备后续资料。 */
    public interface Backend {

        void open() throws IOException;

        default void checkpoint() throws IOException {}
        default boolean ready() { return true; }
        default void onReady(Runnable wake) {}

        long rows();

        /** skipped/references 是本片增量，total 是最新总量；空片允许原后台按预算续进。 */
        Segment next(long available, long workNanos) throws IOException;

        void cancel();

        void close() throws IOException;
    }

    /** 宿主权威容器端口；未知世界结果保留预扣，仅确定未使用的材料由 settle 返还。 */
    public interface Materials {

        boolean available(ConstructionCapability.Action action);

        void debit(ConstructionCapability.Action action);

        void settle(ConstructionCapability.Action action, ConstructionCapability.Outcome outcome);
    }

    public interface Listener {

        void changed(BuildJob job);

        default void problem(BuildJob job, Work item, Throwable error) {}
    }

    private static final class Batch {

        long held, minimum = 512, readTotal = -1, readSkipped, readReferences;
        Segment segment;
        int cursor;
        RestoreWorkerLane.Ticket<Segment> reading;
    }

    public final InstanceFacts facts;
    public final RoundProgress progress;
    private final ConstructionCapability.Source source;
    private final Backend backend;
    private final BuildExecutor executor;
    private final JobScheduler scheduler;
    private final SnapshotBudget budget;
    private final Listener listener;
    private final ConstructionMeasurement measurement;
    private final LongSupplier readBudget;
    private final RestoreWorkerLane lane;
    private final Thread host = Thread.currentThread();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private RestoreWorkerLane.Ticket<Void> opening, cleanup;
    private Batch active, preparing;
    private boolean opened, exhausted, buildOn, sourceClosed, dirty, flushing;
    private long processed, missing, conflicts, unsupported, problems, references;
    private long batches, prefetchBatches, hostWhileBackgroundSteps;
    private long readHint = 512, maximumBatchRows, maximumBatchBytes;
    private long readTickets, readSlices, readContinuations, emptyReadSlices;
    private String firstMaterialUsageYield = "";
    private volatile State state = State.RUNNING;
    private CloseReason closeReason = CloseReason.NONE;
    private volatile Throwable failure;
    private boolean detached;
    private Diagnostic firstProblem;
    private static final int MAX_BLOCKED_GROUPS = 32;
    private final java.util.Map<String, BlockedGroup> blockedGroups = new java.util.LinkedHashMap<>();
    private long otherBlocked, unlocated;
    private ConstructionReport report;

    private static final class BlockedGroup {

        final ConstructionData.Status status;
        final String identity, reason;
        final long x, y, z;
        final long[] world;
        long count;

        BlockedGroup(ConstructionData.Status status, String identity, String reason, ConstructionData.Target target,
            InstanceFacts facts) {
            this.status = status;
            this.identity = identity;
            this.reason = reason;
            x = target.x;
            y = target.y;
            z = target.z;
            world = ConstructionIssue.locate(facts.transform, target);
        }

        ConstructionIssue snapshot() {
            return new ConstructionIssue(status, identity, reason, count, x, y, z, world);
        }
    }

    public BuildJob(InstanceFacts facts, ConstructionCapability.Source source, Backend backend, Materials materials,
        ConstructionExecution execution,
        RoundProgress progress, ExecutorService worker, JobScheduler scheduler, SnapshotBudget budget,
        Listener listener, ConstructionMeasurement measurement, LongSupplier readBudget) {
        this.facts = facts;
        this.source = Objects.requireNonNull(source);
        this.backend = Objects.requireNonNull(backend);
        backend.onReady(() -> scheduler.wake(this));
        Objects.requireNonNull(materials);
        Objects.requireNonNull(execution);
        this.progress = Objects.requireNonNull(progress);
        this.scheduler = Objects.requireNonNull(scheduler);
        this.budget = Objects.requireNonNull(budget);
        this.listener = Objects.requireNonNull(listener);
        this.measurement = Objects.requireNonNull(measurement);
        this.readBudget = Objects.requireNonNull(readBudget);
        lane = new RestoreWorkerLane(worker, measurement, () -> scheduler.wake(this));
        source.onUpdateProblem(error -> {
            problems = Math.incrementExact(problems);
            if (firstProblem == null) firstProblem = Diagnostic.exception(Diagnostic.Kind.ITEM, "宿主更新", error);
            if (closeReason == CloseReason.COMPLETED) closeReason = CloseReason.PARTIAL;
            dirty = true;
        });
        MaterialUsage usage = new MaterialUsage(this.budget, this, this.readBudget.getAsLong());
        executor = new BuildExecutor(source, materials, execution, progress, measurement, new BuildExecutor.Listener() {
            @Override
            public void blocked(ConstructionData.Status status, Work item, String reason) {
                BuildJob.this.blocked(status, item, reason);
            }
            @Override
            public void problem(Work item, Throwable error) { BuildJob.this.problem(item, error); }
        }, usage);
    }

    public State state() {
        return state;
    }

    public boolean settled() {
        return closed.isDone();
    }

    public Throwable failure() {
        return failure;
    }

    public ConstructionStatus status() {
        State current = state;
        long rows = progress.rows(), completed = progress.completed();
        List<Diagnostic> diagnostics = new ArrayList<>(2);
        if (firstProblem != null) diagnostics.add(firstProblem);
        if (failure != null) diagnostics.add(Diagnostic.exception(Diagnostic.Kind.FAILURE, "", failure));
        ConstructionStatus.Statistics statistics = new ConstructionStatus.Statistics(
            completed,
            executor.placedActions,
            executor.satisfiedOnCheck,
            missing,
            conflicts,
            unsupported,
            problems,
            references,
            materialUsage());
        Stage stage = current == State.STOPPING ? Stage.CLOSING
            : current.busy() ? (opened ? Stage.BUILDING : Stage.PREPARING) : Stage.FINISHED;
        return new ConstructionStatus(
            facts.id,
            ConstructionStatus.Mode.SURVIVAL,
            current,
            stage,
            processed,
            rows,
            statistics,
            diagnostics,
            current.busy() ? null : report);
    }

    public long processed() {
        return processed;
    }

    public List<ConstructionIssue> blockedIssues() {
        if (!state.busy()) return report.issues;
        List<ConstructionIssue> result = new ArrayList<>(blockedGroups.size());
        for (BlockedGroup group : blockedGroups.values()) result.add(group.snapshot());
        return Collections.unmodifiableList(result);
    }

    public long otherBlocked() {
        return otherBlocked;
    }

    public String resultSummary() {
        return "processed=" + processed
            + " total="
            + progress.rows()
            + " placedActions="
            + executor.placedActions
            + " satisfiedOnCheck="
            + executor.satisfiedOnCheck
            + " missing="
            + missing
            + " conflicts="
            + conflicts
            + " unsupported="
            + unsupported
            + " problems="
            + problems
            + " references="
            + references
            + " materialUsageRows="
            + materialUsage().rows
            + " materialUsageLimited="
            + materialUsage().limited
            + " materialUsageOverflow="
            + materialUsage().overflow
            + " materialUsageRevision="
            + materialUsage().revision
            + " closeReason="
            + closeReason;
    }

    public CloseReason closeReason() {
        return closeReason;
    }

    public MaterialUsage.Snapshot materialUsage() {
        return executor.materialUsage.snapshot();
    }

    public boolean materialTotalsAvailable() {
        return materialUsage().materialTotalsAvailable;
    }

    /** 兼容单完整材料身份的累计量；可用性为 false 时返回 0，不得当作混合总量。 */
    public long usedMaterials() {
        MaterialUsage.Snapshot usage = materialUsage();
        return usage.materialTotalsAvailable ? usage.valueAt(0).used : 0;
    }

    /** 与 usedMaterials 相同，调用方须先检查 materialTotalsAvailable。 */
    public long returnedMaterials() {
        MaterialUsage.Snapshot usage = materialUsage();
        return usage.materialTotalsAvailable ? usage.valueAt(0).returned : 0;
    }

    public void build() {
        if (state != State.RUNNING) throw new IllegalStateException("作业已结束");
        buildOn = true;
        dirty = true;
        scheduler.wake(this);
    }

    public void stop() {
        if (state != State.RUNNING) return;
        if (closeReason == CloseReason.NONE) closeReason = CloseReason.STOPPED;
        state = State.STOPPING;
        buildOn = false;
        backend.cancel();
        dirty = true;
        scheduler.wake(this);
    }

    private boolean checkpointRequested;
    private RestoreWorkerLane.Ticket<Void> checkpoint;

    public void checkpoint() {
        if (settled() || detached) return;
        checkpointRequested = true;
        scheduler.wake(this);
    }

    public void refreshMeasurement() {
        measurement.stamp();
    }

    private <T> T receive(RestoreWorkerLane.Ticket<T> ticket) throws InterruptedException, ExecutionException {
        lane.accepted(ticket);
        return ticket.result.get();
    }

    /** 票据终结后读取后台增量，异常和取消也保留此前已完成片段的分类结果。 */
    private Segment receiveReading(Batch batch) throws InterruptedException, ExecutionException {
        RestoreWorkerLane.Ticket<Segment> ticket = batch.reading;
        batch.reading = null;
        try {
            return receive(ticket);
        } finally {
            publishReading(batch);
        }
    }

    private void publishReading(Batch batch) {
        if (batch.readTotal < 0) return;
        long nextProcessed = Math.addExact(processed, batch.readSkipped),
            nextUnsupported = Math.addExact(unsupported, batch.readSkipped);
        long nextUnlocated = Math.addExact(unlocated, batch.readSkipped);
        long nextReferences = Math.addExact(references, batch.readReferences);
        progress.published(batch.readTotal);
        processed = nextProcessed;
        unsupported = nextUnsupported;
        unlocated = nextUnlocated;
        references = nextReferences;
        batch.readTotal = -1;
        batch.readSkipped = 0;
        batch.readReferences = 0;
        dirty = true;
    }

    @Override
    public JobStep advance(long deadline) {
        if (Thread.currentThread() != host) throw new IllegalStateException("生存建造只能在服务器宿主线程推进");
        if (settled() || detached) return JobStep.DONE;
        long started = measurement.stamp();
        try {
            if (flushing) {
                if (!source.flush(deadline)) return JobStep.CONTINUE;
                flushing = false;
            }
            JobStep step;
            do {
                step = advanceOne(deadline);
            } while (step == JobStep.CONTINUE && System.nanoTime() < deadline);
            if (!sourceClosed && source.pendingUpdates()) {
                flushing = !source.flush(deadline);
                if (flushing) return JobStep.CONTINUE;
            }
            return step;
        } catch (IOException error) {
            flushing = false;
            failed(error);
            return JobStep.CONTINUE;
        } finally {
            // 同一宿主机会保留区块占用，逐格读写继续复核现场；让出前统一归还平台资源。
            if (!sourceClosed && !source.pendingUpdates()) try {
                source.release();
            } catch (RuntimeException error) {
                failed(error);
            }
            if (dirty) {
                dirty = false;
                listener.changed(this);
            }
            measurement.host(started);
            if (settled()) measurement.finish(state.name(), diagnostics());
        }
    }

    private JobStep advanceOne(long deadline) {
        try {
            if (settled() || detached) return JobStep.DONE;
            if (checkpoint != null && checkpoint.result.isDone()) {
                RestoreWorkerLane.Ticket<Void> saved = checkpoint;
                checkpoint = null;
                receive(saved);
            }
            if (checkpointRequested && checkpoint == null && opened && state == State.RUNNING) {
                checkpointRequested = false;
                checkpoint = lane.submit(() -> { backend.checkpoint(); return null; }, v -> false, 2, true, false);
            }
            if (state == State.STOPPING) return closeStep(deadline);
            if (!buildOn) return JobStep.WAIT;
            if (!opened) {
                if (opening == null) {
                    if (!budget.acquireSession(this)) return JobStep.WAIT;
                    opening = lane.submit(() -> {
                        backend.open();
                        return null;
                    }, v -> false, 0, false, false);
                }
                if (!opening.result.isDone()) return JobStep.WAIT;
                RestoreWorkerLane.Ticket<Void> ticket = opening;
                opening = null;
                receive(ticket);
                opened = true;
                progress.published(backend.rows());
                dirty = true;
            }
            if (System.nanoTime() >= deadline) return JobStep.CONTINUE;
            if (preparing != null && preparing.reading != null && preparing.reading.result.isDone()) {
                Segment segment = receiveReading(preparing);
                if (segment.bytes < 0 || segment.bytes > preparing.held) throw new IOException("生存建造批次额度无效");
                budget.release(preparing.held - segment.bytes);
                preparing.held = segment.bytes;
                preparing.minimum = Math.max(1, segment.minimum);
                readHint = preparing.minimum;
                if (!segment.rows.isEmpty()) {
                    preparing.segment = segment;
                    batches++;
                    maximumBatchRows = Math.max(maximumBatchRows, segment.rows.size());
                    maximumBatchBytes = Math.max(maximumBatchBytes, segment.bytes);
                } else if (segment.exhausted) {
                    exhausted = true;
                    release(preparing);
                    preparing = null;
                }
            }
            if (active != null && active.cursor == active.segment.rows.size()) {
                boolean last = active.segment.exhausted;
                release(active);
                active = null;
                if (last) exhausted = true;
            }
            if (active == null && preparing != null && preparing.segment != null) {
                active = preparing;
                preparing = null;
            }
            // 第一批交给宿主后立即准备下一批；资料不足时只等待真实后台或额度通知。
            if (!exhausted && (active == null || !active.segment.exhausted)) prefetch();
            if (active != null) {
                if (preparing != null && preparing.reading != null) hostWhileBackgroundSteps++;
                if (!executor.advance(active.segment.rows.get(active.cursor), deadline)) return JobStep.CONTINUE;
                active.cursor++;
                processed = Math.incrementExact(processed);
                dirty = true;
                return JobStep.CONTINUE;
            }
            if (exhausted) {
                closeReason = progress.rows() == progress.completed() && problems == 0
                    ? CloseReason.COMPLETED : CloseReason.PARTIAL;
                stop();
                return JobStep.CONTINUE;
            }
            return JobStep.WAIT;
        } catch (InterruptedException error) {
            Thread.currentThread()
                .interrupt();
            failed(error);
            return JobStep.CONTINUE;
        } catch (ExecutionException error) {
            failed(error.getCause());
            return JobStep.CONTINUE;
        } catch (IOException | RuntimeException error) {
            failed(error);
            return JobStep.CONTINUE;
        }
    }

    private void prefetch() throws IOException {
        if (!backend.ready()) return;
        if (preparing == null) preparing = new Batch();
        if (preparing.reading != null || preparing.segment != null) return;
        // 实际读取优先于观测；配置收缩或大目标需要统计预留时，先终止观测并归还额度。
        if (preparing.minimum > budget.limit() - executor.materialUsage.reservedBytes()) {
            observeMaterialUsageYield("hard-fit");
            executor.materialUsage.yieldBudget();
        }
        long limit = budget.limit();
        if (preparing.minimum > limit) {
            throw new IOException("单个施工目标需要的内存过多，建造已停止",
                new IOException("建造工作区不足，需要 " + preparing.minimum + " 字节，上限 " + limit + " 字节"));
        }
        // 上一目标的下界只作温启动申请提示，真实硬门槛仍由当前目标声明。
        long maximum = Math.max(preparing.minimum,
            Math.max(limit / 2, Math.min(readHint, limit)));
        if (preparing.held < preparing.minimum) {
            long added = budget.acquire(
                this,
                preparing.minimum - preparing.held,
                Math.max(preparing.minimum - preparing.held, maximum - preparing.held));
            // 预取与活动批次暂时争用额度时，先消费活动批次；释放其预留后再申请。
            if (added == 0 && active == null && executor.materialUsage.reservedBytes() != 0) {
                observeMaterialUsageYield("acquire-zero");
                executor.materialUsage.yieldBudget();
                added = budget.acquire(this, preparing.minimum - preparing.held,
                    Math.max(preparing.minimum - preparing.held, maximum - preparing.held));
            }
            if (added == 0) return;
            preparing.held = Math.addExact(preparing.held, added);
        }
        Batch batch = preparing;
        final long held = batch.held;
        readTickets++;
        // 空片可持有共同组成游标；其bytes是本片当前保留值，续片覆盖而不重复累计。
        batch.reading = lane.submit(() -> {
            readSlices++;
            Segment segment = backend.next(held, Math.max(1, readBudget.getAsLong()));
            if (segment.bytes < 0 || segment.bytes > held || !segment.rows.isEmpty() && segment.bytes == 0)
                throw new IOException("生存建造批次额度无效");
            if (segment.rows.isEmpty()) emptyReadSlices++;
            long skipped = Math.addExact(batch.readSkipped, segment.skipped),
                references = Math.addExact(batch.readReferences, segment.references);
            batch.readTotal = segment.total;
            batch.readSkipped = skipped;
            batch.readReferences = references;
            return new Segment(
                segment.rows,
                segment.bytes,
                segment.minimum,
                segment.exhausted,
                segment.total,
                skipped,
                references);
        }, segment -> {
            boolean again = state == State.RUNNING && backend.ready() && !segment.exhausted
                && segment.rows.isEmpty()
                && Math.max(1, segment.minimum) <= held;
            if (again) readContinuations++;
            return again;
        }, 1, false, false);
        if (active != null) prefetchBatches++;
    }

    /** 仅在既有效率采样开启时保留首个退让的标量事实；不影响原额度裁决或持有批次对象。 */
    private void observeMaterialUsageYield(String reason) {
        if (!firstMaterialUsageYield.isEmpty() || measurement.stamp() == 0) return;
        firstMaterialUsageYield = "materialUsageYield=" + reason
            + " yieldBudgetLimit=" + budget.limit()
            + " yieldBudgetUsed=" + budget.used()
            + " yieldUsageReserved=" + executor.materialUsage.reservedBytes()
            + " yieldUsageRows=" + executor.materialUsage.snapshot().rows
            + " yieldPreparingMinimum=" + preparing.minimum
            + " yieldPreparingHeld=" + preparing.held
            + " yieldActiveHeld=" + (active == null ? 0 : active.held)
            + " yieldActiveCursor=" + (active == null ? 0 : active.cursor)
            + " yieldActiveRows=" + (active == null || active.segment == null ? 0 : active.segment.rows.size())
            + " yieldPreparingReading=" + (preparing.reading != null)
            + " yieldReadHint=" + readHint;
    }

    private void blocked(ConstructionData.Status status, Work item, String reason) {
        String identity = bounded(
            item.target.interpretation == null ? item.content.contract : item.target.interpretation.identity,
            160);
        reason = bounded(reason, 256);
        String key = status + "\0" + identity + "\0" + reason;
        BlockedGroup group = blockedGroups.get(key);
        if (group == null && blockedGroups.size() < MAX_BLOCKED_GROUPS) {
            group = new BlockedGroup(status, identity, reason, item.target, facts);
            blockedGroups.put(key, group);
        }
        if (group == null) otherBlocked = Math.incrementExact(otherBlocked);
        else group.count = Math.incrementExact(group.count);
        if (status == ConstructionData.Status.NEEDED) missing = Math.incrementExact(missing);
        else if (status == ConstructionData.Status.CONFLICT) conflicts = Math.incrementExact(conflicts);
        else if (status == ConstructionData.Status.UNSUPPORTED) unsupported = Math.incrementExact(unsupported);
        else throw new IllegalArgumentException("未完成项状态无效");
    }

    private static String bounded(String value, int maximum) {
        if (value == null) return "";
        String text = value.replace('\r', ' ')
            .replace('\n', ' ');
        return text.length() > maximum ? text.substring(0, maximum) : text;
    }

    private void problem(Work item, Throwable error) {
        problems = Math.incrementExact(problems);
        if (firstProblem == null) firstProblem = Diagnostic.exception(
            Diagnostic.Kind.ITEM,
            "(" + item.target.x + "," + item.target.y + "," + item.target.z + ") " + item.content.contract,
            error);
        // 单项故障可覆盖超大结构；保留有界样本，终态计数覆盖全部项目。
        if (problems <= MAX_BLOCKED_GROUPS) listener.problem(this, item, error);
    }

    private void failed(Throwable error) {
        recordFailure(error);
        state = State.STOPPING;
        buildOn = false;
        backend.cancel();
        dirty = true;
        scheduler.wake(this);
    }

    private void release(Batch batch) {
        if (batch.segment != null) for (Work row : batch.segment.rows)
            if (row.completion != null) row.completion.close();
        budget.release(batch.held);
        batch.held = 0;
        batch.segment = null;
    }

    /** 收尾排在已接纳的读取之后；未消费的批次仍归后台完成结果，成功或异常都归还其预留。 */
    private JobStep closeStep(long deadline) throws IOException, InterruptedException, ExecutionException {
        if (!sourceClosed) try {
            if (!source.flush(deadline)) return JobStep.CONTINUE;
        } catch (IOException error) {
            recordFailure(error);
        }
        if (opening != null) {
            if (!opening.result.isDone()) return JobStep.WAIT;
            RestoreWorkerLane.Ticket<Void> ticket = opening;
            opening = null;
            try {
                receive(ticket);
            } catch (ExecutionException error) {
                if (!(error.getCause() instanceof java.util.concurrent.CancellationException))
                    recordFailure(error.getCause());
            } catch (java.util.concurrent.CancellationException cancelled) {/* 停止后的开读取消。 */}
        }
        if (preparing != null && preparing.reading != null) {
            if (!preparing.reading.result.isDone()) return JobStep.WAIT;
            try {
                receiveReading(preparing);
            } catch (ExecutionException error) {
                if (!(error.getCause() instanceof java.util.concurrent.CancellationException)) throw error;
            } catch (java.util.concurrent.CancellationException cancelled) {/* 停止后的预取取消，仍归还整批预留。 */}
        }
        closeSource();
        if (cleanup == null) cleanup = lane.submit(() -> {
            backend.close();
            return null;
        }, v -> false, 2, false, true);
        if (!cleanup.result.isDone()) return JobStep.WAIT;
        RestoreWorkerLane.Ticket<Void> ticket = cleanup;
        cleanup = null;
        try {
            receive(ticket);
        } catch (ExecutionException error) {
            recordFailure(error.getCause());
        }
        if (active != null) {
            release(active);
            active = null;
        }
        if (preparing != null) {
            release(preparing);
            preparing = null;
        }
        finish();
        dirty = true;
        return JobStep.DONE;
    }

    public CompletableFuture<Void> shutdown() {
        if (settled() || detached) return closed;
        stop();
        detached = true;
        flushing = false;
        closeSource();
        if (active != null) {
            release(active);
            active = null;
        }
        // 空片会重新排队；先等读取票据终结再排尾，避免 close 在前而续片在后互等。
        // 宿主立即交还世界资源，预取额度保留到原后台安全退出。
        if (cleanup == null) {
            CompletableFuture<?> openingResult = opening == null ? CompletableFuture.completedFuture(null)
                : opening.result;
            CompletableFuture<?> readingResult = preparing == null || preparing.reading == null
                ? CompletableFuture.completedFuture(null)
                : preparing.reading.result;
            CompletableFuture<?> checkpointResult = checkpoint == null ? CompletableFuture.completedFuture(null)
                : checkpoint.result;
            CompletableFuture.allOf(openingResult, readingResult, checkpointResult)
                .whenComplete((ignored, error) -> {
                    cleanup = lane.submit(() -> {
                        try {
                            if (opening != null) shutdownResult(opening);
                            if (checkpoint != null) shutdownResult(checkpoint);
                            if (preparing != null && preparing.reading != null) {
                                shutdownResult(preparing.reading);
                                publishReading(preparing);
                            }
                        } finally {
                            try {
                                backend.close();
                            } finally {
                                if (preparing != null) {
                                    release(preparing);
                                    preparing = null;
                                }
                            }
                        }
                        return null;
                    }, v -> false, 2, false, true);
                    finishShutdown();
                });
        } else finishShutdown();
        return closed;
    }

    private void finishShutdown() {
        cleanup.result.whenComplete((value, error) -> {
            if (active != null) {
                release(active);
                active = null;
            }
            if (preparing != null) {
                release(preparing);
                preparing = null;
            }
            if (error != null) recordFailure(error);
            finish();
            measurement.finish(state.name(), diagnostics());
        });
    }

    private void shutdownResult(RestoreWorkerLane.Ticket<?> ticket) {
        try {
            ticket.result.join();
        } catch (java.util.concurrent.CompletionException error) {
            if (!(error.getCause() instanceof java.util.concurrent.CancellationException))
                recordFailure(error.getCause());
        } catch (java.util.concurrent.CancellationException cancelled) {/* 读取已按停止请求取消，资料由排尾释放。 */}
    }

    private void closeSource() {
        if (sourceClosed) return;
        sourceClosed = true;
        executor.materialUsage.close();
        try {
            source.shutdown();
        } catch (IOException | RuntimeException error) {
            recordFailure(error);
        }
        try {
            source.release();
        } catch (RuntimeException error) {
            recordFailure(error);
        }
        try {
            source.close();
        } catch (IOException | RuntimeException error) {
            recordFailure(error);
        }
    }

    private void recordFailure(Throwable error) {
        if (failure == null) failure = error;
        else if (failure != error) failure.addSuppressed(error);
        closeReason = CloseReason.FAILED;
    }

    private void finish() {
        executor.materialUsage.close();
        budget.forget(this);
        budget.releaseSession(this);
        // 仅在收尾后冻结一次；先写报告再发布 volatile 终态，正常结束和异步退出共用此处。
        report = new ConstructionReport(this, unlocated);
        state = failure != null ? State.FAILED
            : closeReason == CloseReason.STOPPED ? State.CANCELLED
                : closeReason == CloseReason.COMPLETED ? State.COMPLETE : State.COMPLETE_WITH_ERRORS;
        if (failure == null) closed.complete(null);
        else closed.completeExceptionally(failure);
    }

    private String diagnostics() {
        return "mode=SURVIVAL batches=" + batches
            + " prefetchBatches="
            + prefetchBatches
            + " maximumBatchRows="
            + maximumBatchRows
            + " maximumBatchBytes="
            + maximumBatchBytes
            + " readHint="
            + readHint
            + " readTickets="
            + readTickets
            + " readSlices="
            + readSlices
            + " readContinuations="
            + readContinuations
            + " emptyReadSlices="
            + emptyReadSlices
            + " hostWhileBackgroundSteps="
            + hostWhileBackgroundSteps
            + " "
            + resultSummary() + " " + source.diagnostics()
            + (firstMaterialUsageYield.isEmpty() ? "" : " " + firstMaterialUsageYield);
    }
}
