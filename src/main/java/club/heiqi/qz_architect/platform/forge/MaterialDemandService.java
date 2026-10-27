package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import club.heiqi.qz_architect.content.vanilla.VanillaMaterialDemand;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.platform.forge.content.VanillaMaterialItems;
import club.heiqi.qz_architect.storage.material.MaterialDemandCache;

/** 宿主只冻结授权后的内容身份和材料职责；共享文件工作者执行全部校验、IO、解算及分页。 */
final class MaterialDemandService implements AutoCloseable {
    private static final int MAX_PENDING = 4;
    private final ExecutorService worker;
    private final Consumer<Runnable> post;
    private final BooleanSupplier active;
    private final MaterialDemandResolver resolver = new MaterialDemandResolver();
    private final MaterialDemandCache cache;
    private int pending;
    private volatile boolean closed;
    MaterialDemandService(Path directory, ExecutorService worker, Consumer<Runnable> post, BooleanSupplier active) {
        this.worker = worker; this.post = post; this.active = active;
        VanillaMaterialDemand.register(resolver, VanillaMaterialItems.snapshot());
        // 创造复原来源备份只是主体凭据，不重复解释为独立内容或材料。
        resolver.register(club.heiqi.qz_architect.core.content.ContentRecord.ANNEX, "forge:creative_block_source", "qz:forge", null,
            unit -> MaterialDemandResolver.Resolution.empty());
        cache = new MaterialDemandCache(directory, () -> !closed && active.getAsBoolean(), resolver::revision);
    }
    MaterialDemandResolver resolver() { return resolver; }
    void page(Path card, BlueprintIdentity identity, String query, String cursor, Consumer<Outcome<MaterialDemand.Page>> reply) {
        if (closed) throw new IllegalArgumentException("材料查询会话已关闭");
        if (query != null && query.length() > 4096 || cursor != null && cursor.length() > 256)
            throw new IllegalArgumentException("材料查询或游标过长");
        if (pending >= MAX_PENDING) { reply.accept(Outcome.failed("材料查询正在处理，请稍后重试")); return; }
        MaterialDemandResolver.Snapshot fixed = resolver.snapshot(); pending++;
        try { worker.execute(() -> {
            Outcome<MaterialDemand.Page> result;
            try { result = Outcome.ok(cache.page(card, identity, fixed, query, cursor)); }
            catch (IOException | RuntimeException failure) {
                if (!closed && active.getAsBoolean()) ServerRuntime.LOG.error("蓝图材料需求读取失败 content=" + identity.id, failure);
                result = Outcome.failed("材料需求读取失败：" + failure.getMessage());
            }
            Outcome<MaterialDemand.Page> outcome = result;
            post.accept(() -> {
                pending--;
                if (!closed && active.getAsBoolean()) reply.accept(fixed.revision == resolver.revision() ? outcome
                    : Outcome.failed("材料注册能力已变化，请刷新"));
            });
        }); } catch (java.util.concurrent.RejectedExecutionException failure) { pending--; throw failure; }
    }
    /** 管理文件的调用者已在同一文件工作者上，按顺序立即失效。 */
    void invalidate(UUID content) {
        if (!closed) try { cache.invalidate(content); }
        catch (IOException failure) { ServerRuntime.LOG.error("材料缓存失效清理失败 content=" + content, failure); }
    }
    @Override public void close() {
        if (closed) return;
        closed = true;
        worker.execute(() -> {
            try { cache.close(); }
            catch (IOException failure) { ServerRuntime.LOG.error("关闭材料需求缓存失败", failure); }
        });
    }
}
