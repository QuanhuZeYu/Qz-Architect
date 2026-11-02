package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.function.LongSupplier;

import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.IWorldAccess;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.platform.forge.construction.ForgeConstructionWorld;

/** 动态材料独立持有宿主观察及失效监听，后台只交接有界单元。 */
// Forge 的订阅包装器在独立类加载器中跨包调用，订阅方法的声明类必须可公开访问。
public final class DynamicInstanceDemandSelection extends InstanceDemandSelection implements IWorldAccess {

    // 未消费容量涵盖 pending、宿主在途和 ready，与工作片额度及宿主 deadline 独立。
    // 目标仍逐项受既有 MAX_BYTES 保留量背压约束，不代表所有瞬时分配的硬上限。
    private static final int MAX_PREFETCH_TARGETS = 4096;
    private final ContentRegistry<ConstructionData.Capability> capabilities;
    private final ForgeConstructionWorld source;
    private final WorldServer world;
    private final ArrayDeque<Pending> pending = new ArrayDeque<>(), ready = new ArrayDeque<>();
    private final long[] low = new long[3], high = new long[3];
    private long bytes;
    private int outstanding;
    private volatile long unloaded, conflicts, observed;
    private volatile boolean blocked;
    private boolean hostClosed;
    private final MaterialDemandProbe.Scan timing;
    private volatile boolean inventories;
    private volatile byte[] inventoryFingerprint;
    private final java.security.MessageDigest inventoryHash = newInventoryHash();
    private final java.io.DataOutputStream inventoryFacts = new java.io.DataOutputStream(new java.io.OutputStream() {
        @Override public void write(int value) { inventoryHash.update((byte) value); }
        @Override public void write(byte[] value, int offset, int length) { inventoryHash.update(value, offset, length); }
    });

    private static java.security.MessageDigest newInventoryHash() {
        try { return java.security.MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    MaterialDemandProbe.Scan timing() {
        return timing != null && MaterialDemandProbe.enabled(timing.revision) ? timing : null;
    }
    void scanKind(String kind) { if (timing != null) timing.kind(kind); }

    boolean inventories() { return inventories; }
    byte[] inventoryFingerprint() {
        if (!finished) throw new IllegalStateException("库存观察尚未完成");
        return inventoryFingerprint.clone();
    }
    @Override protected void observationsFinished() { inventoryFingerprint = inventoryHash.digest(); }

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

    DynamicInstanceDemandSelection(InstanceFacts facts, WorldServer world, Path progressRoot,
        MaterialDemandResolver.Snapshot resolver, LongSupplier currentResolverRevision, LongSupplier currentContentRevision,
        Runnable wake) {
        super(facts, progressRoot, resolver, currentResolverRevision, currentContentRevision, wake);
        this.world = world;
        timing = ArchitectDiagnostics.debugEnabled() ? new MaterialDemandProbe.Scan(facts.id.toString(), key()) : null;
        capabilities = content.construction(facts.transform);
        capabilities.register(club.heiqi.qz_architect.content.vanilla.InventoryConstruction.CONTRACT, "qz:inventory", null,
            new club.heiqi.qz_architect.platform.forge.construction.ForgeInventoryConstruction());
        source = new ForgeConstructionWorld(facts, world, ConstructionStatus.Mode.SURVIVAL, content);
        long[] a = facts.transform.cell(0, 0, 0), b = facts.transform.cell(facts.sizeX - 1, facts.sizeY - 1, facts.sizeZ - 1);
        for (int axis = 0; axis < 3; axis++) {
            low[axis] = Math.min(a[axis], b[axis]) - 1;
            high[axis] = Math.max(a[axis], b[axis]) + 1;
        }
        world.addWorldAccess(this);
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(this);
    }

    @Override
    public boolean invalid() {
        return super.invalid() || content.revision()
            != club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.currentRevision();
    }

    @Override
    public Tracking tracking() { return Tracking.DYNAMIC; }
    @Override
    public long unloaded() { return unloaded; }
    @Override
    public long conflicts() { return conflicts; }
    @Override
    public boolean waiting() { return blocked && !readingPreparation; }

    @Override
    protected boolean accepts() {
        synchronized (pending) {
            if (outstanding >= MAX_PREFETCH_TARGETS || bytes >= MAX_BYTES) {
                blocked = ready.isEmpty();
                return false;
            }
            return true;
        }
    }

    @Override
    protected Resolution select(ConstructionData.Target target, Resolution full) {
        if (club.heiqi.qz_architect.core.content.ContentRecord.ENTITY.equals(target.ref.partition)
            || club.heiqi.qz_architect.content.vanilla.InventoryConstruction.CONTRACT.equals(target.content.contract)
            || club.heiqi.qz_architect.content.vanilla.InventoryConstruction.inline(target) != null) inventories = true;
        long held = targetBytes(target);
        for (MaterialDemand.Row row : full.rows) held = Math.addExact(held, row.memoryBytes());
        if (held > MAX_BYTES) { unsupported++; return full.uncertain(); }
        synchronized (pending) {
            if (bytes + held > MAX_BYTES) { blocked = ready.isEmpty(); return null; }
            bytes = Math.addExact(bytes, held);
            outstanding++;
            pending.addLast(new Pending(target, full, held));
            MaterialDemandProbe.Scan tracing = timing();
            if (tracing != null) tracing.queue(outstanding, pending.size(), bytes);
        }
        return Resolution.empty();
    }

    @Override
    protected Resolution selectContents(ConstructionData.Target target, Resolution full) { return select(target, full); }

    private static long targetBytes(ConstructionData.Target target) {
        long held = 256L + target.content.value.memoryBytes();
        club.heiqi.qz_architect.core.content.ContentRecord inventory =
            club.heiqi.qz_architect.content.vanilla.InventoryConstruction.CONTRACT.equals(target.content.contract)
                ? target.content : club.heiqi.qz_architect.content.vanilla.InventoryConstruction.inline(target);
        if (inventory != null) held = Math.addExact(held,
            club.heiqi.qz_architect.content.vanilla.InventoryConstruction.workBytes(inventory));
        if (target.interpretation != null) held = Math.addExact(held, target.interpretation.memoryBytes());
        for (ConstructionData.Target member : target.members) {
            held = Math.addExact(held, 256L + member.content.value.memoryBytes());
            if (member.interpretation != null) held = Math.addExact(held, member.interpretation.memoryBytes());
        }
        return held;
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

    @Override
    void pump(long deadline) {
        if (closed) { closeHost(); return; }
        MaterialDemandProbe.Scan tracing = timing();
        long started = tracing == null ? 0 : System.nanoTime();
        boolean published = false;
        while (System.nanoTime() < deadline) {
            Pending value;
            synchronized (pending) { value = pending.pollFirst(); }
            if (value == null) break;
            observed++;
            long singleStarted = tracing == null || !MaterialDemandProbe.enabled(tracing.revision) ? 0 : System.nanoTime();
            try {
                if (tracing != null) tracing.observed();
                ConstructionData.Actual actual = source.observeLoaded(value.target);
                if (actual == null) { unloaded++; value.result = value.full.uncertain(); }
                else {
                    value.result = inspect(value.target, value.full, actual);
                    if (!value.result.resolved) unsupported++;
                }
            } catch (IOException | IllegalArgumentException failure) {
                unsupported++;
                value.result = value.full.uncertain();
                ServerRuntime.LOG.error("实例动态材料检查失败 instance=" + facts.id + " cell=" + value.target.x
                    + "," + value.target.y + "," + value.target.z, failure);
            }
            if (tracing != null && singleStarted != 0 && MaterialDemandProbe.enabled(tracing.revision))
                tracing.single(System.nanoTime() - singleStarted);
            boolean wakeWorker;
            synchronized (pending) {
                if (closed) break;
                wakeWorker = ready.isEmpty();
                ready.addLast(value);
                blocked = false;
            }
            published = true;
            // 先发布可消费状态，再释放 selector 锁唤醒，保持 service → selector 锁序。
            if (wakeWorker) wake.run();
        }
        if (published) wake.run();
        if (tracing != null && MaterialDemandProbe.enabled(tracing.revision)) {
            tracing.host(System.nanoTime() - started);
            if (tracing.complete()) tracing.finish("complete");
        }
    }

    private Resolution inspect(ConstructionData.Target target, Resolution full, ConstructionData.Actual actual) throws IOException {
        if (club.heiqi.qz_architect.content.vanilla.InventoryConstruction.CONTRACT.equals(target.content.contract))
            return inspectContents(target, full, actual);
        if (club.heiqi.qz_architect.core.content.ContentRecord.ENTITY.equals(target.ref.partition)) {
            club.heiqi.qz_architect.storage.binary.ValueCodec.writeText(inventoryFacts, target.ref.partition);
            inventoryFacts.writeLong(target.ref.id);
            club.heiqi.qz_architect.storage.binary.ValueCodec.write(inventoryFacts, actual.state);
            club.heiqi.qz_architect.storage.binary.ValueCodec.writeText(inventoryFacts, actual.problem);
        }
        ConstructionData.Capability capability = capabilities.find(target.interpretation == null
            ? target.content.contract : target.interpretation.identity);
        ConstructionData.Result result = capability == null
            ? ConstructionData.Result.of(ConstructionData.Status.UNSUPPORTED, "内容尚无现场检查能力")
            : capability.compare(target.content, actual, ConstructionStatus.Mode.SURVIVAL);
        if (result.status == ConstructionData.Status.CONFLICT) conflicts++;
        if (result.status == ConstructionData.Status.UNSUPPORTED) return full.uncertain();
        Resolution remaining = InventoryDemand.remaining(full, result.status == ConstructionData.Status.SATISFIED, true);
        club.heiqi.qz_architect.core.content.ContentRecord inventory = club.heiqi.qz_architect.content.vanilla.InventoryConstruction.inline(target);
        Resolution contents = new Resolution(full.additional, full.resolved);
        if (inventory != null) {
            ConstructionData.Target contentTarget = club.heiqi.qz_architect.content.vanilla.InventoryConstruction.target(target, inventory);
            MaterialDemandProbe.Scan tracing = timing();
            if (tracing != null) tracing.observed();
            ConstructionData.Actual observed = source.observeLoaded(contentTarget);
            if (observed == null) { unloaded++; contents = contents.uncertain(); }
            else contents = inspectContents(contentTarget, contents, observed);
        }
        java.util.List<MaterialDemand.Row> rows = new java.util.ArrayList<>(remaining.rows);
        rows.addAll(contents.rows);
        return new Resolution(rows, remaining.resolved && contents.resolved, contents.rows);
    }

    private Resolution inspectContents(ConstructionData.Target target, Resolution full, ConstructionData.Actual actual) throws IOException {
        // 按需求等价事实归一并沿稳定坐标顺序生成指纹；不同异物的相同冲突无需重复发布。
        club.heiqi.qz_architect.storage.binary.ValueCodec.writeText(inventoryFacts, target.ref.partition);
        inventoryFacts.writeLong(target.ref.id);
        inventoryFacts.writeLong(target.x); inventoryFacts.writeLong(target.y); inventoryFacts.writeLong(target.z);
        club.heiqi.qz_architect.storage.binary.ValueCodec.writeText(inventoryFacts, actual.identity);
        club.heiqi.qz_architect.storage.binary.ValueCodec.writeText(inventoryFacts, actual.problem);
        inventoryFacts.writeLong(actual.sourceToken);
        club.heiqi.qz_architect.storage.binary.ValueCodec.write(inventoryFacts, actual.state);
        club.heiqi.qz_architect.core.construction.ConstructionCapability.Plan plan =
            new club.heiqi.qz_architect.platform.forge.construction.ForgeInventoryConstruction()
                .plan(target.content, actual, ConstructionStatus.Mode.SURVIVAL, false);
        if (plan.result.status == ConstructionData.Status.SATISFIED) return Resolution.empty();
        if (plan.action != null) return new Resolution(InventoryDemand.rows(plan.action.materials), full.resolved);
        if (plan.result.status == ConstructionData.Status.CONFLICT) conflicts++;
        return full.uncertain();
    }

    @Override
    public void close() throws IOException {
        super.close();
        synchronized (pending) { pending.clear(); ready.clear(); bytes = 0; outstanding = 0; blocked = false; }
    }

    @Override
    void closeHost() {
        if (hostClosed) return;
        hostClosed = true;
        world.removeWorldAccess(this);
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.unregister(this);
        source.close();
        MaterialDemandProbe.Scan tracing = timing();
        if (tracing != null) tracing.finish(tracing.complete() ? "complete" : "close");
    }

    // 调音仅标记 TileEntity 所属区块为脏，需从正式事件补足现场变化通知。
    @cpw.mods.fml.common.eventhandler.SubscribeEvent(priority = cpw.mods.fml.common.eventhandler.EventPriority.LOWEST)
    public void noteChanged(net.minecraftforge.event.world.NoteBlockEvent.Change event) {
        if (event.world == world && (event.getNote() != event.oldNote || event.getOctave() != event.oldOctave))
            dirty(event.x, event.y, event.z, event.x, event.y, event.z);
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
        if (!changed && observed != 0 && maxX >= low[0] && minX <= high[0] && maxY >= low[1] && minY <= high[1]
            && maxZ >= low[2] && minZ <= high[2]) {
            changed = true;
            wake.run();
        }
    }
    @Override public void markBlockForUpdate(int x, int y, int z) { dirty(x, y, z, x, y, z); }
    @Override public void markBlockForRenderUpdate(int x, int y, int z) { dirty(x, y, z, x, y, z); }
    @Override public void markBlockRangeForRenderUpdate(int x, int y, int z, int ex, int ey, int ez) { dirty(x, y, z, ex, ey, ez); }
    @Override public void playSound(String name, double x, double y, double z, float volume, float pitch) {}
    @Override public void playSoundToNearExcept(EntityPlayer player, String name, double x, double y, double z, float volume, float pitch) {}
    @Override public void spawnParticle(String name, double x, double y, double z, double dx, double dy, double dz) {}
    private void entityChanged(Entity entity) {
        net.minecraft.util.AxisAlignedBB box = entity.boundingBox;
        dirty(net.minecraft.util.MathHelper.floor_double(box.minX), net.minecraft.util.MathHelper.floor_double(box.minY),
            net.minecraft.util.MathHelper.floor_double(box.minZ), net.minecraft.util.MathHelper.floor_double(box.maxX),
            net.minecraft.util.MathHelper.floor_double(box.maxY), net.minecraft.util.MathHelper.floor_double(box.maxZ));
    }
    @Override public void onEntityCreate(Entity entity) { entityChanged(entity); }
    @Override public void onEntityDestroy(Entity entity) { entityChanged(entity); }
    @Override public void playRecord(String name, int x, int y, int z) {}
    @Override public void broadcastSound(int sound, int x, int y, int z, int data) {}
    @Override public void playAuxSFX(EntityPlayer player, int effect, int x, int y, int z, int data) {}
    @Override public void destroyBlockPartially(int breaker, int x, int y, int z, int progress) {}
    @Override public void onStaticEntitiesChanged() {}
}
