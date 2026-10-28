package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;

/** 一个实例一个调度作业：生存完成扫描后按施工顺序执行一轮，副作用与结算在同一宿主机会安全收尾。 */
public final class BuildJob implements JobScheduler.Job {
    public enum State { RUNNING, STOPPING, CLOSED, FAILED }
    public enum CloseReason { NONE, COMPLETED, PARTIAL, STOPPED, FAILED }
    public static final class Work {
        public final long ordinal;public final long bytes;public final ScanJob.Target target;public final ContentRecord content;public final String part;public final ScanJob.Result result;public final ConstructionCapability capability;
        public Work(long ordinal,ScanJob.Target target,ContentRecord content,String part,ScanJob.Result result,ConstructionCapability capability,long bytes){this.bytes=bytes;this.ordinal=ordinal;this.target=Objects.requireNonNull(target);this.content=content;this.part=Objects.requireNonNull(part);this.result=Objects.requireNonNull(result);this.capability=capability;}
    }
    public static final class Segment {
        public final long cells;public final long[] counts;public final List<Work> rows;public final long publishedRows,boundary;public final boolean exhausted;
        public Segment(List<Work> rows,long publishedRows,long boundary,boolean exhausted,long cells,long[] counts){this.cells=cells;this.counts=counts.clone();if(rows.size()>256||publishedRows<0||boundary<0)throw new IllegalArgumentException("发布段无效");this.rows=Collections.unmodifiableList(new ArrayList<>(rows));this.publishedRows=publishedRows;this.boundary=boundary;this.exhausted=exhausted;}
    }
    public interface Backend {
        long[] counts();long cells();Path path();
        void resources(SnapshotBudget budget,JobScheduler.Job owner);
        void open()throws IOException;
        Segment published()throws IOException;
        void cancel();
        List<ScanJob.Target> nextScan(int maximum)throws IOException;
        default ScanJob.Prepared prepareScan(List<ScanJob.Target> targets,long available,long cellBytes)throws IOException {
            List<ScanJob.Target> selected=new ArrayList<>();long bytes=0,minimum=cellBytes;for(ScanJob.Target target:targets){long next=Math.addExact(target.semanticBytes,Math.multiplyExact(cellBytes,1L+target.members.size()));minimum=next;if(next>available-bytes)break;selected.add(target);bytes+=next;}return new ScanJob.Prepared(selected,bytes,minimum);
        }
        Segment append(List<ScanJob.Actual> actual,long heldBytes)throws IOException;
        Path finishScan()throws IOException;
        Segment unfinished(RoundProgress.Snapshot progress,int maximum)throws IOException;
        void close(boolean discard)throws IOException;
    }
    /** 宿主权威容器端口；预扣前验证所有扣料/确定返还上限，已知未使用由settle退回。 */
    public interface Materials {
        boolean available(ConstructionCapability.Action action);
        void debit(ConstructionCapability.Action action);
        void settle(ConstructionCapability.Action action,ConstructionCapability.Outcome outcome);
    }
    public interface Listener {void changed(BuildJob job);}
    public final InstanceFacts facts;public final RoundProgress progress;
    private final ConstructionCapability.Source source;private final Backend backend;private final Materials materials;private final ExecutorService worker;private final JobScheduler scheduler;private final Consumer<Runnable> mailbox;private final Listener listener;
    private long[] publishedCounts=new long[4];private long publishedCells;private final SnapshotBudget budget;private long heldActual;private boolean blockedSegment;
    private FutureTask<Object> pending;private Consumer<Object> accept;
    private List<ScanJob.Target> preparedTargets=Collections.emptyList();private int preparedCursor;private long snapshotMinimum=512;
    private List<ScanJob.Target> targets=Collections.emptyList();private final List<ScanJob.Actual> actual=new ArrayList<>();private List<Work> work=Collections.emptyList();private int targetCursor,workCursor;
    private static long count(long current,long added){return current>Long.MAX_VALUE-added?Long.MAX_VALUE:current+added;}private long usedMaterials,returnedMaterials;public long usedMaterials(){return usedMaterials;}public long returnedMaterials(){return returnedMaterials;}private boolean dirty;private String reason="";public String reason(){return reason;}
    private CloseReason closeReason=CloseReason.NONE;public CloseReason closeReason(){return closeReason;}
    private boolean missingMaterials,conflicting,unsupported;
    private boolean survival(){return facts.type==InstanceFacts.Type.SURVIVAL;}
    private boolean backendClosing;private boolean suspended;private boolean opened,scanComplete,buildOn,force,inFlight,discard,scanAppend,repeatable,scanExhausted,closing,reviewMore,cycleConflict,resourcesClosed,sourceClosed;private long boundary;private Path artifact;private State state=State.RUNNING;private Throwable failure;
    public BuildJob(InstanceFacts facts,ConstructionCapability.Source source,Backend backend,Materials materials,RoundProgress progress,ExecutorService worker,JobScheduler scheduler,SnapshotBudget budget,Consumer<Runnable> mailbox,Listener listener,boolean restoredComplete,Path artifact){
        this.budget=Objects.requireNonNull(budget);backend.resources(budget,this);this.facts=Objects.requireNonNull(facts);this.source=Objects.requireNonNull(source);this.backend=Objects.requireNonNull(backend);this.materials=Objects.requireNonNull(materials);this.progress=Objects.requireNonNull(progress);this.worker=Objects.requireNonNull(worker);this.scheduler=Objects.requireNonNull(scheduler);this.mailbox=Objects.requireNonNull(mailbox);this.listener=Objects.requireNonNull(listener);this.scanComplete=restoredComplete;this.artifact=artifact;
    }
    public long[] counts(){return publishedCounts.clone();}public long cells(){return publishedCells;}public Path path(){return backend.path();}public State state(){return state;}public boolean scanComplete(){return scanComplete;}public boolean buildOn(){return buildOn;}public boolean locked(){return buildOn||inFlight||state==State.STOPPING||closing&&!resourcesClosed;}public boolean settled(){return !inFlight&&resourcesClosed&&(state==State.CLOSED||state==State.FAILED);}public long boundary(){return boundary;}public Path artifact(){return artifact;}public Throwable failure(){return failure;}
    public void build(boolean enabled,boolean force){if(state!=State.RUNNING)throw new IllegalStateException("作业已结束");this.buildOn=enabled;suspended=false;this.force=facts.type==InstanceFacts.Type.CREATIVE&&force;repeatable=true;reviewMore=false;cycleConflict=false;listener.changed(this);scheduler.wake(this);}
    public void stop(boolean discard){if(state!=State.RUNNING)return;if(closeReason==CloseReason.NONE)closeReason=CloseReason.STOPPED;this.discard=discard;if(discard){scanComplete=false;artifact=null;}backend.cancel();buildOn=false;state=State.STOPPING;listener.changed(this);scheduler.wake(this);}
    private void submit(Callable<Object> task,Consumer<Object> accept){
        this.accept=accept;pending=new FutureTask<Object>(task){@Override protected void done(){scheduler.wake(BuildJob.this);}};try{worker.execute(pending);}catch(RuntimeException e){pending=null;this.accept=null;throw e;}
    }
    private void segment(Segment segment){progress.published(segment.publishedRows);boundary=segment.boundary;publishedCounts=segment.counts.clone();publishedCells=segment.cells;clearWork();work=segment.rows;blockedSegment=work.isEmpty()&&!segment.exhausted;workCursor=0;reviewMore=!segment.exhausted;if(!survival())for(Work item:work)if(item.result.status==ScanJob.Status.SATISFIED)progress.complete(item.ordinal);listener.changed(this);}
    @Override public JobStep advance(long deadline){JobStep step;do{step=advanceOne(deadline);}while(step==JobStep.CONTINUE&&System.nanoTime()<deadline);if(dirty){dirty=false;listener.changed(this);}return step;}
    private JobStep advanceOne(long deadline){
        if(state==State.CLOSED||state==State.FAILED)return JobStep.DONE;
        try{
            if(pending!=null){JobStep step=consumePending();if(step!=JobStep.CONTINUE)return step;}
            if(state==State.STOPPING)return beginClose();
            if(suspended)return JobStep.WAIT;
            if(scanComplete&&!buildOn){stop(false);return JobStep.CONTINUE;}
            if(!opened){if(!budget.acquireSession(this))return JobStep.WAIT;submit(()->{backend.open();return null;},value->opened=true);return JobStep.WAIT;}
            if(System.nanoTime()>=deadline)return JobStep.CONTINUE;
            if(buildOn&&(!survival()||scanComplete)&&workCursor<work.size())return advanceConstruction();
            if(workCursor>=work.size()||!buildOn||survival()&&!scanComplete){clearWork();workCursor=0;}
            if(!scanComplete)return advanceScan();
            return advanceReview();
        }catch(InterruptedException e){Thread.currentThread().interrupt();failed(e);return JobStep.CONTINUE;}
        catch(ExecutionException e){pending=null;accept=null;if(state==State.STOPPING&&!backendClosing&&e.getCause() instanceof java.util.concurrent.CancellationException)return JobStep.CONTINUE;if(backendClosing){recordFailure(e.getCause());backendClosing=false;buildOn=false;closing=true;if(!sourceClosed)try{source.release();source.close();sourceClosed=true;}catch(IOException|RuntimeException closeError){recordFailure(closeError);}finishCleanup();return JobStep.DONE;}failed(e.getCause());return JobStep.CONTINUE;}
        catch(IOException|RuntimeException e){if(state==State.STOPPING&&!backendClosing&&e instanceof java.util.concurrent.CancellationException)return JobStep.CONTINUE;if(backendClosing){recordFailure(e);backendClosing=false;buildOn=false;closing=true;finishCleanup();return JobStep.DONE;}failed(e);return JobStep.CONTINUE;}
    }
    private JobStep consumePending()throws InterruptedException,ExecutionException{
        if(!pending.isDone())return JobStep.WAIT;
        Object value=pending.get();Consumer<Object> continuation=accept;pending=null;accept=null;continuation.accept(value);
        if(blockedSegment&&state==State.RUNNING){blockedSegment=false;return JobStep.WAIT;}
        return state==State.CLOSED||state==State.FAILED?JobStep.DONE:JobStep.CONTINUE;
    }
    private JobStep beginClose(){
        if(closing){state=State.FAILED;listener.changed(this);return JobStep.DONE;}closing=true;
        try{source.release();source.close();sourceClosed=true;}catch(IOException|RuntimeException closeError){recordFailure(closeError);}
        backendClosing=true;submit(()->{backend.close(discard);return null;},value->{backendClosing=false;finishCleanup();});return JobStep.WAIT;
    }
    /** 世界副作用与材料结算仍在同一次宿主机会中完成，失败由外层推进统一收尾。 */
    private JobStep advanceConstruction()throws IOException{
        Work item=work.get(workCursor);if(progress.done(item.ordinal)){workCursor++;return JobStep.CONTINUE;}
        if(!survival()&&item.result.status==ScanJob.Status.SATISFIED){progress.complete(item.ordinal);workCursor++;dirty=true;return JobStep.CONTINUE;}
        if(item.capability==null||!item.part.equals("body")||!survival()&&item.result.status==ScanJob.Status.UNSUPPORTED){blocked(ScanJob.Status.UNSUPPORTED,item.result.reason);workCursor++;return JobStep.CONTINUE;}
        if(!source.prepare(item.target))return JobStep.WAIT;
        try{
            ScanJob.Actual current=source.read(item.target);ConstructionCapability.Plan plan=item.capability.plan(item.content,current,facts.type,force);
            if(plan.result.status==ScanJob.Status.SATISFIED){progress.complete(item.ordinal);dirty=true;}
            else if(plan.action!=null&&materials.available(plan.action)){
                inFlight=true;materials.debit(plan.action);ConstructionCapability.Outcome outcome=source.execute(plan.action);
                if(outcome.disposition==ConstructionCapability.Disposition.UNKNOWN){reason="世界建造结果不明（"+item.target.x+","+item.target.y+","+item.target.z+"）："+outcome.reason;throw new IOException(reason);}
                materials.settle(plan.action,outcome);for(ScanJob.Material used:outcome.used)usedMaterials=count(usedMaterials,used.count);long debitCount=0,usedCount=0;for(ScanJob.Material debit:plan.action.materials)debitCount=Math.addExact(debitCount,debit.count);for(ScanJob.Material used:outcome.used)usedCount=Math.addExact(usedCount,used.count);returnedMaterials=count(returnedMaterials,Math.subtractExact(debitCount,usedCount));for(ScanJob.Material returned:outcome.returned)returnedMaterials=count(returnedMaterials,returned.count);if(outcome.completed)progress.complete(item.ordinal);else blocked(ScanJob.Status.CONFLICT,outcome.reason);dirty=true;
            }else{if(plan.result.status==ScanJob.Status.CONFLICT)cycleConflict=true;blocked(plan.action!=null?ScanJob.Status.NEEDED:plan.result.status,plan.action!=null?"材料不足，补料后可重新开始":plan.result.reason);}
            workCursor++;
        }finally{inFlight=false;source.release();}
        return JobStep.CONTINUE;
    }
    private JobStep advanceScan()throws IOException{
        if(reviewMore){submit(()->backend.published(),value->segment((Segment)value));return JobStep.WAIT;}
        if(scanExhausted){submit(()->backend.finishScan(),value->{if(!discard){artifact=(Path)value;scanComplete=true;repeatable=true;listener.changed(this);}});return JobStep.WAIT;}
        if(scanAppend){List<ScanJob.Actual> snapshot=new ArrayList<>(actual);actual.clear();scanAppend=false;long held=heldActual;heldActual=0;try{submit(()->backend.append(snapshot,held),value->segment((Segment)value));}catch(RuntimeException error){snapshot.clear();budget.release(held);throw error;}return JobStep.WAIT;}
        if(targetCursor>=targets.size()){
            submit(()->backend.nextScan(64),value->{@SuppressWarnings("unchecked") List<ScanJob.Target> next=(List<ScanJob.Target>)value;targets=next;targetCursor=0;scanExhausted=next.isEmpty();if(scanExhausted)reviewMore=true;});
            // nextScan空表示EOF；下一所属轮次提交正式完成产物，期间不改读查询头。
            return JobStep.WAIT;
        }
        if(preparedTargets.isEmpty()){
            long reserved=budget.acquire(this,snapshotMinimum);if(reserved==0)return JobStep.WAIT;
            heldActual=reserved;List<ScanJob.Target> candidates=new ArrayList<>(targets.subList(targetCursor,targets.size()));
            submit(()->backend.prepareScan(candidates,reserved,source.maximumCellBytes()),value->{
                ScanJob.Prepared prepared=(ScanJob.Prepared)value;budget.release(heldActual-prepared.bytes);heldActual=prepared.bytes;
                preparedTargets=prepared.targets;preparedCursor=0;snapshotMinimum=preparedTargets.isEmpty()?prepared.minimum:512;
            });return JobStep.WAIT;
        }
        ScanJob.Target target=preparedTargets.get(preparedCursor);
        try{
            if(!source.prepare(target))return JobStep.WAIT;ScanJob.Actual value=source.read(target);
            long declared=Math.addExact(target.semanticBytes,Math.multiplyExact(1L+target.members.size(),source.maximumCellBytes()));
            if(value.bytes()>declared)throw new IOException("平台现场超过已声明的快照上界");
            actual.add(value);targetCursor++;preparedCursor++;
            if(preparedCursor==preparedTargets.size()){preparedTargets=Collections.emptyList();preparedCursor=0;scanAppend=true;}
        }finally{source.release();}return JobStep.CONTINUE;
    }
    private void blocked(ScanJob.Status status,String detail){
        String next=detail;
        if(survival()){
            missingMaterials|=status==ScanJob.Status.NEEDED;conflicting|=status==ScanJob.Status.CONFLICT;unsupported|=status==ScanJob.Status.UNSUPPORTED;
            List<String> summaries=new ArrayList<>();if(missingMaterials)summaries.add("材料不足");if(conflicting)summaries.add("现场冲突");if(unsupported)summaries.add("内容未支持");
            next="本轮未完成："+String.join("、",summaries)+(detail.isEmpty()?"":"（"+detail+"）");
        }
        if(!reason.equals(next)){reason=next;dirty=true;}
    }
    private JobStep advanceReview(){
        RoundProgress.Snapshot completion=progress.snapshot();if(buildOn&&completion.completed==completion.rows){closeReason=CloseReason.COMPLETED;stop(false);return JobStep.CONTINUE;}
        if(survival()){
            // 只顺序遍历一次；扫描满足事实也须在本轮执行时复核，冲突不触发后台热复查。
            if(buildOn&&(reviewMore||repeatable)){repeatable=false;submit(()->backend.unfinished(completion,256),value->segment((Segment)value));return JobStep.WAIT;}
            closeReason=CloseReason.PARTIAL;stop(false);return JobStep.CONTINUE;
        }
        if(buildOn&&(reviewMore||repeatable||cycleConflict)){if(!reviewMore){cycleConflict=false;repeatable=false;}submit(()->backend.unfinished(completion,256),value->segment((Segment)value));return JobStep.WAIT;}
        // 缺料/不支持没有正常复查工作，释放文件缓存会话；建造意图和容器锁保留至显式关闭。
        backendClosing=true;submit(()->{backend.close(false);return null;},value->{backendClosing=false;budget.releaseSession(this);opened=false;suspended=true;});return JobStep.WAIT;
    }
    /** 正常停机后宿主tick停止：不再提交动作，宿主立即释放世界资源，后台尾排在既有步骤之后。 */
    public java.util.concurrent.CompletableFuture<Void> shutdown(){
        if(settled())return java.util.concurrent.CompletableFuture.completedFuture(null);
        java.util.concurrent.CompletableFuture<Void> tail=new java.util.concurrent.CompletableFuture<>();boolean keep=buildOn;boolean closingPending=backendClosing;
        // 先通知排序和读取循环停止，再等待同一后台步骤的安全收尾。
        backend.cancel();
        // 仅正式停机允许宿主等当前独立后台结果；接续发布/完成在宿主，不能由后台读权威实例与容器。
        if(pending!=null){try{Object value=pending.get();Consumer<Object> continuation=accept;pending=null;accept=null;continuation.accept(value);}catch(InterruptedException e){Thread.currentThread().interrupt();recordFailure(e);}catch(ExecutionException e){if(!(e.getCause() instanceof java.util.concurrent.CancellationException))recordFailure(e.getCause());}catch(RuntimeException e){if(!(e instanceof java.util.concurrent.CancellationException))recordFailure(e);}}
        if(closeReason==CloseReason.NONE)closeReason=CloseReason.STOPPED;state=State.STOPPING;backend.cancel();buildOn=keep&&scanComplete&&failure==null;
        try{source.release();source.close();sourceClosed=true;}catch(IOException|RuntimeException e){recordFailure(e);}
        clearWork();actual.clear();preparedTargets=Collections.emptyList();targets=Collections.emptyList();if(heldActual>0){budget.release(heldActual);heldActual=0;}budget.forget(this);
        try{worker.execute(()->{try{if(!closingPending)backend.close(!scanComplete);if(failure!=null)throw new IOException("建造停机存在未成功收尾",failure);if(!sourceClosed)throw new IOException("世界资源收尾未成功");tail.complete(null);}catch(IOException|RuntimeException e){recordFailure(e);tail.completeExceptionally(e);}finally{budget.releaseSession(this);resourcesClosed=sourceClosed;state=failure==null?State.CLOSED:State.FAILED;}});}catch(RuntimeException e){recordFailure(e);tail.completeExceptionally(e);}return tail;
    }
    /** 后台资源关闭已尝试即结束调度责任；保留原异常，世界源失败不伪称已释放。 */
    private void finishCleanup(){clearWork();actual.clear();preparedTargets=Collections.emptyList();targets=Collections.emptyList();if(heldActual>0){budget.release(heldActual);heldActual=0;}budget.forget(this);budget.releaseSession(this);resourcesClosed=sourceClosed;state=failure==null?State.CLOSED:State.FAILED;listener.changed(this);}
    private void clearWork(){for(Work item:work)budget.release(item.bytes);work=Collections.emptyList();}
    private void recordFailure(Throwable error){closeReason=CloseReason.FAILED;if(failure==null)failure=error;else if(failure!=error)failure.addSuppressed(error);}
    private void failed(Throwable error){recordFailure(error);buildOn=false;inFlight=false;discard=!scanComplete;state=State.STOPPING;listener.changed(this);scheduler.wake(this);}
}
