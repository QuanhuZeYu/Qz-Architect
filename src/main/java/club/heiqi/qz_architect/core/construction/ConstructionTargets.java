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

/** 从正式组合中取得实际格位；不解释来源，不因角色或方向补出未捕获的成员。 */
public final class ConstructionTargets {
    /** 当前能力只需双格闭包，较大的正式组合保留为未适配，不在宿主机会展开。 */
    public static final int MAX_MEMBERS=2;
    private ConstructionTargets() {}
    public static ScanJob.Target resolve(ContentReader reader,ScanJob.Target position)throws IOException {
        return resolve(reader,position,reader.record(position.ref));
    }
    public static ScanJob.Target resolve(ContentReader reader,ScanJob.Target position,ContentRecord record)throws IOException {
        if(!record.ref.partition.equals(ContentRecord.COMPOSITE))
            return new ScanJob.Target(position.x,position.y,position.z,position.ref,record,Collections.emptyList());
        SemanticValue parts=record.value.propertyValues().get("parts");
        if(parts==null||parts.type!=SemanticValue.Type.LIST)throw new IOException("组合缺少正式parts列表");
        if(parts.list().size()>MAX_MEMBERS)return new ScanJob.Target(position.x,position.y,position.z,position.ref,record,Collections.emptyList());
        List<ScanJob.Target> members=new ArrayList<>();ContentRecord current=null;
        for(SemanticValue value:parts.list()){
            Map<String,SemanticValue> fields=value.propertyValues();
            long x=coordinate(fields,"x"),y=coordinate(fields,"y"),z=coordinate(fields,"z");
            ContentRecord content=reader.record(RecordRefs.read(fields.get("content")));
            // SOURCE是合法但未适配的主体；异种组合也不能拆成独立格位冒充支持。
            if(!content.ref.partition.equals(ContentRecord.ENTRY)||!record.contract.equals(content.contract))
                return new ScanJob.Target(position.x,position.y,position.z,position.ref,record,Collections.emptyList());
            ScanJob.Target member=new ScanJob.Target(x,y,z,content.ref,content,Collections.emptyList());members.add(member);
            if(x==position.x&&y==position.y&&z==position.z){if(current!=null)throw new IOException("组合重复格位");current=content;}
        }
        if(current==null)throw new IOException("组合未声明当前格位");
        return new ScanJob.Target(position.x,position.y,position.z,position.ref,current,members);
    }
    private static long coordinate(Map<String,SemanticValue> fields,String name)throws IOException {
        SemanticValue value=fields.get(name);if(value==null||value.type!=SemanticValue.Type.LONG)throw new IOException("组合坐标类型无效");return value.bits();
    }
}
