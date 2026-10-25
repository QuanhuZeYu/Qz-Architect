package club.heiqi.qz_architect.content.vanilla;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ScanJob;
import club.heiqi.qz_architect.core.construction.ScanJob.Material;
import club.heiqi.qz_architect.core.construction.ScanJob.Result;
import club.heiqi.qz_architect.core.construction.ScanJob.Status;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 完整实际床组合才有安装能力；需求只归床尾，任一成员推进都复核全组并只消费一份床。 */
final class VanillaBedConstruction implements ConstructionCapability {
    private final Material material;private final SpatialTransform transform;
    VanillaBedConstruction(Material material,SpatialTransform transform){this.material=material;this.transform=transform;}
    private List<Placement> placements(ScanJob.Actual actual){
        if(actual.target.members.size()!=2||actual.members.size()!=2)return Collections.emptyList();
        List<Placement> result=new ArrayList<>();ScanJob.Target foot=null,head=null;
        for(ScanJob.Actual member:actual.members){
            ContentRecord content=member.target.content;int metadata=VanillaStateMetadata.metadata(content,VanillaStateMetadata.Kind.BED,transform);
            if(metadata<0||!VanillaContracts.BED.equals(content.contract))return Collections.emptyList();
            String role=VanillaStateMetadata.text(content,"role");
            if(VanillaContracts.FOOT.equals(role)){if(foot!=null)return Collections.emptyList();foot=member.target;}else{if(head!=null)return Collections.emptyList();head=member.target;}
            result.add(new Placement(member.target,VanillaContracts.BED,metadata,false,member));
        }
        if(foot==null||head==null||!VanillaStateMetadata.text(foot.content,"facing").equals(VanillaStateMetadata.text(head.content,"facing")))return Collections.emptyList();
        String facing=VanillaStateMetadata.text(foot.content,"facing");long dx="east".equals(facing)?1:"west".equals(facing)?-1:0,dz="south".equals(facing)?1:"north".equals(facing)?-1:0;
        if(head.x-foot.x!=dx||head.y!=foot.y||head.z-foot.z!=dz)return Collections.emptyList();
        result.sort((a,b)->Integer.compare(a.metadata&8,b.metadata&8));return result;
    }
    private Result evaluate(ContentRecord target,ScanJob.Actual actual,InstanceFacts.Type type,boolean force,boolean planning){
        List<Placement> placements=placements(actual);if(placements.size()!=2)return Result.of(Status.UNSUPPORTED,"床需要可表达且未占用的完整床头床尾组合");
        boolean satisfied=true,conflict=false;
        for(Placement member:placements){ScanJob.Actual before=member.expected;boolean same=before.identity.equals(member.identity)&&before.metadata==member.metadata&&!before.tileEntity;
            satisfied&=same;if(!before.solidSupport||!same&&(!before.identity.equals("minecraft:air")||before.tileEntity))conflict=true;}
        if(satisfied)return Result.of(Status.SATISFIED,"");
        boolean canonical=VanillaContracts.FOOT.equals(VanillaStateMetadata.text(target,"role"));
        Material demand=type==InstanceFacts.Type.SURVIVAL&&(planning||canonical)?material:null;
        if(conflict&&!(type==InstanceFacts.Type.CREATIVE&&force))return new Result(Status.CONFLICT,demand,"床安装组有主体冲突，保留现场");
        if(type==InstanceFacts.Type.SURVIVAL&&material==null)return Result.of(Status.UNSUPPORTED,"床没有可确认的安装物品");
        return new Result(Status.NEEDED,demand,canonical?"":"等待完整床组合满足");
    }
    @Override public Result compare(ContentRecord target,ScanJob.Actual actual,InstanceFacts.Type type){return evaluate(target,actual,type,false,false);}
    @Override public Plan plan(ContentRecord target,ScanJob.Actual actual,InstanceFacts.Type type,boolean force){
        Result result=evaluate(target,actual,type,force,true);Action action=result.status==Status.NEEDED?new Action(placements(actual),type==InstanceFacts.Type.CREATIVE&&force,result.material==null?Collections.emptyList():Collections.singletonList(result.material)):null;
        return new Plan(result,action);
    }
}
