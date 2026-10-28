package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Definition;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Family;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsState;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.content.ForgeVanillaStateCodec;
import club.heiqi.qz_architect.platform.forge.content.MalisisDoorsStateCodec;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import cpw.mods.fml.common.Loader;
import net.minecraft.nbt.NBTTagCompound;

/** MalisisDoors 的完整来源保留全部字段，此适配器解释本模组声明的姿态与实体链接。
 * 轴姿态表达失败时沿用来源朝向；已解释的绝对链接随实际格位重定位，链接重定位失败时报告错误。
 */
final class MalisisDoorsRestore implements ForgeSemanticRestore.Capability {
    private static final String IMPLEMENTATION_PREFIX="net.malisis.doors.";
    private final Map<Position,Source> neighbors=new LinkedHashMap<Position,Source>(64,.75F,true){
        @Override protected boolean removeEldestEntry(Map.Entry<Position,Source> entry){return size()>4096;}
    };
    private BodyReader owner;
    private SpatialTransform orientation;
    private MalisisDoorsRestore(){}
    static void install(ContentRegistry<ForgeSemanticRestore.Capability> registry){
        if(!Loader.isModLoaded("malisisdoors"))return;
        MalisisDoorsRestore restore=new MalisisDoorsRestore();
        for(Definition definition:MalisisDoorsContracts.definitions()){
            ForgeSemanticRestore.Capability previous=registry.find(definition.identity);
            String replaces=definition.identity.startsWith("minecraft:")?"qz:vanilla":null;
            registry.register(definition.identity,"malisisdoors:restore",replaces,(reader,x,y,z,outer,source,transform,limit)->{
                // 按实际实现类裁决提供者；配置关闭原版替换时，解释责任交还原提供者。
                if(!source.implementation.startsWith(IMPLEMENTATION_PREFIX))
                    return previous==null?source:previous.transform(reader,x,y,z,outer,source,transform,limit);
                return restore.transform(reader,x,y,z,outer,source,transform,limit);
            });
        }
    }
    @Override public ForgeCreativeRestoreContent.Cell transform(BodyReader reader,long x,long y,long z,ContentRecord outer,
        ForgeCreativeRestoreContent.Cell source,SpatialTransform transform,long workspaceLimit)throws IOException{
        if(owner!=reader||orientation!=transform){neighbors.clear();owner=reader;orientation=transform;}
        Definition definition=MalisisDoorsContracts.source(source.identity);
        int metadata=metadata(source.identity,source.metadata,transform);
        boolean oriented=metadata>=0;
        if(oriented&&!transform.isTranslation()&&(definition.family==Family.DOOR||definition.family==Family.CUSTOM_DOOR)){
            Source other=neighbor(reader,x,y+((source.metadata&8)==0?1:-1),z,workspaceLimit);
            oriented=other!=null&&source.identity.equals(other.identity)&&((source.metadata^other.metadata)&8)!=0
                &&other.materialsSupported&&metadata(other.identity,other.metadata,transform)>=0;
            if(oriented&&definition.family==Family.CUSTOM_DOOR)oriented=MalisisDoorsNbtRestore.customMaterials(source.tag,transform);
        }
        // 方向变换与坐标重定位各按职责执行；任一嵌套状态表达失败时，整格方向统一沿用来源。
        SpatialTransform orientation=oriented?transform:SpatialTransform.identity(1,1,1);
        MalisisDoorsNbtRestore.Context context=new MalisisDoorsNbtRestore.Context(this,reader,x,y,z,source.tag,transform,workspaceLimit);
        NBTTagCompound tag=MalisisDoorsNbtRestore.transform(source.identity,source.metadata,source.tag,orientation,context);
        if(tag==null&&source.tag!=null&&oriented){
            oriented=false;tag=MalisisDoorsNbtRestore.transform(source.identity,source.metadata,source.tag,SpatialTransform.identity(1,1,1),context);
        }
        if(source.tag!=null&&tag==null)throw new IOException("MalisisDoors来源实体链接不能重定位："+source.identity);
        return new ForgeCreativeRestoreContent.Cell(source.identity,oriented?metadata:source.metadata,tag,source.implementation);
    }
    static int metadata(String identity,int metadata,SpatialTransform transform){
        if(transform.isTranslation())return metadata;
        Definition definition=MalisisDoorsContracts.source(identity);
        if(definition==null)return ForgeVanillaStateCodec.transformSpatial(identity,metadata,transform);
        SemanticValue state=MalisisDoorsStateCodec.decode(identity,metadata);
        return MalisisDoorsStateCodec.encode(definition.contract,MalisisDoorsState.transform(definition.contract,state,transform));
    }
    /** 邻格缓存保留身份、原始 metadata 与材质能力结论；NBT 在解码后释放，完整 creative 来源优先于语义重组。 */
    Source neighbor(BodyReader reader,long x,long y,long z,long limit)throws IOException{
        if(x<0||y<0||z<0||x>=reader.sizeX()||y>=reader.sizeY()||z>=reader.sizeZ())return null;
        Position key=new Position(x,y,z);if(neighbors.containsKey(key))return neighbors.get(key);
        final Source[] source={null},fallback={null};final boolean[] affordable={true};
        reader.readCellRefs(x,y,z,x,y,z,(cx,cy,cz,ref)->{
            if(reader.recordMemoryBytes(ref)>limit){affordable[0]=false;return;}
            ContentRecord body=reader.record(ref);
            if(ContentRecord.SOURCE.equals(body.ref.partition)&&"forge:block_source".equals(body.contract))fallback[0]=source(body.value);
            else if(ContentRecord.ENTRY.equals(body.ref.partition)){
                String identity=MalisisDoorsStateCodec.identity(body);int metadata=MalisisDoorsStateCodec.metadata(body);
                if(identity==null){identity=body.contract;metadata=ForgeVanillaStateCodec.encode(body);}
                if(metadata>=0)fallback[0]=new Source(identity,metadata);
            }
        });
        if(!affordable[0])return null;
        BodyReader.AttachmentRegionCursor cursor=reader.attachments(x,y,z,x,y,z);
        cursor.advance(Long.MAX_VALUE,(cx,cy,cz,ordinal)->{
            // 附件索引提供序号，此处限制独立快照的额外持有量；定制门临时解码材质以确认两半一致回退。
            ContentRecord annex=reader.attachment(ordinal);
            if(Math.multiplyExact(annex.value.memoryBytes(),16L)>limit){affordable[0]=false;return;}
            if(!"forge:creative_block_source".equals(annex.contract))return;
            if(source[0]!=null)throw new IOException("MalisisDoors邻格重复完整来源");
            source[0]=source(ForgeCreativeRestoreContent.field(annex.value,"data"));
        });
        if(!affordable[0])return null;
        Source result=source[0]==null?fallback[0]:source[0];neighbors.put(key,result);return result;
    }
    private Source source(SemanticValue value)throws IOException{
        if(!"forge".equals(ForgeCreativeRestoreContent.text(value,"platform"))
            ||!"1.7.10".equals(ForgeCreativeRestoreContent.text(value,"game_version")))throw new IOException("MalisisDoors关联来源平台不符");
        long metadata=ForgeCreativeRestoreContent.number(value,"metadata",SemanticValue.Type.INT);
        if(metadata<0||metadata>15)throw new IOException("MalisisDoors关联来源metadata越界");
        String identity=ForgeCreativeRestoreContent.text(value,"identity");
        Definition definition=MalisisDoorsContracts.source(identity);
        SemanticValue data=ForgeCreativeRestoreContent.optional(value,"data");
        boolean supported=orientation.isTranslation()||definition==null||definition.family!=Family.CUSTOM_DOOR||data==null
            ||MalisisDoorsNbtRestore.customMaterials(ForgeCreativeRestoreContent.raw(data),orientation);
        return new Source(identity,(int)metadata,supported);
    }
    static final class Source{
        final String identity;final int metadata;final boolean materialsSupported;
        Source(String identity,int metadata){this(identity,metadata,true);}
        Source(String identity,int metadata,boolean materialsSupported){this.identity=identity;this.metadata=metadata;this.materialsSupported=materialsSupported;}
    }
    private static final class Position{
        final long x,y,z;
        Position(long x,long y,long z){this.x=x;this.y=y;this.z=z;}
        @Override public boolean equals(Object other){if(!(other instanceof Position))return false;Position p=(Position)other;return x==p.x&&y==p.y&&z==p.z;}
        @Override public int hashCode(){return java.util.Objects.hash(x,y,z);}
    }
}
