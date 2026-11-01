package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.UUID;
import java.util.function.LongSupplier;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Unit;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.storage.construction.CompletionPages;
import club.heiqi.qz_architect.storage.construction.ConstructionPreparation;

/** 只共享目标解释与版本边界；静态执行记录和动态宿主事实由各自系统拥有。 */
abstract class InstanceDemandSelection implements MaterialDemandResolver.Selection {

    protected static final long MAX_BYTES = 16L * 1024 * 1024;
    protected final InstanceFacts facts;
    protected final ForgeBlockContent content;
    protected final Runnable wake;
    protected volatile long unsupported;
    protected volatile boolean changed, closed, finished;
    private final MaterialDemandResolver.Snapshot resolver;
    private final LongSupplier currentResolverRevision, currentContentRevision;
    private final long semanticRevision, contentRevision;
    private final String key = UUID.randomUUID().toString(), basis;
    private final ConstructionPreparation preparation = new ConstructionPreparation();
    protected boolean readingPreparation;
    protected long entityRecords;

    InstanceDemandSelection(InstanceFacts facts, Path progressRoot, MaterialDemandResolver.Snapshot resolver,
        LongSupplier currentResolverRevision, LongSupplier currentContentRevision, Runnable wake) {
        this.facts = facts;
        this.resolver = resolver;
        this.currentResolverRevision = currentResolverRevision;
        this.currentContentRevision = currentContentRevision;
        contentRevision = currentContentRevision.getAsLong();
        this.wake = wake;
        basis = CompletionPages.file(progressRoot, facts).toString();
        semanticRevision = club.heiqi.qz_architect.core.content.ContentSemantics.currentRevision();
        content = ForgeBlockContent.snapshot();
    }

    @Override
    public final String key() { return key; }
    @Override
    public final String basis() { return basis + ":" + tracking(); }
    @Override
    public final long unsupported() { return unsupported; }
    @Override
    public boolean invalid() {
        return closed || changed || currentResolverRevision.getAsLong() != resolver.revision
            || currentContentRevision.getAsLong() != contentRevision
            || semanticRevision != club.heiqi.qz_architect.core.content.ContentSemantics.currentRevision();
    }

    boolean closed() { return closed; }
    boolean scanning() { return !finished && !closed; }
    boolean reusable(InstanceFacts current, Path progressRoot) {
        return finished && !invalid() && tracking() == current.construction.tracking
            && basis.equals(CompletionPages.file(progressRoot, current).toString());
    }
    boolean progressReady() { return true; }
    protected boolean accepts() { return true; }

    @Override
    public final Resolution select(ContentReader reader, long x, long y, long z, Unit unit, Resolution full)
        throws IOException {
        if (closed) throw new IOException("实例材料用途已关闭");
        if (!accepts()) return null;
        ConstructionData.Prepared prepared = preparation.prepare(reader,
            new ConstructionData.Target(x, y, z, unit.content.ref), MAX_BYTES, ConstructionPreparation.TARGET_BYTES,
            content.semantics(), facts.transform, System.nanoTime() + 2_000_000L);
        readingPreparation = prepared.targets.isEmpty();
        if (readingPreparation) {
            if (prepared.minimum > MAX_BYTES) throw new IOException("单个材料解释超过有界工作集");
            return null;
        }
        ConstructionData.Target target = prepared.targets.get(0);
        // 自由组合的叶沿实际格位去重；伴随成员只供解释与观察，保留原材料能力的唯一计数权威。
        ConstructionData.Target materialTarget = !target.members.isEmpty() && target.interpretation != null
            && !target.interpretation.hasCompanion
                ? new ConstructionData.Target(x, y, z, target.ref, target.content, Collections.emptyList(),
                    target.semanticBytes, target.interpretation) : target;
        Resolution contextual = resolver.resolveAt(reader, x, y, z,
            new Unit(unit.content, Collections.emptyList(), materialTarget));
        return select(target, contextual);
    }

    protected abstract Resolution select(ConstructionData.Target target, Resolution full) throws IOException;

    @Override
    public final Resolution extra(ContentReader reader, club.heiqi.qz_architect.core.content.ContentRecord record,
        Resolution full) throws IOException {
        if (club.heiqi.qz_architect.core.content.ContentRecord.ENTITY.equals(record.ref.partition)) {
            if (!accepts()) return null;
            entityRecords = ((club.heiqi.qz_architect.storage.binary.BodyReader) reader).recordCount();
            ConstructionData.Target target = club.heiqi.qz_architect.storage.construction.EntityTargetPreparation.prepare(
                reader, record, content.semantics(), facts.transform);
            return select(target, full);
        }
        if (!club.heiqi.qz_architect.content.vanilla.VanillaContracts.INVENTORY.equals(record.contract)) return extra(full);
        if (!accepts()) return null;
        long x = club.heiqi.qz_architect.core.content.SemanticFields.get(record.value, "x").bits();
        long y = club.heiqi.qz_architect.core.content.SemanticFields.get(record.value, "y").bits();
        long z = club.heiqi.qz_architect.core.content.SemanticFields.get(record.value, "z").bits();
        ConstructionData.Prepared prepared = preparation.prepare(reader,
            new ConstructionData.Target(x, y, z, reader.cellReference(x, y, z)), MAX_BYTES,
            ConstructionPreparation.TARGET_BYTES, content.semantics(), facts.transform, System.nanoTime() + 2_000_000L);
        readingPreparation = prepared.targets.isEmpty();
        if (readingPreparation) {
            if (prepared.minimum > MAX_BYTES) throw new IOException("单个库存解释超过有界工作集");
            return null;
        }
        ConstructionData.Target owner = prepared.targets.get(0);
        if (owner.x != x || owner.y != y || owner.z != z) {
            ConstructionData.Target found = null;
            for (ConstructionData.Target member : owner.members)
                if (member.x == x && member.y == y && member.z == z) found = member;
            if (found == null) throw new IllegalStateException("库存材料解释丢失来源格位");
            owner = found;
        }
        String identity = owner.interpretation == null ? owner.content.contract : owner.interpretation.identity;
        club.heiqi.qz_architect.core.content.ContentRecord inventory = new club.heiqi.qz_architect.core.content.ContentRecord(
            record.ref, club.heiqi.qz_architect.content.vanilla.InventoryConstruction.CONTRACT,
            club.heiqi.qz_architect.core.content.SemanticValue.properties(
                club.heiqi.qz_architect.core.content.SemanticValue.property("owner", club.heiqi.qz_architect.core.content.SemanticValue.text(identity)),
                club.heiqi.qz_architect.core.content.SemanticValue.property("inventory", club.heiqi.qz_architect.core.content.SemanticFields.get(record.value, "data"))));
        return selectContents(club.heiqi.qz_architect.content.vanilla.InventoryConstruction.target(owner, inventory), full);
    }

    protected abstract Resolution selectContents(ConstructionData.Target target, Resolution full) throws IOException;

    @Override
    public final Resolution extra(Resolution full) {
        if (full.rows.isEmpty() && full.resolved) return full;
        unsupported++;
        return full.uncertain();
    }

    @Override
    public final void finished() { observationsFinished(); finished = true; }

    protected void observationsFinished() {}

    void pump(long deadline) { if (closed) closeHost(); }

    /** 完成快照归有界缓存拥有；关闭一页只停止扫描，事实失效仍由所属系统监听。 */
    void retireHost() {
        if (finished) return;
        changed = true;
        closed = true;
        closeHost();
        wake.run();
    }

    void invalidateHost() {
        changed = true;
        closed = true;
        closeHost();
        wake.run();
    }

    void closeHost() {}

    @Override
    public void close() throws IOException {
        closed = true;
        preparation.clear();
    }
}
