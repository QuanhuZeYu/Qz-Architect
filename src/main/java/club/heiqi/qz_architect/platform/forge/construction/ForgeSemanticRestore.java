package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import club.heiqi.qz_architect.content.vanilla.VanillaBlockState;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.construction.ScanJob;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.RecordRefs;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.platform.forge.content.ForgeVanillaStateCodec;

/** 完整来源负责建造；方向能力只覆盖可表达的正式状态，未解释部分保持来源原值。 */
final class ForgeSemanticRestore {
    interface Capability {
        ForgeCreativeRestoreContent.Cell transform(BodyReader reader,long x,long y,long z,ContentRecord outer,
            ForgeCreativeRestoreContent.Cell source,SpatialTransform transform,long workspaceLimit)throws IOException;
    }
    private final ContentRegistry<Capability> registry=new ContentRegistry<>("creative-restore:orientation");
    ForgeSemanticRestore(){
        for(String identity:VanillaContracts.FULL_BLOCKS)registry.register(identity,"qz:vanilla",null,this::vanilla);
        for(String identity:VanillaContracts.STAIRS)registry.register(identity,"qz:vanilla",null,this::vanilla);
        registry.register(VanillaContracts.CHEST,"qz:vanilla",null,this::vanilla);
        registry.register("minecraft:trapped_chest","qz:vanilla",null,this::vanilla);
        registry.register(VanillaContracts.BED,"qz:vanilla",null,this::vanilla);
    }
    ContentRegistry<Capability> registry(){return registry;}
    ForgeCreativeRestoreContent.Cell transform(BodyReader reader,long x,long y,long z,ContentRecord outer,
        ForgeCreativeRestoreContent.Cell source,SpatialTransform transform,long workspaceLimit)throws IOException{
        Capability capability=registry.find(outer.contract);
        return capability==null?source:capability.transform(reader,x,y,z,outer,source,transform,workspaceLimit);
    }
    private ForgeCreativeRestoreContent.Cell vanilla(BodyReader reader,long x,long y,long z,ContentRecord outer,
        ForgeCreativeRestoreContent.Cell source,SpatialTransform transform,long workspaceLimit)throws IOException{
        if(ContentRecord.COMPOSITE.equals(outer.ref.partition)){
            SemanticValue members=outer.value.propertyValues().get("parts");
            if(!VanillaContracts.BED.equals(outer.contract)||members==null||members.type!=SemanticValue.Type.LIST||members.list().size()!=2)return source;
            // 限制本次resolve额外持有的两成员工作区；BodyReader已有的局部归属校验与缓存仍独立负责。
            long bytes=reader.recordMemoryBytes(outer.ref);
            for(SemanticValue member:members.list())bytes=Math.addExact(bytes,reader.recordMemoryBytes(RecordRefs.read(member.propertyValues().get("content"))));
            if(bytes>workspaceLimit)return source;
        }
        ScanJob.Target target=ConstructionTargets.resolve(reader,new ScanJob.Target(x,y,z,outer.ref),outer);
        if(!ContentRecord.ENTRY.equals(target.content.ref.partition))return source;
        SemanticValue state=VanillaContracts.BED.equals(outer.contract)
            ?(completeBed(outer,target,transform)?VanillaBlockState.transform(target.content,transform):null)
            :(target.members.isEmpty()?VanillaBlockState.transform(target.content,transform):null);
        if(state==null)return source;
        int metadata=ForgeVanillaStateCodec.encode(target.content.contract,state);if(metadata<0)return source;
        if(!source.identity.equals(target.content.contract))throw new IOException("来源与正式方块身份矛盾："+source.identity+" / "+target.content.contract);
        // 来源TE、库存和未知字段原样保留；方块朝向只来自正式语义，不猜测原始metadata或NBT。
        return metadata==source.metadata?source:new ForgeCreativeRestoreContent.Cell(source.identity,metadata,source.tag);
    }
    private static boolean completeBed(ContentRecord outer,ScanJob.Target target,SpatialTransform transform){
        if(!VanillaContracts.BED.equals(outer.contract)||target.members.size()!=2)return false;
        SemanticValue parts=outer.value.propertyValues().get("parts");if(parts==null||parts.type!=SemanticValue.Type.LIST||parts.list().size()!=2)return false;
        ScanJob.Target foot=null,head=null;int index=0;
        for(ScanJob.Target member:target.members){
            SemanticValue state=VanillaBlockState.transform(member.content,transform);
            if(!VanillaContracts.BED.equals(member.content.contract)||state==null||ForgeVanillaStateCodec.encode(member.content.contract,state)<0)return false;
            SemanticValue role=parts.list().get(index++).propertyValues().get("role");
            if(role==null||role.type!=SemanticValue.Type.TEXT||!role.text().equals(VanillaBlockState.text(member.content,"role")))return false;
            if(VanillaContracts.FOOT.equals(VanillaBlockState.text(member.content,"role"))){if(foot!=null)return false;foot=member;}
            else{if(head!=null)return false;head=member;}
        }
        if(foot==null||head==null)return false;VanillaBlockState.Facing facing=VanillaBlockState.Facing.read(VanillaBlockState.text(foot.content,"facing"));
        return facing.value.equals(VanillaBlockState.text(head.content,"facing"))&&head.x-foot.x==facing.x&&head.y==foot.y&&head.z-foot.z==facing.z;
    }
}
