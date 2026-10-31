package club.heiqi.qz_architect.platform.forge.construction;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.ConstructionMeasurement;
import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.qz_architect.platform.forge.ForgeJobDriver;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;

/**
 * 调用方按当前玩家事实裁决权限；创造策略归本作业所有。
 * 服务器宿主线程创建作业，调用方负责加入 scheduler。
 */
public final class ForgeCreativeRestoreFactory {

    private ForgeCreativeRestoreFactory() {}

    public static CreativeRestoreJob start(InstanceFacts facts, WorldServer world, BlueprintLibrary library,
        ExecutorService worker, JobScheduler scheduler, SnapshotBudget budget, Consumer<CreativeRestoreJob> listener) {
        Objects.requireNonNull(facts);
        Objects.requireNonNull(library);
        // 格位使用实例变换，正文以完整来源恢复；已注册语义能力负责可表达方向的变换。
        ForgeCreativeRestoreWorld access = new ForgeCreativeRestoreWorld(facts, world);
        String context = "instance=" + facts.id
            + " round="
            + UUID.randomUUID()
            + " direction="
            + facts.construction.axis
            + (facts.construction.reverse ? "-" : "+")
            + " chunkSlices="
            + facts.construction.chunkSlices;
        ConstructionMeasurement measurement = new ConstructionMeasurement(
            ArchitectDiagnostics::efficiencyEnabled,
            ArchitectDiagnostics::efficiencyRevision,
            message -> ServerRuntime.LOG.info("[construction-efficiency] " + message),
            context);
        if (ArchitectDiagnostics.debugEnabled()) ServerRuntime.LOG.info("[construction-debug] start " + context);
        final club.heiqi.qz_architect.core.construction.ConstructionStatus.Stage[] previous = { null };
        ForgeCreativeRestoreBackend backend = new ForgeCreativeRestoreBackend(facts, library, access);
        access.onProblem(backend::problem);
        return new CreativeRestoreJob(
            facts.id,
            backend,
            access,
            worker,
            scheduler,
            budget,
            changed -> {
                if (ArchitectDiagnostics.debugEnabled() && previous[0] != changed.status().stage)
                    ServerRuntime.LOG.info(
                        "[construction-debug] " + context
                            + " state="
                            + changed.state()
                            + " phase="
                            + changed.status().stage);
                previous[0] = changed.status().stage;
                listener.accept(changed);
            },
            measurement,
            ForgeJobDriver::budgetNanos);
    }
}
