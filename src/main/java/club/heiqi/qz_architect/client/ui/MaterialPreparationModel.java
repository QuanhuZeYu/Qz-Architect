package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 查询与选择归备料页；库存回读触发按页更新，临时忙碌保留旧卡片与数量草稿。 */
final class MaterialPreparationModel implements AutoCloseable {

    final Signal<List<MaterialPreparation.Item>> rows;
    final Signal<MaterialPreparation.Page> snapshot;
    final Signal<MaterialPreparation.Item> selected;
    final Signal<MaterialPreparation.Filter> filter;
    final Signal<Boolean> loading, known, reference;
    final Signal<String> problem, next;
    final Signal<Long> unresolved;
    final Signal<Integer> index;
    final SceneEditState search, amount;
    private final InstanceInteraction instance;
    private final MaterialSupplyModel supply;
    private final InstancePort port;
    private final SingleplayerSession session;
    private BlueprintIdentity content;
    private String query = "", cursor, requestedCursor;
    private int requestedIndex;
    private long version, targetRevision = -1;
    private club.heiqi.qz_architect.core.space.SpatialTransform targetTransform;
    private club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking tracking;
    private Materials.Page stockSnapshot;
    private boolean pending = true, inFlight, closed, contentAvailable, active, scheduled;
    private SingleplayerSession.Query subscription = SingleplayerSession.Query.NONE;
    private ViewProbe probe;

    MaterialPreparationModel(ScenePageContext page, InstanceInteraction instance, MaterialSupplyModel supply,
        InstancePort port) {
        this.instance = instance;
        this.supply = supply;
        this.port = port;
        session = port.session();
        rows = page.domain()
            .signal(Collections.emptyList());
        snapshot = page.domain()
            .signal(null);
        selected = page.domain()
            .signal(null);
        filter = page.domain()
            .signal(MaterialPreparation.Filter.ALL);
        loading = page.domain()
            .signal(false);
        known = page.domain()
            .signal(false);
        reference = page.domain().signal(false);
        problem = page.domain()
            .signal("");
        next = page.domain()
            .signal(null);
        unresolved = page.domain()
            .signal(0L);
        index = page.domain()
            .signal(0);
        search = new SceneEditState(page.domain(), "");
        amount = new SceneEditState(page.domain(), "1");
    }

    boolean available() {
        InstanceFacts facts = instance.facts.get();
        return !closed && instance.current() && instance.ready.get() && facts != null && facts.contentAvailable();
    }

    boolean canRead() {
        MaterialPreparation.Page page = snapshot.get();
        return available() && !loading.get() && problem.get().isEmpty() && (page == null || !page.refreshing);
    }

    boolean canRefresh() { return available() && !loading.get(); }

    boolean canTransfer() {
        MaterialPreparation.Page page = snapshot.get();
        InstanceFacts latest = session.instances().find(instance.id);
        return latest != null && latest.revision == targetRevision && latest.transform == targetTransform
            && latest.construction.tracking == tracking
            && !reference.get() && active && canRead()
            && page != null && page.complete && !page.locked
            && page.unverified == 0 && page.unloaded == 0 && supply.canTransfer();
    }

    /** 同一补料按钮：创造可补整个缺口，生存受背包可用量约束。 */
    long loadable(MaterialPreparation.Item item) {
        return !reference.get() && item.complete ? (supply.creative() ? item.missing : item.loadable()) : 0;
    }

    void poll(boolean active) {
        if (closed) return;
        if (!active && this.active) {
            version++;
            subscription.close();
            subscription = SingleplayerSession.Query.NONE;
            inFlight = false;
            pending = true;
        }
        this.active = active;
        InstanceFacts facts = instance.facts.get();
        BlueprintIdentity current = facts == null ? null : facts.content;
        boolean ready = facts != null && facts.contentAvailable();
        Materials.Page stock = supply.snapshot.get();
        if (!Objects.equals(content, current) || contentAvailable != ready
            || facts != null && (targetRevision != facts.revision || targetTransform != facts.transform
                || tracking != facts.construction.tracking)) {
            targetRevision = facts == null ? -1 : facts.revision;
            targetTransform = facts == null ? null : facts.transform;
            tracking = facts == null ? null : facts.construction.tracking;
            content = current;
            contentAvailable = ready;
            stockSnapshot = stock;
            request(null, 0, true);
        } else if (stock != stockSnapshot) {
            stockSnapshot = stock;
            // 模式剩余订阅自身持续合并库存/背包；回读不重开整图校验。
        }
        if (active && available() && pending && !inFlight && !instance.operating.get()) dispatch();
    }

    void search(String value) {
        query = value;
        request(null, 0, true);
    }

    void reference(boolean value) {
        if (reference.get() == value) return;
        reference.set(value);
        filter.set(MaterialPreparation.Filter.ALL);
        request(null, 0, true);
    }

    void filter(MaterialPreparation.Filter value) {
        if (reference.get()) return;
        if (filter.get() != value) {
            filter.set(value);
            request(null, 0, true);
        }
    }

    void first() {
        request(null, 0, true);
    }

    // 库存回读可能晚于新查询输入；沿用最新请求意图，避免旧页游标覆盖新查询。
    void refresh() {
        MaterialPreparation.Page page = snapshot.get();
        boolean restart = !problem.get().isEmpty() || page != null && page.refreshing;
        request(restart ? null : requestedCursor, restart ? 0 : requestedIndex, false);
    }

    void next() {
        if (canRead() && next.get() != null) request(next.get(), index.get() + 1, true);
    }

    void select(MaterialPreparation.Item item) {
        MaterialPreparation.Item old = selected.get();
        selected.set(item);
        if (old == null || !old.key.equals(item.key)) amount.reset(Long.toString(Math.max(1, loadable(item))));
        ViewProbe tracing = probe();
        if (tracing != null) {
            if (old == null || !old.key.equals(item.key)) tracing.selectedChanges++;
            else tracing.selectedKept++;
            tracing.sample("select", snapshot.get());
        }
    }

    long quantity() {
        String value = amount.text()
            .get();
        if (value.isEmpty() || value.length() > 19) return 0;
        for (int i = 0; i < value.length(); i++) if (value.charAt(i) < '0' || value.charAt(i) > '9') return 0;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException failure) {
            return 0;
        }
    }

    void replenish(MaterialPreparation.Item item, long quantity) {
        if (canTransfer() && quantity > 0 && loadable(item) > 0)
            supply.replenish(item, snapshot.get().containerRevision, quantity);
    }

    void withdraw(MaterialPreparation.Item item, long quantity) {
        if (canTransfer() && quantity > 0 && item.stored > 0)
            supply.withdraw(item, snapshot.get().containerRevision, quantity);
    }

    private void request(String value, int page, boolean clear) {
        if (closed) return;
        requestedCursor = value;
        requestedIndex = page;
        version++;
        subscription.close();
        subscription = SingleplayerSession.Query.NONE;
        inFlight = false;
        pending = true;
        loading.set(true);
        problem.set("");
        ViewProbe tracing = probe();
        if (tracing != null) {
            tracing.requests++;
            if (clear) {
                tracing.clears++;
                if (selected.get() != null) { tracing.selectedChanges++; tracing.selectedCleared++; }
            }
        }
        if (clear) {
            rows.set(Collections.emptyList());
            snapshot.set(null);
            selected.set(null);
            next.set(null);
            known.set(false);
        }
        if (tracing != null) tracing.sample(clear ? "clear" : "request", snapshot.get());
        schedule();
    }

    private void schedule() {
        if (closed || scheduled) return;
        scheduled = true;
        port.post(() -> {
            scheduled = false;
            if (!closed) poll(active);
        });
    }

    private void dispatch() {
        long requested = version;
        club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking requestedTracking = tracking;
        int pageIndex = requestedIndex;
        String pageCursor = requestedCursor;
        long[] lastRevision = { -1 };
        boolean[] partial = { false };
        pending = false;
        inFlight = true;
        loading.set(true);
        ViewProbe tracing = probe();
        if (tracing != null) { tracing.dispatches++; tracing.sample("dispatch", snapshot.get()); }
        try {
            boolean totalReference = reference.get();
            java.util.function.Consumer<SingleplayerSession.Outcome<MaterialPreparation.Page>> reply = outcome -> port.post(() -> {
                    if (closed || !instance.current()) return;
                    instance.poll();
                    poll(active);
                    // 替换时已关闭旧订阅；迟到回执不归还新查询正在持有的在途资格。
                    if (requested != version) return;
                    if (!outcome.success()) {
                        inFlight = false;
                        loading.set(false);
                        problem.set(outcome.error);
                        traceFailure(outcome.error);
                        return;
                    }
                    MaterialPreparation.Page page = outcome.value;
                    if (!totalReference && page.tracking != requestedTracking) {
                        request(null, 0, true);
                        return;
                    }
                    // DYNAMIC 的 complete 只结束一轮计算，订阅保持到页面/目标/模式失效。
                    if (page.revision <= lastRevision[0]) return;
                    lastRevision[0] = page.revision;
                    ViewProbe observed = probe();
                    if (observed != null) observed.received++;
                    partial[0] |= !page.complete;
                    inFlight = !page.complete;
                    loading.set(!page.complete);
                    // 同一意图的手动刷新/补料回读同样保留完整显示，局部候选只关闭操作资格。
                    if (!page.complete && snapshot.get() != null && snapshot.get().complete) {
                        if (observed != null) {
                            observed.retainedPartial++;
                            if (selected.get() != null) observed.selectedKept++;
                            observed.sample("retained", page);
                        }
                        return;
                    }
                    boolean firstPage = partial[0] || page.resetPage;
                    cursor = firstPage ? null : pageCursor;
                    rows.set(page.rows);
                    snapshot.set(page);
                    next.set(page.complete ? page.nextCursor : null);
                    unresolved.set(page.unresolved);
                    index.set(firstPage ? 0 : pageIndex);
                    known.set(page.complete);
                    if (page.complete) {
                        requestedCursor = cursor;
                        requestedIndex = index.get();
                    }
                    MaterialPreparation.Item selection = selected.get();
                    if (selection != null) {
                        MaterialPreparation.Item replacement = null;
                        for (MaterialPreparation.Item item : page.rows) if (item.key.equals(selection.key)) {
                            replacement = item;
                            break;
                        }
                        // 选择是用户意图；仅当前完整结果可确认材料已退出查询。
                        if (replacement != null || page.complete && !page.refreshing && page.unverified == 0)
                            selected.set(replacement);
                    }
                    if (observed != null) {
                        observed.applied++;
                        if (selection != null) {
                            if (selected.get() == null) { observed.selectedChanges++; observed.selectedCleared++; }
                            else observed.selectedKept++;
                        }
                        observed.sample("apply", page);
                    }
                    if (page.complete && !page.refreshing && page.unverified == 0
                        && page.rows.isEmpty() && index.get() > 0) request(null, 0, true);
                });
            subscription = totalReference ? MaterialReferenceQuery.open(session, instance.id, query, pageCursor, requestedTracking, reply)
                : port.materialPreparation(instance.id, query, filter.get(), pageCursor, reply);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            inFlight = false;
            loading.set(false);
            problem.set(failure.getMessage());
            traceFailure(failure.getMessage());
        }
    }

    private ViewProbe probe() {
        if (!ArchitectDiagnostics.debugEnabled()) return null;
        if (probe == null) probe = new ViewProbe();
        return probe;
    }

    private void traceFailure(String reason) {
        ViewProbe tracing = probe();
        if (tracing == null) return;
        tracing.failures++;
        tracing.failure = tracing.reason(reason);
        tracing.sample("failure", null);
    }

    /** 仅记录状态接纳和用户选择，保持绘制与 Signal/Computed 求值没有日志副作用。 */
    private final class ViewProbe {
        private static final int MAX_SAMPLES = 32;
        private final long started = System.nanoTime();
        private long requests, dispatches, received, applied, retainedPartial, clears, failures;
        private long selectedChanges, selectedKept, selectedCleared, revision = -1;
        private int samples, incomingRows = -1;
        private boolean complete, refreshing, locked, reset;
        private String state = "", failure = "";

        void sample(String event, MaterialPreparation.Page page) {
            if (page != null) {
                revision = page.revision;
                incomingRows = page.rows.size();
                complete = page.complete;
                refreshing = page.refreshing;
                locked = page.locked;
                reset = page.resetPage;
            }
            if (samples >= MAX_SAMPLES) return;
            String nextState = event + ":" + version + ":" + incomingRows + ":" + complete + ":" + refreshing
                + ":" + locked + ":" + reset + ":" + rows.get().size() + ":" + loading.get()
                + ":" + (selected.get() != null) + ":" + selectedChanges;
            if (nextState.equals(state)) return;
            state = nextState;
            samples++;
            write(event);
        }

        void finish() { write("close"); }

        private void write(String event) {
            MaterialPreparation.Page displayed = snapshot.get();
            org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").info(
                "[material-view] instance=" + instance.id + " viewNs=" + started + " event=" + event
                    + " request=" + version + " reference=" + reference.get() + " filter=" + filter.get()
                    + " revision=" + revision + " displayRevision=" + (displayed == null ? -1 : displayed.revision)
                    + " incomingRows=" + incomingRows + " rows=" + rows.get().size() + " index=" + index.get()
                    + " complete=" + complete + " refreshing=" + refreshing + " locked=" + locked
                    + " resetPage=" + reset + " loading=" + loading.get() + " selected=" + (selected.get() != null)
                    + " displayComplete=" + (displayed != null && displayed.complete)
                    + " displayRefreshing=" + (displayed != null && displayed.refreshing)
                    + " requests=" + requests + " dispatched=" + dispatches + " received=" + received
                    + " applied=" + applied + " retainedPartial=" + retainedPartial + " clears=" + clears
                    + " selectedChanges=" + selectedChanges + " selectedKept=" + selectedKept
                    + " selectedCleared=" + selectedCleared + " failures=" + failures + " samples=" + samples
                    + " elapsedNs=" + (System.nanoTime() - started) + " failure=" + failure);
        }

        private String reason(String problem) {
            String value = problem == null ? "unknown" : problem.replace('\r', ' ').replace('\n', ' ');
            if (query != null && !query.isEmpty()) value = value.replace(query, "<query>");
            value = value.replaceAll("[A-Za-z0-9+/=_:-]{32,}", "<opaque>");
            return value.length() <= 160 ? value : value.substring(0, 157) + "...";
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        version++;
        subscription.close();
        subscription = SingleplayerSession.Query.NONE;
        if (probe != null && ArchitectDiagnostics.debugEnabled()) probe.finish();
        rows.set(Collections.emptyList());
        snapshot.set(null);
        selected.set(null);
    }
}
