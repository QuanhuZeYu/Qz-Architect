package club.heiqi.qz_architect.platform.forge.construction;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import net.minecraft.world.WorldServer;
import club.heiqi.qz_architect.content.vanilla.VanillaConstruction;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.BuildJob;
import club.heiqi.qz_architect.core.construction.ConstructionMaterials;
import club.heiqi.qz_architect.core.construction.RoundProgress;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialItems;
import club.heiqi.qz_architect.platform.forge.content.VanillaMaterialItems;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.construction.ConstructionMeasurement;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.qz_architect.platform.forge.ForgeJobDriver;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.storage.construction.ConstructionBackend;

/** 宿主线程装配内容贡献者与世界端口；单一活动作业复用共享后台、调度器和内存额度。 */
public final class ForgeConstructionFactory {
    private ForgeConstructionFactory(){}
    /** 安装物品由宿主注册表解析，床使用 minecraft:bed 物品契约。 */
    static Map<String,ConstructionData.Material> materials(){
        Map<String,ConstructionData.Material> materials=new HashMap<>();
        for(Map.Entry<String,MaterialDemand.Row> entry:VanillaMaterialItems.snapshot().entrySet()) {
            MaterialDemand.Row row=entry.getValue();materials.put(entry.getKey(),new ConstructionData.Material(row.identity,row.damage,row.count));
        }
        return materials;
    }
    public static BuildJob start(InstanceFacts facts,WorldServer world,BlueprintLibrary library,MaterialContainer container,RoundProgress progress,ExecutorService worker,JobScheduler scheduler,SnapshotBudget budget,BuildJob.Listener listener){
        Map<String,ConstructionData.Material> materials=materials();
        ConstructionMaterials stock=new ConstructionMaterials(container,material->new MaterialContainer.Key(ForgeMaterialItems.key(material.identity,material.damage,null),material.identity,material.damage,null));
        ForgeConstructionWorld source=new ForgeConstructionWorld(facts,world,club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode.SURVIVAL);
        String context="instance="+facts.id+" round="+progress.snapshot().round+" mode=SURVIVAL direction="+facts.construction.axis
            +(facts.construction.reverse?"-":"+")+" chunkSlices="+facts.construction.chunkSlices;
        ConstructionMeasurement measurement=new ConstructionMeasurement(ArchitectDiagnostics::efficiencyEnabled,
            ArchitectDiagnostics::efficiencyRevision,message->ServerRuntime.LOG.info("[construction-efficiency] "+message),context);
        return new BuildJob(facts,source,new ConstructionBackend(facts,library,VanillaConstruction.registry(materials,facts.transform),source.maximumCellBytes(),java.util.Collections.singleton("forge:creative_block_source")),
            stock,progress,worker,scheduler,budget,listener,measurement,ForgeJobDriver::budgetNanos);
    }
}
