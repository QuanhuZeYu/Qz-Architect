package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;

/** 创造恢复的调度与资源责任；核心不解释平台来源，不持有活跃世界对象。
 * 两批资料共用一个后台所有者：宿主执行 A 时准备 B，A 提交后优先确认 A。
 * stop 只请求取消；终态必在后台清理结束后发布，已写世界不自动回滚。 */
public final class CreativeRestoreJob implements JobScheduler.Job {
    public enum State { RUNNING, COMPLETE, COMPLETE_WITH_SKIPS, COMPLETE_WITH_ERRORS, CANCELLED, FAILED }
    public interface Operation {
        void apply() throws IOException;
        /** 0方块、1最终TE、2实体、3光照、4通知、5核验、6类型预检。 */
        default int phase(){return -1;}
    }
    /** 仅在本批所有 apply 和世界 flush 完成后，由原后台所有者分片执行。
     * 返回 true 前必须清空本批持有的资料；此后核心才释放本批快照额度。 */
    public interface Completion { boolean complete(long workNanos) throws IOException; }
    public static final class Next {
        public final List<Operation> operations;
        public final long minimum,bytes;
        public final boolean exhausted,blockedOnAck;
        public final Completion completion;
        /** 普通空片保持 preparing 额度；minimum 超过本次 available 的空片不得保留计账 partial，
         * 核心会归还预留、按新 minimum 重申请，避免多个会话各持半额互等扩容。
         * blockedOnAck 表示阶段屏障，不能在后台自行忙等宿主。 */
        public Next(List<Operation> operations,long minimum,boolean exhausted,long bytes,boolean blockedOnAck,Completion completion){
            this.operations=Objects.requireNonNull(operations);this.minimum=minimum;this.exhausted=exhausted;
            this.bytes=bytes;this.blockedOnAck=blockedOnAck;this.completion=completion;
        }
    }
    public interface Backend {
        long prepare(long available) throws IOException;
        /** 与所有 Completion、close 在同一串行后台槽执行；允许同阶段前瞻，跨阶段须等待旧批确认。
         * 非空 Next 的 Completion 拥有本批资料，不能由下次 next 隐式提交上批结果。 */
        Next next(long available,long limit,long workNanos) throws IOException;
        String detail();
        /** 终态效率数据，只在后台收尾完成后读取。 */
        default String diagnostics(){return "";}
        /** 已发现的动作总量随流式读取增长；错误只保留计数，具体上下文交平台日志。 */
        long total();
        long errors();
        /** 缺少语义或目标姿态无法表达的内容；不生成世界动作，不混入错误计数。 */
        default long skipped(){return 0;}
        void problem(Throwable error);
        void cancel();
        void close() throws IOException;
    }
    public interface WorldAccess {
        /** 宿主在截止时间内提交已执行的世界动作；返回 false 时下次继续，期间不接收新动作。 */
        boolean flush(long deadline) throws IOException;
        void close() throws IOException;
    }
    /** 批次的预留覆盖未发布的 partial、就绪动作、宿主执行和后台确认的完整生命周期。 */
    private static final class Batch {
        long held,minimum=512,blockedAt=-1,readAt;
        List<Operation> operations=Collections.emptyList();
        Completion completion;
        int cursor;
        RestoreWorkerLane.Ticket<Next> reading;
        RestoreWorkerLane.Ticket<Boolean> acknowledging;
        void clear(){operations=Collections.emptyList();completion=null;reading=null;acknowledging=null;}
    }
    private final Backend backend;
    private final WorldAccess world;
    private final JobScheduler scheduler;
    private final SnapshotBudget budget;
    private final Consumer<CreativeRestoreJob> listener;
    private final ConstructionMeasurement measurement;
    private final LongSupplier readBudget;
    private final RestoreWorkerLane lane;
    private final Thread host=Thread.currentThread();
    private final CompletableFuture<Void> closedCompletion=new CompletableFuture<>();
    private volatile State state=State.RUNNING;
    private volatile boolean stopped,detached;
    private volatile long completed,total;
    private volatile String detail="准备原始恢复资料";
    private volatile Throwable failure;
    private Batch active,preparing,acknowledging;
    private RestoreWorkerLane.Ticket<Long> opening;
    private RestoreWorkerLane.Ticket<Void> cleanup;
    private long openingHeld,confirmed,reportedErrors,reportedSkipped,prefetchBatches,hostWhileBackgroundSteps;
    private int pipelinePeakSlots;
    private boolean prepared,exhausted,closing,worldDirty,flushing;

    public CreativeRestoreJob(Backend backend,WorldAccess world,ExecutorService worker,JobScheduler scheduler,
        SnapshotBudget budget,Consumer<CreativeRestoreJob> listener,ConstructionMeasurement measurement,LongSupplier readBudget){
        this.backend=Objects.requireNonNull(backend);this.world=Objects.requireNonNull(world);
        this.scheduler=Objects.requireNonNull(scheduler);this.budget=Objects.requireNonNull(budget);
        this.listener=Objects.requireNonNull(listener);this.measurement=Objects.requireNonNull(measurement);
        this.readBudget=Objects.requireNonNull(readBudget);
        lane=new RestoreWorkerLane(Objects.requireNonNull(worker),measurement,()->scheduler.wake(this));
    }
    public State state(){return state;}
    /** 进度单位是已尝试的世界动作，包含更新和核验；total 随来源读取累计。 */
    public long completed(){return completed;}
    public long total(){return total;}
    public String detail(){
        if(state!=State.RUNNING)return detail;
        return detail+(backend.errors()>0?"；已记录错误："+backend.errors():"")+(backend.skipped()>0?"；已跳过："+backend.skipped():"");
    }
    public Throwable failure(){return failure;}
    /** 宿主等待后台时仍观察热开关与流式来源进度。 */
    public void refreshMeasurement(){
        measurement.stamp();
        if(state==State.RUNNING&&!detached&&!closing&&backgroundPending()){
            String progress=backend.detail();long errors=backend.errors(),skipped=backend.skipped();
            if(!progress.equals(detail)||reportedErrors!=errors||reportedSkipped!=skipped){detail=progress;reportedErrors=errors;reportedSkipped=skipped;listener.accept(this);}
        }
    }
    public void stop(){if(state!=State.RUNNING)return;stopped=true;backend.cancel();scheduler.wake(this);}
    private long workNanos(){return Math.max(1,readBudget.getAsLong());}
    @Override public JobStep advance(long deadline){
        if(Thread.currentThread()!=host)throw new IllegalStateException("创造恢复只能在服务器宿主线程推进");
        long started=measurement.stamp();
        try{
            long beforeCompleted=completed,beforeTotal=total;String beforeDetail=detail;
            JobStep step;
            do{step=advanceOne(deadline);}while(step==JobStep.CONTINUE&&System.nanoTime()<deadline);
            long errors=backend.errors(),skipped=backend.skipped();
            if(state==State.RUNNING&&!detached&&(beforeCompleted!=completed||beforeTotal!=total||!beforeDetail.equals(detail)||reportedErrors!=errors||reportedSkipped!=skipped)){
                reportedErrors=errors;reportedSkipped=skipped;listener.accept(this);
            }
            return step;
        }finally{
            try{if((!stopped&&failure==null)||!backgroundPending())flushWorld(deadline);}
            finally{measurement.host(started);if(state!=State.RUNNING)measurement.finish(state.name(),diagnostics());}
        }
    }
    private boolean flushWorld(long deadline){
        if(!worldDirty){flushing=false;return true;}
        if(state!=State.RUNNING||closing||detached){worldDirty=false;flushing=false;return true;}
        flushing=true;if(System.nanoTime()>=deadline)return false;
        try{if(!world.flush(deadline))return false;worldDirty=false;flushing=false;return true;}
        catch(IOException|RuntimeException error){
            worldDirty=false;flushing=false;record(new IOException("批量世界更新提交失败",error));backend.cancel();scheduler.wake(this);return false;
        }
    }
    private <T> T receive(RestoreWorkerLane.Ticket<T> ticket)throws InterruptedException,ExecutionException{
        lane.accepted(ticket);return ticket.result.get();
    }
    private void receiveBackground()throws InterruptedException,ExecutionException{
        if(opening!=null&&opening.result.isDone()){
            RestoreWorkerLane.Ticket<Long> ticket=opening;opening=null;
            total=receive(ticket);prepared=true;budget.release(openingHeld);openingHeld=0;
        }
        if(acknowledging!=null&&acknowledging.acknowledging!=null&&acknowledging.acknowledging.result.isDone()){
            Batch batch=acknowledging;RestoreWorkerLane.Ticket<Boolean> ticket=batch.acknowledging;batch.acknowledging=null;
            receive(ticket);acknowledging=null;release(batch);confirmed++;
        }
        if(preparing!=null&&preparing.reading!=null&&preparing.reading.result.isDone()){
            Batch batch=preparing;RestoreWorkerLane.Ticket<Next> ticket=batch.reading;batch.reading=null;
            Next next=receive(ticket);total=backend.total();detail=backend.detail();batch.minimum=Math.max(1,next.minimum);
            if(!next.operations.isEmpty()){
                if(next.completion==null||next.bytes<0||next.bytes>batch.held)throw new IllegalStateException("创造恢复批次交接额度或确认责任非法");
                batch.operations=next.operations;batch.completion=next.completion;
                if(next.bytes<batch.held){budget.release(batch.held-next.bytes);batch.held=next.bytes;}
            }else if(next.exhausted){exhausted=true;preparing=null;release(batch);}
            else if(next.blockedOnAck)batch.blockedAt=batch.readAt;
            else if(batch.minimum>batch.held){
                // 后端只剩固定单条解码工作区；没有未发布 prepared，可以安全整份重申请。
                budget.release(batch.held);batch.held=0;
            }
        }
    }
    private JobStep advanceOne(long deadline){
        if(state!=State.RUNNING||detached)return JobStep.DONE;
        try{
            if(cleanup!=null){
                if(!cleanup.result.isDone())return JobStep.WAIT;
                RestoreWorkerLane.Ticket<Void> ticket=cleanup;cleanup=null;receive(ticket);return finish();
            }
            receiveBackground();
            if(stopped||failure!=null){
                // 先等单一后台所有权退出，再按宿主截止时间提交已发生的世界副作用。
                if(backgroundPending())return JobStep.WAIT;
                if(worldDirty&&!flushWorld(deadline))return JobStep.CONTINUE;
                return beginClose();
            }
            if(System.nanoTime()>=deadline)return JobStep.CONTINUE;
            if(!budget.acquireSession(this))return JobStep.WAIT;
            if(!prepared){
                if(opening==null){
                    long limit=budget.limit();openingHeld=budget.acquire(this,Math.min(512,limit),Math.max(512,limit/2));
                    if(openingHeld==0)return JobStep.WAIT;
                    final long available=openingHeld;opening=lane.submit(()->backend.prepare(available),value->false,0,false,false);
                }
                return opening.result.isDone()?JobStep.CONTINUE:JobStep.WAIT;
            }
            if(flushing&&!flushWorld(deadline))return JobStep.CONTINUE;
            if(active!=null&&active.cursor==active.operations.size()){
                if(worldDirty&&!flushWorld(deadline))return JobStep.CONTINUE;
                if(acknowledging==null){
                    Batch batch=active;active=null;acknowledging=batch;batch.operations=Collections.emptyList();
                    // Executor 提交建立宿主 applied 标记到 Completion 的 happens-before。
                    batch.acknowledging=lane.submit(()->batch.completion.complete(workNanos()),done->!done,1,true,false);
                }
            }
            if(active==null&&preparing!=null&&!preparing.operations.isEmpty()){
                active=preparing;preparing=null;
            }
            // 两槽中只要有空位就立即补预读；确认中的 A 与执行中的 B 已占满，绝不准备 C。
            fillPreparation();
            if(System.nanoTime()>=deadline)return JobStep.CONTINUE;
            if(active!=null&&active.cursor<active.operations.size()){
                Operation operation=active.operations.get(active.cursor++);long started=measurement.stamp();boolean success=false;
                if(backgroundPending())hostWhileBackgroundSteps++;
                try{worldDirty=true;operation.apply();success=true;}
                catch(IOException|RuntimeException error){backend.problem(error);}
                finally{completed=Math.incrementExact(completed);measurement.operation(started,operation.phase(),success);}
                return JobStep.CONTINUE;
            }
            if(exhausted&&active==null&&preparing==null&&acknowledging==null)return beginClose();
            // 若下一批已在本次宿主循环中就绪，继续接收；WAIT 仅留给真实后台/额度通知。
            if(backgroundReady())return JobStep.CONTINUE;
            return JobStep.WAIT;
        }catch(InterruptedException error){Thread.currentThread().interrupt();record(error);}
        catch(CancellationException error){if(!stopped)record(error);if(closing)return finish();}
        catch(ExecutionException error){if(!(stopped&&error.getCause() instanceof CancellationException))record(error.getCause());if(closing)return finish();}
        catch(RuntimeException error){record(error);if(closing)return finish();}
        backend.cancel();return JobStep.CONTINUE;
    }
    private void fillPreparation(){
        if(exhausted)return;
        int slots=(active==null?0:1)+(acknowledging==null?0:1)+(preparing==null?0:1);
        if(preparing==null&&slots<2){preparing=new Batch();if(active!=null)prefetchBatches++;slots++;pipelinePeakSlots=Math.max(pipelinePeakSlots,slots);}
        if(preparing==null||preparing.reading!=null||!preparing.operations.isEmpty())return;
        Batch batch=preparing;
        if(batch.blockedAt==confirmed)return;
        batch.blockedAt=-1;
        long limit=budget.limit(),minimum=Math.min(batch.minimum,limit);
        long target=Math.max(minimum,Math.max(512,limit/2));
        if(batch.held<minimum){
            long extra=budget.acquire(this,minimum-batch.held,Math.max(minimum-batch.held,target-batch.held));
            if(extra==0)return;batch.held+=extra;
        }
        final long available=batch.held;batch.readAt=confirmed;
        batch.reading=lane.submit(()->backend.next(available,budget.limit(),workNanos()),
            next->!next.exhausted&&!next.blockedOnAck&&next.operations.isEmpty()&&next.minimum<=available,1,false,false);
    }
    private boolean backgroundPending(){
        return opening!=null&&!opening.result.isDone()
            ||preparing!=null&&preparing.reading!=null&&!preparing.reading.result.isDone()
            ||acknowledging!=null&&acknowledging.acknowledging!=null&&!acknowledging.acknowledging.result.isDone()
            ||cleanup!=null&&!cleanup.result.isDone();
    }
    private boolean backgroundReady(){
        return opening!=null&&opening.result.isDone()
            ||preparing!=null&&preparing.reading!=null&&preparing.reading.result.isDone()
            ||acknowledging!=null&&acknowledging.acknowledging!=null&&acknowledging.acknowledging.result.isDone();
    }
    private JobStep beginClose(){
        if(closing)return JobStep.WAIT;
        closing=true;budget.forget(this);
        try{world.close();}catch(IOException|RuntimeException error){record(error);}
        cleanup=lane.submit(()->{backend.close();return null;},value->false,2,false,true);
        return cleanup.result.isDone()?JobStep.CONTINUE:JobStep.WAIT;
    }
    private JobStep finish(){
        releaseAll();budget.forget(this);budget.releaseSession(this);
        if(failure==null&&!stopped&&completed!=total)record(new IOException("恢复清单未完整执行"));
        state=failure!=null?State.FAILED:stopped?State.CANCELLED:backend.errors()>0?State.COMPLETE_WITH_ERRORS:backend.skipped()>0?State.COMPLETE_WITH_SKIPS:State.COMPLETE;
        detail=state==State.COMPLETE?"复原完成":state==State.COMPLETE_WITH_SKIPS?"可处理内容已复原":state==State.COMPLETE_WITH_ERRORS?"恢复遍历结束；已记录错误："+backend.errors()+"，保留已恢复现场":state==State.CANCELLED?"已取消，保留已恢复现场":"恢复失败："+failure.getMessage();
        if(backend.skipped()>0)detail+="；跳过 "+backend.skipped()+" 项，跳过项未直接写入";
        closedCompletion.complete(null);listener.accept(this);return JobStep.DONE;
    }
    /** 停机专用：宿主立即释放世界；等所有票据结束后排尾关闭，不在 worker 中等待自己的续片。 */
    public CompletableFuture<Void> close(){
        if(Thread.currentThread()!=host)throw new IllegalStateException("创造恢复关闭必须在宿主线程");
        if(detached||state!=State.RUNNING)return closedCompletion;
        long started=measurement.stamp();detached=true;stopped=true;backend.cancel();
        try{world.close();}catch(IOException|RuntimeException error){record(error);}
        List<RestoreWorkerLane.Ticket<?>> tickets=new ArrayList<>();
        if(opening!=null)tickets.add(opening);
        if(preparing!=null&&preparing.reading!=null)tickets.add(preparing.reading);
        if(acknowledging!=null&&acknowledging.acknowledging!=null)tickets.add(acknowledging.acknowledging);
        if(cleanup!=null)tickets.add(cleanup);
        CompletableFuture<?>[] futures=new CompletableFuture<?>[tickets.size()];
        for(int i=0;i<tickets.size();i++)futures[i]=tickets.get(i).result;
        boolean alreadyClosing=closing;closing=true;
        CompletableFuture.allOf(futures).whenComplete((ignored,error)->{
            for(RestoreWorkerLane.Ticket<?> ticket:tickets){
                lane.accepted(ticket);
                try{ticket.result.join();}catch(java.util.concurrent.CompletionException failed){if(!(failed.getCause() instanceof CancellationException))record(failed.getCause());}
                catch(CancellationException cancelled){/* stop 的预期结果。 */}
            }
            if(alreadyClosing){finishDetached();return;}
            RestoreWorkerLane.Ticket<Void> tail=lane.submit(()->{backend.close();return null;},value->false,2,false,true);
            tail.result.whenComplete((value,failed)->{lane.accepted(tail);if(failed!=null)record(failed);finishDetached();});
        });
        measurement.host(started);return closedCompletion;
    }
    private void finishDetached(){
        releaseAll();budget.forget(this);budget.releaseSession(this);
        state=failure==null?State.CANCELLED:State.FAILED;detail="服务器停机，恢复资源已收尾";
        try{measurement.finish(state.name(),diagnostics());}finally{closedCompletion.complete(null);}
    }
    private void release(Batch batch){batch.clear();if(batch.held!=0){budget.release(batch.held);batch.held=0;}}
    private void releaseAll(){
        if(active!=null){release(active);active=null;}
        if(preparing!=null){release(preparing);preparing=null;}
        if(acknowledging!=null){release(acknowledging);acknowledging=null;}
        if(openingHeld!=0){budget.release(openingHeld);openingHeld=0;}opening=null;cleanup=null;
    }
    private String diagnostics(){return backend.diagnostics()+" pipelinePeakSlots="+pipelinePeakSlots+" prefetchBatches="+prefetchBatches+" hostWhileBackgroundSteps="+hostWhileBackgroundSteps;}
    private synchronized void record(Throwable error){if(failure==null)failure=error;else if(failure!=error)failure.addSuppressed(error);}
}
