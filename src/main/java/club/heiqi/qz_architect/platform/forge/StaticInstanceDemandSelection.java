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
    private final CompletionPages.Revision version;
    private final long revision;
    private CompletionPages progress;

    StaticInstanceDemandSelection(InstanceFacts facts, Path progressRoot, MaterialDemandResolver.Snapshot resolver,
        LongSupplier currentResolverRevision, LongSupplier currentContentRevision, Runnable wake) {
        super(facts, progressRoot, resolver, currentResolverRevision, currentContentRevision, wake);
        progressPath = CompletionPages.file(progressRoot, facts);
        version = CompletionPages.observe(progressRoot, facts);
        revision = version.value();
    }

    @Override
    public Tracking tracking() { return Tracking.STATIC; }
    @Override
    public boolean invalid() { return super.invalid() || version.pending() || revision != version.value(); }
    @Override
    boolean progressReady() { return !version.pending(); }

    @Override
    protected Resolution select(ConstructionData.Target target, Resolution full) throws IOException {
        if (progress == null) progress = new CompletionPages(progressPath, facts, false);
        BuildJob.Completion completion = progress.pin(target);
        if (completion == null) throw new IOException("静态材料单元超过执行页工作集");
        try {
            Resolution result = completion.done() ? full.afterPlacement() : full;
            if (!result.resolved) unsupported++;
            return result;
        } finally { completion.close(); }
    }

    @Override
    void closeHost() { if (!finished) version.close(); }

    @Override
    public void close() throws IOException {
        super.close();
        version.close();
        if (progress != null) { progress.close(); progress = null; }
    }
}
