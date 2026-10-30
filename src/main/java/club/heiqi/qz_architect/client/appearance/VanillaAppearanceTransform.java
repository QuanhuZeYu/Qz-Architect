package club.heiqi.qz_architect.client.appearance;

import java.io.IOException;
import club.heiqi.qz_architect.client.PreviewPart;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 几何只消费本轮共同内容姿态；不可表达或成员缺失时沿用来源模型。 */
final class VanillaAppearanceTransform {
    private static boolean installed;
    private VanillaAppearanceTransform(){}
    static synchronized void install(){
        if(installed)return;
        for(String identity:ForgeBlockContent.snapshot().identities())
            AppearanceTransforms.registry().register(identity,"qz:vanilla",null,VanillaAppearanceTransform::transform);
        installed=true;
    }
    static AppearanceTransforms.Result transform(PreviewPart part,PreviewPart.Key key,ContentRecord record,SpatialTransform transform){
        SemanticValue data=part.appearanceData.get(key);ForgeBlockContent content=part.blockContent;
        if(!content.supports(record))return new AppearanceTransforms.Result(record,data,null);
        try{
            Interpretation before=part.contentStates.get(key);if(before==null)before=content.interpret(record,SpatialTransform.identity(1,1,1));
            Interpretation after=content.transform(before,transform);boolean complete=true;
            if(before.hasCompanion){
                PreviewPart.Key adjacent=new PreviewPart.Key(Math.addExact(key.x,before.companionX),Math.addExact(key.y,before.companionY),Math.addExact(key.z,before.companionZ));
                ContentRecord other=part.neighbors.get(adjacent);Interpretation member=part.contentStates.get(adjacent);
                if(member==null&&other!=null)member=content.interpret(other,SpatialTransform.identity(1,1,1));
                complete=before.matchesCompanion(member,adjacent.x-key.x,adjacent.y-key.y,adjacent.z-key.z)&&content.transform(member,transform).state!=null;
            }
            int metadata=complete?content.encode(after.identity,after.state):-1;
            Interpretation target=metadata<0?before:after;
            if(metadata<0)metadata=content.metadata(record);
            if(metadata<0)return new AppearanceTransforms.Result(record,data,null,before);
            if("minecraft:piston_extension".equals(before.identity))return new AppearanceTransforms.Result(record,data,"移动活塞的嵌套状态尚不能确定目标外观",target);
            if(data!=null&&target.state!=null){SemanticValue rotation=target.state.propertyValues().get("skull_rotation");
                if(rotation!=null)data=ForgeAppearanceRecords.replace(data,"Rot",SemanticValue.byteValue((byte)rotation.bits()));}
            return new AppearanceTransforms.Result(ForgeAppearanceRecords.source(record,target.identity,metadata),data,null,target);
        }catch(IOException error){throw new IllegalArgumentException("共同外观姿态解释失败："+record.contract,error);}
    }
}
