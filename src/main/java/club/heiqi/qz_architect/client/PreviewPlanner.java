package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.content.ContentRecord;

/** 单后台线程消费；缓存按本体共享，有界且不保存实例变换或绘制条件。 */
public final class PreviewPlanner {
    private final Map<CacheKey,PreviewPart> cache=new LinkedHashMap<CacheKey,PreviewPart>(128,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<CacheKey,PreviewPart> e) {return size()>128;}
    };
    public PreviewPart prepare(SharedContentAccess.Lease lease,PreviewPart.Key key) throws IOException {
        CacheKey ck=new CacheKey(lease.identity(),key);
        PreviewPart found=cache.get(ck); if(found!=null && lease.valid()) return found;
        PreviewPart result=lease.read(reader->{
            long x=key.x*PreviewPart.EDGE,y=key.y*PreviewPart.EDGE,z=key.z*PreviewPart.EDGE;
            long ex=x+Math.min(PreviewPart.EDGE,reader.sizeX()-x)-1;
            long ey=y+Math.min(PreviewPart.EDGE,reader.sizeY()-y)-1;
            long ez=z+Math.min(PreviewPart.EDGE,reader.sizeZ()-z)-1;
            List<PreviewPart.Cell> cells=new ArrayList<>(); Map<PreviewPart.Key,ContentRecord> halo=new HashMap<>();
            reader.readCells(Math.max(0,x-1),Math.max(0,y-1),Math.max(0,z-1),
                Math.min(reader.sizeX()-1,ex+1),Math.min(reader.sizeY()-1,ey+1),Math.min(reader.sizeZ()-1,ez+1),(cx,cy,cz,record)->{
                halo.put(new PreviewPart.Key(cx,cy,cz),record);
                if(cx>=x&&cx<=ex&&cy>=y&&cy<=ey&&cz>=z&&cz<=ez) {
                    ContentRecord local=record;
                    if(ContentRecord.COMPOSITE.equals(record.ref.partition))local=resolve(reader,record,cx,cy,cz);
                    cells.add(new PreviewPart.Cell(cx,cy,cz,local));
                }
            });
            List<PreviewPart.EntityMark> entities=new ArrayList<>();
            boolean complete=reader.readEntitiesUntil(x,y,z,ex+1,ey+1,ez+1,PreviewPart.MAX_ENTITIES,4096,record->{
                entities.add(entity(record));return true;
            });
            return new PreviewPart(key,cells,halo,entities,complete?null:"该局部实体外观达到数量或索引访问预算，部分实体尚未显示");
        });
        cache.put(ck,result);return result;
    }
    /** 单次lease.read内解析当前实际格位；公共缓存仅保留局部主体，不复制完整组合模型。
     * 组合引用结构由正式reader校验，此处仍按精确类型匹配，不从角色反推选区外格位。 */
    private static ContentRecord resolve(club.heiqi.qz_architect.core.storage.ContentReader reader,ContentRecord group,long x,long y,long z) throws IOException {
        club.heiqi.qz_architect.core.content.SemanticValue parts=group.value.propertyValues().get("parts");
        if(parts==null||parts.type!=club.heiqi.qz_architect.core.content.SemanticValue.Type.LIST||parts.list().size()>64)
            throw new IOException("组合外观实际组成字段错误");
        for(club.heiqi.qz_architect.core.content.SemanticValue part:parts.list()) {
            Map<String,club.heiqi.qz_architect.core.content.SemanticValue> fields=part.propertyValues();
            if(coordinate(fields.get("x"),x)&&coordinate(fields.get("y"),y)&&coordinate(fields.get("z"),z))
                return reader.record(club.heiqi.qz_architect.core.content.RecordRefs.read(fields.get("content")));
        }
        throw new IOException("组合外观格位没有实际组成");
    }
    private static boolean coordinate(club.heiqi.qz_architect.core.content.SemanticValue value,long expected) {
        return value!=null&&value.type==club.heiqi.qz_architect.core.content.SemanticValue.Type.LONG&&value.bits()==expected;
    }
    private static PreviewPart.EntityMark entity(ContentRecord record) throws IOException {
        Map<String,club.heiqi.qz_architect.core.content.SemanticValue> fields=record.value.propertyValues();
        double x=Double.longBitsToDouble(fields.get("x").bits()),y=Double.longBitsToDouble(fields.get("y").bits()),z=Double.longBitsToDouble(fields.get("z").bits());
        float yaw=Float.intBitsToFloat((int)fields.get("yaw").bits()),pitch=Float.intBitsToFloat((int)fields.get("pitch").bits());
        if(!Float.isFinite(yaw)||!Float.isFinite(pitch))throw new IOException("实体外观朝向不是有限数值");
        boolean dropped="minecraft:item".equals(record.contract);String item=null;
        club.heiqi.qz_architect.core.content.SemanticValue data=fields.get("data");
        if(dropped&&data!=null&&data.type==club.heiqi.qz_architect.core.content.SemanticValue.Type.PROPERTIES){
            club.heiqi.qz_architect.core.content.SemanticValue value=data.propertyValues().get("item");
            if(value!=null&&value.type==club.heiqi.qz_architect.core.content.SemanticValue.Type.PROPERTIES){
                club.heiqi.qz_architect.core.content.SemanticValue identity=value.propertyValues().get("identity");
                if(identity!=null&&identity.type==club.heiqi.qz_architect.core.content.SemanticValue.Type.TEXT&&identity.text().length()<=256)item=identity.text();
            }
        }
        return new PreviewPart.EntityMark(record.ref.id,x,y,z,yaw,pitch,dropped,item);
    }
    public void clear() {cache.clear();}
    private static final class CacheKey {
        final BlueprintIdentity id;final PreviewPart.Key key;
        CacheKey(BlueprintIdentity id,PreviewPart.Key key){this.id=id;this.key=key;}
        @Override public boolean equals(Object o){if(!(o instanceof CacheKey))return false;CacheKey k=(CacheKey)o;return id.equals(k.id)&&key.equals(k.key);}
        @Override public int hashCode(){return Objects.hash(id,key);}
    }
}
