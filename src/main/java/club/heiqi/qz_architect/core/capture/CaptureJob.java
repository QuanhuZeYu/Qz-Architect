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

/** 单个在途批次作为最小有界交接。取消不打断 I/O，后台在安全边界关闭并清理。 */
public final class CaptureJob implements JobScheduler.Job {
    public interface Source extends java.io.Closeable {
        SnapshotBatch collect(long deadline) throws IOException;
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
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private ContentWriteSession writer;
    private ContentAssembler assembler;
    private Future<BlueprintIdentity> pending;
    private Throwable failure;
    private boolean finishing;
    private volatile State state = State.CAPTURING;
    private volatile BlueprintIdentity identity;
    private long batches;
    public CaptureJob(CaptureRequest request, Source source, Interpreter interpreter, WriterFactory factory,
        BlueprintLibrary library, Path temporary, ExecutorService executor, JobScheduler scheduler, Listener listener) {
        this.request=request; this.source=source; this.interpreter=interpreter; this.factory=factory;
        this.library=library; this.temporary=temporary; this.executor=executor; this.scheduler=scheduler; this.listener=listener;
    }
    public State state() { return state; }
    public long batches() { return batches; }
    public BlueprintIdentity identity() { return identity; }
    public String failureMessage() { return failure == null ? "" : failure.toString(); }
    public boolean terminal() { return state == State.COMPLETE || state == State.CANCELLED || state == State.FAILED; }
    public void cancel() { cancelled.set(true); scheduler.wake(this); }
    private void stage(State next) { if (state != next) { state = next; listener.changed(this, null); } }
    private void submit(Callable<BlueprintIdentity> action) {
        java.util.concurrent.FutureTask<BlueprintIdentity> task = new java.util.concurrent.FutureTask<BlueprintIdentity>(action) {
            @Override protected void done() { scheduler.wake(CaptureJob.this); }
        };
        // Future 完成后再唤醒，避免宿主抢先消费通知后永远等待。
        pending = task; executor.execute(task);
    }
    @Override public JobStep advance(long deadline) {
        if (terminal()) return JobStep.DONE;
        if (System.nanoTime() >= deadline) return JobStep.CONTINUE;
        if (pending != null) {
            if (!pending.isDone()) return JobStep.WAIT;
            try {
                BlueprintIdentity result = pending.get();
                if (result != null) identity = result;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); failure = e; cancelled.set(true);
            } catch (ExecutionException e) { failure = e.getCause(); cancelled.set(true); }
            catch (CancellationException e) { failure = e; cancelled.set(true); }
            pending = null;
            if (finishing) {
                stage(identity != null ? State.COMPLETE : failure != null ? State.FAILED : State.CANCELLED);
                listener.changed(this, failure); return JobStep.DONE;
            }
        }
        try {
            if (cancelled.get() || source.finished()) {
                source.close(); finishing = true;
                submit(() -> finishBackground()); return JobStep.WAIT;
            }
            SnapshotBatch batch = source.collect(deadline);
            if (batch == null) return JobStep.CONTINUE;
            batches = Math.incrementExact(batches);
            stage(State.WRITING);
            submit(() -> {
                try {
                    if (!cancelled.get()) {
                        if (writer == null) { writer = factory.open(); assembler = new ContentAssembler(writer); }
                        interpreter.accept(batch, assembler);
                    }
                    return null;
                } finally { batch.release(); }
            });
            return JobStep.WAIT;
        } catch (IOException | RuntimeException e) {
            failure = e; cancelled.set(true); return JobStep.CONTINUE;
        }
    }
    private BlueprintIdentity finishBackground() throws IOException {
        BlueprintIdentity published = null;
        try {
            if (!cancelled.get()) {
                if (writer == null) throw new IOException("捕获未产生空间页");
                assembler.finish(); Path body = writer.finish();
                if (!cancelled.get()) {
                    // 发布边界一旦开始，不再以取消删除正式文件；成功优先接续为 COMPLETE。
                    state = State.PUBLISHING;
                    published = library.publish(body, temporary.resolve("card.png"), request);
                    identity = published; // 正式文件身份先接续，清理错误不能撤销成功。
                }
            }
            return published;
        } finally {
            try { if (writer != null) writer.close(); }
            finally {
                if (assembler != null) assembler.finish();
                writer = null; assembler = null;
                deleteTemporary(temporary);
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
        cancel(); source.close();
        if (!finishing && !terminal()) {
            finishing = true;
            final Future<BlueprintIdentity> previous = pending;
            submit(() -> {
                if (previous != null) {
                    try { previous.get(); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
                    catch (ExecutionException e) { failure = e.getCause(); }
                }
                return finishBackground();
            });
        }
    }
}
