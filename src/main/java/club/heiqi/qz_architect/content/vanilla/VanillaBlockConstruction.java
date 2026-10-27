package club.heiqi.qz_architect.content.vanilla;

import java.util.Collections;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ScanJob;
import club.heiqi.qz_architect.core.construction.ScanJob.Material;
import club.heiqi.qz_architect.core.construction.ScanJob.Result;
import club.heiqi.qz_architect.core.construction.ScanJob.Status;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 主体满足性和动作只依赖正式状态；宿主负责编码，箱子配置保留现场TE与库存。 */
final class VanillaBlockConstruction implements ConstructionCapability {
    private final String identity;private final Material material;private final VanillaBlockState.Kind kind;private final SpatialTransform transform;
    VanillaBlockConstruction(String identity,Material material,VanillaBlockState.Kind kind,SpatialTransform transform){this.identity=identity;this.material=material;this.kind=kind;this.transform=transform;}
    private Result evaluate(ContentRecord target,ScanJob.Actual actual,InstanceFacts.Type type,boolean force){
        SemanticValue state=VanillaBlockState.transform(target,transform);boolean te=kind==VanillaBlockState.Kind.CHEST;
        if(state==null||!identity.equals(target.contract)||!actual.target.members.isEmpty())return Result.of(Status.UNSUPPORTED,"主体状态或变换不能由本能力表达");
        boolean same=identity.equals(actual.identity)&&actual.tileEntity==te;
        if(same&&state.equals(actual.state))return Result.of(Status.SATISFIED,"");
        boolean overwrite=type==InstanceFacts.Type.CREATIVE&&force;
        if(!overwrite&&identity.equals("minecraft:air"))return Result.of(Status.CONFLICT,"目标为空气，现场须由玩家清理");
        boolean configuration=type==InstanceFacts.Type.SURVIVAL&&te&&same;
        if(!overwrite&&!configuration&&(!actual.identity.equals("minecraft:air")||actual.tileEntity))
            return new Result(Status.CONFLICT,type==InstanceFacts.Type.SURVIVAL?material:null,"现场主体冲突，未启用强制覆盖");
        if(type==InstanceFacts.Type.CREATIVE||configuration)return Result.of(Status.NEEDED,"");
        if(material==null)return Result.of(Status.UNSUPPORTED,"没有可确认的精确主体材料");
        return new Result(Status.NEEDED,material,"");
    }
    @Override public Result compare(ContentRecord target,ScanJob.Actual actual,InstanceFacts.Type type){return evaluate(target,actual,type,false);}
    @Override public Plan plan(ContentRecord target,ScanJob.Actual actual,InstanceFacts.Type type,boolean force){
        Result result=evaluate(target,actual,type,force);Action action=null;
        if(result.status==Status.NEEDED){Placement placement=new Placement(actual.target,identity,VanillaBlockState.transform(target,transform),kind==VanillaBlockState.Kind.CHEST,actual);
            action=new Action(Collections.singletonList(placement),type==InstanceFacts.Type.CREATIVE&&force,result.material==null?Collections.emptyList():Collections.singletonList(result.material));}
        return new Plan(result,action);
    }
}
