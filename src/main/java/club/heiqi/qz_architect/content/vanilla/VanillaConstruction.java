package club.heiqi.qz_architect.content.vanilla;

import java.util.Map;
import club.heiqi.qz_architect.core.construction.ScanJob;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 与捕获同一正式契约入口；状态及材料由贡献者解释，不从来源资料推断。 */
public final class VanillaConstruction {
    private VanillaConstruction() {}
    public static ContentRegistry<ScanJob.Capability> registry(Map<String,ScanJob.Material> materials){return registry(materials,SpatialTransform.identity(1,1,1));}
    public static ContentRegistry<ScanJob.Capability> registry(Map<String,ScanJob.Material> materials,SpatialTransform transform){
        ContentRegistry<ScanJob.Capability> registry=new ContentRegistry<>("construction-body");
        for(String identity:VanillaContracts.FULL_BLOCKS)register(registry,materials,transform,identity,VanillaStateMetadata.Kind.FULL);
        for(String identity:VanillaContracts.STAIRS)register(registry,materials,transform,identity,VanillaStateMetadata.Kind.STAIRS);
        register(registry,materials,transform,VanillaContracts.CHEST,VanillaStateMetadata.Kind.CHEST);
        register(registry,materials,transform,"minecraft:trapped_chest",VanillaStateMetadata.Kind.CHEST);
        registry.register(VanillaContracts.BED,"qz:vanilla",null,new VanillaBedConstruction(materials.get(VanillaContracts.BED),transform));
        return registry;
    }
    private static void register(ContentRegistry<ScanJob.Capability> registry,Map<String,ScanJob.Material> materials,SpatialTransform transform,String identity,VanillaStateMetadata.Kind kind){
        registry.register(identity,"qz:vanilla",null,new VanillaBlockConstruction(identity,materials.get(identity),kind,transform));
    }
}
