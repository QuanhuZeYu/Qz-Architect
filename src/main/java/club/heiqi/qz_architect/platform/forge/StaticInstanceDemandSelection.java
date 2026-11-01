package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.LongSupplier;

import club.heiqi.qz_architect.core.construction.BuildJob;
import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.storage.construction.CompletionPages;

/** 静态材料只读取目标与自身执行页，独立于宿主世界及动态观察。 */
final class StaticInstanceDemandSelection extends InstanceDemandSelection {

    private final Path progressPath;
    private final CompletionPages.Revision version, contentVersion, entityVersion;
    private final long revision, contentsRevision, entitiesRevision;
    private CompletionPages progress, contents, entities;
    private boolean needsDynamicCheck;

    StaticInstanceDemandSelection(InstanceFacts facts, Path progressRoot, MaterialDemandResolver.Snapshot resolver,
        LongSupplier currentResolverRevision, LongSupplier currentContentRevision, Runnable wake) {
        super(facts, progressRoot, resolver, currentResolverRevision, currentContentRevision, wake);
        progressPath = CompletionPages.file(progressRoot, facts);
        version = CompletionPages.observe(progressRoot, facts);
        revision = version.value();
        contentVersion = CompletionPages.observeContents(progressRoot, facts);
        contentsRevision = contentVersion.value();
        entityVersion = CompletionPages.observeEntities(progressRoot, facts);
        entitiesRevision = entityVersion.value();
    }

    @Override
    public Tracking tracking() { return Tracking.STATIC; }
    @Override
    public boolean invalid() { return super.invalid() || version.pending() || revision != version.value()
        || contentVersion.pending() || contentsRevision != contentVersion.value()
        || entityVersion.pending() || entitiesRevision != entityVersion.value(); }
    @Override
    boolean progressReady() { return !version.pending() && !contentVersion.pending() && !entityVersion.pending(); }

    @Override
    protected Resolution select(ConstructionData.Target target, Resolution full) throws IOException {
        if (club.heiqi.qz_architect.core.content.ContentRecord.ENTITY.equals(target.ref.partition)) {
            if (entities == null) entities = CompletionPages.entities(CompletionPages.entitiesFile(progressPath), facts, entityRecords, false, () -> {});
            BuildJob.Completion own = entities.pin(target);
            if (own == null) throw new IOException("实体完成页工作集不足");
            try {
                if (own.done()) return Resolution.empty();
                if (own.uncertainState()) { needsDynamicCheck = true; return full.uncertain(); }
                if (!full.resolved || target.interpretation == null || !target.interpretation.semanticComplete
                    || target.interpretation.problem != null && !target.interpretation.problem.isEmpty()) {
                    unsupported++;
                    return full.uncertain();
                }
                return full;
            } finally { own.close(); }
        }
        if (progress == null) progress = new CompletionPages(progressPath, facts, false);
        BuildJob.Completion completion = progress.pin(target);
        if (completion == null) throw new IOException("静态材料单元超过执行页工作集");
        try {
            int state = contentState(target);
            Resolution result = InventoryDemand.remaining(full, completion.done(), state == 2);
            if (state == 1) { needsDynamicCheck = true; result = result.uncertain(); }
            if (!result.resolved) unsupported++;
            return result;
        } finally { completion.close(); }
    }

    private int contentState(ConstructionData.Target target) throws IOException {
        if (contents == null) contents = CompletionPages.contents(CompletionPages.contentsFile(progressPath), facts, false, () -> {});
        BuildJob.Completion completion = contents.pin(target);
        if (completion == null) throw new IOException("库存材料单元超过完成页工作集");
        try { return completion.done() ? 2 : completion.uncertainState() ? 1 : 0; } finally { completion.close(); }
    }

    @Override
    protected Resolution selectContents(ConstructionData.Target target, Resolution full) throws IOException {
        int state = contentState(target);
        if (state == 2) return Resolution.empty();
        if (state == 1) { needsDynamicCheck = true; unsupported++; return full.uncertain(); }
        return full;
    }

    @Override
    public long unverified() { return needsDynamicCheck ? 1 : 0; }

    @Override
    void closeHost() { if (!finished) { version.close(); contentVersion.close(); entityVersion.close(); } }

    @Override
    public void close() throws IOException {
        super.close();
        version.close();
        contentVersion.close();
        entityVersion.close();
        if (entities != null) { entities.close(); entities = null; }
        if (contents != null) { contents.close(); contents = null; }
        if (progress != null) { progress.close(); progress = null; }
    }
}
