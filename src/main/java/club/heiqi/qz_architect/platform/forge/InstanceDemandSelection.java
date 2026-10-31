package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.UUID;

import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.IWorldAccess;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.BuildJob;
import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Unit;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.platform.forge.construction.ForgeConstructionWorld;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.storage.construction.CompletionPages;

/** 每轮只有有界单元交接；语义与材料仍使用原能力，世界只在宿主线程读取。 */
final class InstanceDemandSelection implements MaterialDemandResolver.Selection, IWorldAccess {

    private static final int MAX_PENDING = 128;
    private static final long MAX_BYTES = 16L * 1024 * 1024;
    private final InstanceFacts facts;
    private final Path progressPath;
    private final MaterialDemandResolver.Snapshot resolver;
    private final ForgeBlockContent content;
    private final ContentRegistry<ConstructionData.Capability> capabilities;
    private final ForgeConstructionWorld source;
    private final WorldServer world;
    private final Runnable wake;
    private final String key = UUID.randomUUID().toString();
    private final ArrayDeque<Pending> pending = new ArrayDeque<>(), ready = new ArrayDeque<>();
    private final long[] low = new long[3], high = new long[3];
    private final club.heiqi.qz_architect.storage.construction.ConstructionPreparation preparation =
        new club.heiqi.qz_architect.storage.construction.ConstructionPreparation();
    private final Path progressRoot;
    private final long progressRevision;
    private final java.util.function.LongSupplier currentResolverRevision;
    private final long resolverRevision;
    private final CompletionPages.Revision progressVersion;
    private final long semanticRevision;
    private CompletionPages progress;
    private long bytes;
    private int outstanding;
    private volatile long unloaded, conflicts, unsupported, observed;
    private volatile boolean blocked, changed, closed;
    private boolean hostClosed, readingPreparation;

    private static final class Pending {
        final ConstructionData.Target target;
        final Resolution full;
        final long bytes;
        Resolution result;
        Pending(ConstructionData.Target target, Resolution full, long bytes) {
            this.target = target;
            this.full = full;
            this.bytes = bytes;
        }
    }

    InstanceDemandSelection(InstanceFacts facts, WorldServer world, Path progressRoot,
        MaterialDemandResolver.Snapshot resolver, java.util.function.LongSupplier currentResolverRevision, Runnable wake) {
        this.facts = facts;
        this.world = world;
        this.resolver = resolver;
        this.currentResolverRevision = currentResolverRevision;
        this.wake = wake;
        this.progressRoot = progressRoot;
        progressPath = CompletionPages.file(progressRoot, facts);
        progressVersion = tracking() == Tracking.STATIC ? CompletionPages.observe(progressRoot, facts) : null;
        progressRevision = progressVersion == null ? 0 : progressVersion.value();
        resolverRevision = resolver.revision;
        semanticRevision = club.heiqi.qz_architect.core.content.ContentSemantics.currentRevision();
        content = ForgeBlockContent.snapshot();
        capabilities = content.construction(facts.transform);
        source = new ForgeConstructionWorld(facts, world, ConstructionStatus.Mode.SURVIVAL, content);
        long[] a = facts.transform.cell(0, 0, 0), b = facts.transform.cell(facts.sizeX - 1, facts.sizeY - 1, facts.sizeZ - 1);
        for (int axis = 0; axis < 3; axis++) {
            low[axis] = Math.min(a[axis], b[axis]) - 1;
            high[axis] = Math.max(a[axis], b[axis]) + 1;
        }
        if (tracking() == Tracking.DYNAMIC) {
            world.addWorldAccess(this);
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(this);
        }
    }

    @Override
    public String key() { return key; }
    @Override
    public String basis() { return progressPath.toString() + ":" + tracking(); }
    @Override
    public Tracking tracking() { return facts.construction.tracking; }
    @Override
    public long unloaded() { return unloaded; }
    @Override
    public long conflicts() { return conflicts; }
    @Override
    public long unsupported() { return unsupported; }
    @Override
    public boolean waiting() { return blocked && !readingPreparation; }
    @Override
    public boolean invalid() {
        return changed || progressVersion != null && (progressVersion.pending() || progressRevision != progressVersion.value())
            || currentResolverRevision.getAsLong() != resolverRevision
            || semanticRevision != club.heiqi.qz_architect.core.content.ContentSemantics.currentRevision();
    }
    boolean closed() { return closed; }
    boolean progressReady() { return progressVersion == null || !progressVersion.pending(); }

    @Override
    public Resolution select(ContentReader reader, long x, long y, long z, Unit unit, Resolution full) throws IOException {
        if (closed) throw new IOException("实例剩余需求用途已关闭");
        synchronized (pending) {
            if (outstanding >= MAX_PENDING || bytes >= MAX_BYTES) { blocked = true; return null; }
        }
        ConstructionData.Prepared prepared = preparation.prepare(reader,
            new ConstructionData.Target(x, y, z, unit.content.ref), MAX_BYTES,
            club.heiqi.qz_architect.storage.construction.ConstructionPreparation.TARGET_BYTES, content.semantics(),
            facts.transform, System.nanoTime() + 2_000_000L);
        readingPreparation = prepared.targets.isEmpty();
        if (readingPreparation) {
            if (prepared.minimum > MAX_BYTES) throw new IOException("单个材料解释超过有界工作集");
            return null;
        }
        ConstructionData.Target target = prepared.targets.get(0);
        // 自由组合的叶已由材料流按实际格位去重；伴随成员只供校验，不再次计入成本。
        ConstructionData.Target materialTarget = !target.members.isEmpty() && target.interpretation != null
            && !target.interpretation.hasCompanion
                ? new ConstructionData.Target(x, y, z, target.ref, target.content, Collections.emptyList(),
                    target.semanticBytes, target.interpretation) : target;
        // 原注册能力决定精确物品；共同解释只作为已准入上下文传入，避免另立材料表。
        Resolution contextual = resolver.resolveAt(reader, x, y, z, new Unit(unit.content, Collections.emptyList(), materialTarget));
        if (!contextual.additional.isEmpty()) contextual = contextual.uncertain();
        if (tracking() == Tracking.STATIC) {
            if (progress == null) progress = new CompletionPages(progressPath, facts, false);
            BuildJob.Completion completion = progress.pin(target);
            if (completion == null) throw new IOException("静态材料单元超过完成页工作集");
            try { return gap(completion.done() ? contextual.afterPlacement() : contextual); }
            finally { completion.close(); }
        }
        long held = targetBytes(target);
        for (MaterialDemand.Row row : contextual.rows) held = Math.addExact(held, row.memoryBytes());
        if (held > MAX_BYTES) { unsupported++; return contextual.uncertain(); }
        synchronized (pending) {
            if (bytes + held > MAX_BYTES) { blocked = true; return null; }
            bytes = Math.addExact(bytes, held);
            outstanding++;
            pending.addLast(new Pending(target, contextual, held));
        }
        return Resolution.empty();
    }

    private static long targetBytes(ConstructionData.Target target) {
        long held = 256L + target.content.value.memoryBytes();
        if (target.interpretation != null) held = Math.addExact(held, target.interpretation.memoryBytes());
        for (ConstructionData.Target member : target.members) {
            held = Math.addExact(held, 256L + member.content.value.memoryBytes());
            if (member.interpretation != null) held = Math.addExact(held, member.interpretation.memoryBytes());
        }
        return held;
    }

    private Resolution gap(Resolution value) {
        if (!value.resolved) unsupported++;
        return value;
    }

    @Override
    public Resolution extra(Resolution full) {
        if (full.rows.isEmpty() && full.resolved) return full;
        unsupported++;
        return full.uncertain();
    }

    @Override
    public Resolution poll() {
        synchronized (pending) {
            Pending value = ready.pollFirst();
            if (value == null) return null;
            bytes -= value.bytes;
            outstanding--;
            blocked = false;
            return value.result;
        }
    }

    @Override
    public boolean pending() {
        synchronized (pending) {
            boolean waiting = outstanding != 0;
            blocked = waiting && ready.isEmpty();
            return waiting;
        }
    }

    /** 宿主连续消费同一批，只有真实背压才唤醒后台续进。 */
    void pump(long deadline) {
        if (closed) { closeHost(); return; }
        boolean published = false;
        while (System.nanoTime() < deadline) {
            Pending value;
            synchronized (pending) { value = pending.pollFirst(); }
            if (value == null) break;
            observed++;
            try {
                ConstructionData.Actual actual = source.observeLoaded(value.target);
                if (actual == null) { unloaded++; value.result = value.full.uncertain(); }
                else {
                    ConstructionData.Capability capability = capabilities.find(value.target.interpretation == null
                        ? value.target.content.contract : value.target.interpretation.identity);
                    ConstructionData.Result result = capability == null
                        ? ConstructionData.Result.of(ConstructionData.Status.UNSUPPORTED, "内容尚无现场核对能力")
                        : capability.compare(value.target.content, actual, ConstructionStatus.Mode.SURVIVAL);
                    if (result.status == ConstructionData.Status.SATISFIED) value.result = value.full.afterPlacement();
                    else {
                        value.result = value.full;
                        if (result.status == ConstructionData.Status.CONFLICT) conflicts++;
                        if (result.status == ConstructionData.Status.UNSUPPORTED) value.result = value.full.uncertain();
                    }
                    if (!value.result.resolved) unsupported++;
                }
            } catch (IOException | IllegalArgumentException failure) {
                // 读取失败不是满足；保留已知材料并使本轮不可用于转移。
                unsupported++;
                value.result = value.full.uncertain();
                changed = true;
                ServerRuntime.LOG.error("实例现场校验失败 instance=" + facts.id + " cell=" + value.target.x
                    + "," + value.target.y + "," + value.target.z, failure);
            }
            synchronized (pending) { if (!closed) ready.addLast(value); blocked = false; }
            published = true;
        }
        if (published) wake.run();
    }

    @Override
    public void close() throws IOException {
        closed = true;
        synchronized (pending) { pending.clear(); ready.clear(); bytes = 0; outstanding = 0; blocked = false; }
        if (progressVersion != null) progressVersion.close();
        preparation.clear();
        if (progress != null) { progress.close(); progress = null; }
    }

    void retireHost() {
        closed = true;
        changed = true;
        if (progressVersion != null) progressVersion.close();
        closeHost();
        wake.run();
    }

    void closeHost() {
        if (hostClosed) return;
        hostClosed = true;
        if (tracking() == Tracking.DYNAMIC) {
            world.removeWorldAccess(this);
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.unregister(this);
        }
        source.close();
    }

    @cpw.mods.fml.common.eventhandler.SubscribeEvent
    public void chunkLoaded(net.minecraftforge.event.world.ChunkEvent.Load event) { chunkChanged(event); }
    @cpw.mods.fml.common.eventhandler.SubscribeEvent
    public void chunkUnloaded(net.minecraftforge.event.world.ChunkEvent.Unload event) { chunkChanged(event); }
    private void chunkChanged(net.minecraftforge.event.world.ChunkEvent event) {
        if (event.world != world) return;
        int x = event.getChunk().xPosition << 4, z = event.getChunk().zPosition << 4;
        dirty(x, Integer.MIN_VALUE, z, x + 15, Integer.MAX_VALUE, z + 15);
    }

    private void dirty(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        if (observed != 0 && maxX >= low[0] && minX <= high[0] && maxY >= low[1] && minY <= high[1]
            && maxZ >= low[2] && minZ <= high[2]) changed = true;
    }
    @Override public void markBlockForUpdate(int x, int y, int z) { dirty(x, y, z, x, y, z); }
    @Override public void markBlockForRenderUpdate(int x, int y, int z) { dirty(x, y, z, x, y, z); }
    @Override public void markBlockRangeForRenderUpdate(int x, int y, int z, int ex, int ey, int ez) { dirty(x, y, z, ex, ey, ez); }
    @Override public void playSound(String name, double x, double y, double z, float volume, float pitch) {}
    @Override public void playSoundToNearExcept(EntityPlayer player, String name, double x, double y, double z, float volume, float pitch) {}
    @Override public void spawnParticle(String name, double x, double y, double z, double dx, double dy, double dz) {}
    @Override public void onEntityCreate(Entity entity) {}
    @Override public void onEntityDestroy(Entity entity) {}
    @Override public void playRecord(String name, int x, int y, int z) {}
    @Override public void broadcastSound(int sound, int x, int y, int z, int data) {}
    @Override public void playAuxSFX(EntityPlayer player, int effect, int x, int y, int z, int data) {}
    @Override public void destroyBlockPartially(int breaker, int x, int y, int z, int progress) {}
    @Override public void onStaticEntitiesChanged() {}
}
