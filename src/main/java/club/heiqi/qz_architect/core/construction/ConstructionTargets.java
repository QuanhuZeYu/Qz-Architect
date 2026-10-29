package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRefs;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.storage.ContentReader;

/** 按正式组合声明解析实际捕获的格位，来源资料由内容适配器解释。 */
public final class ConstructionTargets {
    /** 当前能力支持双格闭包，更大的正式组合整体保留为未适配。 */
    public static final int MAX_MEMBERS=2;
    private ConstructionTargets() {}
    public static ConstructionData.Target resolve(ContentReader reader,ConstructionData.Target position)throws IOException {
        return resolve(reader,position,reader.record(position.ref));
    }
    public static ConstructionData.Target resolve(ContentReader reader,ConstructionData.Target position,ContentRecord record)throws IOException {
        if(!record.ref.partition.equals(ContentRecord.COMPOSITE))
            return new ConstructionData.Target(position.x,position.y,position.z,position.ref,record,Collections.emptyList());
        SemanticValue parts=record.value.propertyValues().get("parts");
        if(parts==null||parts.type!=SemanticValue.Type.LIST)throw new IOException("组合缺少正式parts列表");
        if(parts.list().size()>MAX_MEMBERS)return new ConstructionData.Target(position.x,position.y,position.z,position.ref,record,Collections.emptyList());
        List<ConstructionData.Target> members=new ArrayList<>();ContentRecord current=null;
        for(SemanticValue value:parts.list()){
            Map<String,SemanticValue> fields=value.propertyValues();
            long x=coordinate(fields,"x"),y=coordinate(fields,"y"),z=coordinate(fields,"z");
            ContentRecord content=reader.record(RecordRefs.read(fields.get("content")));
            // SOURCE 主体及异种组合整体保留为未适配，组合能力负责解释完整成员。
            if(!content.ref.partition.equals(ContentRecord.ENTRY)||!record.contract.equals(content.contract))
                return new ConstructionData.Target(position.x,position.y,position.z,position.ref,record,Collections.emptyList());
            ConstructionData.Target member=new ConstructionData.Target(x,y,z,content.ref,content,Collections.emptyList());members.add(member);
            if(x==position.x&&y==position.y&&z==position.z){if(current!=null)throw new IOException("组合重复格位");current=content;}
        }
        if(current==null)throw new IOException("组合未声明当前格位");
        return new ConstructionData.Target(position.x,position.y,position.z,position.ref,current,members);
    }
    private static long coordinate(Map<String,SemanticValue> fields,String name)throws IOException {
        SemanticValue value=fields.get(name);if(value==null||value.type!=SemanticValue.Type.LONG)throw new IOException("组合坐标类型无效");return value.bits();
    }
}
