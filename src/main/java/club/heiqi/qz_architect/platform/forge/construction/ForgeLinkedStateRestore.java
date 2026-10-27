package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import club.heiqi.qz_architect.content.vanilla.VanillaBlockState;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRefs;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.content.ForgeVanillaStateCodec;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 门、床、双高植物只关联蓝图实际捕获的邻格；选区外或缺失组成不补造，也不单独改动其中一半。 */
final class ForgeLinkedStateRestore {
    private ForgeLinkedStateRestore(){}
    static boolean complete(BodyReader reader,long x,long y,long z,ForgeCreativeRestoreContent.Cell source,SpatialTransform transform,long workspaceLimit)throws IOException{
        Kind kind=VanillaSpatialContracts.kind(source.identity);
        if(kind!=Kind.DOOR&&kind!=Kind.BED&&kind!=Kind.PLANT)return true;
        SemanticValue own=ForgeVanillaStateCodec.decodeSpatial(source.identity,source.metadata);if(own==null)return false;
        String role=VanillaBlockState.text(own,"role");long nx=x,ny=y,nz=z;
        if(kind==Kind.BED){
            VanillaBlockState.Facing facing=VanillaBlockState.Facing.read(VanillaBlockState.text(own,"facing"));if(facing==null)return false;
            boolean head="head".equals(role);nx+=head?-facing.x:facing.x;nz+=head?-facing.z:facing.z;
        }else ny+="upper".equals(role)?-1:1;
        if(nx<0||ny<0||nz<0||nx>=reader.sizeX()||ny>=reader.sizeY()||nz>=reader.sizeZ())return false;
        ForgeCreativeRestoreContent.Cell adjacent=read(reader,nx,ny,nz,workspaceLimit);if(adjacent==null||!source.identity.equals(adjacent.identity))return false;
        SemanticValue other=ForgeVanillaStateCodec.decodeSpatial(adjacent.identity,adjacent.metadata);
        if(other==null||ForgeVanillaStateCodec.transformSpatial(adjacent.identity,adjacent.metadata,transform)<0)return false;
        String otherRole=VanillaBlockState.text(other,"role");
        if(kind==Kind.BED)return (("head".equals(role)&&"foot".equals(otherRole))||("foot".equals(role)&&"head".equals(otherRole)))
            &&VanillaBlockState.text(own,"facing").equals(VanillaBlockState.text(other,"facing"));
        return ("upper".equals(role)&&"lower".equals(otherRole))||("lower".equals(role)&&"upper".equals(otherRole));
    }
    private static ForgeCreativeRestoreContent.Cell read(BodyReader reader,long x,long y,long z,long limit)throws IOException{
        final ForgeCreativeRestoreContent.Cell[] found={null};
        reader.readCellRefs(x,y,z,x,y,z,(cx,cy,cz,ref)->{
            // 此处只限制本次额外持有量；首次组合成员解码与缓存仍归 BodyReader 负责。
            long bytes=reader.recordMemoryBytes(ref);if(bytes>limit)return;
            ContentRecord body=reader.record(ref);
            // 完整性只依赖蓝图主体身份和状态，不扫描附件桶，也不解码邻格 NBT。
            if(ContentRecord.COMPOSITE.equals(body.ref.partition)){
                SemanticValue parts=ForgeCreativeRestoreContent.field(body.value,"parts");
                if(!"minecraft:bed".equals(body.contract)||parts.type!=SemanticValue.Type.LIST)return;
                ContentRecord member=null;
                for(SemanticValue part:parts.list()){
                    if(ForgeCreativeRestoreContent.number(part,"x",SemanticValue.Type.LONG)!=x
                        ||ForgeCreativeRestoreContent.number(part,"y",SemanticValue.Type.LONG)!=y
                        ||ForgeCreativeRestoreContent.number(part,"z",SemanticValue.Type.LONG)!=z)continue;
                    if(member!=null)throw new IOException("床组合格位重复");
                    club.heiqi.qz_architect.core.content.RecordRef content=RecordRefs.read(ForgeCreativeRestoreContent.field(part,"content"));
                    bytes=Math.addExact(bytes,reader.recordMemoryBytes(content));if(bytes>limit)return;
                    member=reader.record(content);
                }
                if(member==null)return;body=member;
            }
            if(ContentRecord.SOURCE.equals(body.ref.partition)){
                if(!"forge:block_source".equals(body.contract))return;
                if(!"forge".equals(ForgeCreativeRestoreContent.text(body.value,"platform"))
                    ||!"1.7.10".equals(ForgeCreativeRestoreContent.text(body.value,"game_version")))return;
                found[0]=new ForgeCreativeRestoreContent.Cell(ForgeCreativeRestoreContent.text(body.value,"identity"),
                    Math.toIntExact(ForgeCreativeRestoreContent.number(body.value,"metadata",SemanticValue.Type.INT)),null);
            }else if(ContentRecord.ENTRY.equals(body.ref.partition)){
                int metadata=ForgeVanillaStateCodec.encode(body);if(metadata>=0)found[0]=new ForgeCreativeRestoreContent.Cell(body.contract,metadata,null);
            }
        });return found[0];
    }
}
