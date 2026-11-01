package club.heiqi.qz_architect.platform.forge.construction;

import java.util.concurrent.ExecutorService;

import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.BuildJob;
import club.heiqi.qz_architect.core.construction.ConstructionMaterials;
import club.heiqi.qz_architect.core.construction.ConstructionMeasurement;
import club.heiqi.qz_architect.core.construction.RoundProgress;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.qz_architect.platform.forge.ForgeJobDriver;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialItems;
import club.heiqi.qz_architect.storage.construction.ConstructionBackend;

/** 宿主线程装配内容贡献者与世界端口；单一活动作业复用共享后台、调度器和内存额度。 */
public final class ForgeConstructionFactory {

    private ForgeConstructionFactory() {}

    public static BuildJob start(InstanceFacts facts, WorldServer world, BlueprintLibrary library,
        java.nio.file.Path progressRoot, MaterialContainer container, RoundProgress progress, ExecutorService worker, JobScheduler scheduler,
        SnapshotBudget budget, ForgeConstructionWorld.PlayerContext player, BuildJob.Listener listener) {
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content = club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent
            .snapshot();
        ConstructionMaterials stock = new ConstructionMaterials(
            container,
            material -> new MaterialContainer.Key(
                ForgeMaterialItems.key(material.identity, material.damage, material.data()),
                material.identity,
                material.damage,
                material.data()));
        ForgeConstructionWorld source = new ForgeConstructionWorld(
            facts,
            world,
            club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode.SURVIVAL,
            content,
            java.util.Objects.requireNonNull(player));
        club.heiqi.qz_architect.core.content.ContentRegistry<club.heiqi.qz_architect.core.construction.ConstructionData.Capability> capabilities = content.construction(facts.transform);
        capabilities.register(club.heiqi.qz_architect.content.vanilla.InventoryConstruction.CONTRACT,
            "qz:inventory", null, new ForgeInventoryConstruction());
        String context = "instance=" + facts.id
            + " round="
            + progress.snapshot().round
            + " mode=SURVIVAL direction="
            + facts.construction.axis
            + (facts.construction.reverse ? "-" : "+")
            + " chunkSlices="
            + facts.construction.chunkSlices;
        ConstructionMeasurement measurement = new ConstructionMeasurement(
            ArchitectDiagnostics::efficiencyEnabled,
            ArchitectDiagnostics::efficiencyRevision,
            message -> ServerRuntime.LOG.info("[construction-efficiency] " + message),
            context);
        return new BuildJob(
            facts,
            source,
            new ConstructionBackend(
                facts,
                library,
                capabilities,
                source.maximumCellBytes(),
                new java.util.HashSet<>(java.util.Arrays.asList("forge:creative_block_source", "forge:block_source")),
                content.semantics(),
                message -> ServerRuntime.LOG.info("[construction-content] " + message))
                    .completionPath(facts.construction.tracking == club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking.STATIC
                        ? club.heiqi.qz_architect.storage.construction.CompletionPages.file(progressRoot, facts) : null),
            stock,
            facts.construction.tracking == club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking.STATIC
                ? club.heiqi.qz_architect.core.construction.ConstructionExecution.staticOnce()
                : club.heiqi.qz_architect.core.construction.ConstructionExecution.dynamic(),
            progress,
            worker,
            scheduler,
            budget,
            listener,
            measurement,
            ForgeJobDriver::budgetNanos);
    }
}
