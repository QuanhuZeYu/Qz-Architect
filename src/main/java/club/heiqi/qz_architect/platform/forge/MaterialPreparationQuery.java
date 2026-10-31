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

import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.storage.construction.CompletionPages;

/** 活跃订阅持有一页需求；库存只重叠合，动态在消费期间连续交付有界扫描轮次。 */
final class MaterialPreparationQuery implements MaterialDemandService.Subscription {

    private static final long REFRESH_NANOS = 500_000_000L;
    private final MaterialDemandService demands;
    private final InstanceMaterialService supply;
    private final Supplier<InstanceFacts> current;
    private final InstanceFacts fixed;
    private final EntityPlayerMP player;
    private final Path card, progressRoot;
    private final WorldServer world;
    private final BooleanSupplier locked;
    private final String target;
    private MaterialDemandService.Subscription reading;
    private InstanceDemandSelection selection;
    private MaterialDemandService.PreparedPage latest;
    private Consumer<Outcome<MaterialPreparation.Page>> reply;
    private String query, requestedCursor;
    private MaterialPreparation.Filter filter;
    private long containerRevision = -1, nextRefresh, nextOverlay;
    private boolean finished, observing, inFlight, stalePublished;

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
        requestedCursor = cursor;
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
            MaterialDemandService.Subscription subscription = demands.remaining(card, fixed.content, selection,
                query, cursor, false, outcome -> {
                    if (finished) return;
                    if (!outcome.success()) { fail(outcome.error); return; }
                    try {
                        validate();
                        latest = outcome.value;
                        if (latest.selection instanceof InstanceDemandSelection)
                            selection = (InstanceDemandSelection) latest.selection;
                        stalePublished = false;
                        MaterialDemand.Page demand = latest.demand;
                        if (demand.complete) {
                            inFlight = false;
                            reading = null;
                            nextRefresh = System.nanoTime() + REFRESH_NANOS;
                        }
                        MaterialPreparation.Page result = page();
                        if (demand.complete && result.rows.isEmpty() && demand.nextCursor != null) {
                            round(demand.nextCursor);
                            return;
                        }
                        reply.accept(Outcome.ok(result));
                    } catch (IOException | IllegalArgumentException failure) { fail(failure.getMessage()); }
                });
            reading = inFlight ? subscription : null;
            if (finished) subscription.close();
        } catch (IllegalArgumentException failure) { fail(failure.getMessage()); }
    }

    private MaterialPreparation.Page page() throws IOException {
        InstanceFacts facts = validate();
        MaterialDemand.Page demand = latest.demand;
        containerRevision = supply.revision(facts);
        boolean current = latest.current();
        stalePublished = !current;
        long unverified = Math.max(demand.unverified, current ? 0 : 1);
        boolean verified = demand.complete && unverified == 0 && demand.unloaded == 0;
        List<MaterialPreparation.Item> source = supply.preparation(facts, player, latest, MaterialPreparation.Filter.ALL);
        List<MaterialPreparation.Item> rows = new ArrayList<>(source.size());
        for (MaterialPreparation.Item item : source) {
            MaterialPreparation.Item value = new MaterialPreparation.Item(item.material, item.key, item.stored,
                item.available, verified && demand.unsupported == 0);
            if (filter.accepts(value)) rows.add(value);
        }
        nextOverlay = System.nanoTime() + REFRESH_NANOS;
        return new MaterialPreparation.Page(rows, containerRevision, demand.unresolved,
            locked.getAsBoolean() || !verified, demand.nextCursor, demand.complete, demands.publication(),
            demand.processedCells, demand.totalCells, demand.processedExtras, demand.totalExtras,
            demand.processedMergeRows, demand.tracking, demand.remaining, unverified, demand.unloaded,
            demand.conflicts, demand.unsupported);
    }

    void pump(long deadline) {
        if (finished || System.nanoTime() >= deadline) return;
        try {
            InstanceFacts facts = validate();
            long now = System.nanoTime();
            if (latest != null && (containerRevision != supply.revision(facts) || now >= nextOverlay
                || !latest.current() && !stalePublished)) {
                reply.accept(Outcome.ok(page()));
            }
            if (!inFlight && ((fixed.construction.tracking == Tracking.DYNAMIC && now >= nextRefresh)
                || latest != null && !latest.current() && selection != null && selection.progressReady())) {
                if (selection != null) { selection.invalidateHost(); selection.retireHost(); }
                selection = null;
                // 游标只属于旧轮次；新世界快照从同一查询首页连续发布。
                requestedCursor = null;
                round(null);
            }
        } catch (IOException | IllegalArgumentException failure) { fail(failure.getMessage()); }
    }

    boolean closed() { return finished; }

    @Override
    public void close() {
        if (finished) return;
        finished = true;
        if (reading != null) reading.close();
        reading = null;
        if (selection != null) selection.retireHost();
        latest = null;
    }

    private void fail(String problem) {
        if (finished) return;
        close();
        reply.accept(Outcome.failed(problem));
    }
}
