package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.function.LongSupplier;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;

/** 生存建造按既定顺序流式施工，两批资料共享后台所有者和快照额度。
 * 世界复核、预扣、放置与结算在同一宿主机会完成；停止只清理资料，保留实际副作用。 */
public final class BuildJob implements JobScheduler.Job {
    public enum State { RUNNING, STOPPING, CLOSED, FAILED }
    public enum CloseReason { NONE, COMPLETED, PARTIAL, STOPPED, FAILED }
    public static final class Work {
        public final long ordinal,bytes;
        public final ScanJob.Target target;
        public final ContentRecord content;
        public final ConstructionCapability capability;
        public Work(long ordinal,ScanJob.Target target,ContentRecord content,ConstructionCapability capability,long bytes){
            this.ordinal=ordinal;this.target=Objects.requireNonNull(target);this.content=Objects.requireNonNull(content);
            this.capability=capability;this.bytes=bytes;
        }
    }
    public static final class Segment {
        public final List<Work> rows;
        public final long bytes,minimum;
        public final boolean exhausted;
        public Segment(List<Work> rows,long bytes,long minimum,boolean exhausted){
            this.rows=Collections.unmodifiableList(rows);this.bytes=bytes;this.minimum=minimum;this.exhausted=exhausted;
        }
    }
    /** 单一后台拥有来源；资料发布后由宿主持有至批末，后台只准备后续资料。 */
    public interface Backend {
        void open()throws IOException;
        long rows();
        long unsupportedRows();
        Segment next(long available,long workNanos)throws IOException;
        void cancel();
        void close()throws IOException;
    }
    /** 宿主权威容器端口；未知世界结果保留预扣，仅确定未使用的材料由 settle 返还。 */
    public interface Materials {
        boolean available(ConstructionCapability.Action action);
        void debit(ConstructionCapability.Action action);
        void settle(ConstructionCapability.Action action,ConstructionCapability.Outcome outcome);
    }
    public interface Listener {void changed(BuildJob job);}
    private static final class Batch {
        long held,minimum=512;
        Segment segment;
        int cursor;
        RestoreWorkerLane.Ticket<Segment> reading;
    }
    public final InstanceFacts facts;
    public final RoundProgress progress;
    private final ConstructionCapability.Source source;
    private final Backend backend;
    private final Materials materials;
    private final JobScheduler scheduler;
    private final SnapshotBudget budget;
    private final Listener listener;
    private final ConstructionMeasurement measurement;
    private final LongSupplier readBudget;
    private final RestoreWorkerLane lane;
    private final Thread host=Thread.currentThread();
    private final CompletableFuture<Void> closed=new CompletableFuture<>();
    private RestoreWorkerLane.Ticket<Void> opening,cleanup;
    private Batch active,preparing;
    private boolean opened,exhausted,buildOn,sourceClosed,dirty,missingMaterials,conflicting,unsupported;
    private long usedMaterials,returnedMaterials,batches,prefetchBatches,hostWhileBackgroundSteps;
    private volatile State state=State.RUNNING;
    private CloseReason closeReason=CloseReason.NONE;
    private volatile Throwable failure;
    private boolean detached;
    private String reason="";

    public BuildJob(InstanceFacts facts,ConstructionCapability.Source source,Backend backend,Materials materials,
        RoundProgress progress,ExecutorService worker,JobScheduler scheduler,SnapshotBudget budget,Listener listener,
        ConstructionMeasurement measurement,LongSupplier readBudget){
        if(facts.type!=InstanceFacts.Type.SURVIVAL)throw new IllegalArgumentException("材料建造作业需要生存策略");
        this.facts=facts;this.source=Objects.requireNonNull(source);this.backend=Objects.requireNonNull(backend);
        this.materials=Objects.requireNonNull(materials);this.progress=Objects.requireNonNull(progress);
        this.scheduler=Objects.requireNonNull(scheduler);this.budget=Objects.requireNonNull(budget);
        this.listener=Objects.requireNonNull(listener);this.measurement=Objects.requireNonNull(measurement);
        this.readBudget=Objects.requireNonNull(readBudget);
        lane=new RestoreWorkerLane(worker,measurement,()->scheduler.wake(this));
    }
    public State state(){return state;}
    public boolean settled(){return closed.isDone();}
    public Throwable failure(){return failure;}
    public String reason(){return reason;}
    public CloseReason closeReason(){return closeReason;}
    public long usedMaterials(){return usedMaterials;}
    public long returnedMaterials(){return returnedMaterials;}
    public void build(){if(state!=State.RUNNING)throw new IllegalStateException("作业已结束");buildOn=true;dirty=true;scheduler.wake(this);}
    public void stop(){
        if(state!=State.RUNNING)return;
        if(closeReason==CloseReason.NONE)closeReason=CloseReason.STOPPED;
        state=State.STOPPING;buildOn=false;backend.cancel();dirty=true;scheduler.wake(this);
    }
    public void refreshMeasurement(){measurement.stamp();}
    private <T> T receive(RestoreWorkerLane.Ticket<T> ticket)throws InterruptedException,ExecutionException{
        lane.accepted(ticket);return ticket.result.get();
    }
    @Override public JobStep advance(long deadline){
        if(Thread.currentThread()!=host)throw new IllegalStateException("生存建造只能在服务器宿主线程推进");
        long started=measurement.stamp();
        try{
            JobStep step;do{step=advanceOne(deadline);}while(step==JobStep.CONTINUE&&System.nanoTime()<deadline);
            return step;
        }finally{
            // 同一宿主机会保留区块占用，逐格读写继续复核现场；让出前统一归还平台资源。
            if(!sourceClosed)try{source.release();}catch(RuntimeException error){failed(error);}
            if(dirty){dirty=false;listener.changed(this);}
            measurement.host(started);
            if(settled())measurement.finish(state.name(),diagnostics());
        }
    }
    private JobStep advanceOne(long deadline){
        try{
            if(settled()||detached)return JobStep.DONE;
            if(state==State.STOPPING)return closeStep();
            if(!buildOn)return JobStep.WAIT;
            if(!opened){
                if(opening==null){if(!budget.acquireSession(this))return JobStep.WAIT;opening=lane.submit(()->{backend.open();return null;},v->false,0,false,false);}
                if(!opening.result.isDone())return JobStep.WAIT;
                RestoreWorkerLane.Ticket<Void> ticket=opening;opening=null;receive(ticket);opened=true;
                progress.published(backend.rows());if(backend.unsupportedRows()>0)blocked(ScanJob.Status.UNSUPPORTED,"附加资料与实体尚无安装能力");dirty=true;
            }
            if(System.nanoTime()>=deadline)return JobStep.CONTINUE;
            if(preparing!=null&&preparing.reading!=null&&preparing.reading.result.isDone()){
                RestoreWorkerLane.Ticket<Segment> ticket=preparing.reading;preparing.reading=null;
                Segment segment=receive(ticket);
                if(segment.bytes<0||segment.bytes>preparing.held)throw new IOException("生存建造批次额度无效");
                budget.release(preparing.held-segment.bytes);preparing.held=segment.bytes;preparing.minimum=Math.max(1,segment.minimum);
                if(!segment.rows.isEmpty()){preparing.segment=segment;batches++;}
                else if(segment.exhausted){exhausted=true;release(preparing);preparing=null;}
            }
            if(active!=null&&active.cursor==active.segment.rows.size()){
                boolean last=active.segment.exhausted;release(active);active=null;if(last)exhausted=true;
            }
            if(active==null&&preparing!=null&&preparing.segment!=null){active=preparing;preparing=null;}
            // 第一批交给宿主后立即准备下一批；资料不足时只等待真实后台或额度通知。
            if(!exhausted&&(active==null||!active.segment.exhausted))prefetch();
            if(active!=null){
                if(preparing!=null&&preparing.reading!=null)hostWhileBackgroundSteps++;
                if(!advanceConstruction(active.segment.rows.get(active.cursor)))return JobStep.WAIT;
                active.cursor++;return JobStep.CONTINUE;
            }
            if(exhausted){
                RoundProgress.Snapshot completion=progress.snapshot();closeReason=completion.completed==completion.rows?CloseReason.COMPLETED:CloseReason.PARTIAL;
                stop();return JobStep.CONTINUE;
            }
            return JobStep.WAIT;
        }catch(InterruptedException error){Thread.currentThread().interrupt();failed(error);return JobStep.CONTINUE;}
        catch(ExecutionException error){failed(error.getCause());return JobStep.CONTINUE;}
        catch(IOException|RuntimeException error){failed(error);return JobStep.CONTINUE;}
    }
    private void prefetch()throws IOException{
        if(preparing==null)preparing=new Batch();
        if(preparing.reading!=null||preparing.segment!=null)return;
        if(preparing.minimum>budget.limit())throw new IOException("单项生存建造资料超过当前快照额度");
        long maximum=Math.max(preparing.minimum,budget.limit()/2);
        long held=budget.acquire(this,preparing.minimum,maximum);if(held==0)return;
        Batch batch=preparing;batch.held=held;
        batch.reading=lane.submit(()->backend.next(held,Math.max(1,readBudget.getAsLong())),v->false,1,false,false);
        if(active!=null)prefetchBatches++;
    }
    /** 世界副作用与材料结算在同一次宿主机会完成；已满足项直接完成，冲突只保留本轮摘要。 */
    private boolean advanceConstruction(Work item)throws IOException{
        if(item.capability==null){blocked(ScanJob.Status.UNSUPPORTED,"主体契约或来源资料尚无建造解释能力");return true;}
        if(!source.prepare(item.target))return false;
        ScanJob.Actual current=source.read(item.target);
        ConstructionCapability.Plan plan=item.capability.plan(item.content,current,facts.type,false);
        if(plan.result.status==ScanJob.Status.SATISFIED){progress.complete(item.ordinal);dirty=true;return true;}
        if(plan.action==null){blocked(plan.result.status,plan.result.reason);return true;}
        if(!materials.available(plan.action)){blocked(ScanJob.Status.NEEDED,"材料不足，补料后可重新开始");return true;}
        long started=measurement.stamp();boolean complete=false;
        try{
            materials.debit(plan.action);ConstructionCapability.Outcome outcome=source.execute(plan.action);
            if(outcome.disposition==ConstructionCapability.Disposition.UNKNOWN)throw new IOException("世界建造结果不明（"+item.target.x+","+item.target.y+","+item.target.z+"）："+outcome.reason);
            materials.settle(plan.action,outcome);account(plan.action,outcome);
            complete=outcome.completed;if(complete)progress.complete(item.ordinal);else blocked(ScanJob.Status.CONFLICT,outcome.reason);dirty=true;
        }finally{measurement.operation(started,0,complete,plan.action.placements.size());}
        return true;
    }
    private void account(ConstructionCapability.Action action,ConstructionCapability.Outcome outcome){
        long debit=0,used=0;for(ScanJob.Material item:action.materials)debit=Math.addExact(debit,item.count);
        for(ScanJob.Material item:outcome.used){used=Math.addExact(used,item.count);usedMaterials=Math.addExact(usedMaterials,item.count);}
        returnedMaterials=Math.addExact(returnedMaterials,Math.subtractExact(debit,used));
        for(ScanJob.Material item:outcome.returned)returnedMaterials=Math.addExact(returnedMaterials,item.count);
    }
    private void blocked(ScanJob.Status status,String detail){
        missingMaterials|=status==ScanJob.Status.NEEDED;conflicting|=status==ScanJob.Status.CONFLICT;unsupported|=status==ScanJob.Status.UNSUPPORTED;
        String summary=(missingMaterials?"材料不足、":"")+(conflicting?"现场冲突、":"")+(unsupported?"内容未支持、":"");
        String next="本轮未完成："+summary.substring(0,summary.length()-1)+(detail.isEmpty()?"":"（"+detail+"）");
        if(!reason.equals(next)){reason=next;dirty=true;}
    }
    private void failed(Throwable error){
        recordFailure(error);state=State.STOPPING;buildOn=false;backend.cancel();dirty=true;scheduler.wake(this);
    }
    private void release(Batch batch){budget.release(batch.held);batch.held=0;batch.segment=null;}
    /** 收尾排在已接纳的读取之后；未消费的批次仍归后台完成结果，成功或异常都归还其预留。 */
    private JobStep closeStep()throws IOException,InterruptedException,ExecutionException{
        if(opening!=null){if(!opening.result.isDone())return JobStep.WAIT;RestoreWorkerLane.Ticket<Void> ticket=opening;opening=null;try{receive(ticket);}catch(ExecutionException error){if(!(error.getCause() instanceof java.util.concurrent.CancellationException))recordFailure(error.getCause());}catch(java.util.concurrent.CancellationException cancelled){/* 停止后的开读取消。 */}}
        if(preparing!=null&&preparing.reading!=null){
            if(!preparing.reading.result.isDone())return JobStep.WAIT;
            RestoreWorkerLane.Ticket<Segment> ticket=preparing.reading;preparing.reading=null;
            try{receive(ticket);}catch(ExecutionException error){if(!(error.getCause() instanceof java.util.concurrent.CancellationException))throw error;}
            catch(java.util.concurrent.CancellationException cancelled){/* 停止后的预取取消，仍归还整批预留。 */}
        }
        closeSource();
        if(active!=null){release(active);active=null;}if(preparing!=null){release(preparing);preparing=null;}
        if(cleanup==null)cleanup=lane.submit(()->{backend.close();return null;},v->false,2,false,true);
        if(!cleanup.result.isDone())return JobStep.WAIT;
        RestoreWorkerLane.Ticket<Void> ticket=cleanup;cleanup=null;
        try{receive(ticket);}catch(ExecutionException error){recordFailure(error.getCause());}
        finish();dirty=true;return JobStep.DONE;
    }
    public CompletableFuture<Void> shutdown(){
        if(settled()||detached)return closed;
        stop();detached=true;closeSource();
        if(active!=null){release(active);active=null;}
        // 来源仅由后台访问，关闭排在已接纳的开读和预取之后；宿主立即交还世界资源。
        // 预取的额度保留至后台安全排尾，避免资料仍在解码时提前复用共享预算。
        if(cleanup==null)cleanup=lane.submit(()->{
            if(opening!=null)shutdownResult(opening);
            if(preparing!=null&&preparing.reading!=null)shutdownResult(preparing.reading);
            try{backend.close();}finally{if(preparing!=null){release(preparing);preparing=null;}}
            return null;
        },v->false,2,false,true);
        cleanup.result.whenComplete((value,error)->{
            if(error!=null)recordFailure(error);
            finish();measurement.finish(state.name(),diagnostics());
        });return closed;
    }
    private void shutdownResult(RestoreWorkerLane.Ticket<?> ticket){
        try{ticket.result.join();}catch(java.util.concurrent.CompletionException error){if(!(error.getCause() instanceof java.util.concurrent.CancellationException))recordFailure(error.getCause());}
        catch(java.util.concurrent.CancellationException cancelled){/* 读取已按停止请求取消，资料由排尾释放。 */}
    }
    private void closeSource(){
        if(sourceClosed)return;sourceClosed=true;
        try{source.release();}catch(RuntimeException error){recordFailure(error);}
        try{source.close();}catch(IOException|RuntimeException error){recordFailure(error);}
    }
    private void recordFailure(Throwable error){
        if(failure==null)failure=error;else if(failure!=error)failure.addSuppressed(error);closeReason=CloseReason.FAILED;
    }
    private void finish(){
        budget.forget(this);budget.releaseSession(this);state=failure==null?State.CLOSED:State.FAILED;
        if(failure==null)closed.complete(null);else closed.completeExceptionally(failure);
    }
    private String diagnostics(){return "mode=SURVIVAL batches="+batches+" prefetchBatches="+prefetchBatches
        +" hostWhileBackgroundSteps="+hostWhileBackgroundSteps+" usedMaterials="+usedMaterials+" returnedMaterials="+returnedMaterials+" closeReason="+closeReason;}
}
