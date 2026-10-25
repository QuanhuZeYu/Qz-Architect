package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.construction.ScanJob;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRefs;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 在调用者已持有的额度内后台解码；返回的语义与现场声明共同持有到append结束。 */
final class ScanPreparation {
    private ScanPreparation(){}
    static ScanJob.Prepared prepare(BodyReader reader,List<ScanJob.Target> candidates,long available,long cellBytes)throws IOException {
        List<ScanJob.Target> selected=new ArrayList<>();long held=0,minimum=cellBytes;
        for(ScanJob.Target candidate:candidates){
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
            ScanJob.Target target=ConstructionTargets.resolve(reader,candidate,outer);
            selected.add(new ScanJob.Target(target.x,target.y,target.z,target.ref,target.content,target.members,semantic));
            held=Math.addExact(held,minimum);
        }
        return new ScanJob.Prepared(selected,held,minimum);
    }
}
