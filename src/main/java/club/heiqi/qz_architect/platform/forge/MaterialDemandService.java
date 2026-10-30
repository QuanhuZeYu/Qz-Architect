package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockMaterialDemand;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.content.vanilla.InventoryMaterialDemand;
import club.heiqi.qz_architect.storage.material.MaterialDemandCache;

/** 宿主冻结授权后的内容身份和材料职责；材料工作者独占查询、缓存失效与关闭。 */
final class MaterialDemandService implements AutoCloseable {
    private static final int MAX_PENDING = 4;
    private static final int MAX_INVALIDATIONS = 16;
    private final SessionWorker worker;
    private final Consumer<Runnable> post;
    private final BooleanSupplier active;
    private final MaterialDemandResolver resolver = new MaterialDemandResolver();
    private final ForgeBlockMaterialDemand blocks = new ForgeBlockMaterialDemand();
    private final Path directory;
    private MaterialDemandCache cache;
    private final AtomicLong contentRevision = new AtomicLong();
    private final Set<UUID> invalidations = new HashSet<>();
    private long readingRevision;
    private int pending;
    private boolean invalidateAll, invalidationQueued;
    private volatile boolean closed;
    MaterialDemandService(Path directory, SessionWorker worker, Consumer<Runnable> post, BooleanSupplier active) {
        this.directory = directory; this.worker = worker; this.post = post; this.active = active;
        blocks.refresh(resolver);
        InventoryMaterialDemand.register(resolver, club.heiqi.qz_architect.platform.forge.content.ForgeInventoryMaterialItems::resolve);
        // 创造复原来源附件承载主体凭据，材料需求由主体解释。
        resolver.register(club.heiqi.qz_architect.core.content.ContentRecord.ANNEX, "forge:creative_block_source", "qz:forge", null,
            unit -> MaterialDemandResolver.Resolution.empty());
        cache = newCache();
    }
    private MaterialDemandCache newCache() {
        return new MaterialDemandCache(directory,
            () -> !closed && active.getAsBoolean() && readingRevision == contentRevision.get() && blocks.current(), resolver::revision);
    }
    private void refreshBlocks(){
        if(blocks.current())return;
        blocks.refresh(resolver);
        // 外部 provider 可接管所有默认入口；共同版本变化仍须让旧材料行和在途查询失效。
        synchronized(invalidations){
            contentRevision.incrementAndGet();invalidations.clear();invalidateAll=true;queueInvalidation();
        }
    }
    MaterialDemandResolver resolver() { refreshBlocks(); return resolver; }
    long contentRevision() { return contentRevision.get(); }
    void page(Path card, BlueprintIdentity identity, String query, String cursor, Consumer<Outcome<MaterialDemand.Page>> reply) {
        if (query != null && query.length() > 4096 || cursor != null && cursor.length() > 256)
            throw new IllegalArgumentException("材料查询或游标过长");
        read(identity, fixed -> cache.page(card, identity, fixed, query, cursor), reply);
    }
    void matching(Path card, BlueprintIdentity identity, List<MaterialDemand.Row> candidates, Consumer<Outcome<MaterialDemand.Page>> reply) {
        read(identity, fixed -> cache.matching(card, identity, fixed, candidates), reply);
    }
    /** 工作线程计算不透明精确键，宿主只按键查库存，避免在 tick 内散列完整物品资料。 */
    static final class PreparedPage {
        final MaterialDemand.Page demand;
        final List<String> keys;
        PreparedPage(MaterialDemand.Page demand){
            this.demand=demand;keys=new ArrayList<>(demand.rows.size());
            for(MaterialDemand.Row row:demand.rows)keys.add(club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialItems.key(row.identity,row.damage,row.data()));
        }
    }
    void preparation(Path card,BlueprintIdentity identity,String query,String cursor,Consumer<Outcome<PreparedPage>> reply){
        read(identity,fixed->new PreparedPage(cache.page(card,identity,fixed,query,cursor)),reply);
    }
    private interface Query<T> { T read(MaterialDemandResolver.Snapshot fixed) throws IOException; }
    private <T> void read(BlueprintIdentity identity, Query<T> query, Consumer<Outcome<T>> reply) {
        if (closed) throw new IllegalArgumentException("材料查询会话已关闭");
        if (pending >= MAX_PENDING) { reply.accept(Outcome.failed("材料查询正在处理，请稍后重试")); return; }
        refreshBlocks();
        MaterialDemandResolver.Snapshot fixed = resolver.snapshot();
        long version = contentRevision.get(); pending++;
        try { worker.execute(() -> {
            Outcome<T> result;
            try {
                applyInvalidations();
                if (version != contentRevision.get()) throw new IOException("蓝图内容已变化，请刷新材料需求");
                readingRevision = version;
                result = Outcome.ok(query.read(fixed));
            }
            catch (IOException | RuntimeException failure) {
                if (!closed && active.getAsBoolean()) ServerRuntime.LOG.error("蓝图材料需求读取失败 content=" + identity.id, failure);
                result = Outcome.failed("材料需求读取失败：" + failure.getMessage());
            }
            Outcome<T> outcome = result;
            post.accept(() -> {
                pending--;
                if (!closed && active.getAsBoolean()) reply.accept(!blocks.current() || fixed.revision != resolver.revision()
                    ? Outcome.failed("材料注册能力已变化，请刷新") : version != contentRevision.get()
                    ? Outcome.failed("蓝图内容已变化，请刷新材料需求") : outcome);
            });
        }); } catch (RejectedExecutionException failure) { pending--; reply.accept(Outcome.failed(worker.busyMessage())); }
    }
    /** 管理线程发布版本和有界失效信号后返回；材料工作者负责结束当前解算并更新缓存。 */
    void invalidate(UUID content) {
        synchronized (invalidations) {
            if (closed) return;
            contentRevision.incrementAndGet();
            if (!invalidateAll) {
                invalidations.add(content);
                if (invalidations.size() > MAX_INVALIDATIONS) { invalidations.clear(); invalidateAll = true; }
            }
            queueInvalidation();
        }
    }
    private void queueInvalidation() {
        if (closed || invalidationQueued) return;
        invalidationQueued = true;
        try {
            worker.execute(() -> {
                try { applyInvalidations(); }
                finally {
                    synchronized (invalidations) {
                        invalidationQueued = false;
                        if (invalidateAll || !invalidations.isEmpty()) queueInvalidation();
                    }
                }
            });
        } catch (RejectedExecutionException failure) {
            invalidationQueued = false;
            if (!closed) ServerRuntime.LOG.error("材料缓存失效入队失败", failure);
        }
    }
    private void applyInvalidations() {
        List<UUID> changed;
        boolean all;
        synchronized (invalidations) {
            changed = new ArrayList<>(invalidations); invalidations.clear();
            all = invalidateAll; invalidateAll = false;
        }
        if (all) { closeCache(); cache = newCache(); return; }
        for (UUID content : changed) try { cache.invalidate(content); }
        catch (IOException failure) { ServerRuntime.LOG.error("材料缓存失效清理失败 content=" + content, failure); }
    }
    private void closeCache() {
        try { cache.close(); }
        catch (IOException failure) { ServerRuntime.LOG.error("关闭材料需求缓存失败", failure); }
    }
    @Override public void close() {
        synchronized (invalidations) {
            if (closed) return;
            closed = true; invalidations.clear(); invalidateAll = false;
        }
        worker.finish(this::closeCache);
    }
}
