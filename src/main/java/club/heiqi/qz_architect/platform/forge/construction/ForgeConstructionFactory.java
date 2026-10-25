package club.heiqi.qz_architect.platform.forge.construction;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.world.WorldServer;
import club.heiqi.qz_architect.content.vanilla.VanillaConstruction;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.BuildJob;
import club.heiqi.qz_architect.core.construction.ConstructionMaterials;
import club.heiqi.qz_architect.core.construction.RoundProgress;
import club.heiqi.qz_architect.core.construction.ScanJob;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialItems;
import club.heiqi.qz_architect.storage.construction.ConstructionBackend;

/** 宿主主线程装配正式内容与世界端口；唯一作业复用共享后台、调度及内存额度。 */
public final class ForgeConstructionFactory {
    private ForgeConstructionFactory(){}
    /** 安装物品由宿主注册表提供，床明确使用物品契约，不猜BlockBed对应的ItemBlock。 */
    static Map<String,ScanJob.Material> materials(){
        Map<String,ScanJob.Material> materials=new HashMap<>();java.util.List<String> identities=new java.util.ArrayList<>();
        java.util.Collections.addAll(identities,VanillaContracts.FULL_BLOCKS);java.util.Collections.addAll(identities,VanillaContracts.STAIRS);
        identities.add(VanillaContracts.CHEST);identities.add("minecraft:trapped_chest");
        for(String identity:identities){if(identity.equals("minecraft:air"))continue;Block block=(Block)Block.blockRegistry.getObject(identity);if(block==null||!identity.equals(Block.blockRegistry.getNameForObject(block)))continue;Item item=Item.getItemFromBlock(block);if(item==null)continue;String name=(String)Item.itemRegistry.getNameForObject(item);if(name!=null)materials.put(identity,new ScanJob.Material(name,0,1));}
        Object bed=Item.itemRegistry.getObject("minecraft:bed");if(bed instanceof Item&&"minecraft:bed".equals(Item.itemRegistry.getNameForObject(bed)))materials.put(VanillaContracts.BED,new ScanJob.Material("minecraft:bed",0,1));
        return materials;
    }
    public static BuildJob start(InstanceFacts facts,WorldServer world,BlueprintLibrary library,Path root,MaterialContainer container,RoundProgress progress,Path restored,ExecutorService worker,JobScheduler scheduler,SnapshotBudget budget,Consumer<Runnable> mailbox,BuildJob.Listener listener){
        Map<String,ScanJob.Material> materials=materials();
        ConstructionMaterials stock=new ConstructionMaterials(container,material->new MaterialContainer.Key(ForgeMaterialItems.key(material.identity,material.damage,null),material.identity,material.damage,null));
        return new BuildJob(facts,new ForgeConstructionWorld(facts,world),new ConstructionBackend(facts,library,root,VanillaConstruction.registry(materials,facts.transform),restored),stock,progress,worker,scheduler,budget,mailbox,listener,restored!=null,restored);
    }
}
