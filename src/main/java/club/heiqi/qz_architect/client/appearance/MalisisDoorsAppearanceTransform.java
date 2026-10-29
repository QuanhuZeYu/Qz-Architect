package club.heiqi.qz_architect.client.appearance;

import club.heiqi.qz_architect.client.PreviewPart;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.content.MalisisDoorsStateCodec;

/** MalisisDoors 自行解释来源身份、组成与外观资料需求，图形与世界仍各在所属域。 */
final class MalisisDoorsAppearanceTransform {
    private MalisisDoorsAppearanceTransform(){}
    static void register(String name){
        AppearanceTransforms.Capability previous=AppearanceTransforms.registry().find(name);
        AppearanceTransforms.registry().register(name,"malisisdoors:transform",previous==null?null:"qz:vanilla",(part,key,record,transform)->{
            SemanticValue data=part.appearanceData.get(key);
            // 语义合同直接标识提供者；重名来源沿用已提取的模组独立快照裁决。
            boolean semantic=ContentRecord.ENTRY.equals(record.ref.partition)&&MalisisDoorsContracts.contract(record.contract)!=null;
            if(!semantic&&!name.startsWith("malisisdoors:")&&AppearanceSnapshots.field(data,"raw")==null)
                return previous==null?new AppearanceTransforms.Result(record,data,null):previous.transform(part,key,record,transform);
            return transform(part,key,record,transform,data);
        });
    }
    private static AppearanceTransforms.Result transform(PreviewPart part,PreviewPart.Key key,ContentRecord record,SpatialTransform transform,SemanticValue data){
        String identity=identity(record);int before=metadata(record);
        if(identity==null||before<0||MalisisDoorsContracts.source(identity)==null)return new AppearanceTransforms.Result(record,data,null);
        int[] offset=MalisisDoorsStateCodec.companionOffset(identity,before);
        ContentRecord other=offset==null?null:part.neighbors.get(new PreviewPart.Key(
            Math.addExact(key.x,offset[0]),Math.addExact(key.y,offset[1]),Math.addExact(key.z,offset[2])));
        int after=MalisisDoorsStateCodec.targetMetadata(identity,before,transform,identity(other),metadata(other));
        String problem=MalisisDoorsSnapshot.transformProblem(identity,data);
        if(problem!=null)return new AppearanceTransforms.Result(record,data,problem);
        return new AppearanceTransforms.Result(ForgeAppearanceRecords.source(record,identity,after<0?before:after),data,null);
    }
    private static String identity(ContentRecord record){
        return record!=null&&ContentRecord.ENTRY.equals(record.ref.partition)?MalisisDoorsStateCodec.identity(record):ForgeAppearanceRecords.identity(record);
    }
    private static int metadata(ContentRecord record){
        return record!=null&&ContentRecord.ENTRY.equals(record.ref.partition)?MalisisDoorsStateCodec.metadata(record):ForgeAppearanceRecords.metadata(record);
    }
}
