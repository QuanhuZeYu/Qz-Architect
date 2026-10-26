package club.heiqi.qz_architect.core.capture;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.DirectoryStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.storage.ContentWriteSession;

/** 每作业一个在途批次，共享字节额度与后台执行器。取消不打断 I/O，后台在安全边界关闭并清理。 */
public final class CaptureJob implements JobScheduler.Job {
    public interface Source extends java.io.Closeable {
        SnapshotBatch collect(long deadline, long availableBytes) throws IOException;
        String progress();
        boolean finished();
    }
    public interface Interpreter { void accept(SnapshotBatch batch, ContentAssembler assembler) throws IOException; }
    public interface WriterFactory { ContentWriteSession open() throws IOException; }
    public interface Listener { void changed(CaptureJob job, Throwable failure); }
    public enum State { CAPTURING, WRITING, PUBLISHING, COMPLETE, CANCELLED, FAILED }
    public final CaptureRequest request;
    private final Source source;
    private final Interpreter interpreter;
    private final WriterFactory factory;
    private final BlueprintLibrary library;
    private final Path temporary;
    private final ExecutorService executor;
    private final JobScheduler scheduler;
    private final Listener listener;
    private final SnapshotBudget budget;
    private static final int MAX_SEGMENTS = 256;
    private volatile long collectedSegments;
    private volatile int segmentPeak;
    private long minimumBytes = 512;
    private volatile long snapshotBytes, snapshotPeak;
    private String waitingReason = "无";
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private ContentWriteSession writer;
    private volatile ContentAssembler assembler;
    private Future<BlueprintIdentity> pending;
    private volatile Throwable failure;
    private volatile boolean rejectedCleanup;
    private final AtomicBoolean rejectionCleaned = new AtomicBoolean();
    private boolean finishing;
    private volatile State state = State.CAPTURING;
    private volatile BlueprintIdentity identity;
    private long batches;
    public CaptureJob(CaptureRequest request, Source source, Interpreter interpreter, WriterFactory factory,
        BlueprintLibrary library, Path temporary, ExecutorService executor, JobScheduler scheduler, SnapshotBudget budget, Listener listener) {
        this.request=request; this.source=source; this.interpreter=interpreter; this.factory=factory;
        this.library=library; this.temporary=temporary; this.executor=executor; this.scheduler=scheduler; this.budget=budget; this.listener=listener;
    }
    public State state() { return state; }
    public long batches() { return batches; }
    public BlueprintIdentity identity() { return identity; }
    public String failureMessage() { return failure == null ? "" : failure.toString(); }
    public boolean terminal() { return state == State.COMPLETE || state == State.CANCELLED || state == State.FAILED; }
    public void cancel() { cancelled.set(true); budget.forget(this); scheduler.wake(this); }
    public String status() {
        return state + "，批次=" + batches + "，采集=" + source.progress() + "，等待=" + waitingReason
            + "，采集段=" + collectedSegments + "，每批段峰值=" + segmentPeak + "，快照bytes=" + snapshotBytes + "，快照峰值bytes=" + snapshotPeak
            + "，共享预留bytes=" + budget.used() + "/" + budget.limit() + "，共享预留峰值bytes=" + budget.peak()
            + "，后台页引用bytes=" + (assembler == null ? 0 : assembler.pageReferenceBytes())
            + "，后台会话=" + budget.sessions() + "/" + budget.sessionLimit() + "，会话等待作业=" + budget.sessionWaiting()
            + "，额度等待作业=" + budget.waiting() + "，蓝图=" + identity + "，错误=" + failureMessage();
    }
    public static final class SnapshotSpaceException extends IOException {
        public SnapshotSpaceException(String message) { super(message); }
    }
    private void stage(State next) { if (state != next) { state = next; listener.changed(this, null); } }
    private void submit(Callable<BlueprintIdentity> action) {
        java.util.concurrent.FutureTask<BlueprintIdentity> task = new java.util.concurrent.FutureTask<BlueprintIdentity>(action) {
            @Override protected void done() {
                if (rejectedCleanup) cleanupRejected(this);
                scheduler.wake(CaptureJob.this);
            }
        };
        // Future 完成后再唤醒，避免宿主抢先消费通知后永远等待。
        pending = task;
        try { executor.execute(task); }
        catch (RuntimeException e) { pending = null; throw e; }
    }
    @Override public JobStep advance(long deadline) {
        if (terminal()) return JobStep.DONE;
        if (System.nanoTime() >= deadline) return JobStep.CONTINUE;
        if (pending != null) {
            if (!pending.isDone()) { waitingReason = finishing ? "后台收尾/发布" : "后台排队/处理"; return JobStep.WAIT; }
            try {
                BlueprintIdentity result = pending.get();
                if (result != null) identity = result;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); failure = e; cancelled.set(true);
            } catch (ExecutionException e) { failure = e.getCause(); cancelled.set(true); }
            catch (CancellationException e) { failure = e; cancelled.set(true); }
            pending = null;
            if (finishing) {
                waitingReason = "无";
                stage(identity != null ? State.COMPLETE : failure != null ? State.FAILED : State.CANCELLED);
                listener.changed(this, failure); return JobStep.DONE;
            }
        }
        try {
            if (cancelled.get() || source.finished()) {
                budget.forget(this);
                // 宿主源关闭失败也必须进入一次后台收尾，不能反复回队占满每轮预算。
                try { source.close(); } catch (IOException | RuntimeException error) { recordCleanupFailure(error); cancelled.set(true); }
                finishing = true; waitingReason = "后台收尾/发布";
                submit(() -> finishBackground()); return JobStep.WAIT;
            }
            if (!budget.acquireSession(this)) { waitingReason = "共享后台会话许可"; return JobStep.WAIT; }
            waitingReason = "采集";
            minimumBytes = Math.min(minimumBytes, budget.limit());
            long reserved = budget.acquire(this, minimumBytes);
            if (reserved == 0) { waitingReason = "共享快照额度"; return JobStep.WAIT; }
            SnapshotBatch batch;
            try { batch = source.collect(deadline, reserved); }
            catch (SnapshotSpaceException e) {
                budget.release(reserved);
                if (reserved >= budget.limit()) throw e;
                // 单格不能塞入当前余量，等全部额度可用后再读；不持有半份 NBT，不忙回队。
                minimumBytes = budget.limit(); waitingReason = "单格快照等待共享额度";
                long retry = budget.acquire(this, minimumBytes);
                if (retry != 0) { budget.release(retry); return JobStep.CONTINUE; }
                return JobStep.WAIT;
            } catch (IOException | RuntimeException e) { budget.release(reserved); throw e; }
            if (batch == null) { budget.release(reserved); waitingReason = "时间预算"; return JobStep.CONTINUE; }
            long occupied;
            try{occupied=batch.occupiedBytes();if(occupied<=0||occupied>reserved)throw new IllegalStateException("平台快照超过预留额度");}
            catch(RuntimeException error){try{batch.release();}catch(RuntimeException cleanup){error.addSuppressed(cleanup);}finally{budget.release(reserved);}throw error;}
            java.util.List<SnapshotBatch> segments=new java.util.ArrayList<>();segments.add(batch);
            try{
                // 页是存储单位，不是宿主推进单位；同一时间/字节预算内顺序收集，仍只交一个在途任务。
                while(segments.size()<MAX_SEGMENTS&&!cancelled.get()&&!source.finished()&&occupied<reserved&&System.nanoTime()<deadline){
                    SnapshotBatch next;
                    try{next=source.collect(deadline,reserved-occupied);}catch(SnapshotSpaceException space){break;}
                    if(next==null)break;
                    segments.add(next);long bytes=next.occupiedBytes();
                    if(bytes<=0||bytes>reserved-occupied)throw new IllegalStateException("平台快照超过剩余预留额度");
                    occupied=Math.addExact(occupied,bytes);
                }
                collectedSegments=Math.addExact(collectedSegments,segments.size());segmentPeak=Math.max(segmentPeak,segments.size());
            }catch(IOException|RuntimeException error){try{releaseSegments(segments);}catch(RuntimeException cleanup){error.addSuppressed(cleanup);}finally{budget.release(reserved);}throw error;}
            final long held=occupied;
            snapshotBytes = occupied; snapshotPeak = Math.max(snapshotPeak, occupied);
            budget.release(reserved - occupied); minimumBytes = 512; waitingReason = "后台排队/处理";
            try {
                batches = Math.incrementExact(batches);
                stage(State.WRITING);
                submit(() -> {
                try {
                    if (!cancelled.get()) {
                        if (writer == null) { writer = factory.open(); assembler = new ContentAssembler(writer); }
                        for(SnapshotBatch segment:segments){if(cancelled.get())break;interpreter.accept(segment, assembler);}
                    }
                    return null;
                } finally {
                    try { releaseSegments(segments); } finally { snapshotBytes = 0; budget.release(held); }
                }
                });
            } catch (RuntimeException e) {
                try { releaseSegments(segments); } finally { snapshotBytes = 0; budget.release(held); }
                throw e;
            }
            return JobStep.WAIT;
        } catch (IOException | RuntimeException e) {
            failure = e; cancelled.set(true);
            if (e instanceof java.util.concurrent.RejectedExecutionException) {
                rejectedCleanup = true; cleanupRejected(null); return JobStep.DONE;
            }
            return JobStep.CONTINUE;
        }
    }
    private static void releaseSegments(java.util.List<SnapshotBatch> segments){
        RuntimeException failure=null;for(SnapshotBatch segment:segments)try{segment.release();}catch(RuntimeException error){if(failure==null)failure=error;else failure.addSuppressed(error);}segments.clear();if(failure!=null)throw failure;
    }
    /** executor 已拒绝收尾时不能继续回队重试，也不能与仍在途的 I/O 同时关闭。
     * stop 先登记，再复查 Future；其 done 回调与复查用 CAS 竞争唯一清理者。 */
    private void cleanupRejected(Future<BlueprintIdentity> previous) {
        if (previous != null && !previous.isDone()) return;
        if (!rejectionCleaned.compareAndSet(false, true)) return;
        budget.forget(this); finishing = true; cancelled.set(true);
        try { source.close(); } catch (IOException | RuntimeException e) { recordCleanupFailure(e); }
        try { finishBackground(); } catch (IOException | RuntimeException e) { recordCleanupFailure(e); }
        waitingReason = "无";
        stage(identity != null ? State.COMPLETE : State.FAILED);
        listener.changed(this, failure);
    }
    private void recordCleanupFailure(Throwable e) {
        if (failure == null) failure = e; else if (failure != e) failure.addSuppressed(e);
    }
    private BlueprintIdentity finishBackground() throws IOException {
        BlueprintIdentity published = null;
        try {
            if (!cancelled.get()) {
                if (writer == null) throw new IOException("捕获未产生空间页");
                assembler.finish(); Path body = writer.finish();
                if (!cancelled.get()) {
                    // 发布边界一旦开始，不再以取消删除正式文件；成功优先接续为 COMPLETE。
                    stage(State.PUBLISHING);
                    published = library.publish(body, temporary.resolve("card.png"), request);
                    identity = published; // 正式文件身份先接续，清理错误不能撤销成功。
                }
            }
            return published;
        } finally {
            try { if (writer != null) writer.close(); }
            finally {
                if (assembler != null) assembler.discard();
                writer = null; assembler = null;
                try { deleteTemporary(temporary); } finally { budget.releaseSession(this); }
            }
        }
    }
    public static void deleteTemporary(Path directory) throws IOException {
        if (!Files.exists(directory)) return;
        try (DirectoryStream<Path> children = Files.newDirectoryStream(directory)) {
            for (Path child : children) {
                if (Files.isDirectory(child)) deleteTemporary(child); else Files.delete(child);
            }
        }
        Files.delete(directory);
    }
    /** 服务器退出时不再读取世界，后台在途结束后接续清理，避免宿主阻塞等待。 */
    public void stop() throws IOException {
        cancel();
        try { source.close(); } catch (IOException | RuntimeException e) { recordCleanupFailure(e); }
        if (!finishing && !terminal()) {
            finishing = true;
            final Future<BlueprintIdentity> previous = pending;
            try { submit(() -> {
                if (previous != null) {
                    try { previous.get(); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
                    catch (ExecutionException e) { failure = e.getCause(); }
                }
                return finishBackground();
            }); } catch (java.util.concurrent.RejectedExecutionException e) {
                recordCleanupFailure(e); rejectedCleanup = true; cleanupRejected(previous);
            }
        }
    }
}
