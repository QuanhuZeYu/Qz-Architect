package club.heiqi.qz_architect.content.vanilla;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.construction.ConstructionData.Result;
import club.heiqi.qz_architect.core.construction.ConstructionData.Status;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 床的成员身份、几何关系和安装顺序均依赖正式语义；占用事实由施工能力单独裁决。 */
final class VanillaBedConstruction implements ConstructionCapability {
    private final Material material;private final SpatialTransform transform;
    VanillaBedConstruction(Material material,SpatialTransform transform){this.material=material;this.transform=transform;}
    private List<Placement> placements(ConstructionData.Actual actual){
        if(actual.target.members.size()!=2||actual.members.size()!=2)return Collections.emptyList();
        Placement foot=null,head=null;
        for(ConstructionData.Actual member:actual.members){
            ContentRecord content=member.target.content;SemanticValue state=VanillaBlockState.transform(content,transform);
            if(state==null||!VanillaContracts.BED.equals(content.contract)||state.propertyValues().get("occupied").bits()!=0)return Collections.emptyList();
            Placement placement=new Placement(member.target,VanillaContracts.BED,state,false,member);
            if(VanillaContracts.FOOT.equals(VanillaBlockState.text(state,"role"))){if(foot!=null)return Collections.emptyList();foot=placement;}
            else{if(head!=null)return Collections.emptyList();head=placement;}
        }
        if(foot==null||head==null)return Collections.emptyList();
        VanillaBlockState.Facing facing=VanillaBlockState.Facing.read(VanillaBlockState.text(foot.target.content,"facing"));
        if(!facing.value.equals(VanillaBlockState.text(head.target.content,"facing"))
            ||head.target.x-foot.target.x!=facing.x||head.target.y!=foot.target.y||head.target.z-foot.target.z!=facing.z)return Collections.emptyList();
        return Arrays.asList(foot,head);
    }
    private Result evaluate(ContentRecord target,ConstructionData.Actual actual,Mode mode,boolean force,boolean planning){
        List<Placement> placements=placements(actual);if(placements.size()!=2)return Result.of(Status.UNSUPPORTED,"床需要可表达且未占用的完整床头床尾组合");
        boolean satisfied=true,conflict=false;
        for(Placement member:placements){ConstructionData.Actual before=member.expected;boolean same=before.identity.equals(member.identity)&&member.state.equals(before.state)&&!before.tileEntity;
            // 生存建造按完整床组裁决，整组均可放置时安装；可替换事实由宿主提供。
            satisfied&=same;if(!before.solidSupport||(mode==Mode.SURVIVAL?!before.replaceable:!same&&(!before.identity.equals("minecraft:air")||before.tileEntity)))conflict=true;}
        if(satisfied)return Result.of(Status.SATISFIED,"");
        boolean canonical=VanillaContracts.FOOT.equals(VanillaBlockState.text(target,"role"));
        Material demand=mode==Mode.SURVIVAL&&(planning||canonical)?material:null;
        if(conflict&&!(mode==Mode.CREATIVE&&force))return new Result(Status.CONFLICT,demand,"床安装组有主体冲突，保留现场");
        if(mode==Mode.SURVIVAL&&material==null)return Result.of(Status.UNSUPPORTED,"床没有可确认的安装物品");
        return new Result(Status.NEEDED,demand,canonical?"":"等待完整床组合满足");
    }
    @Override public Result compare(ContentRecord target,ConstructionData.Actual actual,Mode mode){return evaluate(target,actual,mode,false,false);}
    @Override public Plan plan(ContentRecord target,ConstructionData.Actual actual,Mode mode,boolean force){
        Result result=evaluate(target,actual,mode,force,true);Action action=result.status==Status.NEEDED?new Action(placements(actual),mode==Mode.CREATIVE&&force,result.material==null?Collections.emptyList():Collections.singletonList(result.material)):null;
        return new Plan(result,action);
    }
}
