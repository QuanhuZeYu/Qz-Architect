package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.platform.forge.content.ForgeVanillaStateCodec;

/** 完整来源支撑建造，Forge 将来源解码为共同语义后执行空间变换。
 * 原版身份经统一扩展入口注册，SOURCE 记录共用该入口；变换表达失败或组成缺失时沿用完整来源建造。
 */
final class ForgeSemanticRestore {
    interface Capability {
        ForgeCreativeRestoreContent.Cell transform(BodyReader reader,long x,long y,long z,ContentRecord outer,
            ForgeCreativeRestoreContent.Cell source,SpatialTransform transform,long workspaceLimit)throws IOException;
    }
    private final ContentRegistry<Capability> registry=new ContentRegistry<>("creative-restore:orientation");
    ForgeSemanticRestore(){
        for(String identity:VanillaSpatialContracts.identities().keySet())registry.register(identity,"qz:vanilla",null,this::vanilla);
        MalisisDoorsRestore.install(registry);
    }
    ContentRegistry<Capability> registry(){return registry;}
    ForgeCreativeRestoreContent.Cell transform(BodyReader reader,long x,long y,long z,ContentRecord outer,
        ForgeCreativeRestoreContent.Cell source,SpatialTransform transform,long workspaceLimit)throws IOException{
        // SOURCE 使用 forge:block_source 合同，能力身份取自已校验的 Forge 来源。
        Capability capability=registry.find(source.identity);
        return capability==null?source:capability.transform(reader,x,y,z,outer,source,transform,workspaceLimit);
    }
    private ForgeCreativeRestoreContent.Cell vanilla(BodyReader reader,long x,long y,long z,ContentRecord outer,
        ForgeCreativeRestoreContent.Cell source,SpatialTransform transform,long workspaceLimit)throws IOException{
        if(transform.isTranslation())return source;
        Kind kind=VanillaSpatialContracts.kind(source.identity);
        if(kind==Kind.MOVING){ForgeCreativeRestoreContent.Cell moved=ForgeSpatialNbtRestore.transform(source,source.metadata,transform);return moved==null?source:moved;}
        int metadata=ForgeVanillaStateCodec.transformSpatial(source.identity,source.metadata,transform);if(metadata<0)return source;
        if(!ForgeLinkedStateRestore.complete(reader,x,y,z,source,transform,workspaceLimit))return source;
        ForgeCreativeRestoreContent.Cell result=ForgeSpatialNbtRestore.transform(source,metadata,transform);
        return result==null?source:result;
    }
}
