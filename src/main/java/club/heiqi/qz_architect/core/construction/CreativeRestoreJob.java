package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.Objects;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;

/** 创造恢复的调度与资源责任；核心不解释平台来源，不持有活跃世界对象。
 * stop 只请求取消；终态必在后台清理结束后发布，已写世界不自动回滚。 */
public final class CreativeRestoreJob implements JobScheduler.Job {
    public enum State { RUNNING, COMPLETE, COMPLETE_WITH_ERRORS, CANCELLED, FAILED }
    public interface Operation {
        void apply() throws IOException;
        /** 0方块、1最终TE、2实体、3光照、4通知、5核验、6类型预检。 */
        default int phase(){return -1;}
    }
    public static final class Next {
        public final List<Operation> operations;
        public final long minimum;
        public final boolean exhausted;
        public Next(List<Operation> operations,long minimum,boolean exhausted) {
            this.operations=operations;this.minimum=minimum;this.exhausted=exhausted;
        }
    }
    public interface Backend {
        long prepare(long available) throws IOException;
        Next next(long available,long limit,long workNanos) throws IOException;
        String detail();
        /** 终态效率数据，只在后台收尾完成后读取。 */
        default String diagnostics(){return "";}
        /** 已发现的动作总量随流式读取增长；错误只保留计数，具体上下文交平台日志。 */
        long total();
        long errors();
        void problem(Throwable error);
        void cancel();
        void close() throws IOException;
    }
    public interface WorldAccess {
        /** 宿主在截止时间内提交已执行的世界动作；返回 false 时下次继续，期间不接收新动作。 */
        boolean flush(long deadline) throws IOException;
        void close() throws IOException;
    }
    private final Backend backend;
    private final WorldAccess world;
    private final ExecutorService worker;
    private final JobScheduler scheduler;
    private final SnapshotBudget budget;
    private final Consumer<CreativeRestoreJob> listener;
    private final ConstructionMeasurement measurement;
    private final LongSupplier readBudget;
    private long pendingSubmitted;
    private volatile long pendingReady;
    private final Thread host=Thread.currentThread();
    private volatile State state=State.RUNNING;
    private volatile boolean stopped;
    private volatile long completed,total;
    private volatile String detail="准备原始恢复资料";
    private volatile Throwable failure;
    private CompletableFuture<Object> pending;
    private final CompletableFuture<Void> closedCompletion=new CompletableFuture<>();
    private Consumer<Object> continuation;
    private List<Operation> operations=Collections.emptyList();
    private int cursor;
    private long held,minimum=512;
    private boolean prepared,exhausted,closing,worldDirty,flushing;
    private volatile boolean detached;
    private long reportedErrors;

    public CreativeRestoreJob(Backend backend,WorldAccess world,ExecutorService worker,JobScheduler scheduler,
        SnapshotBudget budget,Consumer<CreativeRestoreJob> listener,ConstructionMeasurement measurement,LongSupplier readBudget) {
        this.backend=Objects.requireNonNull(backend);this.world=Objects.requireNonNull(world);
        this.worker=Objects.requireNonNull(worker);this.scheduler=Objects.requireNonNull(scheduler);
        this.budget=Objects.requireNonNull(budget);this.listener=Objects.requireNonNull(listener);
        this.measurement=Objects.requireNonNull(measurement);this.readBudget=Objects.requireNonNull(readBudget);
    }
    public State state(){return state;}
    /** 进度单位是已尝试的世界动作，包含更新和核验；total 随来源读取累计。 */
    public long completed(){return completed;}
    public long total(){return total;}
    public String detail(){long errors=backend.errors();return state==State.RUNNING&&errors>0?detail+"；已记录错误："+errors:detail;}
    public Throwable failure(){return failure;}
    /** 宿主仍在等待后台时也观察热开关，不等待读取完成才停止采集。 */
    public void refreshMeasurement(){
        measurement.stamp();
        if(state==State.RUNNING&&!detached&&!closing&&pending!=null){
            String progress=backend.detail();if(!progress.equals(detail)){detail=progress;listener.accept(this);}
        }
    }
    public void stop(){if(state!=State.RUNNING)return;stopped=true;backend.cancel();scheduler.wake(this);}
    private void submit(Callable<Object> task,Consumer<Object> accept,boolean cleanup) {
        continuation=accept;
        final long submitted=measurement.stamp();pendingSubmitted=submitted;pendingReady=0;
        final int kind=cleanup?2:prepared?1:0;
        final long available=held;
        CompletableFuture<Object> result=new CompletableFuture<>();pending=result;
        result.whenComplete((value,error)->scheduler.wake(CreativeRestoreJob.this));
        Runnable step=new Runnable(){
            private long queued=submitted;
            @Override public void run(){
                long start=measurement.stamp();Object value=null;Throwable failure=null;
                try{value=task.call();}catch(Throwable error){failure=error;}
                finally{measurement.background(queued,start,System.nanoTime(),kind);}
                // 空片段只表示后台游标尚未产出动作；在同一额度下续读，无须每片往返宿主 tick。
                // 每次重排仍是有预算的后台步骤，取消检查和单一所有权保持在 backend 内。
                if(failure==null&&kind==1&&value instanceof Next){
                    Next next=(Next)value;
                    if(!next.exhausted&&next.operations.isEmpty()&&next.minimum<=available){
                        queued=measurement.stamp();
                        try{worker.execute(this);return;}catch(RuntimeException rejected){failure=rejected;}
                    }
                }
                pendingReady=System.nanoTime();
                if(failure==null)result.complete(value);else result.completeExceptionally(failure);
            }
        };
        try{worker.execute(step);}catch(RuntimeException rejected){
            if(cleanup){record(rejected);ForkJoinPool.commonPool().execute(step);}
            else{pending=null;continuation=null;throw rejected;}
        }
    }
    @Override public JobStep advance(long deadline) {
        if(Thread.currentThread()!=host)throw new IllegalStateException("创造恢复只能在服务器宿主线程推进");
        long started=measurement.stamp();
        try{return advanceMeasured(deadline);}
        finally{
            try{flushWorld(deadline);}
            finally{measurement.host(started);if(state!=State.RUNNING)measurement.finish(state.name(),backend.diagnostics());}
        }
    }
    private boolean flushWorld(long deadline) {
        if(!worldDirty){flushing=false;return true;}
        if(state!=State.RUNNING||closing||detached){worldDirty=false;flushing=false;return true;}
        flushing=true;
        if(System.nanoTime()>=deadline)return false;
        try{
            if(!world.flush(deadline))return false;
            worldDirty=false;flushing=false;return true;
        }catch(IOException|RuntimeException error){
            // 批量提交失败后保留在途后台任务的收尾责任，不重试同批世界副作用。
            worldDirty=false;flushing=false;
            record(new IOException("批量世界更新提交失败",error));backend.cancel();scheduler.wake(this);return false;
        }
    }
    private JobStep advanceMeasured(long deadline) {
        long beforeCompleted=completed,beforeTotal=total;String beforeDetail=detail;
        JobStep step;
        do{step=advanceOne(deadline);}while(step==JobStep.CONTINUE&&System.nanoTime()<deadline);
        long errors=backend.errors();
        if(state==State.RUNNING&&!detached&&(beforeCompleted!=completed||beforeTotal!=total||!beforeDetail.equals(detail)||reportedErrors!=errors)){reportedErrors=errors;listener.accept(this);}
        return step;
    }
    private JobStep advanceOne(long deadline) {
        if(state!=State.RUNNING||detached)return JobStep.DONE;
        try {
            if(pending!=null){
                if(!pending.isDone())return JobStep.WAIT;
                measurement.accepted(pendingSubmitted,pendingReady);pendingSubmitted=0;
                Object value=pending.get();Consumer<Object> accept=continuation;pending=null;continuation=null;accept.accept(value);
                if(state!=State.RUNNING||detached)return JobStep.DONE;
            }
            if(stopped||failure!=null){
                // 停止仍按截止时间提交已发生的世界副作用，再进入资源收尾，不能整单元阻塞取消 tick。
                if(worldDirty&&!flushWorld(deadline))return JobStep.CONTINUE;
                return beginClose();
            }
            if(flushing&&!flushWorld(deadline))return JobStep.CONTINUE;
            if(exhausted&&cursor==operations.size()){
                if(worldDirty&&!flushWorld(deadline))return JobStep.CONTINUE;
                return beginClose();
            }
            if(System.nanoTime()>=deadline)return JobStep.CONTINUE;
            if(!budget.acquireSession(this))return JobStep.WAIT;
            if(cursor<operations.size()){
                Operation operation=operations.get(cursor++);long started=measurement.stamp();boolean success=false;
                try{worldDirty=true;operation.apply();success=true;}
                catch(IOException|RuntimeException error){backend.problem(error);}
                finally{completed=Math.incrementExact(completed);measurement.operation(started,operation.phase(),success);}
                if(cursor==operations.size()){operations=Collections.emptyList();cursor=0;}
                return JobStep.CONTINUE;
            }
            // 当前批次先完成世界提交，再把后续清单交给后台；未完刷新与逐格动作共用宿主截止时间。
            if(worldDirty&&!flushWorld(deadline))return JobStep.CONTINUE;
            if(System.nanoTime()>=deadline)return JobStep.CONTINUE;
            // 上批结果在后台生成后续清单前仍占额度；复用同一预留，避免释放后带着未记账资料申请下一批。
            final long limit=budget.limit();
            if(held==0)held=budget.acquire(this,prepared?Math.min(minimum,limit):limit);if(held==0)return JobStep.WAIT;
            final long available=held;
            if(!prepared){submit(()->backend.prepare(available),value->{total=(Long)value;prepared=true;release();},false);}
            else {final long workNanos=Math.max(1,readBudget.getAsLong());submit(()->backend.next(available,limit,workNanos),value->{
                Next next=(Next)value;total=backend.total();detail=backend.detail();operations=next.operations;cursor=0;exhausted=next.exhausted;
                minimum=next.minimum; if(operations.isEmpty())release();
            },false);}
            return JobStep.WAIT;
        } catch(InterruptedException error){Thread.currentThread().interrupt();record(error);}
        catch(CancellationException error){pending=null;continuation=null;if(!stopped)record(error);if(closing)return finish();}
        catch(ExecutionException error){pending=null;continuation=null;if(!(stopped&&error.getCause() instanceof java.util.concurrent.CancellationException))record(error.getCause());if(closing)return finish();}
        catch(RuntimeException error){record(error);if(closing)return finish();}
        operations=Collections.emptyList();cursor=0;backend.cancel();return JobStep.CONTINUE;
    }
    private JobStep beginClose() {
        if(closing)return finish();
        closing=true;operations=Collections.emptyList();cursor=0;budget.forget(this);
        try{world.close();}catch(IOException|RuntimeException error){record(error);}
        submit(()->{backend.close();return null;},value->finish(),true);
        return JobStep.WAIT;
    }
    private JobStep finish(){
        release();budget.forget(this);budget.releaseSession(this);
        if(failure==null&&!stopped&&completed!=total)record(new IOException("恢复清单未完整执行"));
        state=failure!=null?State.FAILED:stopped?State.CANCELLED:backend.errors()>0?State.COMPLETE_WITH_ERRORS:State.COMPLETE;
        detail=state==State.COMPLETE?"原始资料恢复完成；再次恢复会新增实体":state==State.COMPLETE_WITH_ERRORS?"恢复遍历结束；已记录错误："+backend.errors()+"，保留已恢复现场":state==State.CANCELLED?"已取消，保留已恢复现场":"恢复失败："+failure.getMessage();
        closedCompletion.complete(null);listener.accept(this);return JobStep.DONE;
    }
    /** 停机专用：宿主立即释放世界，后台排尾关闭，不再依赖调度；不通知已关闭会话。 */
    public CompletableFuture<Void> close(){
        if(Thread.currentThread()!=host)throw new IllegalStateException("创造恢复关闭必须在宿主线程");
        if(detached||state!=State.RUNNING)return closedCompletion;
        long started=measurement.stamp();
        detached=true;stopped=true;backend.cancel();operations=Collections.emptyList();cursor=0;
        try{world.close();}catch(IOException|RuntimeException error){record(error);}
        final CompletableFuture<Object> inFlight=pending;final long inFlightSubmitted=pendingSubmitted;
        pending=null;continuation=null;pendingSubmitted=0;
        final long cleanupQueued=measurement.stamp();
        Runnable cleanup=()->{
            try{
                try{if(inFlight!=null)inFlight.get();}
                catch(InterruptedException error){Thread.currentThread().interrupt();record(error);}
                catch(CancellationException error){if(!stopped)record(error);}
                catch(ExecutionException error){if(!(error.getCause() instanceof CancellationException))record(error.getCause());}
                if(inFlight!=null)measurement.accepted(inFlightSubmitted,pendingReady);
                long cleanupStarted=measurement.stamp();
                try{backend.close();}catch(IOException|RuntimeException error){record(error);}
                finally{measurement.background(cleanupQueued,cleanupStarted,System.nanoTime(),2);}
            }finally{
                release();budget.forget(this);budget.releaseSession(this);
                state=failure==null?State.CANCELLED:State.FAILED;detail="服务器停机，恢复资源已收尾";
                try{measurement.finish(state.name(),backend.diagnostics());}finally{closedCompletion.complete(null);}
            }
        };
        measurement.host(started);
        // 续读会重新排队，关闭不能在同一工作线程阻塞等待排在自己后面的续读。
        Runnable enqueue=()->{try{worker.execute(cleanup);}catch(RuntimeException rejected){record(rejected);ForkJoinPool.commonPool().execute(cleanup);}};
        if(inFlight==null)enqueue.run();else inFlight.whenComplete((value,error)->enqueue.run());
        return closedCompletion;
    }
    private void release(){if(held!=0){budget.release(held);held=0;}}
    private void record(Throwable error){if(failure==null)failure=error;else if(failure!=error)failure.addSuppressed(error);}
}
