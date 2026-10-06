package club.heiqi.qz_architect.content.vanilla;

import java.util.Map;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.construction.ScanJob.Capability;
import club.heiqi.qz_architect.core.construction.ScanJob.Material;
import club.heiqi.qz_architect.core.construction.ScanJob.Result;
import club.heiqi.qz_architect.core.construction.ScanJob.Status;

/** 与捕获同一正式契约入口；只解释已确认的完整方块空属性，未知来源不猜材料。 */
public final class VanillaConstruction {
    private VanillaConstruction() {}
    public static ContentRegistry<Capability> registry(Map<String,Material> suppliedMaterials){
        ContentRegistry<Capability> registry=new ContentRegistry<>("construction-body");
        for(String identity:VanillaContracts.FULL_BLOCKS){
            Material material=suppliedMaterials.get(identity);
            registry.register(identity,"qz:vanilla",null,(target,actual,type)->{
                if(!target.ref.partition.equals(ContentRecord.ENTRY)||target.value.type!=SemanticValue.Type.PROPERTIES
                    ||!target.value.propertyValues().isEmpty())return Result.of(Status.UNSUPPORTED,"该完整方块语义尚未支持");
                if(identity.equals(actual.identity)&&actual.metadata==0&&!actual.tileEntity)return Result.of(Status.SATISFIED,"");
                if(identity.equals("minecraft:air"))return Result.of(Status.CONFLICT,"目标为空气，现场须由玩家清理");
                if(!actual.identity.equals("minecraft:air")||actual.tileEntity)return Result.of(Status.CONFLICT,"现场主体冲突，未启用强制覆盖");
                if(type==InstanceFacts.Type.CREATIVE)return Result.of(Status.NEEDED,"");
                if(material==null)return Result.of(Status.UNSUPPORTED,"没有可确认的精确主体材料");
                return new Result(Status.NEEDED,material,"");
            });
        }
        return registry;
    }
}
