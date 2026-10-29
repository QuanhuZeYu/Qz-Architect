package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRefs;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.content.ForgeVanillaStateCodec;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 门、床、双高植物按实际捕获邻格校验组成；组成完整时共同变换，选区外或组成缺失时沿用来源状态。 */
final class ForgeLinkedStateRestore {
    private ForgeLinkedStateRestore(){}
    static int targetMetadata(BodyReader reader,long x,long y,long z,ForgeCreativeRestoreContent.Cell source,SpatialTransform transform,long workspaceLimit)throws IOException{
        int[] offset=ForgeVanillaStateCodec.companionOffset(source.identity,source.metadata);
        ForgeCreativeRestoreContent.Cell adjacent=null;
        if(offset!=null&&!transform.isTranslation()){
            long nx=Math.addExact(x,offset[0]),ny=Math.addExact(y,offset[1]),nz=Math.addExact(z,offset[2]);
            if(nx>=0&&ny>=0&&nz>=0&&nx<reader.sizeX()&&ny<reader.sizeY()&&nz<reader.sizeZ())
                adjacent=read(reader,nx,ny,nz,workspaceLimit);
        }
        return ForgeVanillaStateCodec.targetSpatial(source.identity,source.metadata,transform,
            adjacent==null?null:adjacent.identity,adjacent==null?-1:adjacent.metadata);
    }
    private static ForgeCreativeRestoreContent.Cell read(BodyReader reader,long x,long y,long z,long limit)throws IOException{
        final ForgeCreativeRestoreContent.Cell[] found={null};
        reader.readCellRefs(x,y,z,x,y,z,(cx,cy,cz,ref)->{
            // 此处限制本次额外持有量；首次组合成员解码与缓存由 BodyReader 负责。
            long bytes=reader.recordMemoryBytes(ref);if(bytes>limit)return;
            ContentRecord body=reader.record(ref);
            // 组成完整性由主体身份和状态裁决；邻格读取范围为主体记录。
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
