package club.heiqi.qz_architect.network;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.transfer.ShardRetryPolicy;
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

/**
 * 捕获协议的客户端/服务端两侧入口：C2S 捕获请求 + S2C 逐片回包。
 *
 * <p><b>职责边界（第 66 路 R66-I3 订正）</b>：接收侧<b>编排</b>（缺片补齐、退避重试、取消语义、整体摘要
 * 校验与暂存删除）全部在 {@link ShardReceptionDriver} 与 {@link CaptureReception} 里；本类只做三件事——
 * 把 UILib 端点的一次往返翻译成 {@link ShardReceptionDriver.Channel} 的回执、把 driver 的等待翻译成
 * 定时器 + 主线程执行器、把 driver 的收口翻译成 {@link Completion}。片级单次超时也在这一层：它是承载层
 * 属性，不是编排决策。</p>
 *
 * <p><b>覆盖边界（第 68 路 R68-I1 回写）</b>：判定核心已抽成 {@link #resolveShardFrame} 并由
 * {@code BlueprintCaptureNetworkDispatchTest} 覆盖；<b>零用例覆盖的只剩端点翻译层</b>——{@link #request}
 * 的元数据往返 / 回调分派与 {@code handleShardRequest} 的 {@code context.reply} / 失败回执，需要活的
 * UILib 端点或 {@code NetStreamRequestContext} 轻量替身（第 64 路 R64-I2、第 65 路 R65-O6、第 66 路
 * R66-I3 连续登记的就是这一层）。编排语义由 {@code ShardReceptionDriverTest} 与
 * {@code CapturePlatformWiringTest} 的端到端用例钉住。</p>
 */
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
                // 空蓝图（0 片）分支已删除：BlueprintHeader 强制尺寸 > 0 ⇒ cellCount ≥ 1 ⇒ 片数 ≥ 1，
                // 该分支不可达；而它为不可达路径保留了「第二份摘要实现」，口径还与 driver 不一致
                // （第 66 路 R66-I3 实测：分支不可达且实现是错的）。真出现 0 片时
                // CaptureReception.open 会 fail-fast（ShardBitmap.of(0) 拒绝），由下面的 catch 收成
                // NETWORK_FAILED——响亮失败优于两套校验并存。
                final CaptureReception reception =
                    CaptureReception.open(
                        gameDirectory, requestId, metadata.getShardCount(), metadata.getHeaderBytes());
                receptionRef.set(reception);
                final ShardRetryPolicy policy = QzArchitectClientConfig.shardRetryPolicy();
                driverRef.set(ShardReceptionDriver.start(
                    reception,
                    metadata.getHeaderBytes(),
                    metadata.getDigest(),
                    policy,
                    new ShardReceptionDriver.Channel() {

                        @Override
                        public void request(int shardIndex, ShardReceptionDriver.Reply reply) {
                            requestShardFrame(requestId, shardIndex, reply, policy.timeoutMillis());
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

    /**
     * 片请求的适配：把 UILib 端点的一次往返翻译成 {@link ShardReceptionDriver.Reply}，并补上
     * <b>片级单次超时</b>。
     *
     * <p>超时是必要的：没有它，一次「发出后无回执」的片请求只能等端点级 30 分钟超时，期间
     * {@code pendingCapture} 一直被占（第 66 路 R66-I2 实测：配置键 {@code shardTimeoutMillis} 当时只被
     * 用作退避封顶，是个不生效的旋钮）。回执用 single-shot 包装：正常回执与超时兜底谁先到谁生效，
     * 后到的被丢弃——driver 的 Reply 契约要求「只回调一次」。端点调用同步抛出的未检查异常（端点未就绪
     * 等）也走同一条 failure 通道：它若逃逸出本方法，重试 / 续收路径上只会被 CompletableFuture 吞掉或
     * 退到主线程，该片只能等超时看门狗拉回（第 68 路 O2）。</p>
     */
    private static void requestShardFrame(
        long requestId, int shardIndex, final ShardReceptionDriver.Reply reply, long timeoutMillis) {
        final AtomicBoolean answered = new AtomicBoolean(false);
        final ShardReceptionDriver.Reply once = new ShardReceptionDriver.Reply() {

            @Override
            public void frame(byte[] frame) {
                if (answered.compareAndSet(false, true)) {
                    reply.frame(frame);
                }
            }

            @Override
            public void failure(Throwable failure) {
                if (answered.compareAndSet(false, true)) {
                    reply.failure(failure);
                }
            }
        };
        scheduleOnClientThread(timeoutMillis, new Runnable() {

            @Override
            public void run() {
                if (answered.compareAndSet(false, true)) {
                    reply.failure(new IOException(
                        "Capture shard " + shardIndex + " timed out after " + timeoutMillis + " ms"));
                }
            }
        });
        final NetStreamCall shardCall;
        try {
            shardCall = endpoint.call(NetRequest.binary(BlueprintCaptureProtocol.encodeShardRequest(
                new BlueprintCaptureProtocol.ShardRequest(requestId, shardIndex))));
        } catch (IOException | RuntimeException failure) {
            once.failure(failure);
            return;
        }
        shardCall.future().whenCompleteAsync((response, failure) -> {
            if (failure != null) {
                once.failure(failure);
                return;
            }
            try {
                if (!response.isOk() || !response.getContentType().isBinary()) {
                    throw new IOException("Capture shard " + shardIndex + " was rejected");
                }
                once.frame(response.getBody().getBytes());
            } catch (IOException | RuntimeException rejected) {
                once.failure(rejected);
            }
        }, NetService.mainThreadExecutor(NetSide.CLIENT));
    }

    /**
     * 退避/超时等待的适配：定时器线程等待，任务回到客户端主线程执行。
     *
     * <p><b>不该有「执行器拒绝」兜底</b>（第 68 路 F2 实测）：UILib 的主线程执行器是排队派发器
     * （{@code execute} 只入队，由客户端 tick 排空），对 {@code NetSide.CLIENT} 只在专用服务端上静默丢弃
     * 并告警一次，<b>不抛异常</b>；本类的接收侧只在客户端使用，因此不存在可捕获的拒绝。旧实现内层的
     * {@code catch (RuntimeException) { task.run(); }} 在 {@code NetService.shutdown()} 前后都不可达，
     * 是误导性防御，已删。</p>
     *
     * <p><b>外层 catch 的触发条件如实写明</b>：只有调度器本身已关停（本类无关停调用，属退出竞态）时
     * {@code schedule} 才抛 {@code RejectedExecutionException}；此时就地执行发生在<b>调用线程</b>——真实
     * 链路里就是客户端主线程（首次请求来自回执回调，重试来自主线程排空的任务），既不碰客户端世界状态，
     * 也不引入跨线程状态竞争。保留它的唯一理由是终止性：无论调度器发生什么，driver 都必须收到退避任务。</p>
     */
    private static void scheduleOnClientThread(long delayMillis, final Runnable task) {
        try {
            RETRY_SCHEDULER.schedule(new Runnable() {

                @Override
                public void run() {
                    NetService.mainThreadExecutor(NetSide.CLIENT).execute(task);
                }
            }, delayMillis, TimeUnit.MILLISECONDS);
        } catch (RuntimeException rejected) {
            task.run();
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
     * <p><b>覆盖边界</b>：判定核心已抽成 {@link #resolveShardFrame} 并由
     * {@code BlueprintCaptureNetworkDispatchTest} 覆盖（畸形请求 / 错 id / 越界 → null；正常 → 片帧），
     * 管理器侧语义由 {@code CapturePlatformWiringTest} 钉死；<b>剩下未覆盖的只有端点翻译</b>——即
     * 「{@code context.reply} 一次二进制回包 / null 翻成 INVALID_REQUEST」这一层，它需要
     * {@code NetStreamRequestContext} 的轻量替身。第 64/65/66 路登记的就是这最后一层。</p>
     */
    private static void handleShardRequest(
        byte[] frame, final NetStreamEndpoint.NetStreamRequestContext context) {
        byte[] shard = resolveShardFrame(frame, new ShardLookup() {

            @Override
            public byte[] readShard(long requestId, int shardIndex) {
                return ServerBlueprintCaptureManager.getInstance().readShard(requestId, shardIndex);
            }
        });
        if (shard == null) {
            replyFailure(context, Status.INVALID_REQUEST);
            return;
        }
        try {
            context.reply(NetResponse.binary(shard));
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Could not reply capture shard", failure);
            failContext(context, failure);
        }
    }

    /** 片读取来源：生产 = 管理器的保留件；用例 = 任意实现。这就是本类可分派的那一半接缝。 */
    interface ShardLookup {

        /**
         * @param requestId  捕获请求 id
         * @param shardIndex 片号
         * @return 片帧；无保留 / 错 id / 越界时返回 null
         */
        byte[] readShard(long requestId, int shardIndex);
    }

    /**
     * 片请求的判定核心（纯逻辑、零端点依赖）：解析请求帧 → 取片。
     *
     * <p><b>为什么单独抽出来</b>：第 64/65/66 路连续三路登记「网络层零用例覆盖」——端点翻译无法在纯 JVM 里
     * 驱动，但「畸形请求 → 无效；错 id / 越界 → 无效；正常 → 片帧」这段判定可以。抽成静态纯函数后由
     * {@code BlueprintCaptureNetworkDispatchTest} 直接驱动，端点侧只剩「把 null 翻成 INVALID_REQUEST」一行。</p>
     *
     * @param requestFrame 请求帧（不可信输入）
     * @param lookup       片读取来源
     * @return 片帧；请求畸形、没有保留件、请求 id 不匹配或片号越界时返回 null（调用方回 INVALID_REQUEST）
     */
    static byte[] resolveShardFrame(byte[] requestFrame, ShardLookup lookup) {
        Objects.requireNonNull(lookup, "lookup");
        final BlueprintCaptureProtocol.ShardRequest decoded;
        try {
            decoded = BlueprintCaptureProtocol.decodeShardRequest(requestFrame);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Discarding invalid Architect capture shard request", failure);
            return null;
        }
        return lookup.readShard(decoded.getRequestId(), decoded.getShardIndex());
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
