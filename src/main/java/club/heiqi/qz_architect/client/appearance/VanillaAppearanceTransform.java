package club.heiqi.qz_architect.client.appearance;

import club.heiqi.qz_architect.client.PreviewPart;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialState;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.content.ForgeVanillaStateCodec;

/** 原版贡献目标外观；已捕获成员与编码裁决共用复原使用的内容规则。 */
final class VanillaAppearanceTransform {
    private static boolean installed;
    private VanillaAppearanceTransform(){}
    static synchronized void install(){
        if(installed)return;
        for(String identity:VanillaSpatialContracts.identities().keySet())
            AppearanceTransforms.registry().register(identity,"qz:vanilla",null,VanillaAppearanceTransform::transform);
        installed=true;
    }
    private static AppearanceTransforms.Result transform(PreviewPart part,PreviewPart.Key key,ContentRecord record,SpatialTransform transform){
        SemanticValue data=part.appearanceData.get(key);
        String identity=ForgeAppearanceRecords.identity(record);int before=metadata(record);
        if(identity==null||before<0)return new AppearanceTransforms.Result(record,data,null);
        if("minecraft:piston_extension".equals(identity))
            return new AppearanceTransforms.Result(record,data,"移动活塞的嵌套状态尚不能确定目标外观");
        int[] offset=ForgeVanillaStateCodec.companionOffset(identity,before);
        ContentRecord other=offset==null?null:part.neighbors.get(new PreviewPart.Key(
            Math.addExact(key.x,offset[0]),Math.addExact(key.y,offset[1]),Math.addExact(key.z,offset[2])));
        int after=ForgeVanillaStateCodec.targetSpatial(identity,before,transform,ForgeAppearanceRecords.identity(other),metadata(other));
        if("minecraft:skull".equals(identity)&&(before&7)==1&&after>=0){
            SemanticValue rotation=AppearanceSnapshots.field(data,"Rot");
            if(rotation==null||rotation.type!=SemanticValue.Type.BYTE||(rotation.bits()&255)>15)after=-1;
            else {
                SemanticValue heading=SemanticValue.properties(SemanticValue.property("heading_half_degrees",SemanticValue.intValue((int)(rotation.bits()&255)*45)));
                SemanticValue next=VanillaSpatialState.transform(heading,transform);
                if(next==null||next.propertyValues().get("heading_half_degrees").bits()%45!=0)after=-1;
                else data=ForgeAppearanceRecords.replace(data,"Rot",SemanticValue.byteValue((byte)(next.propertyValues().get("heading_half_degrees").bits()/45)));
            }
        }
        // 缺失成员或不可表达的姿态整体沿用来源，在目标格位重新生成静态模型。
        return new AppearanceTransforms.Result(ForgeAppearanceRecords.source(record,identity,after<0?before:after),data,null);
    }
    private static int metadata(ContentRecord record){
        return record!=null&&ContentRecord.ENTRY.equals(record.ref.partition)?ForgeVanillaStateCodec.encode(record):ForgeAppearanceRecords.metadata(record);
    }
}
