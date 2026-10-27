package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import net.minecraft.nbt.NBTTagCompound;
import club.heiqi.qz_architect.content.vanilla.VanillaBlockState;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.construction.ScanJob;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.content.RecordRefs;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.platform.forge.content.ForgeVanillaStateCodec;

/** 变换后的创造复原按正式契约选择能力；完整来源和残余NBT不参与方向推断。 */
final class ForgeSemanticRestore {
    enum Skip { UNINTERPRETED_BLOCK, UNREPRESENTABLE_STATE, INCOMPLETE_COMPOSITE, UNKNOWN_ATTACHMENT }
    static final class Selection {
        final ForgeCreativeRestoreContent.Cell cell;final Skip skip;
        private Selection(ForgeCreativeRestoreContent.Cell cell,Skip skip){this.cell=cell;this.skip=skip;}
        static Selection accepted(ForgeCreativeRestoreContent.Cell cell){return new Selection(cell,null);}
        static Selection skipped(Skip reason){return new Selection(null,reason);}
    }
    interface Capability {
        Selection restore(ContentRecord outer,ScanJob.Target target,ForgeCreativeRestoreContent.Attachments parts,SpatialTransform transform)throws IOException;
    }
    private final ContentRegistry<Capability> registry=new ContentRegistry<>("creative-restore:transformed");
    ForgeSemanticRestore(){
        for(String identity:VanillaContracts.FULL_BLOCKS)registry.register(identity,"qz:vanilla",null,this::block);
        for(String identity:VanillaContracts.STAIRS)registry.register(identity,"qz:vanilla",null,this::block);
        registry.register(VanillaContracts.CHEST,"qz:vanilla",null,this::chest);
        registry.register("minecraft:trapped_chest","qz:vanilla",null,this::chest);
        registry.register(VanillaContracts.BED,"qz:vanilla",null,this::bed);
    }
    ContentRegistry<Capability> registry(){return registry;}
    Selection restore(BodyReader reader,long x,long y,long z,ContentRecord outer,ForgeCreativeRestoreContent.Attachments parts,SpatialTransform transform,long workspaceLimit)throws IOException{
        Capability capability=registry.find(outer.contract);if(capability==null)return Selection.skipped(Skip.UNINTERPRETED_BLOCK);
        if(ContentRecord.COMPOSITE.equals(outer.ref.partition)){
            SemanticValue members=outer.value.propertyValues().get("parts");
            if(!VanillaContracts.BED.equals(outer.contract)||members==null||members.type!=SemanticValue.Type.LIST||members.list().size()!=2)
                return Selection.skipped(Skip.INCOMPLETE_COMPOSITE);
            // 限制本次resolve额外持有的两成员工作区；BodyReader已有的局部归属校验与缓存仍独立负责。
            long bytes=reader.recordMemoryBytes(outer.ref);
            for(SemanticValue member:members.list())bytes=Math.addExact(bytes,reader.recordMemoryBytes(RecordRefs.read(member.propertyValues().get("content"))));
            if(bytes>workspaceLimit)throw new IOException("床组合语义超过当前快照工作区："+bytes);
        }
        ScanJob.Target target=ConstructionTargets.resolve(reader,new ScanJob.Target(x,y,z,outer.ref),outer);
        if(!ContentRecord.ENTRY.equals(target.content.ref.partition))return Selection.skipped(Skip.UNINTERPRETED_BLOCK);
        return capability.restore(outer,target,parts,transform);
    }
    private Selection block(ContentRecord outer,ScanJob.Target target,ForgeCreativeRestoreContent.Attachments parts,SpatialTransform transform)throws IOException{
        if(!target.members.isEmpty())return Selection.skipped(Skip.INCOMPLETE_COMPOSITE);
        return state(target.content,parts,transform,false);
    }
    private Selection chest(ContentRecord outer,ScanJob.Target target,ForgeCreativeRestoreContent.Attachments parts,SpatialTransform transform)throws IOException{
        if(!target.members.isEmpty())return Selection.skipped(Skip.INCOMPLETE_COMPOSITE);
        return state(target.content,parts,transform,true);
    }
    private Selection bed(ContentRecord outer,ScanJob.Target target,ForgeCreativeRestoreContent.Attachments parts,SpatialTransform transform)throws IOException{
        if(!completeBed(outer,target,transform))return Selection.skipped(Skip.INCOMPLETE_COMPOSITE);
        // 正文完整不构成跨单元事务。分格附件、取消和世界邻居行为仍遵循既有恢复语义。
        return state(target.content,parts,transform,false);
    }
    private Selection state(ContentRecord body,ForgeCreativeRestoreContent.Attachments parts,SpatialTransform transform,boolean chest)throws IOException{
        SemanticValue state=VanillaBlockState.transform(body,transform);
        if(state==null)return Selection.skipped(Skip.UNREPRESENTABLE_STATE);
        if(parts.hasUnknown())return Selection.skipped(Skip.UNKNOWN_ATTACHMENT);
        int metadata=ForgeVanillaStateCodec.encode(body.contract,state);if(metadata<0)return Selection.skipped(Skip.UNREPRESENTABLE_STATE);
        SemanticValue inventory=parts.inventory();NBTTagCompound tag=null;
        if(chest){
            if(inventory==null)return Selection.skipped(Skip.UNKNOWN_ATTACHMENT);
            tag=new NBTTagCompound();tag.setString("id","Chest");tag.setTag("Items",ForgeCreativeRestoreContent.inventory(inventory));
        }else if(inventory!=null)return Selection.skipped(Skip.UNKNOWN_ATTACHMENT);
        return Selection.accepted(new ForgeCreativeRestoreContent.Cell(body.contract,metadata,tag));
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
