package club.heiqi.qz_architect.client.appearance;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import club.heiqi.qz_architect.client.PreviewPart;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsState;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialState;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.content.ForgeVanillaStateCodec;
import club.heiqi.qz_architect.platform.forge.content.MalisisDoorsStateCodec;
import net.minecraft.nbt.NBTTagCompound;

/** 外观沿用内容姿态合同；编码失败时按恢复语义保留来源方向，在目标格位重新生成模型。 */
public final class AppearanceTransforms {
    private AppearanceTransforms() { }
    public static final class Result {
        public final ContentRecord record;
        public final SemanticValue data;
        public final String problem;
        private Result(ContentRecord record,SemanticValue data,String problem){this.record=record;this.data=data;this.problem=problem;}
    }
    public static Result transform(PreviewPart part,PreviewPart.Key key,ContentRecord record,SpatialTransform transform){
        SemanticValue data=part.appearanceData.get(key);
        String identity=identity(record);int before=metadata(record);
        if(identity==null||before<0)return new Result(record,data,null);
        if("minecraft:piston_extension".equals(identity))
            return new Result(record,data,"移动活塞的嵌套状态尚不能确定目标外观");
        boolean malisis=malisis(identity,data);
        int after=metadata(identity,before,transform,malisis);
        if(after>=0&&!complete(part,key,identity,before,transform,malisis))after=-1;
        if("minecraft:skull".equals(identity)&&(before&7)==1&&after>=0){
            SemanticValue rotation=AppearanceSnapshots.field(data,"Rot");
            if(rotation==null||rotation.type!=SemanticValue.Type.BYTE||(rotation.bits()&255)>15)after=-1;
            else {
                SemanticValue heading=SemanticValue.properties(SemanticValue.property("heading_half_degrees",SemanticValue.intValue((int)(rotation.bits()&255)*45)));
                SemanticValue next=VanillaSpatialState.transform(heading,transform);
                if(next==null)after=-1;
                else data=replace(data,"Rot",SemanticValue.byteValue((byte)(next.propertyValues().get("heading_half_degrees").bits()/45)));
            }
        }
        if(malisis&&data!=null){
            NBTTagCompound fields=MalisisDoorsSnapshot.data(data);
            if(fields.hasKey("BlockID")&&fields.getInteger("BlockID")!=0)
                return new Result(record,data,"复制方块的嵌套状态尚不能确定目标外观");
            // DoorDescriptor 的整型 block 保存门自身 ID；BigDoor 的同名字段保存独立材质。
            // 按内容族与类型解释身份，普通门与活板门共用此路径，避免同名字段再次截断静态模型。
            if(fields.hasKey("block")&&(MalisisDoorsContracts.source(identity).family==MalisisDoorsContracts.Family.BIG_DOOR
                ||!fields.hasKey("block",3)))
                return new Result(record,data,"门体材质包含独立方块状态，目标外观需要材质变换能力");
            for(String name:new String[]{"multiBlock","mainBlockSet","copiedTileEntity","frame","topMaterial","bottomMaterial","block1","block2"}){
                if(fields.hasKey(name)&&(!"mainBlockSet".equals(name)||fields.getBoolean(name)))
                    return new Result(record,data,"该外观包含嵌套姿态或多格链接，尚不能确定目标状态："+name);
            }
        }
        // 未语义化身份与不可表达姿态沿用来源状态；目标视图变换位置，并按该状态重新生成模型。
        if(after<0)after=before;
        if("forge:block_source".equals(record.contract))
            return new Result(new ContentRecord(record.ref,record.contract,replace(record.value,"metadata",SemanticValue.intValue(after))),data,null);
        ContentRecord target=new ContentRecord(new RecordRef(ContentRecord.SOURCE,record.ref.id),"forge:block_source",
            SemanticValue.properties(SemanticValue.property("platform",SemanticValue.text("forge")),
                SemanticValue.property("game_version",SemanticValue.text("1.7.10")),
                SemanticValue.property("identity",SemanticValue.text(identity)),SemanticValue.property("metadata",SemanticValue.intValue(after))));
        return new Result(target,data,null);
    }
    private static String identity(ContentRecord record){
        if(ContentRecord.ENTRY.equals(record.ref.partition)){
            String name=MalisisDoorsStateCodec.identity(record);return name==null?record.contract:name;
        }
        if(!"forge:block_source".equals(record.contract))return null;
        if(!"forge".equals(text(record.value,"platform"))||!"1.7.10".equals(text(record.value,"game_version")))return null;
        SemanticValue name=AppearanceSnapshots.field(record.value,"identity");
        return name!=null&&name.type==SemanticValue.Type.TEXT?name.text():null;
    }
    private static int metadata(ContentRecord record){
        if(ContentRecord.ENTRY.equals(record.ref.partition)){
            int metadata=MalisisDoorsStateCodec.metadata(record);return metadata<0?ForgeVanillaStateCodec.encode(record):metadata;
        }
        SemanticValue number=AppearanceSnapshots.field(record.value,"metadata");
        return number!=null&&number.type==SemanticValue.Type.INT&&number.bits()>=0&&number.bits()<16?(int)number.bits():-1;
    }
    private static boolean malisis(String identity,SemanticValue data){
        return MalisisDoorsContracts.source(identity)!=null&&(identity.startsWith("malisisdoors:")||AppearanceSnapshots.field(data,"raw")!=null);
    }
    private static int metadata(String identity,int metadata,SpatialTransform transform,boolean malisis){
        MalisisDoorsContracts.Definition definition=malisis?MalisisDoorsContracts.source(identity):null;
        if(definition==null)return ForgeVanillaStateCodec.transformSpatial(identity,metadata,transform);
        return MalisisDoorsStateCodec.encode(definition.contract,
            MalisisDoorsState.transform(definition.contract,MalisisDoorsStateCodec.decode(identity,metadata),transform));
    }
    /** 与恢复入口相同，只关联真实捕获的另一半；缺失、错误朝向或不可表达时两半保持来源状态。 */
    private static boolean complete(PreviewPart part,PreviewPart.Key key,String identity,int metadata,SpatialTransform transform,boolean malisis){
        VanillaSpatialContracts.Kind kind=VanillaSpatialContracts.kind(identity);
        MalisisDoorsContracts.Definition definition=malisis?MalisisDoorsContracts.source(identity):null;
        boolean door=definition!=null&&(definition.family==MalisisDoorsContracts.Family.DOOR||definition.family==MalisisDoorsContracts.Family.CUSTOM_DOOR);
        if(!door&&kind!=VanillaSpatialContracts.Kind.DOOR&&kind!=VanillaSpatialContracts.Kind.BED&&kind!=VanillaSpatialContracts.Kind.PLANT)return true;
        long x=key.x,y=key.y,z=key.z;
        SemanticValue state=ForgeVanillaStateCodec.decodeSpatial(identity,metadata);
        if(kind==VanillaSpatialContracts.Kind.BED){
            String facing=text(state,"facing");int sign="head".equals(text(state,"role"))?-1:1;
            if("north".equals(facing))z-=sign;else if("south".equals(facing))z+=sign;
            else if("east".equals(facing))x+=sign;else if("west".equals(facing))x-=sign;else return false;
        }else y+=(metadata&8)==0?1:-1;
        ContentRecord other=part.neighbors.get(new PreviewPart.Key(x,y,z));
        if(other==null||!identity.equals(identity(other)))return false;
        int next=metadata(other);if(next<0||metadata(identity,next,transform,malisis)<0)return false;
        if(kind==VanillaSpatialContracts.Kind.BED){
            SemanticValue adjacent=ForgeVanillaStateCodec.decodeSpatial(identity,next);
            return text(state,"facing").equals(text(adjacent,"facing"))&&!text(state,"role").equals(text(adjacent,"role"));
        }
        return ((metadata^next)&8)!=0;
    }
    private static String text(SemanticValue value,String name){
        SemanticValue field=AppearanceSnapshots.field(value,name);return field==null||field.type!=SemanticValue.Type.TEXT?null:field.text();
    }
    private static SemanticValue replace(SemanticValue value,String name,SemanticValue field){
        Map<String,SemanticValue> fields=new TreeMap<>(value.propertyValues());fields.put(name,field);
        ArrayList<SemanticValue.Property> result=new ArrayList<>();
        for(Map.Entry<String,SemanticValue> entry:fields.entrySet())result.add(SemanticValue.property(entry.getKey(),entry.getValue()));
        return SemanticValue.properties(result.toArray(new SemanticValue.Property[0]));
    }
}
