package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.client.appearance.AppearanceSnapshots;

/** 单后台线程管理有界本体缓存；实例变换与绘制条件由预览会话持有。 */
public final class PreviewPlanner {
    // 主体缓存以租约版本、分区键和外观注册版本为键，最多保留两个分区。
    private final Map<CacheKey,PreviewPart> cache=new LinkedHashMap<CacheKey,PreviewPart>(128,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<CacheKey,PreviewPart> e) {return size()>2;}
    };
    public PreviewPart prepare(SharedContentAccess.Lease lease,PreviewPart.Key key) throws IOException {
        CacheKey ck=new CacheKey(lease.cacheVersion(),key,AppearanceSnapshots.revision());
        PreviewPart found=cache.get(ck); if(found!=null && lease.valid()) return found;
        ContentRegistry<AppearanceSnapshots.Capability> snapshots=AppearanceSnapshots.snapshot();
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content=club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.snapshot();
        PreviewPart result=lease.read(reader->{
            long x=key.x*PreviewPart.EDGE,y=key.y*PreviewPart.EDGE,z=key.z*PreviewPart.EDGE;
            long ex=x+Math.min(PreviewPart.EDGE,reader.sizeX()-x)-1;
            long ey=y+Math.min(PreviewPart.EDGE,reader.sizeY()-y)-1;
            long ez=z+Math.min(PreviewPart.EDGE,reader.sizeZ()-z)-1;
            List<PreviewPart.Cell> cells=new ArrayList<>(); Map<PreviewPart.Key,ContentRecord> halo=new HashMap<>();
            Map<PreviewPart.Key,SemanticValue> appearanceData=new HashMap<>();
            Map<PreviewPart.Key,String> appearanceProblems=new HashMap<>();
            Map<PreviewPart.Key,club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation> contentStates=new HashMap<>();
            // 第一层供跨分区面遮挡判断，第二层供这些邻格自身的模型解释读取邻居。
            reader.readCells(Math.max(0,x-2),Math.max(0,y-2),Math.max(0,z-2),
                Math.min(reader.sizeX()-1,ex+2),Math.min(reader.sizeY()-1,ey+2),Math.min(reader.sizeZ()-1,ez+2),(cx,cy,cz,record)->{
                ContentRecord local=ContentRecord.COMPOSITE.equals(record.ref.partition)?resolve(reader,record,cx,cy,cz):record;
                PreviewPart.Key position=new PreviewPart.Key(cx,cy,cz);
                // 邻域与实际格位使用同一主体解释，跨局部的床、箱子和楼梯才能正确连接。
                try{
                    contentStates.put(position,club.heiqi.qz_architect.core.construction.ConstructionTargets.interpret(reader,cx,cy,cz,local,content,club.heiqi.qz_architect.core.space.SpatialTransform.identity(1,1,1)));
                    SemanticValue visual=AppearanceSnapshots.snapshot(snapshots,reader,cx,cy,cz,local);
                    if(visual!=null)appearanceData.put(position,visual);
                }catch(IOException|RuntimeException error){
                    // 来源外观解码失败时记录本格诊断，其余有效格继续准备。
                    appearanceProblems.put(position,"来源外观数据无法解码");
                    org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").warn(
                        "预览来源外观解码失败 blueprint="+lease.identity()+" cell="+position+" contract="+local.contract,error);
                }
                local=appearanceRecord(local);
                halo.put(position,local);
                if(cx>=x&&cx<=ex&&cy>=y&&cy<=ey&&cz>=z&&cz<=ez) {
                    cells.add(new PreviewPart.Cell(cx,cy,cz,local));
                }
            });
            AppearanceNeighborhood.extend(snapshots,reader,halo,appearanceData,appearanceProblems,content,contentStates);
            List<PreviewPart.EntityMark> entities=new ArrayList<>();
            // 实体按小区域查询，每次查询使用独立数量和索引访问预算。
            boolean complete=true;
            for(long ix=x;ix<=ex;ix+=PreviewPart.ENTITY_EDGE)
                for(long iy=y;iy<=ey;iy+=PreviewPart.ENTITY_EDGE)
                    for(long iz=z;iz<=ez;iz+=PreviewPart.ENTITY_EDGE)
                        complete &= reader.readEntitiesUntil(ix,iy,iz,Math.min(ex+1,ix+PreviewPart.ENTITY_EDGE),
                            Math.min(ey+1,iy+PreviewPart.ENTITY_EDGE),Math.min(ez+1,iz+PreviewPart.ENTITY_EDGE),
                            PreviewPart.MAX_ENTITIES,4096,record->{entities.add(entity(record));return true;});
            return new PreviewPart(key,cells,halo,entities,complete?null:"该局部实体外观达到数量或索引访问预算，部分实体尚未显示",appearanceData,appearanceProblems,content,contentStates);
        });
        cache.put(ck,result);return result;
    }
    /** 来源记录保留身份与状态；snapshot 提取后移除原始 NBT，缓存使用独立外观字段。 */
    static ContentRecord appearanceRecord(ContentRecord record){
        if(!"forge:block_source".equals(record.contract)||record.value.type!=SemanticValue.Type.PROPERTIES)return record;
        List<SemanticValue.Property> properties=new ArrayList<>();
        for(Map.Entry<String,SemanticValue> field:record.value.propertyValues().entrySet())
            if(!"data".equals(field.getKey()))properties.add(SemanticValue.property(field.getKey(),field.getValue()));
        return new ContentRecord(record.ref,record.contract,SemanticValue.properties(properties.toArray(new SemanticValue.Property[0])));
    }
    /** 在单次 lease.read 内按精确坐标和类型解析已捕获的实际组成，缓存保存局部主体。
     * 组合引用结构由正式 reader 校验，选区边界以实际组成记录为准。 */
    static ContentRecord resolve(club.heiqi.qz_architect.core.storage.ContentReader reader,ContentRecord group,long x,long y,long z) throws IOException {
        SemanticValue parts=group.value.propertyValues().get("parts");
        if(parts==null||parts.type!=SemanticValue.Type.LIST||parts.list().size()>64)
            throw new IOException("组合外观实际组成字段错误");
        for(SemanticValue part:parts.list()) {
            Map<String,SemanticValue> fields=part.propertyValues();
            if(coordinate(fields.get("x"),x)&&coordinate(fields.get("y"),y)&&coordinate(fields.get("z"),z))
                return reader.record(club.heiqi.qz_architect.core.content.RecordRefs.read(fields.get("content")));
        }
        throw new IOException("组合外观格位没有实际组成");
    }
    private static boolean coordinate(SemanticValue value,long expected) {
        return value!=null&&value.type==SemanticValue.Type.LONG&&value.bits()==expected;
    }
    private static PreviewPart.EntityMark entity(ContentRecord record) throws IOException {
        Map<String,SemanticValue> fields=record.value.propertyValues();
        double x=Double.longBitsToDouble(fields.get("x").bits()),y=Double.longBitsToDouble(fields.get("y").bits()),z=Double.longBitsToDouble(fields.get("z").bits());
        float yaw=Float.intBitsToFloat((int)fields.get("yaw").bits()),pitch=Float.intBitsToFloat((int)fields.get("pitch").bits());
        if(!Float.isFinite(yaw)||!Float.isFinite(pitch))throw new IOException("实体外观朝向不是有限数值");
        boolean dropped="minecraft:item".equals(record.contract);String item=null;
        SemanticValue data=fields.get("data");
        if(dropped&&data!=null&&data.type==SemanticValue.Type.PROPERTIES){
            SemanticValue value=data.propertyValues().get("item");
            if(value!=null&&value.type==SemanticValue.Type.PROPERTIES){
                SemanticValue identity=value.propertyValues().get("identity");
                if(identity!=null&&identity.type==SemanticValue.Type.TEXT&&identity.text().length()<=256)item=identity.text();
            }
        }
        return new PreviewPart.EntityMark(record.ref.id,x,y,z,yaw,pitch,dropped,item);
    }
    public void clear() {cache.clear();}
    private static final class CacheKey {
        final Object version;final PreviewPart.Key key;final long appearanceRevision;
        CacheKey(Object version,PreviewPart.Key key,long appearanceRevision){this.version=version;this.key=key;this.appearanceRevision=appearanceRevision;}
        @Override public boolean equals(Object o){if(!(o instanceof CacheKey))return false;CacheKey k=(CacheKey)o;return version==k.version&&appearanceRevision==k.appearanceRevision&&key.equals(k.key);}
        @Override public int hashCode(){return Objects.hash(version,key,appearanceRevision);}
    }
}
