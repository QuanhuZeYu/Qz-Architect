package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.storage.construction.CompletionPages;

/** 活跃订阅持有一页需求；库存只重叠合，所属事实失效后才交付下一轮有界扫描。 */
final class MaterialPreparationQuery implements MaterialDemandService.Subscription {

    private static final long OVERLAY_NANOS = 500_000_000L;
    private final MaterialDemandService demands;
    private final InstanceMaterialService supply;
    private final Supplier<InstanceFacts> current;
    private final InstanceFacts fixed;
    private final EntityPlayerMP player;
    private final Path card, progressRoot;
    private final WorldServer world;
    private final BooleanSupplier locked;
    private final String target;
    private MaterialDemandService.Subscription reading, inventoryCheck;
    private InstanceDemandSelection selection;
    private MaterialDemandService.PreparedPage latest;
    private Consumer<Outcome<MaterialPreparation.Page>> reply;
    private String query;
    private MaterialPreparation.Filter filter;
    private long containerRevision = -1, nextOverlay, nextInventoryCheck;
    private boolean finished, observing, inFlight, stalePublished, resetting, resetPage;
    private QueryProbe probe;

    MaterialPreparationQuery(MaterialDemandService demands, InstanceMaterialService supply,
        Supplier<InstanceFacts> current, EntityPlayerMP player, Path card, BooleanSupplier locked,
        WorldServer world, Path progressRoot) {
        this.demands = demands;
        this.supply = supply;
        this.current = current;
        this.player = player;
        this.card = card;
        this.locked = locked;
        this.world = world;
        this.progressRoot = progressRoot;
        fixed = current.get();
        target = CompletionPages.file(progressRoot, fixed).toString();
        if (!fixed.contentAvailable()) throw new IllegalArgumentException("实例内容不可用：" + fixed.contentProblem);
    }

    MaterialDemandService.Subscription read(String query, MaterialPreparation.Filter filter, String cursor,
        Consumer<Outcome<MaterialPreparation.Page>> reply) {
        this.query = query;
        this.filter = java.util.Objects.requireNonNull(filter);
        this.reply = reply;
        if (!observing) { demands.observe(this); observing = true; }
        round(cursor);
        return this;
    }

    private InstanceFacts validate() {
        InstanceFacts facts = current.get();
        if (!facts.contentAvailable() || !target.equals(CompletionPages.file(progressRoot, facts).toString())
            || facts.construction.tracking != fixed.construction.tracking)
            throw new IllegalArgumentException("实例目标或材料模式已变化，请刷新");
        return facts;
    }

    private void round(String cursor) {
        if (finished) return;
        try {
            validate();
            if (selection == null) selection = demands.selection(fixed, world, progressRoot);
            inFlight = true;
            QueryProbe tracing = probe();
            if (tracing != null) { tracing.rounds++; tracing.sample("round", null); }
            // 先撤销上一页的操作资格，再接纳可能同步完成或失败的后继读取。
            if (latest != null && latest.demand.complete) publish(page());
            MaterialDemandService.Subscription subscription = demands.remaining(card, fixed.content, selection,
                query, cursor, false, outcome -> {
                    if (finished) return;
                    if (!outcome.success()) { fail(outcome.error); return; }
                    try {
                        validate();
                        MaterialDemandService.PreparedPage received = outcome.value;
                        if (received.selection instanceof InstanceDemandSelection)
                            selection = (InstanceDemandSelection) received.selection;
                        MaterialDemand.Page demand = received.demand;
                        QueryProbe observed = probe();
                        if (observed != null) {
                            if (demand.complete) observed.completed++;
                            else observed.partials++;
                        }
                        inFlight = !demand.complete;
                        // 同一查询的后继轮次先在后台累积；完整显示页只由后继完整页替换。
                        if (latest != null && latest.demand.complete && inFlight) {
                            if (observed != null) { observed.retainedPartial++; observed.sample("retained", null); }
                            if (!stalePublished) publish(page());
                            return;
                        }
                        MaterialPreparation.Page result = page(received, inFlight, resetPage || resetting);
                        if (demand.complete) {
                            reading = null;
                            if (result.rows.isEmpty() && demand.nextCursor != null) {
                                // 筛选尚有后续候选页时，旧显示页继续保留到真正可交付的结果。
                                if (observed != null) { observed.skipped++; observed.sample("skip", result); }
                                round(demand.nextCursor);
                                return;
                            }
                            if (resetting) { resetPage = true; resetting = false; }
                        }
                        latest = received;
                        publish(result);
                    } catch (IOException | IllegalArgumentException failure) { fail(failure.getMessage()); }
                });
            reading = inFlight ? subscription : null;
            if (finished) subscription.close();
        } catch (IOException | IllegalArgumentException failure) { fail(failure.getMessage()); }
    }

    private MaterialPreparation.Page page() throws IOException {
        return page(latest, inFlight, resetPage);
    }

    private MaterialPreparation.Page page(MaterialDemandService.PreparedPage value, boolean scanning,
        boolean firstPage) throws IOException {
        InstanceFacts facts = validate();
        MaterialDemand.Page demand = value.demand;
        containerRevision = supply.revision(facts);
        boolean current = value.current();
        stalePublished = !current;
        long unverified = Math.max(demand.unverified, current ? 0 : 1);
        boolean verified = demand.complete && unverified == 0 && demand.unloaded == 0;
        boolean refreshing = demand.complete && (scanning || !current);
        List<MaterialPreparation.Item> source = supply.preparation(facts, player, value, MaterialPreparation.Filter.ALL);
        List<MaterialPreparation.Item> rows = new ArrayList<>(source.size());
        for (MaterialPreparation.Item item : source) {
            MaterialPreparation.Item row = new MaterialPreparation.Item(item.material, item.key, item.stored,
                item.available, demand.complete && demand.unsupported == 0);
            if (filter.accepts(row)) rows.add(row);
        }
        nextOverlay = System.nanoTime() + OVERLAY_NANOS;
        return new MaterialPreparation.Page(rows, containerRevision, demand.unresolved,
            locked.getAsBoolean() || !verified, demand.nextCursor, demand.complete, demands.publication(),
            demand.processedCells, demand.totalCells, demand.processedExtras, demand.totalExtras,
            demand.processedMergeRows, demand.tracking, demand.remaining, unverified, demand.unloaded,
            demand.conflicts, demand.unsupported, refreshing, firstPage);
    }

    void pump(long deadline) {
        if (finished || System.nanoTime() >= deadline) return;
        try {
            InstanceFacts facts = validate();
            long now = System.nanoTime();
            if (latest != null && (containerRevision != supply.revision(facts) || now >= nextOverlay
                || !latest.current() && !stalePublished)) {
                publish(page());
            }
            if (inventoryCheck == null && !inFlight && latest != null && latest.current()
                && selection instanceof DynamicInstanceDemandSelection
                && ((DynamicInstanceDemandSelection) selection).inventories() && now >= nextInventoryCheck) {
                DynamicInstanceDemandSelection baseline = (DynamicInstanceDemandSelection) selection;
                nextInventoryCheck = now + OVERLAY_NANOS;
                boolean[] completed = { false };
                QueryProbe tracing = probe();
                long recheckStarted = tracing == null ? 0 : System.nanoTime();
                if (tracing != null) tracing.rechecksStarted++;
                MaterialDemandService.Subscription checking = demands.recheckInventory(card, fixed, world, progressRoot, baseline, outcome -> {
                    completed[0] = true;
                    if (tracing != null && MaterialDemandProbe.enabled(tracing.debugRevision)) {
                        tracing.rechecksCompleted++;
                        long elapsed = System.nanoTime() - recheckStarted;
                        tracing.recheckSumNs += elapsed;
                        tracing.recheckMaxNs = Math.max(tracing.recheckMaxNs, elapsed);
                    }
                    inventoryCheck = null;
                    nextInventoryCheck = System.nanoTime() + OVERLAY_NANOS;
                    if (!finished && selection == baseline && (!outcome.success() || outcome.value)) baseline.invalidateHost();
                });
                inventoryCheck = completed[0] ? null : checking;
            }
            if (!inFlight && latest != null && !latest.current() && selection != null && selection.progressReady()) {
                selection.invalidateHost();
                selection = null;
                // 游标只属于旧轮次；新世界快照从同一查询首页连续发布。
                resetting = true;
                round(null);
            }
        } catch (IOException | IllegalArgumentException failure) { fail(failure.getMessage()); }
    }

    private void publish(MaterialPreparation.Page page) {
        QueryProbe tracing = probe();
        if (tracing != null) { tracing.published++; tracing.sample("publish", page); }
        reply.accept(Outcome.ok(page));
    }

    private QueryProbe probe() {
        if (!ArchitectDiagnostics.debugEnabled()) { probe = null; return null; }
        if (probe == null || probe.debugRevision != ArchitectDiagnostics.revision()) probe = new QueryProbe();
        return probe;
    }

    /** 只观察订阅边界；修订号关联前端回执，但不将每次库存叠合当作状态边沿。 */
    private final class QueryProbe {
        private static final int MAX_SAMPLES = 32;
        private final long debugRevision = ArchitectDiagnostics.revision(), started = System.nanoTime();
        private long rechecksStarted, rechecksCompleted, recheckSumNs, recheckMaxNs;
        private long rounds, partials, retainedPartial, published, completed, skipped, failures;
        private long revision = -1, unverified, unloaded;
        private int samples, rows = -1;
        private boolean complete, refreshing, locked, reset;
        private String state = "", failure = "";

        void sample(String event, MaterialPreparation.Page page) {
            if (page != null) {
                revision = page.revision;
                rows = page.rows.size();
                complete = page.complete;
                refreshing = page.refreshing;
                locked = page.locked;
                reset = page.resetPage;
                unverified = page.unverified;
                unloaded = page.unloaded;
            }
            if (samples >= MAX_SAMPLES) return;
            String next = event + ":" + rounds + ":" + rows + ":" + complete + ":" + refreshing
                + ":" + locked + ":" + reset + ":" + inFlight + ":" + unverified + ":" + unloaded;
            if (next.equals(state)) return;
            state = next;
            samples++;
            write(event);
        }

        void finish() { write("close"); }

        private void write(String event) {
            ServerRuntime.LOG.info("[material-query] instance=" + fixed.id + " subscriptionNs=" + started
                + " selection=" + (selection == null ? "none" : selection.key()) + " debugRevision=" + debugRevision
                + " rechecksStarted=" + rechecksStarted + " rechecksCompleted=" + rechecksCompleted
                + " recheckSumNs=" + recheckSumNs + " recheckMaxNs=" + recheckMaxNs
                + " event=" + event + " tracking=" + fixed.construction.tracking + " filter=" + filter
                + " round=" + rounds + " revision=" + revision + " rows=" + rows
                + " complete=" + complete + " refreshing=" + refreshing + " locked=" + locked
                + " resetPage=" + reset + " inFlight=" + inFlight
                + " current=" + (latest != null && latest.current()) + " unverified=" + unverified + " unloaded=" + unloaded
                + " partial=" + partials + " retainedPartial=" + retainedPartial + " published=" + published
                + " completed=" + completed + " skipped=" + skipped + " failures=" + failures
                + " samples=" + samples + " elapsedNs=" + (System.nanoTime() - started) + " failure=" + failure);
        }

        private String reason(String problem) {
            String value = problem == null ? "unknown" : problem.replace('\r', ' ').replace('\n', ' ');
            if (query != null && !query.isEmpty()) value = value.replace(query, "<query>");
            value = value.replaceAll("[A-Za-z0-9+/=_:-]{32,}", "<opaque>");
            return value.length() <= 160 ? value : value.substring(0, 157) + "...";
        }
    }

    boolean closed() { return finished; }

    @Override
    public void close() {
        if (finished) return;
        finished = true;
        if (reading != null) reading.close();
        reading = null;
        if (inventoryCheck != null) inventoryCheck.close();
        inventoryCheck = null;
        if (selection != null) selection.retireHost();
        if (probe != null && MaterialDemandProbe.enabled(probe.debugRevision)) probe.finish();
        latest = null;
    }

    private void fail(String problem) {
        if (finished) return;
        QueryProbe tracing = probe();
        if (tracing != null) { tracing.failures++; tracing.failure = tracing.reason(problem); }
        close();
        reply.accept(Outcome.failed(problem));
    }
}
