package club.heiqi.qz_architect.network;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Accepted;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Cancel;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CancelRejected;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.PreflightDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Progress;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Result;
import club.heiqi.qz_architect.server.ServerBlueprintLimitRegistry;
import club.heiqi.qz_architect.server.ServerBlueprintPlacementManager;
import club.heiqi.uilib.net.api.NetChannel;
import club.heiqi.uilib.net.api.NetChannelId;
import club.heiqi.uilib.net.api.NetMessage;
import club.heiqi.uilib.net.api.NetRealtimeChannel;
import club.heiqi.uilib.net.api.NetRealtimeChannelId;
import club.heiqi.uilib.net.api.NetRealtimeMessage;
import club.heiqi.uilib.net.api.NetReceiveContext;
import club.heiqi.uilib.net.api.NetService;
import club.heiqi.uilib.net.transport.NetSide;
import net.minecraft.entity.player.EntityPlayerMP;

/**
 * Side-neutral Architect placement route over the already bootstrapped Qz-UILib transport.
 *
 * <p>作业 / 观测 / 控制 / 协商四个语义域共用一条可靠通道（{@code placement-v1}）；只有进度走独立的
 * realtime 通道（{@code placement-progress-v1}）——它可丢弃、要新鲜度，不能阻塞作业帧。</p>
 */
public final class BlueprintPlacementNetwork {

    private static final String CHANNEL_NAME = "placement-v1";
    private static final String PROGRESS_CHANNEL_NAME = "placement-progress-v1";

    private static NetChannel channel;
    private static NetRealtimeChannel progressChannel;
    private static final AtomicInteger progressSequence = new AtomicInteger();

    private BlueprintPlacementNetwork() {}

    /** 双端注册；必须在 {@code NetService.freeze()} 之前调用。 */
    public static synchronized void register() {
        if (channel != null) {
            return;
        }
        channel = NetService.getInstance()
            .channel(NetChannelId.of(QzArchitect.MODID, CHANNEL_NAME))
            .onReceive(new NetChannel.NetChannelHandler() {

                @Override
                public void onReceive(NetMessage message, NetReceiveContext context) {
                    handleInbound(message, context);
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

    public static void sendRequest(Request request) {
        requireRegistered();
        try {
            channel.toServer().sendBinary(BlueprintPlacementProtocol.encodeRequest(request));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not encode placement request", exception);
        }
    }

    /**
     * 客户端请求中止在途作业（C2S）。
     *
     * @param cancel 中止请求
     */
    public static void sendCancel(Cancel cancel) {
        requireRegistered();
        try {
            channel.toServer().sendBinary(BlueprintPlacementProtocol.encodeCancel(cancel));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not encode placement cancel", exception);
        }
    }

    /**
     * 服务端受理确认（S2C）。
     *
     * @param player    接收玩家
     * @param requestId 请求 id
     */
    public static void sendAccepted(EntityPlayerMP player, long requestId) {
        if (player == null) {
            return;
        }
        requireRegistered();
        sendSafely(player, "accepted", requestId, new FrameEncoder() {

            @Override
            public byte[] encode() throws IOException {
                return BlueprintPlacementProtocol.encodeAccepted(new Accepted(requestId));
            }
        });
    }

    /**
     * 服务端唯一终态（S2C）。
     *
     * @param player 接收玩家
     * @param result 终态
     */
    public static void sendResult(EntityPlayerMP player, Result result) {
        if (player == null || result == null) {
            return;
        }
        requireRegistered();
        sendSafely(player, "result " + result.getStatus(), result.getRequestId(), new FrameEncoder() {

            @Override
            public byte[] encode() throws IOException {
                return BlueprintPlacementProtocol.encodeResult(result);
            }
        });
    }

    /**
     * 服务端预检明细快照（S2C，观测域）。
     *
     * @param player 接收玩家
     * @param detail 明细
     */
    public static void sendPreflightDetail(EntityPlayerMP player, PreflightDetail detail) {
        if (player == null || detail == null || channel == null) {
            // 观测域快照：通道缺失时静默丢弃，与 sendProgress / sendLimitResult 同一条既有规则。
            // 这里此前调 requireRegistered() —— 于是「通道没就绪」会把预检相位直接炸成 PLACEMENT_FAILED，
            // 即观测域帧的缺失改变了作业结果（违反 I4）。实测依据：删掉该守卫会让 PlacementJobTest 的
            // **绝大多数**用例在 PREFLIGHT 变成 DONE/PLACEMENT_FAILED（其余用例本来就在更早的预检分支收口，
            // 掩盖了它）。**刻意不写条数**——同一处已三次因写死数字过期（第 48 路 I5、第 49/50 路复核）。
            // 复现方法（第 51 路审查 IMP-1 订正过一版错配方）：必须把本方法首行的 channel == null 提前返回
            // **换回** requireRegistered()；**只删守卫测不出来**——异常会被 sendSafely 自己吞成一条 WARN。
            return;
        }
        sendSafely(player, "preflight detail", detail.getRequestId(), new FrameEncoder() {

            @Override
            public byte[] encode() throws IOException {
                return BlueprintPlacementProtocol.encodePreflightDetail(detail);
            }
        });
    }

    /**
     * 服务端中止被拒（S2C，控制域）。
     *
     * @param player   接收玩家
     * @param rejected 被拒载荷
     */
    public static void sendCancelRejected(EntityPlayerMP player, CancelRejected rejected) {
        if (player == null || rejected == null) {
            return;
        }
        requireRegistered();
        sendSafely(player, "cancel rejection", rejected.getRequestId(), new FrameEncoder() {

            @Override
            public byte[] encode() throws IOException {
                return BlueprintPlacementProtocol.encodeCancelRejected(rejected);
            }
        });
    }

    /**
     * 服务端阶段内进度（S2C，realtime，可丢弃）。
     *
     * @param player   接收玩家
     * @param progress 进度
     */
    public static void sendProgress(EntityPlayerMP player, Progress progress) {
        if (player == null || progress == null || progressChannel == null) {
            return;
        }
        try {
            byte[] payload = BlueprintPlacementProtocol.encodeProgressPayload(progress);
            progressChannel.toPlayer(player)
                .sendFrame(
                    progress.getRequestId(),
                    nextProgressSequence(),
                    System.currentTimeMillis(),
                    payload);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn(
                "Could not send blueprint placement progress for " + progress.getRequestId(),
                failure);
        }
    }

    /**
     * 客户端提交本机愿意发送的蓝图字节上限（C2S）。
     *
     * <p>当前连接未就绪时 UILib 发送路径会抛运行时异常，调用方按「未提交」处理并重试。</p>
     *
     * @param requestedMaxBytes 客户端意愿上限（字节）
     */
    public static void sendLimitRequest(int requestedMaxBytes) {
        requireRegistered();
        try {
            channel.toServer().sendBinary(BlueprintPlacementProtocol.encodeLimitRequest(requestedMaxBytes));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not encode blueprint limit request", exception);
        }
    }

    /**
     * 服务端回发夹取后的生效上限（S2C）。
     *
     * @param player            接收玩家
     * @param effectiveMaxBytes 生效上限（字节）
     */
    public static void sendLimitResult(EntityPlayerMP player, int effectiveMaxBytes) {
        if (player == null || channel == null) {
            // 下发失败不该影响服务端运行态的推进（对齐 Qz-Miner 的 sendAcceptedConfig 静默返回形态）
            return;
        }
        try {
            channel.toPlayer(player)
                .sendBinary(BlueprintPlacementProtocol.encodeLimitResult(effectiveMaxBytes));
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn(
                "Could not send blueprint limit result " + effectiveMaxBytes + " to " + player.getCommandSenderName(),
                failure);
        }
    }

    private static void handleInbound(NetMessage message, NetReceiveContext context) {
        if (message == null || context == null || !message.getContentType().isBinary()) {
            QzArchitect.LOG.warn("Discarding non-binary Architect placement message");
            return;
        }
        final byte[] frame = message.getBody().getBytes();
        final NetSide side = context.getSide();
        final Object sender = context.getSenderPlayer();
        context.runOnMainThread(new Runnable() {

            @Override
            public void run() {
                dispatchOnMainThread(frame, side, sender);
            }
        });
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

    private static void dispatchProgress(byte[] payload) {
        try {
            Progress progress = BlueprintPlacementProtocol.decodeProgressPayload(payload);
            QzArchitect.proxy.onPlacementProgress(
                progress.getRequestId(),
                progress.getStage(),
                progress.getDone(),
                progress.getTotal());
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Discarding invalid Architect placement progress frame", failure);
        }
    }

    private static void dispatchOnMainThread(byte[] frame, NetSide side, Object sender) {
        try {
            int kind = BlueprintPlacementProtocol.messageKind(frame);
            if (side == NetSide.SERVER && kind == BlueprintPlacementProtocol.KIND_JOB_REQUEST) {
                if (!(sender instanceof EntityPlayerMP)) {
                    QzArchitect.LOG.warn("Discarding placement request without EntityPlayerMP sender");
                    return;
                }
                EntityPlayerMP requester = (EntityPlayerMP) sender;
                ServerBlueprintPlacementManager.getInstance()
                    .submit(
                        requester,
                        BlueprintPlacementProtocol.decodeRequest(frame),
                        result -> sendResult(requester, result));
                return;
            }
            if (side == NetSide.SERVER && kind == BlueprintPlacementProtocol.KIND_CONTROL_CANCEL) {
                if (!(sender instanceof EntityPlayerMP)) {
                    QzArchitect.LOG.warn("Discarding placement cancel without EntityPlayerMP sender");
                    return;
                }
                EntityPlayerMP requester = (EntityPlayerMP) sender;
                ServerBlueprintPlacementManager.getInstance()
                    .cancel(
                        requester,
                        BlueprintPlacementProtocol.decodeCancel(frame),
                        rejected -> sendCancelRejected(requester, rejected));
                return;
            }
            if (side == NetSide.SERVER && kind == BlueprintPlacementProtocol.KIND_LIMIT_REQUEST) {
                if (!(sender instanceof EntityPlayerMP)) {
                    QzArchitect.LOG.warn("Discarding blueprint limit request without EntityPlayerMP sender");
                    return;
                }
                ServerBlueprintLimitRegistry.getInstance()
                    .acceptRequest((EntityPlayerMP) sender, BlueprintPlacementProtocol.decodeLimitRequest(frame));
                return;
            }
            if (side == NetSide.CLIENT && kind == BlueprintPlacementProtocol.KIND_JOB_ACCEPTED) {
                Accepted accepted = BlueprintPlacementProtocol.decodeAccepted(frame);
                QzArchitect.proxy.onPlacementAccepted(accepted.getRequestId());
                return;
            }
            if (side == NetSide.CLIENT && kind == BlueprintPlacementProtocol.KIND_JOB_RESULT) {
                Result result = BlueprintPlacementProtocol.decodeResult(frame);
                QzArchitect.proxy.onPlacementResult(result);
                return;
            }
            if (side == NetSide.CLIENT && kind == BlueprintPlacementProtocol.KIND_OBSERVATION_PREFLIGHT_DETAIL) {
                PreflightDetail detail = BlueprintPlacementProtocol.decodePreflightDetail(frame);
                QzArchitect.proxy.onPlacementDetail(detail);
                return;
            }
            if (side == NetSide.CLIENT && kind == BlueprintPlacementProtocol.KIND_CONTROL_CANCEL_REJECTED) {
                CancelRejected rejected = BlueprintPlacementProtocol.decodeCancelRejected(frame);
                QzArchitect.proxy.onPlacementCancelRejected(rejected.getRequestId(), rejected.getReason());
                return;
            }
            if (side == NetSide.CLIENT && kind == BlueprintPlacementProtocol.KIND_LIMIT_RESULT) {
                QzArchitect.proxy.onBlueprintLimitResult(BlueprintPlacementProtocol.decodeLimitResult(frame));
                return;
            }
            QzArchitect.LOG.warn("Discarding placement message with invalid direction: side={} kind={}", side, kind);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Discarding invalid Architect placement message", failure);
        }
    }

    private static void sendSafely(EntityPlayerMP player, String what, long requestId, FrameEncoder encoder) {
        try {
            channel.toPlayer(player).sendBinary(encoder.encode());
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn(
                "Could not send blueprint placement " + what + " for " + requestId,
                failure);
        }
    }

    private static int nextProgressSequence() {
        return progressSequence.updateAndGet(value -> value >= Integer.MAX_VALUE ? 0 : value + 1);
    }

    private static void requireRegistered() {
        if (channel == null) {
            throw new IllegalStateException("Architect placement network channel is not registered");
        }
    }

    /** 延迟到发送点才编码，避免调用方为异常处理付出重复样板。 */
    private interface FrameEncoder {

        byte[] encode() throws IOException;
    }
}
