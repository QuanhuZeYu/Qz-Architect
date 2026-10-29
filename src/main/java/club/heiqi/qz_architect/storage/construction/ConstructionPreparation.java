package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRefs;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 在调用者已持有的额度内后台解码；语义与现场声明共同持有至扫描追加结束或施工批末。 */
final class ConstructionPreparation {
    private ConstructionPreparation(){}
    static ConstructionData.Prepared prepare(BodyReader reader,List<ConstructionData.Target> candidates,long available,long cellBytes)throws IOException {
        List<ConstructionData.Target> selected=new ArrayList<>();long held=0,minimum=cellBytes;
        for(ConstructionData.Target candidate:candidates){
            long semantic=reader.recordMemoryBytes(candidate.ref);
            long cells=candidate.ref.partition.equals(ContentRecord.COMPOSITE)?1L+ConstructionTargets.MAX_MEMBERS:1;
            minimum=Math.addExact(semantic,Math.multiplyExact(cells,cellBytes));
            if(minimum>available-held)break;
            ContentRecord outer=reader.record(candidate.ref);
            if(outer.ref.partition.equals(ContentRecord.COMPOSITE)){
                SemanticValue parts=outer.value.propertyValues().get("parts");
                if(parts==null||parts.type!=SemanticValue.Type.LIST)throw new IOException("组合缺少正式parts列表");
                if(parts.list().size()<=ConstructionTargets.MAX_MEMBERS){
                    for(SemanticValue part:parts.list())semantic=Math.addExact(semantic,reader.recordMemoryBytes(RecordRefs.read(part.propertyValues().get("content"))));
                }
                minimum=Math.addExact(semantic,Math.multiplyExact(cells,cellBytes));
                if(minimum>available-held)break;
            }
            ConstructionData.Target target=ConstructionTargets.resolve(reader,candidate,outer);
            selected.add(new ConstructionData.Target(target.x,target.y,target.z,target.ref,target.content,target.members,semantic));
            held=Math.addExact(held,minimum);
        }
        return new ConstructionData.Prepared(selected,held,minimum);
    }
}
