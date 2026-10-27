package club.heiqi.qz_architect.platform.forge.content;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts.Kind;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialState;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 创造来源恢复专用：先解释来源姿态，再经共同语义变换，最后匹配本版本可表达状态。
 * 不向旧捕获消费者发布新状态合同；非空间属性保留，编码不成立由调用者整体保留完整来源。
 */
final class ForgeSpatialStateCodec {
    private static final Map<String,SemanticValue[]> STATES=states();
    private ForgeSpatialStateCodec(){}
    private static Map<String,SemanticValue[]> states(){
        Map<String,SemanticValue[]> result=new LinkedHashMap<>();
        for(Map.Entry<String,Kind> entry:VanillaSpatialContracts.identities().entrySet()){
            SemanticValue[] states=new SemanticValue[16];for(int meta=0;meta<states.length;meta++){
                SemanticValue state=ForgeDirectionalStateCodec.decode(entry.getKey(),entry.getValue(),meta);
                states[meta]=state==null?ForgeShapeStateCodec.decode(entry.getKey(),entry.getValue(),meta):state;
            }result.put(entry.getKey(),states);
        }return Collections.unmodifiableMap(result);
    }
    static SemanticValue decode(String identity,int metadata){SemanticValue[] states=STATES.get(identity);return states==null||metadata<0||metadata>=16?null:states[metadata];}
    static int encode(String identity,SemanticValue state){
        SemanticValue[] states=STATES.get(identity);if(states==null||state==null)return -1;
        for(int meta=0;meta<states.length;meta++)if(state.equals(states[meta]))return meta;return -1;
    }
    static int transform(String identity,int metadata,SpatialTransform transform){
        SemanticValue state=decode(identity,metadata);return encode(identity,VanillaSpatialState.transform(state,transform));
    }
}
