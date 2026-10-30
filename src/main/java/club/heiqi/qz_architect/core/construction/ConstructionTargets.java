package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRefs;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.storage.ContentReader;

/** 正式组合与来源邻格共享内容的组成声明；只关联实际捕获格位，不补造选区外成员。 */
public final class ConstructionTargets {
    public static final int MAX_MEMBERS=2;
    private ConstructionTargets() {}
    public static ConstructionData.Target resolve(ContentReader reader,ConstructionData.Target position)throws IOException {
        return resolve(reader,position,reader.record(position.ref));
    }
    public static ConstructionData.Target resolve(ContentReader reader,ConstructionData.Target position,ContentRecord record)throws IOException {
        return resolve(reader,position,record,null,SpatialTransform.identity(1,1,1));
    }
    public static ConstructionData.Target resolve(ContentReader reader,ConstructionData.Target position,ContentRecord record,
        ConstructionData.Interpreter interpreter,SpatialTransform transform)throws IOException {
        if(record.ref.partition.equals(ContentRecord.COMPOSITE)){
            SemanticValue parts=record.value.propertyValues().get("parts");
            if(parts==null||parts.type!=SemanticValue.Type.LIST)throw new IOException("组合缺少正式parts列表");
            if(parts.list().size()>MAX_MEMBERS)return target(reader,position.x,position.y,position.z,record,interpreter,transform,Collections.emptyList());
            List<ConstructionData.Target> members=new ArrayList<>();ConstructionData.Target current=null;
            for(SemanticValue value:parts.list()){
                Map<String,SemanticValue> fields=value.propertyValues();long x=coordinate(fields,"x"),y=coordinate(fields,"y"),z=coordinate(fields,"z");
                ContentRecord content=reader.record(RecordRefs.read(fields.get("content")));
                ConstructionData.Target member=target(reader,x,y,z,content,interpreter,transform,Collections.emptyList());members.add(member);
                if(x==position.x&&y==position.y&&z==position.z){if(current!=null)throw new IOException("组合重复格位");current=member;}
            }
            if(current==null)throw new IOException("组合未声明当前格位");
            return new ConstructionData.Target(position.x,position.y,position.z,position.ref,current.content,members,0,current.interpretation);
        }
        ConstructionData.Target current=target(reader,position.x,position.y,position.z,record,interpreter,transform,Collections.emptyList());
        ConstructionData.Interpretation content=current.interpretation;
        if(content==null||!content.hasCompanion)return current;
        long x=Math.addExact(position.x,content.companionX),y=Math.addExact(position.y,content.companionY),z=Math.addExact(position.z,content.companionZ);
        if(x<0||y<0||z<0||x>=reader.sizeX()||y>=reader.sizeY()||z>=reader.sizeZ())return current;
        final ContentRecord[] adjacent={null};reader.readCells(x,y,z,x,y,z,(cx,cy,cz,value)->adjacent[0]=value);
        if(adjacent[0]==null||ContentRecord.COMPOSITE.equals(adjacent[0].ref.partition))return current;
        List<ConstructionData.Target> members=new ArrayList<>();members.add(current);members.add(target(reader,x,y,z,adjacent[0],interpreter,transform,Collections.emptyList()));
        return new ConstructionData.Target(position.x,position.y,position.z,position.ref,record,members,0,content);
    }
    private static ConstructionData.Target target(ContentReader reader,long x,long y,long z,ContentRecord record,ConstructionData.Interpreter interpreter,SpatialTransform transform,List<ConstructionData.Target> members)throws IOException{
        return new ConstructionData.Target(x,y,z,record.ref,record,members,0,interpreter==null?null:interpret(reader,x,y,z,record,interpreter,transform));
    }
    /** 只有内容声明需要来源时才查询附件；平台包装与白名单仍由解释提供者裁决。 */
    public static ConstructionData.Interpretation interpret(ContentReader reader,long x,long y,long z,ContentRecord record,ConstructionData.Interpreter interpreter,SpatialTransform transform)throws IOException{
        String contract=interpreter.sourceContract(record);if(contract==null)return interpreter.interpret(record,transform);
        final ContentRecord[] source={null};reader.readAttachments(x,y,z,attachment->{
            if(contract.equals(attachment.contract)){if(source[0]!=null)throw new IOException("共同内容存在重复来源附件");source[0]=attachment;}
        });
        return interpreter.interpret(record,source[0],transform);
    }
    private static long coordinate(Map<String,SemanticValue> fields,String name)throws IOException {
        SemanticValue value=fields.get(name);if(value==null||value.type!=SemanticValue.Type.LONG)throw new IOException("组合坐标类型无效");return value.bits();
    }
}
