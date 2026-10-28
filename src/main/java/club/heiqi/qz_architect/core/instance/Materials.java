package club.heiqi.qz_architect.core.instance;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** need/missing 在 needKnown=true 时表达需求结论，stored 独立表达精确库存。 */
public final class Materials {
    public static final int MAX_ROWS=16,MAX_SOURCES=36,MAX_PACKET=24*1024;
    private Materials(){}
    public static final class Row {
        public final String key,identity;public final int damage;public final boolean hasTag;public final long need,stored,missing;
        public Row(String key,String identity,int damage,boolean hasTag,long need,long stored){if(need<0||stored<0)throw new IllegalArgumentException("材料数量无效");this.key=key;this.identity=identity;this.damage=damage;this.hasTag=hasTag;this.need=need;this.stored=stored;this.missing=need>stored?need-stored:0;}
    }
    public static final class Source {
        public final int slot,available,damage;public final String key,identity,name;public final boolean hasTag;
        public Source(int slot,String key,String identity,int damage,boolean hasTag,String name,int available){this.slot=slot;this.key=key;this.identity=identity;this.damage=damage;this.hasTag=hasTag;this.name=name;this.available=available;}
    }
    public static final class Page {
        public final UUID instance,artifact;public final long containerRevision,factsRevision;
        public final ScanResults.Availability availability;public final boolean needKnown,more,hasItems,locked;
        public final String nextCursor,message,persistenceProblem;public final List<Row> rows;public final List<Source> sources;
        public Page(UUID instance,UUID artifact,long containerRevision,long factsRevision,ScanResults.Availability availability,boolean needKnown,boolean more,boolean hasItems,boolean locked,String nextCursor,String message,String persistenceProblem,List<Row> rows,List<Source> sources){
            if(rows.size()>MAX_ROWS||sources.size()>MAX_SOURCES||containerRevision<0||factsRevision<=0)throw new IllegalArgumentException("材料页超限或版本无效");this.instance=instance;this.artifact=artifact;this.containerRevision=containerRevision;this.factsRevision=factsRevision;this.availability=availability;this.needKnown=needKnown;this.more=more;this.hasItems=hasItems;this.locked=locked;this.nextCursor=nextCursor;this.message=message;this.persistenceProblem=persistenceProblem;this.rows=Collections.unmodifiableList(new ArrayList<>(rows));this.sources=Collections.unmodifiableList(new ArrayList<>(sources));
        }
    }
    public enum Code { OK, PARTIAL, NOT_FOUND, FORBIDDEN, OCCUPIED, STALE, INVALID, UNKNOWN, NEEDS_FORCE, ACCEPTED }
    public static final class Result {
        public final UUID instance;public final Code code;public final long actualMoved,requested,containerRevision;public final String message;
        public Result(UUID instance,Code code,long actualMoved,long requested,long containerRevision,String message){this.instance=instance;this.code=code;this.actualMoved=actualMoved;this.requested=requested;this.containerRevision=containerRevision;this.message=message;}
    }
}
