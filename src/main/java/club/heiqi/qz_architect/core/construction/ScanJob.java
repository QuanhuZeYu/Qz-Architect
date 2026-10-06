package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;

/** 仅需求扫描：现场只在advance读取，后台只解释独立值并追加磁盘结果，不建造、不扣料。 */
public final class ScanJob implements JobScheduler.Job {
    public enum State { RUNNING, COMPLETE, STOPPED, FAILED }
    public enum Status { SATISFIED, NEEDED, CONFLICT, UNSUPPORTED }
    public static final class Material {
        public final String identity; public final int damage; public final long count;
        public Material(String identity,int damage,long count) { this.identity=Objects.requireNonNull(identity);this.damage=damage;this.count=count;if(count<=0)throw new IllegalArgumentException("非法材料数量"); }
    }
    public static final class Result {
        public final Status status; public final Material material; public final String reason;
        public Result(Status status,Material material,String reason) {this.status=status;this.material=material;this.reason=reason;}
        public static Result of(Status status,String reason) {return new Result(status,null,reason);}
    }
    public interface Capability { Result compare(ContentRecord target,Actual actual,InstanceFacts.Type type); }
    public static final class Target {
        public final long x,y,z; public final RecordRef ref;
        public Target(long x,long y,long z,RecordRef ref){this.x=x;this.y=y;this.z=z;this.ref=ref;}
    }
    public static final class Actual {
        public final Target target;public final String identity;public final int metadata;public final boolean tileEntity;
        public Actual(Target target,String identity,int metadata,boolean tileEntity){this.target=target;this.identity=Objects.requireNonNull(identity);this.metadata=metadata;this.tileEntity=tileEntity;}
        public long bytes(){return 192L+identity.length()*2L;}
    }
    public interface Source extends AutoCloseable { Actual read(Target target) throws IOException; @Override void close() throws IOException; }
    public interface Backend {
        void open() throws IOException;
        List<Target> next(int maximum) throws IOException;
        void append(List<Actual> actual) throws IOException;
        Path finish() throws IOException;
        void abort() throws IOException;
        long[] counts();
    }
    public interface Listener { void changed(ScanJob job); }
    public final InstanceFacts facts;
    private final Source source;private final Backend backend;private final ExecutorService worker;private final JobScheduler scheduler;
    private final SnapshotBudget budget;private final Consumer<Runnable> mailbox;private final Listener listener;
    private final AtomicBoolean cancelled=new AtomicBoolean(),cleaned=new AtomicBoolean();
    private volatile FutureTask<List<Target>> pending;private volatile State state=State.RUNNING;private volatile Throwable failure;
    private volatile Path artifact;private volatile long scanned;private volatile long[] counts=new long[4];
    private boolean opened;private List<Target> targets;private int cursor;private long minimumBytes=512;
    public ScanJob(InstanceFacts facts,Source source,Backend backend,ExecutorService worker,JobScheduler scheduler,
        SnapshotBudget budget,Consumer<Runnable> mailbox,Listener listener){
        if(facts.phase!=InstanceFacts.Phase.FIXED)throw new IllegalArgumentException("扫描必须固定实例变换");
        this.facts=facts;this.source=source;this.backend=backend;this.worker=worker;this.scheduler=scheduler;this.budget=budget;this.mailbox=mailbox;this.listener=listener;
    }
    public State state(){return state;} public long scanned(){return scanned;} public long[] counts(){return counts.clone();}
    public Path artifact(){return artifact;} public Throwable failure(){return failure;}
    public void stop(){
        synchronized(cancelled){if(state!=State.RUNNING)return;cancelled.set(true);}budget.forget(this);
        try{source.close();}catch(IOException|RuntimeException e){fail(e);}
        FutureTask<List<Target>> task=pending;
        if(task==null||task.isDone())scheduleCleanup();
        scheduler.wake(this);
    }
    private void fail(Throwable e){if(failure==null)failure=e;else if(failure!=e)failure.addSuppressed(e);cancelled.set(true);}
    private void cleanup(){
        if(!cleaned.compareAndSet(false,true))return;
        try{backend.abort();}catch(IOException|RuntimeException e){fail(e);}
        finally{budget.forget(this);budget.releaseSession(this);targets=null;state=failure==null?State.STOPPED:State.FAILED;
            mailbox.accept(()->listener.changed(this));scheduler.wake(this);}
    }
    private void scheduleCleanup(){
        if(cleaned.get())return;
        try{worker.execute(this::cleanup);}catch(RejectedExecutionException e){fail(e);cleanup();}
    }
    private void submit(Callable<List<Target>> action){
        FutureTask<List<Target>> task=new FutureTask<List<Target>>(action){
            @Override protected void done(){if(cancelled.get())cleanup();scheduler.wake(ScanJob.this);}
        };
        pending=task;
        try{worker.execute(task);}catch(RejectedExecutionException e){pending=null;throw e;}
    }
    @Override public JobStep advance(long deadline){
        if(state!=State.RUNNING)return JobStep.DONE;
        if(cancelled.get()){FutureTask<List<Target>> task=pending;if(task==null||task.isDone())scheduleCleanup();return JobStep.WAIT;}
        if(System.nanoTime()>=deadline)return JobStep.CONTINUE;
        try{
            if(pending!=null){
                if(!pending.isDone())return JobStep.WAIT;
                targets=pending.get();pending=null;cursor=partialCursor;partialCursor=0;counts=backend.counts();listener.changed(this);
                if(state!=State.RUNNING)return JobStep.DONE;
                if(cancelled.get())return JobStep.CONTINUE;
            }
            if(!opened){
                if(!budget.acquireSession(this))return JobStep.WAIT;
                submit(()->{backend.open();return backend.next(64);});opened=true;return JobStep.WAIT;
            }
            if(targets==null||targets.isEmpty()){
                submit(()->{
                    if(cancelled.get())return null;
                    Path result=backend.finish();
                    synchronized(cancelled){if(cancelled.get())return null;artifact=result;state=State.COMPLETE;}
                    targets=null;counts=backend.counts();budget.releaseSession(this);sourceClosedNotification();return null;
                });return JobStep.WAIT;
            }
            long reserved=budget.acquire(this,Math.min(minimumBytes,budget.limit()));if(reserved==0)return JobStep.WAIT;
            List<Actual> snapshot=new ArrayList<>();long occupied=0;
            try{
                while(cursor<targets.size()&&System.nanoTime()<deadline&&!cancelled.get()){
                    // 原注册身份为不可变String；不足时不推进格位，也不跨轮保留未预留的值。
                    if(reserved-occupied<192)break;
                    Actual value=source.read(targets.get(cursor));long bytes=value.bytes();
                    if(bytes>budget.limit())throw new IOException("单格现场身份超过共享快照额度");
                    if(bytes>reserved-occupied){minimumBytes=bytes;break;}
                    snapshot.add(value);occupied=Math.addExact(occupied,bytes);cursor++;minimumBytes=512;
                }
            }catch(IOException|RuntimeException e){budget.release(reserved);throw e;}
            budget.release(reserved-occupied);
            if(snapshot.isEmpty()){budget.release(occupied);return JobStep.CONTINUE;}
            final long held=occupied;final boolean last=cursor==targets.size();final List<Target> remaining=targets;
            try{submit(()->{try{if(!cancelled.get()){backend.append(snapshot);scanned=Math.addExact(scanned,snapshot.size());}return last&&!cancelled.get()?backend.next(64):remaining;}
                finally{snapshot.clear();budget.release(held);}});}
            catch(RuntimeException e){snapshot.clear();budget.release(held);throw e;}
            // 下一后台结果只有整段完成才重置cursor。
            if(!last){final int resume=cursor;partialCursor=resume;}else partialCursor=0;
            return JobStep.WAIT;
        }catch(InterruptedException e){Thread.currentThread().interrupt();fail(e);stop();return JobStep.WAIT;}
        catch(ExecutionException e){pending=null;fail(e.getCause());stop();return JobStep.WAIT;}
        catch(IOException|RuntimeException e){fail(e);stop();return JobStep.WAIT;}
    }
    private int partialCursor;
    private void sourceClosedNotification(){mailbox.accept(()->{try{source.close();}catch(IOException e){failure=e;state=State.FAILED;}listener.changed(this);});}
}
