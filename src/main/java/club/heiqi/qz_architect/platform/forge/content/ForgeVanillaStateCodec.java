package club.heiqi.qz_architect.platform.forge.content;

import java.util.EnumMap;
import java.util.Map;
import club.heiqi.qz_architect.content.vanilla.VanillaBlockState;
import club.heiqi.qz_architect.content.vanilla.VanillaBlockState.Kind;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** Forge 1.7.10 状态编解码入口；既有捕获状态与完整来源姿态各自保留消费合同。
 * 数值仅在本版本适配器内解释；空间变换交给原版共同语义。
 */
public final class ForgeVanillaStateCodec {
    private static final int STATE_COUNT=16,DIRECTION_MASK=3,STAIRS_TOP=4,BED_HEAD=8,BED_OCCUPIED=4;
    // 本版本有限状态共用不可变语义值，宿主读取不为同一状态反复分配属性树。
    private static final Map<Kind,SemanticValue[]> STATES=states();
    private ForgeVanillaStateCodec(){}
    /** 完整来源在 Forge 边界解释，旧 SOURCE 与新捕获使用同一姿态入口。 */
    public static SemanticValue decodeSpatial(String identity,int metadata){return ForgeSpatialStateCodec.decode(identity,metadata);}
    public static int encodeSpatial(String identity,SemanticValue state){return ForgeSpatialStateCodec.encode(identity,state);}
    public static int transformSpatial(String identity,int metadata,club.heiqi.qz_architect.core.space.SpatialTransform transform){return ForgeSpatialStateCodec.transform(identity,metadata,transform);}
    private static Map<Kind,SemanticValue[]> states(){
        Map<Kind,SemanticValue[]> result=new EnumMap<>(Kind.class);
        for(Kind kind:Kind.values()){
            SemanticValue[] values=new SemanticValue[STATE_COUNT];
            for(int metadata=0;metadata<values.length;metadata++)values[metadata]=decode(kind,metadata);
            result.put(kind,values);
        }
        return result;
    }
    public static SemanticValue decode(String identity,int metadata){
        Kind kind=VanillaBlockState.kind(identity);
        return kind==null||metadata<0||metadata>=STATE_COUNT?null:STATES.get(kind)[metadata];
    }
    public static int encode(ContentRecord record){
        return record!=null&&ContentRecord.ENTRY.equals(record.ref.partition)?encode(record.contract,record.value):-1;
    }
    public static int encode(String identity,SemanticValue state){
        Kind kind=VanillaBlockState.kind(identity);if(kind==null||state==null)return -1;
        SemanticValue[] values=STATES.get(kind);
        for(int metadata=0;metadata<values.length;metadata++)if(state.equals(values[metadata]))return metadata;
        return -1;
    }
    public static long maximumStateBytes(){
        long maximum=0;for(SemanticValue[] values:STATES.values())for(SemanticValue state:values)if(state!=null)maximum=Math.max(maximum,state.memoryBytes());return maximum;
    }
    private static SemanticValue decode(Kind kind,int metadata){
        if(kind==Kind.FULL)return metadata==0?SemanticValue.properties():null;
        String facing;
        if(kind==Kind.STAIRS){
            if(metadata>7)return null;
            switch(metadata&DIRECTION_MASK){case 0:facing="east";break;case 1:facing="west";break;case 2:facing="south";break;default:facing="north";}
            return SemanticValue.properties(SemanticValue.property("facing",SemanticValue.text(facing)),
                SemanticValue.property("half",SemanticValue.text((metadata&STAIRS_TOP)==0?"bottom":"top")));
        }
        if(kind==Kind.CHEST){
            switch(metadata){case 2:facing="north";break;case 3:facing="south";break;case 4:facing="west";break;case 5:facing="east";break;default:return null;}
            return SemanticValue.properties(SemanticValue.property("facing",SemanticValue.text(facing)));
        }
        switch(metadata&DIRECTION_MASK){case 0:facing="south";break;case 1:facing="west";break;case 2:facing="north";break;default:facing="east";}
        return SemanticValue.properties(SemanticValue.property("facing",SemanticValue.text(facing)),
            SemanticValue.property("role",SemanticValue.text((metadata&BED_HEAD)==0?VanillaContracts.FOOT:VanillaContracts.HEAD)),
            SemanticValue.property("occupied",SemanticValue.bool((metadata&BED_OCCUPIED)!=0)));
    }
}
