package club.heiqi.qz_architect.network;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.transfer.ShardRetryPolicy;
import club.heiqi.qz_architect.client.capture.CaptureReception;
import club.heiqi.qz_architect.client.capture.ShardReceptionDriver;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;

/**
 * 捕获下载唯一的重活所有者：元数据、恢复扫描、片读写、整体复制/摘要、删除及 driver 状态只在单 worker。
 * tick 上的网络/退避回执只投事件，UI 回调只经绑定连接代的 clientExecutor。
 * 跨连接仍共用同一 worker，先清理旧会话再处理新会话，避免重连时同一路径被两个线程操作。
 * 事件、字节与会话控制槽均有界；断线释放会话，worker 空闲后自动释放线程。
 */
final class CaptureDownloadSession implements BlueprintCaptureNetwork.CaptureCall {

    private static final Worker WORKER = new Worker();
    private enum Phase { WAITING_METADATA, DOWNLOADING, DELIVERING, SUCCEEDED, FAILED, CANCELLED }

    private final long generation;
    private final long requestId;
    private final File directory;
    private final ArchitectTransport.Call metadataCall;
    private final Executor main;
    private final BlueprintCaptureNetwork.Progress progress;
    private final BlueprintCaptureNetwork.Completion completion;
    private final AtomicBoolean progressQueued = new AtomicBoolean();
    private volatile Phase phase = Phase.WAITING_METADATA;
    private volatile boolean stopRequested;
    // main 回调进入/返回与控制槽的仲裁只在 WORKER monitor 内；文件操作仍只在 worker。
    private boolean deliveryRunning, deliveryAcknowledged;
    private volatile String blueprintId;
    private volatile int received, total;
    // 以下可变对象只由 worker 读写，控制入口仅发布 stopRequested / Control。
    private CaptureReception reception;
    private CaptureDownloadBudget budget;
    private ShardReceptionDriver driver;
    private ArchitectTransport.Call shardCall;

    private CaptureDownloadSession(long generation, long requestId, File directory,
        ArchitectTransport.Call metadataCall, BlueprintCaptureNetwork.Progress progress,
        BlueprintCaptureNetwork.Completion completion) {
        this.generation = generation;
        this.requestId = requestId;
        this.directory = directory;
        this.metadataCall = metadataCall;
        this.main = metadataCall.clientExecutor();
        this.progress = progress;
        this.completion = completion;
    }

    static BlueprintCaptureNetwork.CaptureCall start(long requestId, File directory, ArchitectTransport.Call call,
        BlueprintCaptureNetwork.Progress progress, BlueprintCaptureNetwork.Completion completion) {
        final CaptureDownloadSession session = new CaptureDownloadSession(
            WORKER.generation(), requestId, directory, call, progress, completion);
        if (!WORKER.register(session)) {
            call.cancel();
            session.publish(Status.NETWORK_FAILED, ResultDetail.none(), null,
                new RejectedExecutionException("Architect download session capacity exceeded"));
            return () -> false;
        }
        call.future().whenComplete((response, failure) -> {
            if (session.stopRequested) return;
            // 配置读取只取已发布快照；文件/解码与 driver 创建都在后续 worker 事件。
            ShardRetryPolicy policy = QzArchitectClientConfig.shardRetryPolicy();
            int bytes = response == null ? 0 : response.body().length;
            WORKER.post(session, bytes, () -> session.metadata(response, failure, policy));
        });
        return session;
    }

    static void connected(long generation) { WORKER.connection(generation, true); }
    static void disconnected(long generation) { WORKER.connection(generation, false); }
    static String probeSnapshot() { return WORKER.snapshot(); }

    @Override
    public boolean cancel() {
        boolean discard = metadataCall.isCurrentConnection() && WORKER.current(generation);
        return WORKER.stop(this, new Control(discard, null));
    }

    private boolean terminal() {
        return phase == Phase.SUCCEEDED || phase == Phase.FAILED || phase == Phase.CANCELLED;
    }

    private boolean live() {
        return !stopRequested && !terminal() && WORKER.current(generation) && metadataCall.isCurrentConnection();
    }

    private void metadata(ArchitectTransport.Response response, Throwable failure, ShardRetryPolicy policy) {
        if (!live()) return;
        if (failure != null) {
            finish(Status.NETWORK_FAILED, ResultDetail.none(), null, failure);
            return;
        }
        try {
            if (!response.isOk()) {
                BlueprintCaptureProtocol.FailureReply refusal = BlueprintCaptureProtocol.decodeFailure(response.text());
                finish(refusal.getStatus(), refusal.getDetail(), null, null);
                return;
            }
            BlueprintCaptureProtocol.CaptureMetadata metadata = BlueprintCaptureProtocol.decodeMetadata(response.body());
            if (metadata.getRequestId() != requestId) throw new IOException("Capture metadata request id mismatch");
            blueprintId = CaptureReception.normalizeBlueprintId(metadata.getBlueprintId());
            int count = CaptureDownloadBudget.requireMetadata(metadata);
            reception = CaptureReception.open(directory, blueprintId, count, metadata.getHeaderBytes());
            budget = CaptureDownloadBudget.open(metadata, reception);
            if (!live()) return;
            phase = Phase.DOWNLOADING;
            ShardReceptionDriver started = ShardReceptionDriver.start(reception, metadata.getHeaderBytes(), metadata.getDigest(),
                policy, (index, reply) -> requestShard(index, reply, policy),
                (delayMillis, task) -> metadataCall.scheduleClient(delayMillis,
                    () -> WORKER.post(this, 0, task)),
                new ShardReceptionDriver.Outcome() {
                    @Override public void assembled(byte[] bytes) { finish(Status.SUCCESS, ResultDetail.none(), bytes, null); }
                    @Override public void failed(Throwable problem) { finish(Status.NETWORK_FAILED, ResultDetail.none(), null, problem); }
                }, progress == null ? null : this::progress);
            if (!terminal()) driver = started;
        } catch (IOException | RuntimeException problem) {
            finish(Status.NETWORK_FAILED, ResultDetail.none(), null, problem);
        }
    }

    private void requestShard(final int index, final ShardReceptionDriver.Reply reply, ShardRetryPolicy policy) {
        if (!live()) return;
        shardCall = BlueprintLibraryNetwork.requestShardCall(blueprintId, index, new ShardReceptionDriver.Reply() {
            @Override public void frame(byte[] bytes) {
                WORKER.post(CaptureDownloadSession.this, bytes.length, () -> {
                    shardCall = null;
                    budget.guard(index, reply).frame(bytes);
                });
            }
            @Override public void failure(Throwable failure) {
                WORKER.post(CaptureDownloadSession.this, 0, () -> {
                    shardCall = null;
                    reply.failure(failure);
                });
            }
        }, policy.timeoutMillis(), metadataCall);
    }

    private void progress(int received, int total) {
        this.received = received;
        this.total = total;
        if (!progressQueued.compareAndSet(false, true)) return;
        main.execute(() -> {
            progressQueued.set(false);
            if (live() && progress != null) progress.progress(blueprintId, this.received, this.total);
        });
    }

    private void finish(Status status, ResultDetail detail, byte[] bytes, Throwable failure) {
        if (status == Status.SUCCESS) {
            if (!WORKER.delivering(this)) return;
            // 摘要通过仅进入交付中；保留 reception、session 槽与控制槽，等待 main 的可靠确认。
            try {
                main.execute(() -> {
                    if (!WORKER.beginDelivery(this)) return;
                    boolean accepted = false;
                    try {
                        completion.complete(requestId, status, detail, bytes, failure);
                        accepted = true;
                    } finally {
                        WORKER.deliveryReturned(this, accepted);
                    }
                });
            } catch (RuntimeException rejected) {
                WORKER.stop(this, new Control(false, rejected));
            }
            return;
        }
        if (!WORKER.finish(this, Phase.FAILED)) return;
        release();
        publish(status, detail, bytes, failure);
    }

    private void publish(Status status, ResultDetail detail, byte[] bytes, Throwable failure) {
        try {
            main.execute(() -> {
                if (WORKER.current(generation) && metadataCall.isCurrentConnection()) {
                    completion.complete(requestId, status, detail, bytes, failure);
                }
            });
        } catch (RuntimeException rejected) {
            // 终态队列也耗尽时显式终结所属连接，不能静默留一个永久等待的 UI 作业。
            QzArchitect.LOG.error("Architect 下载终态无法进入客户端主线程", rejected);
            metadataCall.closeConnection("Architect download completion queue is full");
        }
    }

    private void control(Control control) {
        try {
            if (control.acknowledged) {
                if (reception != null) reception.discard();
                return;
            }
            metadataCall.cancel();
            if (shardCall != null) shardCall.cancel();
            if (driver != null) driver.cancel();
            if (control.discard && reception != null) reception.discard();
        } finally {
            WORKER.finishStopped(this, control.acknowledged ? Phase.SUCCEEDED
                : control.failure == null ? Phase.CANCELLED : Phase.FAILED);
            release();
            if (control.failure != null) publish(Status.NETWORK_FAILED, ResultDetail.none(), null, control.failure);
        }
    }

    private void release() { driver = null; budget = null; reception = null; shardCall = null; }

    private static final class Control {
        final boolean discard, acknowledged;
        final Throwable failure;
        Control(boolean discard, Throwable failure) { this(discard, failure, false); }
        Control(boolean discard, Throwable failure, boolean acknowledged) {
            this.discard = discard; this.failure = failure; this.acknowledged = acknowledged;
        }
    }

    private static final class Event {
        final CaptureDownloadSession session;
        final int bytes;
        final Runnable action;
        Event(CaptureDownloadSession session, int bytes, Runnable action) {
            this.session = session; this.bytes = bytes; this.action = action;
        }
    }

    /** 单 worker 的控制槽独立于普通事件容量；过载仍可取消所属作业并发布 FAILED。 */
    private static final class Worker {
        private static final int MAX_SESSIONS = 128;
        private static final int MAX_EVENTS = 256;
        private static final long MAX_BYTES = 1L << 30;
        private final Map<CaptureDownloadSession, Boolean> sessions = new LinkedHashMap<CaptureDownloadSession, Boolean>();
        private final Map<CaptureDownloadSession, Control> controls = new LinkedHashMap<CaptureDownloadSession, Control>();
        private final ArrayDeque<Event> events = new ArrayDeque<Event>();
        private final ThreadPoolExecutor executor = new ThreadPoolExecutor(0, 1, 30L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<Runnable>(1), action -> {
                Thread thread = new Thread(action, "qz-architect-download");
                thread.setDaemon(true);
                return thread;
            });
        private long generation, queuedBytes;
        private boolean connected, pumping;
        private long rejected;

        synchronized long generation() { return generation; }
        synchronized boolean current(long epoch) { return connected && generation == epoch; }
        synchronized boolean register(CaptureDownloadSession session) {
            if (!current(session.generation) || !session.metadataCall.isCurrentConnection() || sessions.size() >= MAX_SESSIONS) return false;
            sessions.put(session, Boolean.TRUE);
            return true;
        }
        synchronized void connection(long epoch, boolean open) {
            generation = epoch;
            connected = open;
            for (CaptureDownloadSession session : sessions.keySet()) {
                if (session.deliveryAcknowledged) continue;
                session.stopRequested = true;
                if (!controls.containsKey(session)) controls.put(session, new Control(false, null));
            }
            events.clear();
            queuedBytes = 0L;
            pump();
        }
        synchronized void post(CaptureDownloadSession session, int bytes, Runnable action) {
            if (session.stopRequested || session.terminal() || !sessions.containsKey(session)) return;
            if (!current(session.generation) || !session.metadataCall.isCurrentConnection()) {
                stop(session, new Control(false, null));
                return;
            }
            if (bytes < 0 || events.size() >= MAX_EVENTS || bytes > MAX_BYTES - queuedBytes) {
                rejected++;
                stop(session, new Control(false, new RejectedExecutionException("Architect download event queue is full")));
                return;
            }
            events.addLast(new Event(session, bytes, action));
            queuedBytes += bytes;
            pump();
        }
        synchronized boolean stop(CaptureDownloadSession session, Control control) {
            if (session.terminal() || session.deliveryAcknowledged || !sessions.containsKey(session)) return false;
            session.stopRequested = true;
            if (!controls.containsKey(session)) controls.put(session, control);
            Iterator<Event> queued = events.iterator();
            while (queued.hasNext()) {
                Event event = queued.next();
                if (event.session == session) { queuedBytes -= event.bytes; queued.remove(); }
            }
            pump();
            return true;
        }
        synchronized boolean delivering(CaptureDownloadSession session) {
            if (session.stopRequested || session.terminal() || !sessions.containsKey(session)) return false;
            session.phase = Phase.DELIVERING;
            return true;
        }
        synchronized boolean beginDelivery(CaptureDownloadSession session) {
            if (session.stopRequested || session.phase != Phase.DELIVERING || !sessions.containsKey(session)
                || !current(session.generation) || !session.metadataCall.isCurrentConnection()) return false;
            session.deliveryRunning = true;
            return true;
        }
        synchronized void deliveryReturned(CaptureDownloadSession session, boolean accepted) {
            session.deliveryRunning = false;
            if (accepted) {
                // callback 正常返回为提交点；确认使用预留会话控制槽，断线不能覆盖已交付的回收责任。
                session.deliveryAcknowledged = true;
                controls.put(session, new Control(true, null, true));
            } else {
                session.stopRequested = true;
                controls.put(session, new Control(false, null));
            }
            pump();
        }
        synchronized boolean finish(CaptureDownloadSession session, Phase phase) {
            if (session.stopRequested || session.terminal()) return false;
            session.phase = phase;
            sessions.remove(session);
            return true;
        }
        synchronized void finishStopped(CaptureDownloadSession session, Phase phase) {
            session.phase = phase;
            sessions.remove(session);
        }
        private void pump() {
            if (pumping || controls.isEmpty() && events.isEmpty()) return;
            pumping = true;
            executor.execute(this::drain);
        }
        private void drain() {
            while (true) {
                final Event event;
                CaptureDownloadSession stopped = null;
                Control control = null;
                synchronized (this) {
                    Iterator<Map.Entry<CaptureDownloadSession, Control>> pending = controls.entrySet().iterator();
                    while (pending.hasNext()) {
                        Map.Entry<CaptureDownloadSession, Control> next = pending.next();
                        // main 已受理的回调先完成仲裁，worker 不与它并发释放 reception/session。
                        if (next.getKey().deliveryRunning) continue;
                        stopped = next.getKey(); control = next.getValue(); pending.remove(); break;
                    }
                    if (control != null) event = null;
                    else {
                        event = events.pollFirst();
                        if (event == null) { pumping = false; return; }
                        queuedBytes -= event.bytes;
                    }
                }
                // 任何业务、文件、future 或外部回调均在 worker monitor 之外。
                try {
                    if (control != null) stopped.control(control);
                    else if (event.session.live()) event.action.run();
                } catch (RuntimeException failure) {
                    CaptureDownloadSession session = stopped == null ? event.session : stopped;
                    QzArchitect.LOG.error("Architect 下载 worker 任务失败", failure);
                    if (!session.terminal()) stop(session, new Control(false, failure));
                }
            }
        }
        synchronized String snapshot() {
            return "download{sessions=" + sessions.size() + ",events=" + events.size() + ",bytes=" + queuedBytes
                + ",controls=" + controls.size() + ",rejected=" + rejected + "}";
        }
    }
}
