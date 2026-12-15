package club.heiqi.qz_architect.core.tool;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.construction.SiteReview;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.core.library.BlueprintKind;
import club.heiqi.qz_architect.core.library.BlueprintMarks;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 玩家独立的工具会话：本地和远程后端共用查询、命令及不可变快照。 */
public final class ToolSession {

    /** 查询可跨多次增量回执；关闭由前端标记，再交所属宿主释放订阅。 */
    public interface Query extends AutoCloseable {

        Query NONE = () -> {};

        @Override
        void close();
    }

    public interface Backend {

        void capture(int dimension, long[] first, long[] second, String name, Consumer<Outcome<UUID>> reply);

        Query library(String query, boolean favoritesOnly, UUID cursor, Consumer<Outcome<LibraryPage>> reply);

        /** 后端必须在截页前筛选；旧后端不能用当前页冒充完整的分类结果。 */
        default Query library(String query, boolean favoritesOnly, BlueprintKind kind, UUID cursor,
            Consumer<Outcome<LibraryPage>> reply) {
            if (kind != null) throw new IllegalArgumentException("当前后端不支持蓝图分类查询");
            return library(query, favoritesOnly, cursor, reply);
        }

        void markBlueprint(BlueprintIdentity content, BlueprintMarks expected, BlueprintMarks marks,
            Consumer<Outcome<BlueprintIdentity>> reply);

        Query materialDemand(UUID instance, String query, String cursor, Consumer<Outcome<MaterialDemand.Page>> reply);

        Query inspectSite(UUID instance, long revision, List<SiteInspection.Cell> cells,
            Consumer<Outcome<List<SiteInspection.Result>>> reply);

        Query watchSite(UUID instance, long revision, Consumer<Outcome<SiteInspection.Changes>> reply);

        Query reviewSite(UUID instance, long revision, Consumer<Outcome<SiteReview>> reply);

        void renameBlueprint(BlueprintIdentity content, String name, Consumer<Outcome<BlueprintIdentity>> reply);

        void deleteBlueprint(BlueprintIdentity content, Consumer<Outcome<UUID>> reply);

        void configureConstruction(UUID instance, club.heiqi.qz_architect.core.construction.ConstructionConfig config,
            Consumer<Outcome<UUID>> reply);

        void place(BlueprintIdentity content, int dimension, long[] target, double[] look,
            Consumer<Outcome<InstanceFacts>> reply);

        void transform(UUID instance, long expectedRevision, SpatialTransform transform, Consumer<Outcome<UUID>> reply);

        void remove(UUID instance, Consumer<Outcome<UUID>> reply);

        void restore(UUID instance, Consumer<Outcome<UUID>> reply);

        void build(UUID instance, Consumer<Outcome<UUID>> reply);

        Query materialPreparation(UUID instance, String query, MaterialPreparation.Filter filter, String cursor,
            Consumer<Outcome<MaterialPreparation.Page>> reply);

        void materials(UUID instance, String cursor, Consumer<Outcome<Materials.Page>> reply);

        void replenishMaterial(UUID instance, String key, long amount, long revision,
            Consumer<Outcome<Materials.Result>> reply);

        void withdrawMaterial(UUID instance, String key, long amount, long revision,
            Consumer<Outcome<Materials.Result>> reply);

        void fillMaterial(UUID instance, int slot, String key, long revision,
            Consumer<Outcome<Materials.Result>> reply);

        void withdrawMaterial(UUID instance, String key, long revision, Consumer<Outcome<Materials.Result>> reply);

        void replenishMaterials(UUID instance, long revision, Consumer<Outcome<Materials.Result>> reply);

        void stopRestore(UUID instance, Consumer<Outcome<UUID>> reply);
    }

    public static final class Outcome<T> {

        public final T value;
        public final String error;

        private Outcome(T value, String error) {
            this.value = value;
            this.error = error;
        }

        public boolean success() {
            return error.isEmpty();
        }

        public static <T> Outcome<T> ok(T value) {
            return new Outcome<>(value, "");
        }

        public static <T> Outcome<T> failed(String error) {
            return new Outcome<>(null, java.util.Objects.requireNonNull(error));
        }
    }

    /** 同一游标覆盖可用卡片和无法读取的文件。后者只有文件标识，不能充当已验证的蓝图身份。 */
    public static final class LibraryPage {

        public final List<BlueprintSummary> cards;
        public final List<UUID> unreadable;
        public final UUID next;

        public LibraryPage(List<BlueprintSummary> cards, List<UUID> unreadable, UUID next) {
            this.cards = Collections.unmodifiableList(new ArrayList<>(cards));
            this.unreadable = Collections.unmodifiableList(new ArrayList<>(unreadable));
            this.next = next;
        }
    }

    public static final class CaptureStatus {

        public final UUID id;
        public final String name, detail;
        public final CaptureJob.State state;
        public final CaptureJob.Waiting waiting;
        public final long completedCells, totalCells, capturedEntities;
        public final BlueprintIdentity content;
        public final club.heiqi.qz_architect.core.capture.CaptureProgress progress;

        public CaptureStatus(UUID id, String name, CaptureJob.State state, CaptureJob.Waiting waiting, String detail,
            long completedCells, long totalCells, long capturedEntities, BlueprintIdentity content,
            club.heiqi.qz_architect.core.capture.CaptureProgress progress) {
            this.id = id;
            this.name = name;
            this.state = state;
            this.waiting = waiting;
            this.detail = detail;
            this.content = content;
            this.completedCells = completedCells;
            this.totalCells = totalCells;
            this.capturedEntities = capturedEntities;
            this.progress = progress;
        }
    }

    // 每次进度只复制持久索引的改变路径；客户端观察新版本，旧版本保持不变。
    private volatile club.heiqi.qz_architect.core.collection.PersistentMap<UUID, ConstructionStatus> constructions = club.heiqi.qz_architect.core.collection.PersistentMap
        .empty();

    public Map<UUID, ConstructionStatus> constructions() {
        return constructions;
    }

    /** 仅宿主发布单个作业变化；终态由下一轮替换，不按模式保留并行候选。 */
    public void publishConstruction(ConstructionStatus value) {
        if (!active || value.equals(constructions.get(value.instance))) return;
        constructions = constructions.with(value.instance, value);
    }

    public void removeConstruction(UUID instance, ConstructionStatus.Mode mode) {
        ConstructionStatus value = constructions.get(instance);
        if (!active || value == null || value.mode != mode) return;
        constructions = constructions.without(instance);
    }

    public boolean constructionBusy(UUID instance) {
        ConstructionStatus value = constructions.get(instance);
        return value != null && value.busy();
    }

    private final Backend backend;
    private final Consumer<Runnable> serverPost, releasePost;
    private final BlueprintIndex cards;
    private volatile boolean active = true, ready;
    private volatile String problem = "";
    private volatile club.heiqi.qz_architect.core.instance.InstanceSnapshot instances = club.heiqi.qz_architect.core.instance.InstanceSnapshot
        .empty();
    private volatile List<CaptureStatus> captures = Collections.emptyList();

    public ToolSession(Path cards, Consumer<Runnable> serverPost, Consumer<Runnable> releasePost,
        Backend backend) {
        this(new BlueprintIndex(cards), serverPost, releasePost, backend);
    }

    public ToolSession(BlueprintIndex cards, Consumer<Runnable> serverPost, Consumer<Runnable> releasePost,
        Backend backend) {
        this.cards = cards;
        this.serverPost = serverPost;
        this.releasePost = releasePost;
        this.backend = backend;
    }

    public boolean active() {
        return active;
    }

    public boolean ready() {
        return active && ready;
    }

    public String problem() {
        return problem;
    }

    public void failed(String value) {
        problem = java.util.Objects.requireNonNull(value);
        ready = false;
    }

    public club.heiqi.qz_architect.core.instance.InstanceSnapshot instances() {
        return instances;
    }

    public List<CaptureStatus> captures() {
        return captures;
    }

    public Path cardFile(BlueprintIdentity identity) {
        return cards.file(identity.id);
    }

    public void publishInstances(club.heiqi.qz_architect.core.instance.InstanceSnapshot values) {
        if (active) instances = java.util.Objects.requireNonNull(values);
    }

    public void publishCaptures(List<CaptureStatus> values) {
        if (active) captures = Collections.unmodifiableList(new ArrayList<>(values));
    }

    public void ready(boolean value) {
        ready = value;
    }

    public void close() {
        active = false;
        ready = false;
        instances = club.heiqi.qz_architect.core.instance.InstanceSnapshot.empty();
        captures = Collections.emptyList();
        constructions = club.heiqi.qz_architect.core.collection.PersistentMap.empty();
    }

    private <T> void submit(Consumer<Consumer<Outcome<T>>> action, Consumer<Outcome<T>> reply) {
        if (!ready()) throw new IllegalStateException("工具会话正在准备或已关闭");
        try {
            serverPost.accept(() -> {
                if (!ready()) return;
                try {
                    action.accept(result -> { if (active) reply.accept(result); });
                } catch (IllegalArgumentException error) {
                    if (active) reply.accept(Outcome.failed(error.getMessage()));
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            if (active) reply.accept(Outcome.failed(busy.getMessage()));
        }
    }

    private final class PendingQuery implements Query {

        private final java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        private final java.util.concurrent.atomic.AtomicReference<Query> handle = new java.util.concurrent.atomic.AtomicReference<>();

        void attach(Query value) {
            handle.set(java.util.Objects.requireNonNull(value));
            if (cancelled.get()) {
                Query closing = handle.getAndSet(null);
                if (closing != null) closing.close();
            }
        }

        @Override
        public void close() {
            if (!cancelled.compareAndSet(false, true)) return;
            Query closing = handle.getAndSet(null);
            if (closing != null) releasePost.accept(closing::close);
        }
    }

    private <T> Query query(java.util.function.Function<Consumer<Outcome<T>>, Query> action,
        Consumer<Outcome<T>> reply) {
        if (!ready()) throw new IllegalStateException("工具会话正在准备或已关闭");
        PendingQuery request = new PendingQuery();
        try {
            serverPost.accept(() -> {
                if (request.cancelled.get() || !ready()) return;
                try {
                    request.attach(
                        action.apply(result -> { if (active && !request.cancelled.get()) reply.accept(result); }));
                } catch (IllegalArgumentException error) {
                    if (active && !request.cancelled.get()) reply.accept(Outcome.failed(error.getMessage()));
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            request.close();
            if (active) reply.accept(Outcome.failed(busy.getMessage()));
        }
        return request;
    }

    public void capture(int dimension, long[] first, long[] second, String name, Consumer<Outcome<UUID>> reply) {
        long[] a = first.clone(), b = second.clone();
        submit(done -> backend.capture(dimension, a, b, name, done), reply);
    }

    public Query library(String search, boolean favoritesOnly, UUID cursor, Consumer<Outcome<LibraryPage>> reply) {
        return query(done -> backend.library(search, favoritesOnly, cursor, done), reply);
    }

    public Query library(String search, boolean favoritesOnly, BlueprintKind kind, UUID cursor,
        Consumer<Outcome<LibraryPage>> reply) {
        return query(done -> backend.library(search, favoritesOnly, kind, cursor, done), reply);
    }

    public void markBlueprint(BlueprintIdentity content, BlueprintMarks expected, BlueprintMarks marks,
        Consumer<Outcome<BlueprintIdentity>> reply) {
        submit(done -> backend.markBlueprint(content, expected, marks, done), reply);
    }

    public Query materialDemand(UUID instance, String query, String cursor,
        Consumer<Outcome<MaterialDemand.Page>> reply) {
        return query(done -> backend.materialDemand(instance, query, cursor, done), reply);
    }

    /** 按提交的世界格顺序回读；后续检查独立受理，不重用上次现场结果。 */
    public Query inspectSite(UUID instance, long revision, List<SiteInspection.Cell> cells,
        Consumer<Outcome<List<SiteInspection.Result>>> reply) {
        if (cells.isEmpty() || cells.size() > SiteInspection.MAX_CELLS) throw new IllegalArgumentException("检查格数越界");
        List<SiteInspection.Cell> fixed = Collections.unmodifiableList(new ArrayList<>(cells));
        if (fixed.contains(null)) throw new IllegalArgumentException("检查位置为空");
        return query(done -> backend.inspectSite(instance, revision, fixed, done), reply);
    }

    /** 先接收变更通道，再查询现场；关闭查询即解除宿主监听。 */
    public Query watchSite(UUID instance, long revision, Consumer<Outcome<SiteInspection.Changes>> reply) {
        return query(done -> backend.watchSite(instance, revision, done), reply);
    }

    /** 独立于可见分区和施工进度。逐批回执，已查数达到总数、失败或关闭时结束。 */
    public Query reviewSite(UUID instance, long revision, Consumer<Outcome<SiteReview>> reply) {
        return query(done -> backend.reviewSite(instance, revision, done), reply);
    }

    public void place(BlueprintIdentity content, int dimension, long[] target, double[] look,
        Consumer<Outcome<InstanceFacts>> reply) {
        long[] point = target.clone();
        double[] direction = look.clone();
        submit(done -> backend.place(content, dimension, point, direction, done), reply);
    }

    public void renameBlueprint(BlueprintIdentity content, String name, Consumer<Outcome<BlueprintIdentity>> reply) {
        submit(done -> backend.renameBlueprint(content, name, done), reply);
    }

    public void deleteBlueprint(BlueprintIdentity content, Consumer<Outcome<UUID>> reply) {
        submit(done -> backend.deleteBlueprint(content, done), reply);
    }

    public void configureConstruction(UUID instance,
        club.heiqi.qz_architect.core.construction.ConstructionConfig config, Consumer<Outcome<UUID>> reply) {
        submit(done -> backend.configureConstruction(instance, config, done), reply);
    }

    /** 平移、旋转和镜像提交同一不可变变换；来源版本约束覆盖异步排队期间的事实变化。 */
    public void transform(UUID instance, long expectedRevision, SpatialTransform transform,
        Consumer<Outcome<UUID>> reply) {
        java.util.Objects.requireNonNull(transform);
        submit(done -> backend.transform(instance, expectedRevision, transform, done), reply);
    }

    public void remove(UUID instance, Consumer<Outcome<UUID>> reply) {
        submit(done -> backend.remove(instance, done), reply);
    }

    public void restore(UUID instance, Consumer<Outcome<UUID>> reply) {
        submit(done -> backend.restore(instance, done), reply);
    }

    public void build(UUID instance, Consumer<Outcome<UUID>> reply) {
        submit(done -> backend.build(instance, done), reply);
    }

    public Query materialPreparation(UUID instance, String query, MaterialPreparation.Filter filter, String cursor,
        Consumer<Outcome<MaterialPreparation.Page>> reply) {
        return query(done -> backend.materialPreparation(instance, query, filter, cursor, done), reply);
    }

    public void replenishMaterial(UUID instance, String key, long amount, long revision,
        Consumer<Outcome<Materials.Result>> reply) {
        submit(done -> backend.replenishMaterial(instance, key, amount, revision, done), reply);
    }

    public void withdrawMaterial(UUID instance, String key, long amount, long revision,
        Consumer<Outcome<Materials.Result>> reply) {
        submit(done -> backend.withdrawMaterial(instance, key, amount, revision, done), reply);
    }

    public void materials(UUID instance, String cursor, Consumer<Outcome<Materials.Page>> reply) {
        submit(done -> backend.materials(instance, cursor, done), reply);
    }

    public void fillMaterial(UUID instance, int slot, String key, long revision,
        Consumer<Outcome<Materials.Result>> reply) {
        submit(done -> backend.fillMaterial(instance, slot, key, revision, done), reply);
    }

    public void withdrawMaterial(UUID instance, String key, long revision, Consumer<Outcome<Materials.Result>> reply) {
        submit(done -> backend.withdrawMaterial(instance, key, revision, done), reply);
    }

    public void replenishMaterials(UUID instance, long revision, Consumer<Outcome<Materials.Result>> reply) {
        submit(done -> backend.replenishMaterials(instance, revision, done), reply);
    }

    public void stopRestore(UUID instance, Consumer<Outcome<UUID>> reply) {
        submit(done -> backend.stopRestore(instance, done), reply);
    }
}
