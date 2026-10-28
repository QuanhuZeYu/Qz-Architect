package club.heiqi.qz_architect.core.instance;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import club.heiqi.qz_architect.core.construction.ScanJob;

/** 本轮扫描完成后的只读结果；counts 按 Status.ordinal 排列，以结果行为单位，库存归材料容器维护。 */
public final class ScanResults {
    public static final int MAX_ROWS=16,MAX_PACKET=24*1024,MAX_REASON=1024,MAX_IDENTITY=256,MAX_PART=128;
    public enum Availability { READY, RUNNING, UNAVAILABLE, FAILED, STALE, NOT_FOUND }
    private ScanResults(){}
    public static final class Row {
        public final long index,x,y,z;
        public final String part,reason;
        public final ScanJob.Status status;
        public final ScanJob.Material material;
        public Row(long index,long x,long y,long z,String part,ScanJob.Status status,String reason,ScanJob.Material material){
            if(index<0||status==null||part==null||reason==null)throw new IllegalArgumentException("扫描结果行无效");
            this.index=index;this.x=x;this.y=y;this.z=z;this.part=part;this.status=status;this.reason=reason;this.material=material;
        }
    }
    public static final class Page {
        public final UUID instance,artifact;
        public final Availability availability;
        public final long cursor,nextCursor,totalRows;
        public final boolean more;
        public final long[] counts;
        public final List<Row> rows;
        public final String message;
        public Page(UUID instance,UUID artifact,Availability availability,long cursor,long nextCursor,long totalRows,boolean more,long[] counts,List<Row> rows,String message){
            if(instance==null||availability==null||cursor<0||nextCursor<cursor||totalRows<0||counts.length!=4||rows.size()>MAX_ROWS||message==null)throw new IllegalArgumentException("扫描结果页无效");
            long sum=0;for(long count:counts){if(count<0)throw new IllegalArgumentException("扫描分类数量无效");sum=Math.addExact(sum,count);}
            if(availability==Availability.READY&&(artifact==null||sum!=totalRows||nextCursor>totalRows||more!=(nextCursor<totalRows)))throw new IllegalArgumentException("扫描结果页汇总无效");
            if(availability!=Availability.READY&&(!rows.isEmpty()||more))throw new IllegalArgumentException("不可用扫描页不能带结果");
            this.instance=instance;this.artifact=artifact;this.availability=availability;this.cursor=cursor;this.nextCursor=nextCursor;this.totalRows=totalRows;this.more=more;this.counts=counts.clone();this.rows=Collections.unmodifiableList(new ArrayList<>(rows));this.message=message;
        }
    }
    public static Page unavailable(UUID instance,UUID artifact,Availability availability,long cursor,String message){return new Page(instance,artifact,availability,cursor,cursor,0,false,new long[4],Collections.emptyList(),bounded(message,MAX_REASON));}
    public static String bounded(String value,int max){
        if(value==null)return "";StringBuilder out=new StringBuilder();int size=0;
        for(int i=0;i<value.length();){int point=value.codePointAt(i);String next=new String(Character.toChars(point));int bytes=next.getBytes(StandardCharsets.UTF_8).length;if(size+bytes>max)break;out.append(next);size+=bytes;i+=Character.charCount(point);}return out.toString();
    }
    public static void filter(int filter){if(filter<-1||filter>=ScanJob.Status.values().length)throw new IllegalArgumentException("扫描结果筛选无效");}
}
