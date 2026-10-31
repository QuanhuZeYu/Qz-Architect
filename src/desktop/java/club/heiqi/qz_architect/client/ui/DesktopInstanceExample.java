package club.heiqi.qz_architect.client.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceSnapshot;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 提供桌面样例事实与命令结果，页面树、确认和可用性规则复用正式实例交互模型。 */
final class DesktopInstanceExample implements InstancePort, SingleplayerSession.Backend, AutoCloseable {

    enum Scenario {
        CREATIVE,
        SURVIVAL,
        RUNNING,
        MISSING
    }

    final UUID id = UUID.fromString("42c82bca-606e-4f18-9213-e5ea18ea2201");
    private final SingleplayerSession session;
    private final ScenePageContext page;
    private final club.heiqi.uilib.ui.scene.image.ImageService images;
    private static final club.heiqi.uilib.ui.scene.image.ImageSource SAMPLE_ICON = club.heiqi.uilib.ui.scene.image.ImageSource
        .bitmap(
            new club.heiqi.uilib.ui.scene.image.ImageContent(
                2,
                2,
                new byte[] { (byte) 160, (byte) 160, (byte) 160, (byte) 255, (byte) 128, (byte) 128, (byte) 128,
                    (byte) 255, (byte) 128, (byte) 128, (byte) 128, (byte) 255, (byte) 96, (byte) 96, (byte) 96,
                    (byte) 255 }));
    private final boolean creative;
    private final Scenario scenario;
    private final PanelText text;
    private final club.heiqi.qz_architect.client.ClientInstanceWorkspace workspace;
    private InstanceFacts facts;
    private final DesktopMaterialExample materials = new DesktopMaterialExample(id);
    private final List<PreparationQuery> preparationQueries = new ArrayList<>();

    DesktopInstanceExample(ScenePageContext page, Path directory, Scenario scenario, PanelText text,
        club.heiqi.uilib.ui.scene.image.ImageService images) {
        this.page = page;
        this.images = images;
        this.scenario = scenario;
        this.text = text;
        creative = scenario != Scenario.SURVIVAL;
        session = new SingleplayerSession(directory, page.domain()::enqueue, page.domain()::enqueue, this);
        BlueprintIdentity content = new BlueprintIdentity(
            UUID.fromString("25c4a152-4898-4ac8-817e-19795728ebcf"),
            new byte[32]);
        long sx = 24, sy = 16, sz = 32;
        facts = new InstanceFacts(
            id,
            UUID.fromString("e606c4c9-4bf1-43ef-9468-326e925cd483"),
            content,
            0,
            sx,
            sy,
            sz,
            1,
            SpatialTransform.identity(sx, sy, sz)
                .move(128, 64, -256),
            InstanceFacts.Display.TERRAIN,
            .75f,
            scenario == Scenario.MISSING ? text.text("desktop_missing_detail") : null);
        publish();
        session.ready(true);
        workspace = new club.heiqi.qz_architect.client.ClientInstanceWorkspace(page.domain(), () -> {});
        workspace.update(session, this, this, 0);
        workspace.select(id);
        if (scenario == Scenario.RUNNING) restore(id, result -> {});
    }

    @Override
    public SingleplayerSession session() {
        return session;
    }

    @Override
    public club.heiqi.qz_architect.client.ClientInstanceWorkspace workspace() {
        return workspace;
    }

    @Override
    public int dimension() {
        return 0;
    }

    @Override
    public boolean current() {
        return session.active();
    }

    @Override
    public boolean creative() {
        return creative;
    }

    @Override
    public void post(Runnable action) {
        page.domain()
            .enqueue(action);
    }

    @Override
    public String materialName(MaterialDemand.Row material) {
        return material.identity;
    }

    @Override
    public club.heiqi.uilib.ui.scene.image.ImageService images() {
        return images;
    }

    @Override
    public club.heiqi.uilib.ui.scene.image.ImageSource materialImage(MaterialDemand.Row material) {
        return SAMPLE_ICON;
    }

    @Override
    public SingleplayerSession.Query materialDemand(UUID instance, String query, String cursor,
        Consumer<SingleplayerSession.Outcome<MaterialDemand.Page>> reply) {
        require(instance);
        if (!facts.contentAvailable()) {
            reply.accept(SingleplayerSession.Outcome.failed(facts.contentProblem));
            return SingleplayerSession.Query.NONE;
        }
        reply.accept(SingleplayerSession.Outcome.ok(materials.demand(query, cursor)));
        return SingleplayerSession.Query.NONE;
    }

    @Override
    public SingleplayerSession.Query materialPreparation(UUID instance, String query,
        club.heiqi.qz_architect.core.material.MaterialPreparation.Filter filter, String cursor,
        Consumer<SingleplayerSession.Outcome<club.heiqi.qz_architect.core.material.MaterialPreparation.Page>> reply) {
        require(instance);
        if (!facts.contentAvailable()) {
            reply.accept(SingleplayerSession.Outcome.failed(facts.contentProblem));
            return SingleplayerSession.Query.NONE;
        }
        PreparationQuery subscription = new PreparationQuery(query, filter, cursor, reply);
        preparationQueries.add(subscription);
        subscription.publish();
        return subscription;
    }

    /** 与游戏后端保持同一订阅合同；库存、背包和实例事实改变后重发当前有界页。 */
    private final class PreparationQuery implements SingleplayerSession.Query {

        private final String query;
        private final MaterialPreparation.Filter filter;
        private final Consumer<SingleplayerSession.Outcome<MaterialPreparation.Page>> reply;
        private String cursor;
        private long revision;
        private boolean closed, resetPage;

        PreparationQuery(String query, MaterialPreparation.Filter filter, String cursor,
            Consumer<SingleplayerSession.Outcome<MaterialPreparation.Page>> reply) {
            this.query = query;
            this.filter = filter;
            this.cursor = cursor;
            this.reply = reply;
        }

        void publish() {
            if (closed) return;
            if (facts == null || !facts.contentAvailable()) {
                close();
                reply.accept(SingleplayerSession.Outcome.failed(facts == null
                    ? "桌面样例实例已移除" : facts.contentProblem));
                return;
            }
            MaterialPreparation.Page source = materials.preparation(query, filter, cursor, materialLocked());
            if (source.rows.isEmpty() && cursor != null) {
                cursor = null;
                resetPage = true;
                source = materials.preparation(query, filter, null, materialLocked());
            }
            // 发布序号归订阅，分页重置与仅事实变化同样递增；库存版本继续表达库存事实。
            revision = Math.incrementExact(revision);
            reply.accept(SingleplayerSession.Outcome.ok(new MaterialPreparation.Page(source.rows, source.containerRevision,
                source.unresolved, source.locked, source.nextCursor, source.complete, revision, source.processedCells,
                source.totalCells, source.processedExtras, source.totalExtras, source.processedMergeRows,
                facts.construction.tracking, true, 0, 0, 0, 0, false, resetPage)));
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            preparationQueries.remove(this);
        }
    }

    private void refreshPreparations() {
        for (PreparationQuery query : new ArrayList<>(preparationQueries)) query.publish();
    }

    private boolean materialLocked() {
        return session.constructionBusy(id);
    }

    @Override
    public void materials(UUID instance, String cursor, Consumer<SingleplayerSession.Outcome<Materials.Page>> reply) {
        require(instance);
        reply.accept(SingleplayerSession.Outcome.ok(materials.page(cursor, facts.revision, materialLocked())));
    }

    private void transfer(UUID instance, java.util.function.Supplier<Materials.Result> action,
        Consumer<SingleplayerSession.Outcome<Materials.Result>> reply) {
        require(instance);
        if (materialLocked()) throw new IllegalArgumentException("请先停止实例建造并等待收尾再存取材料");
        Materials.Result result = action.get();
        refreshPreparations();
        reply.accept(SingleplayerSession.Outcome.ok(result));
    }

    @Override
    public void fillMaterial(UUID instance, int slot, String key, long revision,
        Consumer<SingleplayerSession.Outcome<Materials.Result>> reply) {
        transfer(instance, () -> materials.fill(slot, key, revision), reply);
    }

    @Override
    public void replenishMaterials(UUID instance, long revision,
        Consumer<SingleplayerSession.Outcome<Materials.Result>> reply) {
        replenishMaterial(instance, null, Long.MAX_VALUE, revision, reply);
    }

    @Override
    public void replenishMaterial(UUID instance, String key, long amount, long revision,
        Consumer<SingleplayerSession.Outcome<Materials.Result>> reply) {
        require(instance);
        if (!facts.contentAvailable()) throw new IllegalArgumentException("实例内容不可用：" + facts.contentProblem);
        transfer(
            instance,
            () -> creative ? materials.create(key, amount, revision) : materials.replenish(key, amount, revision),
            reply);
    }

    @Override
    public void withdrawMaterial(UUID instance, String key, long revision,
        Consumer<SingleplayerSession.Outcome<Materials.Result>> reply) {
        withdrawMaterial(instance, key, 64, revision, reply);
    }

    @Override
    public void withdrawMaterial(UUID instance, String key, long amount, long revision,
        Consumer<SingleplayerSession.Outcome<Materials.Result>> reply) {
        transfer(instance, () -> materials.withdraw(key, amount, revision), reply);
    }

    @Override
    public void build(UUID instance, Consumer<SingleplayerSession.Outcome<UUID>> reply) {
        restore(instance, reply);
    }

    void refreshLanguage() {
        if (scenario != Scenario.MISSING || facts == null) return;
        // 本地样例错误随语言重发事实；游戏服务端错误仍保留原文。
        facts = new InstanceFacts(
            facts.id,
            facts.owner,
            facts.content,
            facts.dimension,
            facts.sizeX,
            facts.sizeY,
            facts.sizeZ,
            Math.incrementExact(facts.revision),
            facts.transform,
            facts.display,
            facts.opacity,
            text.text("desktop_missing_detail"),
            facts.construction);
        publish();
    }

    private void publish() {
        session.publishInstances(
            facts == null ? InstanceSnapshot.empty()
                : InstanceSnapshot.empty()
                    .append(facts));
        if (workspace != null) workspace.update(session, this, this, 0);
        refreshPreparations();
    }

    private void require(UUID instance) {
        if (facts == null || !id.equals(instance)) throw new IllegalArgumentException("桌面样例实例已移除");
    }

    @Override
    public void configureConstruction(UUID instance, ConstructionConfig config,
        Consumer<SingleplayerSession.Outcome<UUID>> reply) {
        require(instance);
        if (materialLocked()) throw new IllegalArgumentException(text.text("order_locked"));
        facts = facts.construction(config);
        publish();
        reply.accept(SingleplayerSession.Outcome.ok(id));
    }

    @Override
    public void transform(UUID instance, long expectedRevision, SpatialTransform transform,
        Consumer<SingleplayerSession.Outcome<UUID>> reply) {
        require(instance);
        if (facts.revision != expectedRevision) {
            reply.accept(SingleplayerSession.Outcome.failed(text.text("transform_changed")));
            return;
        }
        if (InstanceMovementRules.locked(facts, session)) {
            reply.accept(SingleplayerSession.Outcome.failed(text.text("position_locked")));
            return;
        }
        facts = facts.transform(transform);
        publish();
        session.removeConstruction(id, creative ? ConstructionStatus.Mode.CREATIVE : ConstructionStatus.Mode.SURVIVAL);
        reply.accept(SingleplayerSession.Outcome.ok(id));
    }

    @Override
    public void remove(UUID instance, Consumer<SingleplayerSession.Outcome<UUID>> reply) {
        require(instance);
        if (materialLocked()) throw new IllegalArgumentException(text.text("interaction_remove_stop_first"));
        facts = null;
        publish();
        session.removeConstruction(id, creative ? ConstructionStatus.Mode.CREATIVE : ConstructionStatus.Mode.SURVIVAL);
        reply.accept(SingleplayerSession.Outcome.ok(id));
    }

    @Override
    public void restore(UUID instance, Consumer<SingleplayerSession.Outcome<UUID>> reply) {
        require(instance);
        long total = Math.multiplyExact(Math.multiplyExact(facts.sizeX, facts.sizeY), facts.sizeZ);
        if (materialLocked()) throw new IllegalArgumentException(text.text("order_locked"));
        session.publishConstruction(
            new ConstructionStatus(
                id,
                creative ? ConstructionStatus.Mode.CREATIVE : ConstructionStatus.Mode.SURVIVAL,
                ConstructionStatus.State.RUNNING,
                creative ? ConstructionStatus.Stage.BLOCKS : ConstructionStatus.Stage.BUILDING,
                0,
                total,
                ConstructionStatus.Statistics.EMPTY,
                Collections.emptyList()));
        refreshPreparations();
        reply.accept(SingleplayerSession.Outcome.ok(id));
    }

    @Override
    public void stopRestore(UUID instance, Consumer<SingleplayerSession.Outcome<UUID>> reply) {
        require(instance);
        ConstructionStatus status = session.constructions()
            .get(id);
        if (status == null || !status.canStop()) throw new IllegalArgumentException("桌面样例没有可停止的施工作业");
        session.publishConstruction(
            new ConstructionStatus(
                id,
                status.mode,
                ConstructionStatus.State.STOPPING,
                ConstructionStatus.Stage.CLOSING,
                status.completed,
                status.total,
                status.statistics,
                status.diagnostics));
        // 保留一个宿主交接机会，让正式面板观察收尾占用后再接纳终态。
        refreshPreparations();
        post(
            () -> {
                session.publishConstruction(
                    new ConstructionStatus(
                        id,
                        status.mode,
                        ConstructionStatus.State.CANCELLED,
                        ConstructionStatus.Stage.FINISHED,
                        status.completed,
                        status.total,
                        status.statistics,
                        status.diagnostics));
                refreshPreparations();
            });
        reply.accept(SingleplayerSession.Outcome.ok(id));
    }

    // 游戏与磁盘蓝图操作归正式宿主；桌面样例对这些动作抛出 UnsupportedOperationException。
    private UnsupportedOperationException unavailable() {
        return new UnsupportedOperationException("该动作不属于实例桌面预览");
    }

    @Override
    public void capture(int dimension, long[] first, long[] second, String name,
        Consumer<SingleplayerSession.Outcome<UUID>> reply) {
        throw unavailable();
    }

    @Override
    public void library(String query, UUID cursor,
        Consumer<SingleplayerSession.Outcome<SingleplayerSession.LibraryPage>> reply) {
        throw unavailable();
    }

    @Override
    public void renameBlueprint(BlueprintIdentity content, String name,
        Consumer<SingleplayerSession.Outcome<BlueprintIdentity>> reply) {
        throw unavailable();
    }

    @Override
    public void deleteBlueprint(BlueprintIdentity content, Consumer<SingleplayerSession.Outcome<UUID>> reply) {
        throw unavailable();
    }

    @Override
    public void place(BlueprintIdentity content, int dimension, long[] target, double[] look,
        Consumer<SingleplayerSession.Outcome<InstanceFacts>> reply) {
        throw unavailable();
    }

    @Override
    public void close() {
        for (PreparationQuery query : new ArrayList<>(preparationQueries)) query.close();
        session.close();
    }
}
