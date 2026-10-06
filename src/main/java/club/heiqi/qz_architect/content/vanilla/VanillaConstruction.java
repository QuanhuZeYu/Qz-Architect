package club.heiqi.qz_architect.content.vanilla;

import java.util.Map;
import java.util.Collections;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ScanJob;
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
            registry.register(identity,"qz:vanilla",null,new ConstructionCapability(){
                @Override public Result compare(ContentRecord target,ScanJob.Actual actual,InstanceFacts.Type type){return evaluate(target,actual,type,false);}
                private Result evaluate(ContentRecord target,ScanJob.Actual actual,InstanceFacts.Type type,boolean force){
                    if(!target.ref.partition.equals(ContentRecord.ENTRY)||target.value.type!=SemanticValue.Type.PROPERTIES
                        ||!target.value.propertyValues().isEmpty())return Result.of(Status.UNSUPPORTED,"该完整方块语义尚未支持");
                    if(identity.equals(actual.identity)&&actual.metadata==0&&!actual.tileEntity)return Result.of(Status.SATISFIED,"");
                    boolean overwrite=type==InstanceFacts.Type.CREATIVE&&force;
                    if(!overwrite&&identity.equals("minecraft:air"))return Result.of(Status.CONFLICT,"目标为空气，现场须由玩家清理");
                    if(!overwrite&&(!actual.identity.equals("minecraft:air")||actual.tileEntity))return new Result(Status.CONFLICT,type==InstanceFacts.Type.SURVIVAL?material:null,"现场主体冲突，未启用强制覆盖");
                    if(type==InstanceFacts.Type.CREATIVE)return Result.of(Status.NEEDED,"");
                    if(material==null)return Result.of(Status.UNSUPPORTED,"没有可确认的精确主体材料");
                    return new Result(Status.NEEDED,material,"");
                }
                @Override public Plan plan(ContentRecord target,ScanJob.Actual actual,InstanceFacts.Type type,boolean force){
                    Result result=evaluate(target,actual,type,force);Action action=result.status==Status.NEEDED?new Action(actual.target,identity,0,actual,type==InstanceFacts.Type.CREATIVE&&force,result.material==null?Collections.emptyList():Collections.singletonList(result.material)):null;
                    return new Plan(result,action);
                }
            });
        }
        return registry;
    }
}