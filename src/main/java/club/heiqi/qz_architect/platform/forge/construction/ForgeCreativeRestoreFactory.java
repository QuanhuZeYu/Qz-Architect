package club.heiqi.qz_architect.platform.forge.construction;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import net.minecraft.world.WorldServer;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.construction.ConstructionMeasurement;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.platform.forge.ForgeJobDriver;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;

/** 权限由调用方按当前玩家事实裁决；本入口不把实例放置时的 type 当成当前权限。
 * 必须在服务器线程创建，返回值尚未加入 scheduler。 */
public final class ForgeCreativeRestoreFactory {
    private ForgeCreativeRestoreFactory(){}
    public static CreativeRestoreJob start(InstanceFacts facts,WorldServer world,BlueprintLibrary library,
        ExecutorService worker,JobScheduler scheduler,SnapshotBudget budget,Consumer<CreativeRestoreJob> listener){
        Objects.requireNonNull(facts);Objects.requireNonNull(library);
        // 原始 metadata、方块实体内部坐标和实体朝向尚未适配轴变换；预览支持变换不等于原始快照可直接复原。
        if(!facts.transform.isTranslation())throw new IllegalArgumentException("原始创造恢复只支持恒等朝向和平移，拒绝旋转或镜像");
        ForgeCreativeRestoreWorld access=new ForgeCreativeRestoreWorld(facts,world);
        String context="instance="+facts.id+" round="+UUID.randomUUID()+" direction="+facts.construction.axis
            +(facts.construction.reverse?"-":"+")+" chunkSlices="+facts.construction.chunkSlices;
        ConstructionMeasurement measurement=new ConstructionMeasurement(ArchitectDiagnostics::efficiencyEnabled,
            ArchitectDiagnostics::efficiencyRevision,message->ServerRuntime.LOG.info("[construction-efficiency] "+message),context);
        if(ArchitectDiagnostics.debugEnabled())ServerRuntime.LOG.info("[construction-debug] start "+context);
        final String[] previous={""};
        return new CreativeRestoreJob(new ForgeCreativeRestoreBackend(facts,library,access),access,worker,scheduler,budget,changed->{
            if(ArchitectDiagnostics.debugEnabled()&&!previous[0].equals(changed.detail()))
                ServerRuntime.LOG.info("[construction-debug] "+context+" state="+changed.state()+" phase="+changed.detail());
            previous[0]=changed.detail();listener.accept(changed);
        },measurement,ForgeJobDriver::budgetNanos);
    }
}
