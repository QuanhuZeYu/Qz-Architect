package club.heiqi.qz_architect.network;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.library.BlueprintEntry;
import club.heiqi.qz_architect.blueprint.transfer.ShardRetryPolicy;
import club.heiqi.qz_architect.client.capture.CaptureReception;
import club.heiqi.qz_architect.client.capture.ShardReceptionDriver;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyProgress;
import club.heiqi.uilib.net.api.NetBody;
import club.heiqi.uilib.net.api.NetEndpointId;
import club.heiqi.uilib.net.api.NetRealtimeChannel;
import club.heiqi.uilib.net.api.NetRealtimeChannelId;
import club.heiqi.uilib.net.api.NetRealtimeMessage;
import club.heiqi.uilib.net.api.NetReceiveContext;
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
 * <p><b>覆盖边界（第 68 路 R68-I1 回写；批次 148 后收敛）</b>：片下载的语义与判定核心已随身份变更搬到
 * {@link BlueprintLibraryNetwork}（{@code resolveShard} 由 {@code BlueprintLibraryNetworkDispatchTest}
 * 覆盖）；本类只剩「捕获请求 → 作业 → 元数据回执」一条链路，{@link #request} 的元数据往返 / 回调分派与
 * 捕获回执仍在端点翻译层，零用例覆盖——它们需要活的 UILib 端点或 {@code NetStreamRequestContext} 轻量
 * 替身（第 64 路 R64-I2、第 65 路 R65-O6、第 66 路 R66-I3 连续登记的就是这一层）。编排语义由
 * {@code ShardReceptionDriverTest} 与 {@code CapturePlatformWiringTest} 的端到端用例钉住。</p>
 */
public final class BlueprintCaptureNetwork {

    private static final long STREAM_API_MAX_BYTES = 1L << 30;

    /**
     * 供给进度的 realtime 通道名。
     *
     * <p>与放置侧 {@code placement-progress-v1} 同一条理由：进度是<b>观测域</b>帧——可丢弃、要新鲜度，
     * 不能挤占承载捕获请求与逐片回包的 {@code capture-v1} 可靠通道（那条通道上每个字节都在关键路径上）。</p>
     */
    private static final String PROGRESS_CHANNEL_NAME = "capture-progress-v1";

    private static NetStreamEndpoint endpoint;
    private static NetRealtimeChannel progressChannel;
    private static final AtomicInteger progressSequence = new AtomicInteger();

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
        progressChannel = NetService.getInstance()
            .realtime(NetRealtimeChannelId.of(QzArchitect.MODID, PROGRESS_CHANNEL_NAME))
            .onReceive(new NetRealtimeChannel.NetRealtimeHandler() {

                @Override
                public void onReceive(NetRealtimeMessage message, NetReceiveContext context) {
                    handleProgress(message, context);
                }
            })
            .register();
    }

    /**
     * 服务端推送区块供给进度（S2C，realtime，可丢弃）。
     *
     * <p>只发给<b>作业所有者</b>：供给读数里带选区列数与读取格数，是本次捕获的过程信息；且一次只有
     * 一个活动作业，广播等于把别人的作业读数画到所有人屏上。</p>
     *
     * <p>失败不回退业务结论：通道未就绪时静默丢弃（观测帧的缺失不得改变结论，与
     * {@code sendView} / {@code sendLimitResult} 同一条规则）；发送本身抛异常才记 WARN。</p>
     *
     * @param player   作业所有者
     * @param progress 供给进度
     */
    public static void sendSupplyProgress(EntityPlayerMP player, SupplyProgress progress) {
        if (player == null || progress == null || progressChannel == null) {
            return;
        }
        try {
            progressChannel.toPlayer(player)
                .sendFrame(
                    progress.getRequestId(),
                    nextProgressSequence(),
                    System.currentTimeMillis(),
                    BlueprintCaptureProtocol.encodeProgressPayload(progress));
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn(
                "Could not send capture supply progress for request " + progress.getRequestId(), failure);
        }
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
     * @param progress      下载进度回调（{@code null} = 不关心）；身份是服务端给的蓝图 id
     * @param completion    终态回调
     * @return 可取消句柄；取消会停止后续片请求并删除暂存
     */
    public static CaptureCall request(
        Request request, File gameDirectory, final Progress progress, final Completion completion) {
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
                completion.complete(requestId, Status.NETWORK_FAILED, ResultDetail.none(), null, failure);
                return;
            }
            try {
                if (!response.isOk() || !response.getContentType().isBinary()) {
                    // 失败回执是「状态名 + 可选区块坐标」（批次 157 的 wire 变更）：精确原因与位置
                    // 都要送到玩家面前，不能只写日志（实机那次只能翻日志才知道是 CHUNK_UNLOADED）
                    BlueprintCaptureProtocol.FailureReply reply =
                        BlueprintCaptureProtocol.decodeFailure(response.getBody().asUtf8String());
                    completion.complete(requestId, reply.getStatus(), reply.getDetail(), null, null);
                    return;
                }
                BlueprintCaptureProtocol.CaptureMetadata metadata =
                    BlueprintCaptureProtocol.decodeMetadata(response.getBody().getBytes());
                if (metadata.getRequestId() != requestId) {
                    completion.complete(requestId, Status.NETWORK_FAILED, ResultDetail.none(), null,
                        new IOException("Capture metadata request id mismatch"));
                    return;
                }
                // 空蓝图（0 片）分支已删除：BlueprintHeader 强制尺寸 > 0 ⇒ cellCount ≥ 1 ⇒ 片数 ≥ 1，
                // 该分支不可达；而它为不可达路径保留了「第二份摘要实现」，口径还与 driver 不一致
                // （第 66 路 R66-I3 实测：分支不可达且实现是错的）。真出现 0 片时
                // CaptureReception.open 会 fail-fast（ShardBitmap.of(0) 拒绝），由下面的 catch 收成
                // NETWORK_FAILED——响亮失败优于两套校验并存。
                // 下载与会话身份 = 服务端给的蓝图 id（批次 148/149）：片由 library-v1 按 id 提供，
                // 暂存也按 id 寻址（同一 id 再次下载即续传），一次性 requestId 只用于回执配对
                // 归一化只做一次并贯穿到底：暂存目录、片请求与进度回调必须是同一个身份——片请求若发原始写法，
        // 暂存会命中而服务端 BlueprintLibrary.find 的精确匹配会失败（第 72 路 F72-I3）。
        final String blueprintId = CaptureReception.normalizeBlueprintId(metadata.getBlueprintId());
                final CaptureReception reception = CaptureReception.open(
                    gameDirectory, blueprintId, metadata.getShardCount(), metadata.getHeaderBytes());
                receptionRef.set(reception);
                final ShardRetryPolicy policy = QzArchitectClientConfig.shardRetryPolicy();
                final ShardReceptionDriver.Progress progressAdapter = progress == null ? null
                    : new ShardReceptionDriver.Progress() {

                        @Override
                        public void progress(int received, int total) {
                            progress.progress(blueprintId, received, total);
                        }
                    };
                driverRef.set(ShardReceptionDriver.start(
                    reception,
                    metadata.getHeaderBytes(),
                    metadata.getDigest(),
                    policy,
                    new ShardReceptionDriver.Channel() {

                        @Override
                        public void request(int shardIndex, ShardReceptionDriver.Reply reply) {
                            BlueprintLibraryNetwork.requestShardFrame(
                                blueprintId, shardIndex, reply, policy.timeoutMillis());
                        }
                    },
                    new ShardReceptionDriver.Delay() {

                        @Override
                        public void schedule(long delayMillis, Runnable task) {
                            BlueprintLibraryNetwork.scheduleOnClientThread(delayMillis, task);
                        }
                    },
                    new ShardReceptionDriver.Outcome() {

                        @Override
                        public void assembled(byte[] bytes) {
                            // 整体摘要校验与暂存删除都在 driver 里完成（digest 是它的输入）；这里只回报终态
                            completion.complete(requestId, Status.SUCCESS, ResultDetail.none(), bytes, null);
                        }

                        @Override
                        public void failed(Throwable failure) {
                            completion.complete(requestId, Status.NETWORK_FAILED, ResultDetail.none(), null, failure);
                        }
                    },
                    progressAdapter));
            } catch (IOException | RuntimeException invalidResponse) {
                completion.complete(requestId, Status.NETWORK_FAILED, ResultDetail.none(), null, invalidResponse);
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

    private static void handleProgress(NetRealtimeMessage message, NetReceiveContext context) {
        if (message == null || context == null) {
            return;
        }
        final byte[] payload = message.getPayload();
        context.runOnMainThread(new Runnable() {

            @Override
            public void run() {
                dispatchProgress(payload);
            }
        });
    }

    /**
     * 把一帧实时载荷解码后交给代理钩子（主线程；畸形帧丢弃并留 WARN）。
     *
     * <p><b>为什么单独一个方法</b>：它是「读数能不能到玩家眼前」的<b>唯一咽喉</b>——这段接线一旦被
     * 删掉或改坏，整条通道静默失效而屏上什么都不显示（第 79 路 M10 实测：全仓 661 例零反应）。
     * 抽成包内可见的静态方法后，纯 JVM 用例可以直接喂字节、断言代理钩子收到的是解码后的读数
     * （与放置侧 {@code BlueprintPlacementNetwork.dispatchProgress} 同形）。</p>
     *
     * @param payload realtime 载荷（不含帧头）
     */
    static void dispatchProgress(byte[] payload) {
        try {
            QzArchitect.proxy.onCaptureSupplyProgress(
                BlueprintCaptureProtocol.decodeProgressPayload(payload));
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Discarding invalid capture supply progress frame", failure);
        }
    }

    private static int nextProgressSequence() {
        return progressSequence.updateAndGet(value -> value >= Integer.MAX_VALUE ? 0 : value + 1);
    }

    private static void handleRequest(
        NetRequest request,
        final NetStreamEndpoint.NetStreamRequestContext context) {
        if (request == null || context == null || !request.getContentType().isBinary()) {
            replyFailure(context, Status.INVALID_REQUEST);
            return;
        }
        final byte[] frame = request.getBody().getBytes();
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
                                    // S7-3 + 批次 148：整份字节不再一次送达——回元数据（蓝图 id / 片数 /
                                    // 整份摘要 / header），客户端据此从库端点逐片拉取并在本地组装
                                    BlueprintEntry entry =
                                        ServerBlueprintCaptureManager.getInstance().storedEntry();
                                    if (entry == null) {
                                        // 成功却没入库：契约被破坏。宁可响亮失败，也不回一份下载不了的元数据
                                        replyFailure(context, Status.CAPTURE_FAILED);
                                        return;
                                    }
                                    context.reply(NetResponse.binary(BlueprintCaptureProtocol.encodeMetadata(
                                        new BlueprintCaptureProtocol.CaptureMetadata(
                                            decoded.getRequestId(),
                                            entry.id(),
                                            entry.shardCount(),
                                            entry.digestBytes(),
                                            entry.headerBytes()))));
                                } else {
                                    replyFailure(context, result.getStatus(), result.getDetail());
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

    private static void replyFailure(NetStreamEndpoint.NetStreamRequestContext context, Status status) {
        replyFailure(context, status, ResultDetail.none());
    }

    private static void replyFailure(
        NetStreamEndpoint.NetStreamRequestContext context,
        Status status,
        ResultDetail detail) {
        try {
            context.reply(NetResponse.of(
                BlueprintCaptureProtocol.errorCode(status),
                NetBody.text(BlueprintCaptureProtocol.encodeFailure(status, detail))));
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

    /** 下载进度回调：捕获完成后的那次自动下载靠它给 HUD / 库界面报进度。 */
    public interface Progress {

        /**
         * @param blueprintId 服务端生成的蓝图 id（下载与续传的会话身份）
         * @param received    已收到的片数（含续传时上次留下的）
         * @param total       总片数
         */
        void progress(String blueprintId, int received, int total);
    }

    public interface Completion {

        /**
         * @param requestId 一次性请求 id（只用于回执配对）
         * @param status 终态
         * @param detail 失败定位载荷（区块供给失败时带区块坐标）；无定位时为 {@code ResultDetail.none()}
         * @param qzbp 组装好的整份字节；失败时为 null
         * @param failure 网络 / 本地失败原因；服务端拒绝时为 null
         */
        void complete(long requestId, Status status, ResultDetail detail, byte[] qzbp, Throwable failure);
    }

    public interface CaptureCall {

        boolean cancel();
    }
}
