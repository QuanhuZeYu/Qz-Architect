package club.heiqi.qz_architect.blueprint.job;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import club.heiqi.qz_architect.blueprint.execution.ExecutionBudget;
import club.heiqi.qz_architect.blueprint.execution.WorkAdvance;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;

/**
 * 提交／查询控制／内部推进三能力面的可信装配：唯一作业登记与控制面。
 *
 * <p><b>能力隔离</b>：{@link JobHandle} 只给查询与控制，{@link JobDriver} 只供可信调度装配推进；
 * 外部拿不到驱动器，驱动器也替不了业务作业判成功或发布终态。</p>
 *
 * <p><b>owner 隔离</b>：submit、requestControl、subscribe 与 advance 只在构造时绑定的 owner 线程执行，
 * 且只做有界校验、登记或排队，不阻塞等待后台结果；其他线程的宿主入口应经消息投递调用它们。
 * snapshot 与句柄获取可从任意线程进行，读到的是最近一次发布的不可变快照（revision 识别水位）。</p>
 *
 * <p><b>来源租约</b>：放置提交在取得作业前先 {@link IndexedBlueprint#retain()} 独立副本交作业持有——
 * 调用者关闭自己的租约不终止作业；提交被拒与作业到达终态时登记处归还副本，调用者资源计数零变化。</p>
 */
public final class BlueprintJobBoard implements BlueprintJobs {

    /** 可信装配端口：把纯值请求变成业务作业；返回 null 表示绑定的宿主授权上下文拒绝本次提交。 */
    public interface JobFactory {
        BlueprintJob openCapture(CaptureRequest request);
        BlueprintJob openPlacement(PlacementRequest request);
    }

    private final Thread owner;
    private final int capacity;
    private final JobFactory factory;
    private final Map<JobId, Entry> entries = new LinkedHashMap<JobId, Entry>();

    public BlueprintJobBoard(int capacity, JobFactory factory) {
        if (capacity < 1) throw new IllegalArgumentException("Admission capacity must be positive");
        this.owner = Thread.currentThread();
        this.capacity = capacity;
        this.factory = Objects.requireNonNull(factory, "factory");
    }

    @Override
    public SubmissionResult submitCapture(CaptureRequest request) {
        requireOwner();
        Objects.requireNonNull(request, "request");
        String malformed = captureStructureFailure(request);
        if (malformed != null) {
            return SubmissionResult.rejected(SubmissionResult.Reject.MALFORMED, malformed);
        }
        synchronized (this) {
            if (activeCount() >= capacity) return capacityFailure();
        }
        BlueprintJob job;
        try {
            job = factory.openCapture(request);
        } catch (RuntimeException | LinkageError failure) {
            // 工厂拒绝或无法受理都归授权拒绝：提交面不外抛，请求资源零变化。
            return SubmissionResult.rejected(SubmissionResult.Reject.NOT_AUTHORIZED,
                "Capture submission refused by the bound host context: " + failure);
        }
        if (job == null) {
            return SubmissionResult.rejected(SubmissionResult.Reject.NOT_AUTHORIZED,
                "Capture submission refused by the bound host context");
        }
        return admit(job, null);
    }

    @Override
    public SubmissionResult submitPlacement(PlacementRequest request) {
        requireOwner();
        Objects.requireNonNull(request, "request");
        String malformed = placementStructureFailure(request);
        if (malformed != null) {
            return SubmissionResult.rejected(SubmissionResult.Reject.MALFORMED, malformed);
        }
        synchronized (this) {
            if (activeCount() >= capacity) return capacityFailure();
        }
        IndexedBlueprint retained;
        try {
            retained = request.source().retain();
        } catch (RuntimeException | LinkageError failure) {
            return SubmissionResult.rejected(SubmissionResult.Reject.MALFORMED,
                "Placement source lease is not readable: " + failure);
        }
        PlacementRequest bound = new PlacementRequest(retained, request.targetX(), request.targetY(),
            request.targetZ(), request.transform(), request.scope(), request.mode());
        BlueprintJob job;
        try {
            job = factory.openPlacement(bound);
        } catch (RuntimeException | LinkageError failure) {
            releaseQuietly(retained);
            return SubmissionResult.rejected(SubmissionResult.Reject.NOT_AUTHORIZED,
                "Placement submission refused by the bound host context: " + failure);
        }
        if (job == null) {
            releaseQuietly(retained);
            return SubmissionResult.rejected(SubmissionResult.Reject.NOT_AUTHORIZED,
                "Placement submission refused by the bound host context");
        }
        return admit(job, retained);
    }

    /** 可信调度装配面：取非终态作业的驱动器；终态作业不再驱动，其句柄仍可恢复查询终态。 */
    public Collection<JobDriver> drivers() {
        requireOwner();
        synchronized (this) {
            List<JobDriver> drivers = new ArrayList<JobDriver>();
            for (Entry entry : entries.values()) {
                if (!entry.job.lifecycle().isTerminal()) drivers.add(entry);
            }
            return Collections.unmodifiableList(drivers);
        }
    }

    /** 可信调度装配面：按身份取驱动器；未知或已终态返回 null（调度器应停止驱动）。 */
    public JobDriver driver(JobId id) {
        synchronized (this) {
            Entry entry = entries.get(Objects.requireNonNull(id, "id"));
            return entry == null || entry.job.lifecycle().isTerminal() ? null : entry;
        }
    }

    /** 查询面：任意线程可取得句柄（终态句柄保留，支持可靠终态恢复查询）。 */
    public JobHandle handle(JobId id) {
        synchronized (this) {
            return entries.get(Objects.requireNonNull(id, "id"));
        }
    }

    /**
     * 清除已终态的登记（可信装配面）：宿主确认终态事件已交付、无人再查询后调用；
     * 非终态登记绝不清除。返回清除数量。
     */
    public int purgeTerminal() {
        requireOwner();
        synchronized (this) {
            int purged = 0;
            for (java.util.Iterator<Map.Entry<JobId, Entry>> iterator = entries.entrySet().iterator();
                iterator.hasNext();) {
                if (iterator.next().getValue().job.lifecycle().isTerminal()) {
                    iterator.remove();
                    purged++;
                }
            }
            return purged;
        }
    }

    private SubmissionResult admit(BlueprintJob job, IndexedBlueprint retainedSource) {
        Objects.requireNonNull(job, "job");
        Entry entry = new Entry(job, retainedSource);
        synchronized (this) {
            // 重复身份覆盖登记＝丢作业责任；宁可拒绝装配错误也不能顶掉既有登记。
            if (entries.containsKey(entry.id())) {
                releaseQuietly(retainedSource);
                throw new IllegalStateException("Duplicate job identity: " + entry.id());
            }
            entries.put(entry.id(), entry);
        }
        return SubmissionResult.accepted(entry);
    }

    private int activeCount() {
        int active = 0;
        for (Entry entry : entries.values()) {
            if (!entry.job.lifecycle().isTerminal()) active++;
        }
        return active;
    }

    private static SubmissionResult capacityFailure() {
        return SubmissionResult.rejected(SubmissionResult.Reject.CAPACITY,
            "In-flight job admission capacity exhausted");
    }

    /** 结构校验只做有界检查：锚点必须落在选区内，采集登记名非空。 */
    private static String captureStructureFailure(CaptureRequest request) {
        long sizeX = request.bounds().sizeX();
        long sizeY = request.bounds().sizeY();
        long sizeZ = request.bounds().sizeZ();
        if (sizeX < 1 || sizeY < 1 || sizeZ < 1) {
            return "Capture bounds must have positive size";
        }
        if (request.anchorX() < 0 || request.anchorX() >= sizeX
            || request.anchorY() < 0 || request.anchorY() >= sizeY
            || request.anchorZ() < 0 || request.anchorZ() >= sizeZ) {
            return "Capture anchor must lie inside the selection bounds";
        }
        if (request.options().blueprintName().isEmpty()) {
            return "Capture blueprint name must not be empty";
        }
        return null;
    }

    /** 结构校验只做有界检查：作用域必须与变换后的蓝图尺寸一致。 */
    private static String placementStructureFailure(PlacementRequest request) {
        BlueprintHeader header = request.source().getHeader();
        TransformedDimensions dimensions = request.transform()
            .transformDimensions(header.getSizeX(), header.getSizeY(), header.getSizeZ());
        if (request.scope().sizeX() != dimensions.sizeX() || request.scope().sizeY() != dimensions.sizeY()
            || request.scope().sizeZ() != dimensions.sizeZ()) {
            return "Placement scope does not match the transformed blueprint dimensions";
        }
        return null;
    }

    private static void releaseQuietly(IndexedBlueprint lease) {
        try {
            lease.close();
        } catch (IOException | RuntimeException | LinkageError ignored) {
            // 归还失败不覆盖拒绝结论；副本的删除责任已由 TemporaryFileLease 持久交接兜底。
        }
    }

    private void requireOwner() {
        if (Thread.currentThread() != owner) {
            throw new IllegalStateException("Job board mutation must run on its bound owner");
        }
    }

    /** 一个作业的登记：同时实现查询／控制面与驱动面，但两者只经各自接口暴露。 */
    private final class Entry implements JobHandle, JobDriver {

        private final BlueprintJob job;
        private final IndexedBlueprint retainedSource;
        private final Set<JobObserver> observers = new LinkedHashSet<JobObserver>();
        private volatile JobSnapshot published;
        private boolean sourceReleased;

        Entry(BlueprintJob job, IndexedBlueprint retainedSource) {
            this.job = Objects.requireNonNull(job, "job");
            this.retainedSource = retainedSource;
            this.published = JobSnapshot.of(job.lifecycle().state());
        }

        @Override public JobId id() {
            return job.lifecycle().state().id();
        }

        @Override public JobSnapshot snapshot() {
            return published;
        }

        @Override public ControlReceipt requestControl(JobControl control) {
            requireOwner();
            Objects.requireNonNull(control, "control");
            ControlReceipt receipt = job.lifecycle().requestControl(control);
            publishProgress();
            return receipt;
        }

        @Override public EventSubscription subscribe(JobObserver observer) {
            requireOwner();
            Objects.requireNonNull(observer, "observer");
            observers.add(observer);
            // 新订阅者先收到当前水位快照，此后只按 revision 前进投递。
            deliver(observer, published);
            return new Subscription(observer);
        }

        @Override public WorkAdvance advance(ExecutionBudget budget) {
            requireOwner();
            Objects.requireNonNull(budget, "budget");
            if (job.lifecycle().isTerminal()) {
                throw new IllegalStateException("Terminal job cannot advance: " + id());
            }
            WorkAdvance result = Objects.requireNonNull(job.advance(budget), "advance result");
            publishProgress();
            return result;
        }

        /** 只有状态前进了才发布新快照；终态在责任交接完成后随快照发布，之后归还来源副本。 */
        private void publishProgress() {
            JobState<?> state = job.lifecycle().state();
            if (state.revision() > published.revision()) {
                published = JobSnapshot.of(state);
                for (JobObserver observer : new ArrayList<JobObserver>(observers)) {
                    deliver(observer, published);
                }
            }
            releaseSourceIfTerminal();
        }

        /**作业到终态即归还提交时取得的独立来源副本；幂等，查询与订阅不受影响。 */
        private void releaseSourceIfTerminal() {
            if (sourceReleased || !job.lifecycle().isTerminal()) return;
            sourceReleased = true;
            if (retainedSource != null) releaseQuietly(retainedSource);
        }

        /** 观察者回调失败不属于作业账本：隔离后继续服务其他观察者，不改变状态与提交结果。 */
        private void deliver(JobObserver observer, JobSnapshot snapshot) {
            try {
                observer.onState(snapshot);
            } catch (RuntimeException | LinkageError ignored) {
                // 观察者的异常不改变账本结果（§6.6）；它也不阻断对其他观察者的投递。
            }
        }

        private final class Subscription implements EventSubscription {

            private final JobObserver observer;
            private volatile boolean cancelled;

            Subscription(JobObserver observer) {
                this.observer = observer;
            }

            @Override public void cancel() {
                requireOwner();
                cancelled = true;
                observers.remove(observer);
            }

            @Override public boolean isCancelled() {
                return cancelled;
            }
        }
    }
}
