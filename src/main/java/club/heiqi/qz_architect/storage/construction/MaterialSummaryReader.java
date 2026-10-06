package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.LinkedHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.construction.ScanJob;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 两遍完整CRC验证，仅保留本页候选及计数，不建立整份需求索引。 */
public final class MaterialSummaryReader {
    public static final class Summary {
        public final List<Materials.Row> rows;public final boolean more;public final String cursor;
        Summary(List<Materials.Row> rows,boolean more,String cursor){this.rows=java.util.Collections.unmodifiableList(rows);this.more=more;this.cursor=cursor;}
    }
    private MaterialSummaryReader(){}
    private static void select(TreeMap<String,MaterialContainer.Key> keys,MaterialContainer.Key item,String cursor,String query){
        if(item.key.compareTo(cursor)<=0||!item.identity.toLowerCase(java.util.Locale.ROOT).contains(query))return;
        MaterialContainer.Key previous=keys.get(item.key);if(previous!=null&&(!previous.identity.equals(item.identity)||previous.damage!=item.damage||!java.util.Arrays.equals(previous.tag(),item.tag())))throw new IllegalArgumentException("材料精确身份冲突");keys.put(item.key,item);if(keys.size()>Materials.MAX_ROWS+1)keys.pollLastEntry();
    }
    public static Summary read(Path path,InstanceFacts facts,Map<String,MaterialContainer.Entry> stock,String cursor,String query,Function<ScanJob.Material,MaterialContainer.Key> identities,BooleanSupplier active)throws IOException{
        return read(path,facts,stock,cursor,query,identities,active,null,-1,0,0,null);
    }
    public static Summary read(Path path,InstanceFacts facts,Map<String,MaterialContainer.Entry> stock,String cursor,String query,Function<ScanJob.Material,MaterialContainer.Key> identities,BooleanSupplier active,club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot progress,long boundary,long publishedRows,long cells,long[] counts)throws IOException{
        TreeMap<String,MaterialContainer.Key> selected=new TreeMap<>();for(MaterialContainer.Entry entry:stock.values()){checkActive(active);select(selected,entry.item,cursor,query);}
        if(path!=null)try(ScanLedger.Reader reader=new ScanLedger.Reader(path,boundary,publishedRows,cells,counts)){checkReader(reader,facts);ScanLedger.Row row;long ordinal=0;while((row=reader.next())!=null){checkActive(active);boolean done=progress!=null&&progress.done(ordinal++);if(!done&&row.result.material!=null&&(row.result.status==ScanJob.Status.NEEDED||row.result.status==ScanJob.Status.CONFLICT))select(selected,identities.apply(row.result.material),cursor,query);}}
        boolean more=selected.size()>Materials.MAX_ROWS;if(more)selected.pollLastEntry();Map<String,Long> needs=new LinkedHashMap<>();for(String key:selected.keySet())needs.put(key,0L);
        if(path!=null)try(ScanLedger.Reader reader=new ScanLedger.Reader(path,boundary,publishedRows,cells,counts)){checkReader(reader,facts);ScanLedger.Row row;long ordinal=0;while((row=reader.next())!=null){checkActive(active);boolean done=progress!=null&&progress.done(ordinal++);if(!done&&row.result.material!=null&&(row.result.status==ScanJob.Status.NEEDED||row.result.status==ScanJob.Status.CONFLICT)){String key=identities.apply(row.result.material).key;if(needs.containsKey(key))needs.put(key,Math.addExact(needs.get(key),row.result.material.count));}}}
        List<Materials.Row> rows=new ArrayList<>();String next=cursor;for(MaterialContainer.Key item:selected.values()){MaterialContainer.Entry entry=stock.get(item.key);rows.add(new Materials.Row(item.key,item.identity,item.damage,item.tag()!=null,needs.get(item.key),entry==null?0:entry.count));next=item.key;}return new Summary(rows,more,next);
    }
    /** 只累计调用方冻结的背包候选键；完整验证账本，未出现的候选明确返回零需求。 */
    public static Map<String,Long> needs(Path path,InstanceFacts facts,java.util.Set<String> wanted,Function<ScanJob.Material,MaterialContainer.Key> identities,BooleanSupplier active,club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot progress,long boundary,long publishedRows,long cells,long[] counts)throws IOException{
        if(wanted.size()>Materials.MAX_SOURCES)throw new IllegalArgumentException("材料需求候选超过背包来源限额");
        Map<String,Long> needs=new LinkedHashMap<>();for(String key:wanted){checkActive(active);needs.put(key,0L);}
        if(path!=null)try(ScanLedger.Reader reader=new ScanLedger.Reader(path,boundary,publishedRows,cells,counts)){
            checkReader(reader,facts);ScanLedger.Row row;long ordinal=0;
            while((row=reader.next())!=null){
                checkActive(active);boolean done=progress!=null&&progress.done(ordinal++);
                if(!done&&row.result.material!=null&&(row.result.status==ScanJob.Status.NEEDED||row.result.status==ScanJob.Status.CONFLICT)){
                    String key=identities.apply(row.result.material).key;
                    if(needs.containsKey(key))needs.put(key,Math.addExact(needs.get(key),row.result.material.count));
                }
            }
        }
        return java.util.Collections.unmodifiableMap(needs);
    }
    private static void checkActive(BooleanSupplier active)throws IOException{if(!active.getAsBoolean())throw new IOException("材料查询用途已结束");}
    private static void checkReader(ScanLedger.Reader reader,InstanceFacts facts)throws IOException{
        if(!reader.complete||!reader.instance.equals(facts.id)||!reader.content.equals(facts.content)||reader.dimension!=facts.dimension||reader.type!=facts.type||reader.sizeX!=facts.sizeX||reader.sizeY!=facts.sizeY||reader.sizeZ!=facts.sizeZ||!java.util.Arrays.equals(reader.transform.basis(),facts.transform.basis()))throw new IOException("材料账本固定事实不匹配");
        for(SpatialTransform.Axis axis:SpatialTransform.Axis.values())if(reader.transform.anchor(axis)!=facts.transform.anchor(axis))throw new IOException("材料账本位置不匹配");
    }
}
