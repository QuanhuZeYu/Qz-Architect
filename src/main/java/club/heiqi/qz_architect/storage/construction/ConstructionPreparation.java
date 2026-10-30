package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.RecordRefs;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 解码前按剩余额度准入；入批只持有目标资料，现场工作集由施工后台另行预留。 */
final class ConstructionPreparation {
    // 64位引用保守计费：Target 96、成员列表及包装96、Work 64、批列表引用与余量64。
    // 每个组成格都计入一份，实际record与Interpretation另按自身大小计费。
    static final long TARGET_BYTES=320;
    private ConstructionPreparation(){}
    static ConstructionData.Prepared prepare(BodyReader reader,List<ConstructionData.Target> candidates,long available,long targetBytes)throws IOException {
        return prepare(reader,candidates,available,targetBytes,null,SpatialTransform.identity(1,1,1));
    }
    static ConstructionData.Prepared prepare(BodyReader reader,List<ConstructionData.Target> candidates,long available,long targetBytes,
        ConstructionData.Interpreter interpreter,SpatialTransform transform)throws IOException {
        List<ConstructionData.Target> selected=new ArrayList<>();long held=0,minimum=targetBytes;
        long interpretationBound=interpreter==null?0:interpreter.maximumInterpretationBytes();
        for(ConstructionData.Target candidate:candidates){
            long semantic=reader.recordMemoryBytes(candidate.ref);minimum=Math.addExact(semantic,Math.addExact(targetBytes,interpretationBound));
            if(minimum>available-held)break;
            ContentRecord outer=reader.recordForBudget(candidate.ref);List<RecordRef> memberRefs=new ArrayList<>();List<ConstructionData.Target> memberPositions=new ArrayList<>();
            if(outer.ref.partition.equals(ContentRecord.COMPOSITE)){
                // 完整校验会重新解码根；保守覆盖两份根结构，成员正文在其预算检查之后才读取。
                semantic=Math.addExact(semantic,reader.recordMemoryBytes(candidate.ref));
                SemanticValue parts=outer.value.propertyValues().get("parts");
                if(parts==null||parts.type!=SemanticValue.Type.LIST)throw new IOException("组合缺少正式parts列表");
                // 存储允许比安装器更多的成员；完整校验会读取全部成员，准入也覆盖全部合法引用。
                for(SemanticValue part:parts.list()){
                    java.util.Map<String,SemanticValue> fields=part.propertyValues();RecordRef ref=RecordRefs.read(fields.get("content"));memberRefs.add(ref);
                    memberPositions.add(new ConstructionData.Target(fields.get("x").bits(),fields.get("y").bits(),fields.get("z").bits(),ref));
                }
            }else if(interpreter!=null){
                ConstructionData.Interpretation content=interpreter.interpret(outer,transform);
                if(content.hasCompanion){long x=Math.addExact(candidate.x,content.companionX),y=Math.addExact(candidate.y,content.companionY),z=Math.addExact(candidate.z,content.companionZ);
                    if(x>=0&&y>=0&&z>=0&&x<reader.sizeX()&&y<reader.sizeY()&&z<reader.sizeZ())
                        reader.readCellRefs(x,y,z,x,y,z,(cx,cy,cz,ref)->{if(!ContentRecord.COMPOSITE.equals(ref.partition)){memberRefs.add(ref);memberPositions.add(new ConstructionData.Target(cx,cy,cz,ref));}});
                }
            }
            for(RecordRef ref:memberRefs)semantic=Math.addExact(semantic,reader.recordMemoryBytes(ref));
            long cells=memberRefs.isEmpty()?1:outer.ref.partition.equals(ContentRecord.COMPOSITE)?1L+memberRefs.size():3;
            minimum=Math.addExact(semantic,Math.multiplyExact(cells,Math.addExact(targetBytes,interpretationBound)));
            if(minimum>available-held)break;
            if(interpreter!=null){
                long sourceBytes=0;
                if(!ContentRecord.COMPOSITE.equals(outer.ref.partition)&&interpreter.requiresSource(outer))sourceBytes=Math.addExact(sourceBytes,sourceBytes(reader,candidate));
                for(ConstructionData.Target member:memberPositions)if(interpreter.requiresSource(reader.record(member.ref)))sourceBytes=Math.addExact(sourceBytes,sourceBytes(reader,member));
                minimum=Math.addExact(minimum,sourceBytes);if(minimum>available-held)break;
            }
            if(ContentRecord.COMPOSITE.equals(outer.ref.partition))outer=reader.record(candidate.ref);
            ConstructionData.Target target=ConstructionTargets.resolve(reader,candidate,outer,interpreter,transform);
            long explained=target.interpretation==null?0:target.interpretation.memoryBytes();
            for(ConstructionData.Target member:target.members)if(member.interpretation!=null&&member.interpretation!=target.interpretation)explained=Math.addExact(explained,member.interpretation.memoryBytes());
            if(explained>Math.multiplyExact(cells,interpretationBound))throw new IOException("内容解释超出声明的内存上界");
            // recordMemoryBytes 是解析瞬时上界；批内仅持有实际记录及纯语义结果。
            semantic=recordBytes(target.content);
            for(ConstructionData.Target member:target.members)if(member.content!=target.content)semantic=Math.addExact(semantic,recordBytes(member.content));
            semantic=Math.addExact(semantic,explained);long bytes=Math.addExact(semantic,Math.multiplyExact(cells,targetBytes));
            selected.add(new ConstructionData.Target(target.x,target.y,target.z,target.ref,target.content,target.members,semantic,target.interpretation));
            held=Math.addExact(held,bytes);
        }
        return new ConstructionData.Prepared(selected,held,minimum);
    }
    private static long sourceBytes(BodyReader reader,ConstructionData.Target target)throws IOException{
        final long[] bytes={0};reader.attachments(target.x,target.y,target.z).advanceReferences(Long.MAX_VALUE,(x,y,z,id)->
            bytes[0]=Math.addExact(bytes[0],reader.recordMemoryBytes(new RecordRef(ContentRecord.ANNEX,id))));return bytes[0];
    }
    private static long recordBytes(ContentRecord record){return Math.addExact(128L+record.contract.length()*2L,record.value.memoryBytes());}
}
