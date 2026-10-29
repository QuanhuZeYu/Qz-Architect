package club.heiqi.qz_architect.content.vanilla;

import java.util.Map;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 施工与捕获共用内容契约，注册能力负责状态与精确材料解释。 */
public final class VanillaConstruction {
    private VanillaConstruction() {}
    public static ContentRegistry<ConstructionData.Capability> registry(Map<String,ConstructionData.Material> materials){return registry(materials,SpatialTransform.identity(1,1,1));}
    public static ContentRegistry<ConstructionData.Capability> registry(Map<String,ConstructionData.Material> materials,SpatialTransform transform){
        ContentRegistry<ConstructionData.Capability> registry=new ContentRegistry<>("construction-body");
        for(String identity:VanillaContracts.FULL_BLOCKS)register(registry,materials,transform,identity,VanillaBlockState.Kind.FULL);
        for(String identity:VanillaContracts.STAIRS)register(registry,materials,transform,identity,VanillaBlockState.Kind.STAIRS);
        register(registry,materials,transform,VanillaContracts.CHEST,VanillaBlockState.Kind.CHEST);
        register(registry,materials,transform,"minecraft:trapped_chest",VanillaBlockState.Kind.CHEST);
        registry.register(VanillaContracts.BED,"qz:vanilla",null,new VanillaBedConstruction(materials.get(VanillaContracts.BED),transform));
        return registry;
    }
    private static void register(ContentRegistry<ConstructionData.Capability> registry,Map<String,ConstructionData.Material> materials,SpatialTransform transform,String identity,VanillaBlockState.Kind kind){
        registry.register(identity,"qz:vanilla",null,new VanillaBlockConstruction(identity,materials.get(identity),kind,transform));
    }
}
