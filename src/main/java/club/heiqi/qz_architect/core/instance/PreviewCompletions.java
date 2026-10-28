package club.heiqi.qz_architect.core.instance;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** 当前连接内的局部完成读取，游标用于同一实例、轮次及 4³ 局部分页，操作身份由业务协议维护。 */
public final class PreviewCompletions {
    public static final int EDGE=4,MAX_ROWS=128,MAX_VISITS=256;
    private PreviewCompletions(){}
    public static final class Row {
        public final long x,y,z,entity;public final boolean body;
        public Row(long x,long y,long z,boolean body,long entity){this.x=x;this.y=y;this.z=z;this.body=body;this.entity=entity;}
    }
    public static final class Page {
        public final UUID instance,round;public final long revision,x,y,z,nextCursor;public final ScanResults.Availability availability;
        public final List<Row> rows;public final String message;
        public Page(UUID instance,UUID round,long revision,long x,long y,long z,long nextCursor,ScanResults.Availability availability,List<Row> rows,String message){
            if(instance==null||revision<0||x<0||y<0||z<0||nextCursor<0||rows.size()>MAX_ROWS||availability==null||message==null)throw new IllegalArgumentException("局部完成页无效");
            if(availability!=ScanResults.Availability.READY&&(!rows.isEmpty()||nextCursor!=0))throw new IllegalArgumentException("不可用局部页不能携带完成事实");
            this.instance=instance;this.round=round;this.revision=revision;this.x=x;this.y=y;this.z=z;this.nextCursor=nextCursor;this.availability=availability;this.rows=Collections.unmodifiableList(new ArrayList<>(rows));this.message=message;
        }
    }
    public static Page unavailable(UUID id,UUID round,long revision,long x,long y,long z,ScanResults.Availability availability,String reason){return new Page(id,round,revision,x,y,z,0,availability,Collections.emptyList(),ScanResults.bounded(reason,ScanResults.MAX_REASON));}
}
