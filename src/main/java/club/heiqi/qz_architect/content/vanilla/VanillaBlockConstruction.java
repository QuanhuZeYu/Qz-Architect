package club.heiqi.qz_architect.content.vanilla;

import java.util.Collections;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.construction.ConstructionData.Result;
import club.heiqi.qz_architect.core.construction.ConstructionData.Status;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 按正式状态判断主体满足性并生成动作；生存建造安装宿主可替换格位，保留已有箱体。 */
final class VanillaBlockConstruction implements ConstructionCapability {
    private final String identity;private final Material material;private final VanillaBlockState.Kind kind;private final SpatialTransform transform;
    VanillaBlockConstruction(String identity,Material material,VanillaBlockState.Kind kind,SpatialTransform transform){this.identity=identity;this.material=material;this.kind=kind;this.transform=transform;}
    private Result evaluate(ContentRecord target,ConstructionData.Actual actual,Mode mode,boolean force){
        SemanticValue state=VanillaBlockState.transform(target,transform);boolean te=kind==VanillaBlockState.Kind.CHEST;
        if(state==null||!identity.equals(target.contract)||!actual.target.members.isEmpty())return Result.of(Status.UNSUPPORTED,"主体状态或变换不能由本能力表达");
        boolean same=identity.equals(actual.identity)&&actual.tileEntity==te;
        if(same&&state.equals(actual.state))return Result.of(Status.SATISFIED,"");
        boolean overwrite=mode==Mode.CREATIVE&&force;
        if(!overwrite&&identity.equals("minecraft:air"))return Result.of(Status.CONFLICT,"目标为空气，现场须由玩家清理");
        if(!overwrite&&(mode==Mode.SURVIVAL?!actual.replaceable:!actual.identity.equals("minecraft:air")||actual.tileEntity))
            return new Result(Status.CONFLICT,mode==Mode.SURVIVAL?material:null,"现场主体冲突，未启用强制覆盖");
        if(mode==Mode.CREATIVE)return Result.of(Status.NEEDED,"");
        if(material==null)return Result.of(Status.UNSUPPORTED,"没有可确认的精确主体材料");
        return new Result(Status.NEEDED,material,"");
    }
    @Override public Result compare(ContentRecord target,ConstructionData.Actual actual,Mode mode){return evaluate(target,actual,mode,false);}
    @Override public Plan plan(ContentRecord target,ConstructionData.Actual actual,Mode mode,boolean force){
        Result result=evaluate(target,actual,mode,force);Action action=null;
        if(result.status==Status.NEEDED){Placement placement=new Placement(actual.target,identity,VanillaBlockState.transform(target,transform),kind==VanillaBlockState.Kind.CHEST,actual);
            action=new Action(Collections.singletonList(placement),mode==Mode.CREATIVE&&force,result.material==null?Collections.emptyList():Collections.singletonList(result.material));}
        return new Plan(result,action);
    }
}
