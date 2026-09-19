package club.heiqi.qz_architect.network;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.capture.CaptureReception;
import club.heiqi.qz_architect.client.capture.ShardReceptionDriver;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager;
import club.heiqi.uilib.net.api.NetBody;
import club.heiqi.uilib.net.api.NetEndpointId;
import club.heiqi.uilib.net.api.NetRequest;
import club.heiqi.uilib.net.api.NetResponse;
import club.heiqi.uilib.net.api.NetService;
import club.heiqi.uilib.net.api.NetStreamCall;
import club.heiqi.uilib.net.api.NetStreamEndpoint;
import club.heiqi.uilib.net.transport.NetSide;
import net.minecraft.entity.player.EntityPlayerMP;

/** C2S capture request and streamed S2C authoritative QZBP response. */
public final class BlueprintCaptureNetwork {

    private static final long STREAM_API_MAX_BYTES = 1L << 30;

    /** 片级重试的延迟调度：单线程 daemon；任务内部再投递到客户端主线程执行器。 */
    private static final ScheduledExecutorService RETRY_SCHEDULER =
        Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {

            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "qz-architect-shard-retry");
                thread.setDaemon(true);
                return thread;
            }
        });

    private static NetStreamEndpoint endpoint;

    private BlueprintCaptureNetwork() {}

    public static synchronized void register() {
        if (endpoint != null) {
            return;
        }
        endpoint = NetService.getInstance()
            .stream(NetEndpointId.of(QzArchitect.MODID, "capture-v1"))
            .timeout(Duration.ofMinutes(30L))
            .maxBytes(STREAM_API_MAX_BYTES)
            .onRequest(new NetStreamEndpoint.NetStreamHandler() {

                @Override
                public void onRequest(NetRequest request, NetStreamEndpoint.NetStreamRequestContext context) {
                    handleRequest(request, context);
                }
            })
            .register();
    }

    /**
     * 发起一次服务端权威捕获（S7-3 / S7-4）。
     *
     * <p><b>接收侧是「暂存会话 + 缺片补齐」而不是一次性拼装</b>：片一旦收到就落进 {@code gameDirectory}
     * 下的暂存目录（{@link CaptureReception}），同一 requestId 重开会从已落盘的片重建进度，只请求缺失片；
     * 片级失败按 {@link QzArchitectClientConfig#shardRetryPolicy()} 退避重试。</p>
     *
     * <p><b>收口语义</b>：全部片到齐 → 整体摘要（SHA-256）校验 → 通过才交付整份字节并删除暂存；摘要不符
     * 或拼接失败 → 暂存整体丢弃，绝不交付半成品；重试用尽 → 保留暂存（同一 requestId 可续收），以
     * {@code NETWORK_FAILED} 收口。</p>
     *
     * @param request       捕获请求
     * @param gameDirectory 客户端游戏目录（暂存会话落在其 {@code qz_architect/capture-pending} 下）
     * @param completion    终态回调
     * @return 可取消句柄；取消会停止后续片请求并删除暂存
     */
    public static CaptureCall request(Request request, File gameDirectory, final Completion completion) {
        if (endpoint == null) {
            throw new IllegalStateException("Architect capture stream endpoint is not registered");
        }
        if (gameDirectory == null) {
            throw new IllegalArgumentException("gameDirectory must not be null");
        }
        final long requestId = request.getRequestId();
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicReference<CaptureReception> receptionRef = new AtomicReference<CaptureReception>();
        final AtomicReference<ShardReceptionDriver> driverRef = new AtomicReference<ShardReceptionDriver>();
        final NetStreamCall call;
        try {
            call = endpoint.call(NetRequest.binary(BlueprintCaptureProtocol.encodeRequest(request)));
        } catch (IOException failure) {
            throw new IllegalStateException("Could not encode capture request", failure);
        }
        call.future().whenCompleteAsync((response, failure) -> {
            if (cancelled.get()) {
                return;
            }
            if (failure != null) {
                completion.complete(requestId, Status.NETWORK_FAILED, null, failure);
                return;
            }
            try {
                if (!response.isOk() || !response.getContentType().isBinary()) {
                    completion.complete(
                        requestId,
                        Status.fromWire(response.getBody().asUtf8String()),
                        null,
                        null);
                    return;
                }
                BlueprintCaptureProtocol.CaptureMetadata metadata =
                    BlueprintCaptureProtocol.decodeMetadata(response.getBody().getBytes());
                if (metadata.getRequestId() != requestId) {
                    completion.complete(requestId, Status.NETWORK_FAILED, null,
                        new IOException("Capture metadata request id mismatch"));
                    return;
                }
                if (metadata.getShardCount() <= 0) {
                    finishEmptyReception(metadata, completion);
                    return;
                }
                final CaptureReception reception =
                    CaptureReception.open(gameDirectory, requestId, metadata.getShardCount());
                receptionRef.set(reception);
                driverRef.set(ShardReceptionDriver.start(
                    reception,
                    metadata.getHeaderBytes(),
                    metadata.getDigest(),
                    QzArchitectClientConfig.shardRetryPolicy(),
                    new ShardReceptionDriver.Channel() {

                        @Override
                        public void request(int shardIndex, ShardReceptionDriver.Reply reply) {
                            requestShardFrame(requestId, shardIndex, reply);
                        }
                    },
                    new ShardReceptionDriver.Delay() {

                        @Override
                        public void schedule(long delayMillis, Runnable task) {
                            scheduleOnClientThread(delayMillis, task);
                        }
                    },
                    new ShardReceptionDriver.Outcome() {

                        @Override
                        public void assembled(byte[] bytes) {
                            // 整体摘要校验与暂存删除都在 driver 里完成（digest 是它的输入）；这里只回报终态
                            completion.complete(requestId, Status.SUCCESS, bytes, null);
                        }

                        @Override
                        public void failed(Throwable failure) {
                            completion.complete(requestId, Status.NETWORK_FAILED, null, failure);
                        }
                    }));
            } catch (IOException | RuntimeException invalidResponse) {
                completion.complete(requestId, Status.NETWORK_FAILED, null, invalidResponse);
            }
        }, NetService.mainThreadExecutor(NetSide.CLIENT));
        return new CaptureCall() {

            @Override
            public boolean cancel() {
                cancelled.set(true);
                ShardReceptionDriver driver = driverRef.getAndSet(null);
                if (driver != null) {
                    driver.cancel();
                }
                CaptureReception reception = receptionRef.getAndSet(null);
                if (reception != null) {
                    reception.discard();
                }
                return call.cancel();
            }
        };
    }

    /** 片请求的薄适配：把 UILib 端点的一次往返翻译成 {@link ShardReceptionDriver.Reply}。 */
    private static void requestShardFrame(
        long requestId, int shardIndex, final ShardReceptionDriver.Reply reply) {
        final NetStreamCall shardCall;
        try {
            shardCall = endpoint.call(NetRequest.binary(BlueprintCaptureProtocol.encodeShardRequest(
                new BlueprintCaptureProtocol.ShardRequest(requestId, shardIndex))));
        } catch (IOException failure) {
            reply.failure(failure);
            return;
        }
        shardCall.future().whenCompleteAsync((response, failure) -> {
            if (failure != null) {
                reply.failure(failure);
                return;
            }
            try {
                if (!response.isOk() || !response.getContentType().isBinary()) {
                    throw new IOException("Capture shard " + shardIndex + " was rejected");
                }
                reply.frame(response.getBody().getBytes());
            } catch (IOException | RuntimeException rejected) {
                reply.failure(rejected);
            }
        }, NetService.mainThreadExecutor(NetSide.CLIENT));
    }

    /** 退避等待的薄适配：定时器线程等待，任务回到客户端主线程执行。 */
    private static void scheduleOnClientThread(long delayMillis, final Runnable task) {
        RETRY_SCHEDULER.schedule(new Runnable() {

            @Override
            public void run() {
                NetService.mainThreadExecutor(NetSide.CLIENT).execute(task);
            }
        }, delayMillis, TimeUnit.MILLISECONDS);
    }

    /** 空蓝图（0 片）：只有 header，仍按整份摘要校验。 */
    private static void finishEmptyReception(
        BlueprintCaptureProtocol.CaptureMetadata metadata, Completion completion) {
        long requestId = metadata.getRequestId();
        byte[] bytes = metadata.getHeaderBytes();
        if (!java.util.Arrays.equals(sha256(bytes), metadata.getDigest())) {
            completion.complete(requestId, Status.NETWORK_FAILED, null,
                new IOException("Assembled blueprint digest does not match"));
            return;
        }
        completion.complete(requestId, Status.SUCCESS, bytes, null);
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 must be available", impossible);
        }
    }

    private static void handleRequest(
        NetRequest request,
        final NetStreamEndpoint.NetStreamRequestContext context) {
        if (request == null || context == null || !request.getContentType().isBinary()) {
            replyFailure(context, Status.INVALID_REQUEST);
            return;
        }
        final byte[] frame = request.getBody().getBytes();
        if (BlueprintCaptureProtocol.isShardRequest(frame)) {
            handleShardRequest(frame, context);
            return;
        }
        final Request decoded;
        try {
            decoded = BlueprintCaptureProtocol.decodeRequest(frame);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Discarding invalid Architect capture request", failure);
            replyFailure(context, Status.INVALID_REQUEST);
            return;
        }
        final Object sender = context.getReceiveContext().getSenderPlayer();
        context.getReceiveContext().runOnMainThread(new Runnable() {

            @Override
            public void run() {
                if (!(sender instanceof EntityPlayerMP)) {
                    replyFailure(context, Status.OWNER_ONLY);
                    return;
                }
                ServerBlueprintCaptureManager.getInstance().submit(
                    (EntityPlayerMP) sender,
                    decoded,
                    new ServerBlueprintCaptureManager.Cancellation() {

                        @Override
                        public boolean isCancelled() {
                            return context.isCancelled();
                        }
                    },
                    new ServerBlueprintCaptureManager.Completion() {

                        @Override
                        public void complete(ServerBlueprintCaptureManager.Result result) {
                            try {
                                if (result.getStatus() == Status.SUCCESS) {
                                    // S7-3：整份字节不再一次送达——回元数据（片数 / 整份摘要 / header），
                                    // 客户端据此逐片拉取并在本地组装
                                    ServerBlueprintCaptureManager registry =
                                        ServerBlueprintCaptureManager.getInstance();
                                    context.reply(NetResponse.binary(BlueprintCaptureProtocol.encodeMetadata(
                                        new BlueprintCaptureProtocol.CaptureMetadata(
                                            decoded.getRequestId(),
                                            registry.retainedShardCount(),
                                            registry.retainedDigest(),
                                            result.takeHeaderBytes()))));
                                } else {
                                    replyFailure(context, result.getStatus());
                                }
                            } catch (IOException | RuntimeException failure) {
                                QzArchitect.LOG.error("Could not reply to server-authoritative capture "
                                    + decoded.getRequestId(), failure);
                                failContext(context, failure instanceof RuntimeException
                                    ? (RuntimeException) failure
                                    : new IllegalStateException(failure));
                            }
                        }
                    });
            }
        });
    }

    /**
     * 片请求（S7-2b）：从服务端保留的片存储里取一片回包。
     *
     * <p>承载仍是同一条流端点——片语义与承载解耦（用户 2026-09-19 裁定：每片一次 request/response）。
     * 请求 id 不匹配 / 没有保留的片存储 / 片号越界一律回 {@code INVALID_REQUEST}：客户端据此重试或
     * 重新发起捕获，而不是拿到一段静默错位的字节。</p>
     * <p><b>覆盖边界</b>：本方法与片请求的端到端往返在全测试树<b>零用例覆盖</b>（第 64 路 R64-I2 与第 65 路
     * R65-O6 连续两路登记）——管理器侧的语义（按 requestId 寻址 / 越界与错 id 拒绝 / 保留件生命周期）已被
     * {@code CapturePlatformWiringTest} 钉死，但「网络分派把 null 翻成 INVALID_REQUEST」这一步只有静态审阅。
     * 要补防线需要能造 {@code NetStreamRequestContext} 的轻量替身；在那之前如实登记，不用沉默掩盖。</p>
     */
    private static void handleShardRequest(
        byte[] frame, final NetStreamEndpoint.NetStreamRequestContext context) {
        final BlueprintCaptureProtocol.ShardRequest decoded;
        try {
            decoded = BlueprintCaptureProtocol.decodeShardRequest(frame);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Discarding invalid Architect capture shard request", failure);
            replyFailure(context, Status.INVALID_REQUEST);
            return;
        }
        byte[] shard = ServerBlueprintCaptureManager.getInstance()
            .readShard(decoded.getRequestId(), decoded.getShardIndex());
        if (shard == null) {
            replyFailure(context, Status.INVALID_REQUEST);
            return;
        }
        try {
            context.reply(NetResponse.binary(shard));
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Could not reply capture shard " + decoded.getShardIndex(), failure);
            failContext(context, failure);
        }
    }

    private static void replyFailure(NetStreamEndpoint.NetStreamRequestContext context, Status status) {
        try {
            context.reply(NetResponse.of(errorCode(status), NetBody.text(status.name())));
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Could not send server-authoritative capture failure " + status, failure);
            failContext(context, failure);
        }
    }

    private static void failContext(NetStreamEndpoint.NetStreamRequestContext context, RuntimeException failure) {
        try {
            context.fail(failure);
        } catch (RuntimeException failFailure) {
            QzArchitect.LOG.error("Could not terminate failed server-authoritative capture Stream", failFailure);
        }
    }

    private static int errorCode(Status status) {
        switch (status) {
            case INVALID_REQUEST:
                return 400;
            case OWNER_ONLY:
                return 403;
            case WORLD_CHANGED:
            case CHUNK_UNLOADED:
                return 409;
            case CAPTURE_FAILED:
            case NETWORK_FAILED:
                return 500;
            default:
                throw new IllegalArgumentException("Status is not a capture failure: " + status);
        }
    }

    public interface Completion {

        void complete(long requestId, Status status, byte[] qzbp, Throwable failure);
    }

    public interface CaptureCall {

        boolean cancel();
    }
}
