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
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;

/** 需求扫描由宿主在 advance 读取现场，后台解释独立值并写入磁盘结果；建造与扣料归 BuildJob 负责。 */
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
        /** 运行态持有解析内容与实际捕获的格位成员，存储行保存坐标与原始 ref。 */
        public final ContentRecord content;public final List<Target> members;public final long semanticBytes;
        public Target(long x,long y,long z,RecordRef ref){this(x,y,z,ref,null,java.util.Collections.emptyList());}
        public Target(long x,long y,long z,RecordRef ref,ContentRecord content,List<Target> members){this(x,y,z,ref,content,members,0);}
        public Target(long x,long y,long z,RecordRef ref,ContentRecord content,List<Target> members,long semanticBytes){
            if(members.size()>64)throw new IllegalArgumentException("安装组成员超限");
            this.x=x;this.y=y;this.z=z;this.ref=Objects.requireNonNull(ref);this.content=content;this.members=java.util.Collections.unmodifiableList(new ArrayList<>(members));this.semanticBytes=semanticBytes;
        }
    }
    public static final class Actual {
        public final Target target;public final String identity;public final SemanticValue state;public final boolean tileEntity;
        /** 同一 Source 内的原始观测凭证，用途限定为并发核对与诊断。 */
        public final int sourceToken;
        public final List<Actual> members;public final boolean solidSupport,replaceable;
        /** state 为 null 表示正式解释缺失，现场变化仍由 sourceToken 标识。 */
        public Actual(Target target,String identity,SemanticValue state,int sourceToken,boolean tileEntity,boolean solidSupport,List<Actual> members){
            this(target,identity,state,sourceToken,tileEntity,solidSupport,members,"minecraft:air".equals(identity)&&!tileEntity);
        }
        public Actual(Target target,String identity,SemanticValue state,int sourceToken,boolean tileEntity,boolean solidSupport,List<Actual> members,boolean replaceable){
            this.replaceable=replaceable&&!tileEntity;
            this.target=target;this.identity=Objects.requireNonNull(identity);this.state=state;this.sourceToken=sourceToken;this.tileEntity=tileEntity;this.solidSupport=solidSupport;this.members=java.util.Collections.unmodifiableList(new ArrayList<>(members));
        }
        public long bytes(){long size=Math.addExact(target.semanticBytes,224L+identity.length()*2L);if(state!=null)size=Math.addExact(size,state.memoryBytes());for(Actual member:members)size=Math.addExact(size,member.bytes());return size;}
    }
    public interface Source extends AutoCloseable { Actual read(Target target) throws IOException;
        /** 单个现场值的保守上界；平台注册表变化后，新用途重新声明。 */
        default long maximumCellBytes(){return 512;}
        @Override void close() throws IOException;
    }
    public static final class Prepared {
        public final List<Target> targets;public final long bytes,minimum;
        public Prepared(List<Target> targets,long bytes,long minimum){this.targets=java.util.Collections.unmodifiableList(new ArrayList<>(targets));this.bytes=bytes;this.minimum=minimum;}
    }
    public interface Backend {
        void open() throws IOException;
        List<Target> next(int maximum) throws IOException;
        default Prepared prepare(List<Target> targets,long available,long cellBytes)throws IOException {
            List<Target> selected=new ArrayList<>();long bytes=0,minimum=cellBytes;for(Target target:targets){long next=Math.addExact(target.semanticBytes,Math.multiplyExact(cellBytes,1L+target.members.size()));minimum=next;if(next>available-bytes)break;selected.add(target);bytes+=next;}
            return new Prepared(selected,bytes,minimum);
        }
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
    private boolean opened,preparing;private List<Target> targets;private int cursor;private long minimumBytes=512,heldPrepared;
    private volatile Prepared preparationResult;private List<Target> preparedTargets=java.util.Collections.emptyList();private int preparedCursor;private final List<Actual> snapshot=new ArrayList<>();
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
        finally{snapshot.clear();preparationResult=null;preparedTargets=java.util.Collections.emptyList();targets=null;if(heldPrepared>0){budget.release(heldPrepared);heldPrepared=0;}budget.forget(this);budget.releaseSession(this);state=failure==null?State.STOPPED:State.FAILED;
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
                targets=pending.get();pending=null;cursor=partialCursor;partialCursor=0;
                if(preparing){preparing=false;Prepared result=preparationResult;preparationResult=null;budget.release(heldPrepared-result.bytes);heldPrepared=result.bytes;preparedTargets=result.targets;preparedCursor=0;minimumBytes=preparedTargets.isEmpty()?result.minimum:512;}
                counts=backend.counts();listener.changed(this);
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
            if(preparedTargets.isEmpty()){
                long reserved=budget.acquire(this,minimumBytes);if(reserved==0)return JobStep.WAIT;
                heldPrepared=reserved;preparing=true;partialCursor=cursor;final List<Target> remaining=targets;
                final List<Target> candidates=new ArrayList<>(targets.subList(cursor,targets.size()));
                submit(()->{preparationResult=backend.prepare(candidates,reserved,source.maximumCellBytes());return remaining;});return JobStep.WAIT;
            }
            while(preparedCursor<preparedTargets.size()&&System.nanoTime()<deadline&&!cancelled.get()){
                Target target=preparedTargets.get(preparedCursor);Actual value=source.read(target);
                long declared=Math.addExact(target.semanticBytes,Math.multiplyExact(1L+target.members.size(),source.maximumCellBytes()));
                if(value.bytes()>declared)throw new IOException("平台现场超过已声明的快照上界");
                snapshot.add(value);cursor++;preparedCursor++;
            }
            if(preparedCursor<preparedTargets.size())return JobStep.CONTINUE;
            preparedTargets=java.util.Collections.emptyList();preparedCursor=0;
            final List<Actual> batch=new ArrayList<>(snapshot);snapshot.clear();final long held=heldPrepared;heldPrepared=0;
            final boolean last=cursor==targets.size();final List<Target> remaining=targets;
            if(!last)partialCursor=cursor;else partialCursor=0;
            try{submit(()->{try{if(!cancelled.get()){backend.append(batch);scanned=Math.addExact(scanned,batch.size());}return last&&!cancelled.get()?backend.next(64):remaining;}
                finally{batch.clear();budget.release(held);}});}
            catch(RuntimeException e){batch.clear();budget.release(held);throw e;}
            return JobStep.WAIT;
        }catch(InterruptedException e){Thread.currentThread().interrupt();fail(e);stop();return JobStep.WAIT;}
        catch(ExecutionException e){pending=null;fail(e.getCause());stop();return JobStep.WAIT;}
        catch(IOException|RuntimeException e){fail(e);stop();return JobStep.WAIT;}
    }
    private int partialCursor;
    private void sourceClosedNotification(){mailbox.accept(()->{try{source.close();}catch(IOException e){failure=e;state=State.FAILED;}listener.changed(this);});}
}
