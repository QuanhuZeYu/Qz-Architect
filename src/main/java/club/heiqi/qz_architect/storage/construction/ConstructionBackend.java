package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import club.heiqi.qz_architect.core.construction.BuildJob;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.RoundProgress;
import club.heiqi.qz_architect.core.construction.ScanJob;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.qz_architect.storage.png.CardValidator;

/** 同一共享后台顺序使用；完整账本不驻内存，剩余项顺序读取且仅保留当前有界段。 */
public final class ConstructionBackend implements BuildJob.Backend {
    private final InstanceFacts facts;private final BlueprintLibrary library;private final ContentRegistry<ScanJob.Capability> registry;private final ScanLedger ledger;
    private SnapshotBudget budget;private JobScheduler.Job owner;private volatile boolean cancelled;
    public long[] counts(){return counts==null?new long[4]:counts.clone();}public long cells(){return cells;}public Path path(){return artifact==null?ledger.partial():artifact;}
    @Override public void resources(SnapshotBudget budget,JobScheduler.Job owner){this.budget=budget;this.owner=owner;}
    @Override public void cancel(){cancelled=true;}
    private void active()throws IOException{if(cancelled)throw new IOException("实例后台已停止");}
    private BodyReader body;private ScanLedger.Reader remaining;private ConstructionRows ordered;private long[] deferred;private Path artifact;private long boundary,rows,cells,remainingOrdinal,publishedOrdinal;private long[] counts;private long publishedOffset,publishedCells;private final long[] publishedCounts=new long[4];
    public ConstructionBackend(InstanceFacts facts,BlueprintLibrary library,Path root,ContentRegistry<ScanJob.Capability> registry,Path restoredArtifact){this.facts=facts;this.library=library;this.registry=registry;this.ledger=restoredArtifact==null?new ScanLedger(facts,library,root,registry):null;this.artifact=restoredArtifact;}
    @Override public void open()throws IOException{
        Path card=library.file(facts.content.id);if(!CardValidator.validate(card).equals(facts.content))throw new IOException("建造蓝图引用不匹配");PngCardReader png=new PngCardReader(card);try{body=new BodyReader(png);}catch(IOException|RuntimeException e){try{png.close();}catch(IOException close){e.addSuppressed(close);}throw e;}
        if(body.sizeX()!=facts.sizeX||body.sizeY()!=facts.sizeY||body.sizeZ()!=facts.sizeZ)throw new IOException("建造蓝图尺寸不匹配");
        if(artifact==null){ledger.open();boundary=ledger.boundary();rows=ledger.rows();cells=ledger.bodyCells();counts=ledger.counts();publishedOffset=boundary;}
        else try(ScanLedger.Reader reader=new ScanLedger.Reader(artifact)){if(!reader.complete||!reader.instance.equals(facts.id)||!reader.content.equals(facts.content)||facts.scan==InstanceFacts.Scan.COMPLETE&&reader.rows!=facts.discoveredRows||reader.dimension!=facts.dimension||reader.type!=facts.type||reader.sizeX!=facts.sizeX||reader.sizeY!=facts.sizeY||reader.sizeZ!=facts.sizeZ||!java.util.Arrays.equals(reader.transform.basis(),facts.transform.basis()))throw new IOException("恢复账本不匹配");ScanLedger.Row row;while((row=reader.next())!=null){}rows=reader.rows;cells=reader.bodyCells;counts=reader.counts.clone();boundary=java.nio.file.Files.size(artifact);}
    }
    @Override public List<ScanJob.Target> nextScan(int maximum)throws IOException{return ledger.next(maximum);}
    @Override public ScanJob.Prepared prepareScan(List<ScanJob.Target> targets,long available,long cellBytes)throws IOException{active();return ScanPreparation.prepare(body,targets,available,cellBytes);}
    @Override public BuildJob.Segment append(List<ScanJob.Actual> actual,long heldBytes)throws IOException{
        try{ledger.append(actual);}finally{actual.clear();budget.release(heldBytes);}return published();
    }
    @Override public BuildJob.Segment published()throws IOException{
        boundary=ledger.boundary();rows=ledger.rows();cells=ledger.bodyCells();counts=ledger.counts();List<BuildJob.Work> published=new ArrayList<>();
        try(ScanLedger.Reader reader=new ScanLedger.Reader(ledger.partial(),boundary,rows,cells,counts)){reader.resume(publishedOffset,publishedOrdinal,publishedCells,publishedCounts);ScanLedger.Row row;while(published.size()<256&&(row=reader.next())!=null){active();BuildJob.Work item=work(publishedOrdinal,row);if(item==null)break;published.add(item);publishedOrdinal++;if(row.part.equals("body"))publishedCells++;publishedCounts[row.result.status.ordinal()]++;publishedOffset=reader.position();}
        }catch(IOException|RuntimeException error){for(BuildJob.Work item:published)budget.release(item.bytes);throw error;}
        return new BuildJob.Segment(published,rows,boundary,publishedOrdinal==rows,cells,counts);
    }
    private BuildJob.Work work(long ordinal,ScanLedger.Row row)throws IOException{
        long minimum=row.part.equals("body")?body.recordMemoryBytes(row.target.ref):512;
        long reserved=budget.acquire(owner,minimum);if(reserved==0)return null;
        try{
            ContentRecord outer=null;
            if(row.part.equals("body")){
                outer=body.record(row.target.ref);
                if(outer.ref.partition.equals(ContentRecord.COMPOSITE)){
                    club.heiqi.qz_architect.core.content.SemanticValue parts=outer.value.propertyValues().get("parts");
                    if(parts!=null&&parts.type==club.heiqi.qz_architect.core.content.SemanticValue.Type.LIST&&parts.list().size()<=club.heiqi.qz_architect.core.construction.ConstructionTargets.MAX_MEMBERS){
                        for(club.heiqi.qz_architect.core.content.SemanticValue part:parts.list())minimum=Math.addExact(minimum,body.recordMemoryBytes(club.heiqi.qz_architect.core.content.RecordRefs.read(part.propertyValues().get("content"))));
                    }
                }
                if(minimum>reserved){
                    // 等待整个组所需额度，不能持有半份额度再等待余量造成多作业互锁。
                    budget.release(reserved);reserved=0;reserved=budget.acquire(owner,minimum);if(reserved==0)return null;
                }
            }
            ScanJob.Target position=row.part.equals("body")?club.heiqi.qz_architect.core.construction.ConstructionTargets.resolve(body,row.target,outer):row.target;
            ContentRecord target=row.part.equals("body")?(position.content==null?outer:position.content):null;ScanJob.Capability capability=target!=null&&target.ref.partition.equals(ContentRecord.ENTRY)?registry.find(target.contract):null;
            budget.release(reserved-minimum);return new BuildJob.Work(ordinal,position,target,row.part,row.result,capability instanceof ConstructionCapability?(ConstructionCapability)capability:null,minimum);
        }catch(IOException|RuntimeException e){budget.release(reserved);throw e;}
    }
    @Override public Path finishScan()throws IOException{artifact=ledger.finish();return artifact;}
    @Override public BuildJob.Segment unfinished(RoundProgress.Snapshot progress,int maximum)throws IOException{
        if(maximum<1||maximum>256)throw new IllegalArgumentException("建造剩余段上限无效");
        if(ordered==null)ordered=new ConstructionRows(artifact,facts,()->!cancelled);
        if(remaining==null)remaining=new ScanLedger.Reader(artifact);
        List<BuildJob.Work> selected=new ArrayList<>();boolean exhausted=false;
        try{while(selected.size()<maximum){active();long[] position=deferred==null?ordered.next():deferred;if(position==null){exhausted=true;ordered.rewind();break;}long ordinal=position[0];if(!progress.done(ordinal)){ScanLedger.Row row=remaining.at(position[1]);BuildJob.Work item=work(ordinal,row);if(item==null){deferred=position;return new BuildJob.Segment(selected,rows,boundary,false,cells,counts);}selected.add(item);}deferred=null;}}
        catch(IOException|RuntimeException error){for(BuildJob.Work item:selected)budget.release(item.bytes);throw error;}
        return new BuildJob.Segment(selected,rows,boundary,exhausted,cells,counts);
    }
    @Override public void close(boolean discard)throws IOException{
        IOException failed=null;try{if(ordered!=null)ordered.close();}catch(IOException e){failed=e;}finally{ordered=null;}try{if(remaining!=null)remaining.close();}catch(IOException e){if(failed==null)failed=e;else failed.addSuppressed(e);}finally{remaining=null;deferred=null;}
        try{if(body!=null)body.close();}catch(IOException e){if(failed==null)failed=e;else failed.addSuppressed(e);}finally{body=null;}
        if(ledger!=null&&artifact==null)try{ledger.abort();}catch(IOException e){if(failed==null)failed=e;else failed.addSuppressed(e);}
        if(discard&&artifact!=null)try{try{PreviewCompletionIndex.delete(artifact);}finally{java.nio.file.Files.deleteIfExists(artifact);}artifact=null;}catch(IOException e){if(failed==null)failed=e;else failed.addSuppressed(e);}
        if(failed!=null)throw failed;
    }
}
