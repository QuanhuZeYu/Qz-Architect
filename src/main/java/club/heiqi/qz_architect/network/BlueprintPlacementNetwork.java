package club.heiqi.qz_architect.network;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.OperationRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Progress;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import club.heiqi.qz_architect.server.ServerBlueprintLimitRegistry;
import club.heiqi.qz_architect.server.ServerProjectionRegistry;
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
import net.minecraft.server.MinecraftServer;

/**
 * Side-neutral Architect projection route over the already bootstrapped Qz-UILib transport.
 *
 * <p>投影指令与回执共用一条可靠通道（{@code placement-v1}）；视图同步是同一条通道上的低频观测帧；
 * 只有建造进度走独立的 realtime 通道（{@code placement-progress-v1}）——它可丢弃、要新鲜度，
 * 不能阻塞指令帧。</p>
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

    /**
     * 客户端创建投影（C2S）。
     *
     * @param request 创建请求
     */
    public static void sendCreate(CreateRequest request) {
        requireRegistered();
        try {
            channel.toServer().sendBinary(BlueprintPlacementProtocol.encodeCreate(request));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not encode projection create request", exception);
        }
    }

    /**
     * 客户端发起投影操作（C2S）。
     *
     * @param request 操作请求
     */
    public static void sendOperation(OperationRequest request) {
        requireRegistered();
        try {
            channel.toServer().sendBinary(BlueprintPlacementProtocol.encodeOperation(request));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not encode projection operation", exception);
        }
    }

    /**
     * 服务端回执（S2C）。
     *
     * <p>回执是<b>指令域</b>帧：调用方（注册表）已在业务上做出结论，这里只负责送。送达失败不回退结论，
     * 但必须留 ERROR——否则玩家只能等客户端超时，服务端零日志。</p>
     *
     * @param player  接收玩家
     * @param receipt 回执
     */
    public static void sendReceipt(EntityPlayerMP player, Receipt receipt) {
        if (player == null || receipt == null) {
            return;
        }
        requireRegistered();
        sendSafely(player, "receipt " + receipt.getOperation() + "/" + receipt.getStatus(), new FrameEncoder() {

            @Override
            public byte[] encode() throws IOException {
                return BlueprintPlacementProtocol.encodeReceipt(receipt);
            }
        });
    }

    /**
     * 服务端投影视图同步（S2C，观测域，一对一）。
     *
     * <p>观测帧的缺失<b>不得</b>改变业务结论：通道未就绪时静默丢弃（与既有 sendLimitResult 同一条规则）。</p>
     *
     * @param player 接收玩家
     * @param view   视图
     */
    public static void sendView(EntityPlayerMP player, View view) {
        if (player == null || view == null || channel == null) {
            return;
        }
        sendSafely(player, "projection view", new FrameEncoder() {

            @Override
            public byte[] encode() throws IOException {
                return BlueprintPlacementProtocol.encodeView(view);
            }
        });
    }

    /**
     * 把投影视图广播给全部在线玩家。
     *
     * <p>权限默认开放（蓝图 §1.4），因此视图不按归属者过滤；面板上显示归属者名字由视图内容承担。</p>
     *
     * @param view 视图；调用方负责只构造一次
     */
    public static void broadcastView(View view) {
        if (view == null || channel == null) {
            return;
        }
        for (Object entry : onlinePlayers()) {
            sendView((EntityPlayerMP) entry, view);
        }
    }

    /**
     * @return 当前在线玩家列表；服务端未就绪时返回空列表（观测帧宁可不发，也不能抛）
     */
    private static List<EntityPlayerMP> onlinePlayers() {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || server.getConfigurationManager() == null) {
            return java.util.Collections.emptyList();
        }
        List<EntityPlayerMP> players = new ArrayList<EntityPlayerMP>();
        for (Object entry : server.getConfigurationManager().playerEntityList) {
            if (entry instanceof EntityPlayerMP) {
                players.add((EntityPlayerMP) entry);
            }
        }
        return players;
    }

    /**
     * 把建造进度广播给全部在线玩家。
     *
     * <p>与视图同步同一条理由：权限默认开放，进度不是归属者的私有读数；多投影并存时，
     * 每帧都带投影 id，客户端据此把进度画到正确的投影上（见 {@code Progress}）。</p>
     *
     * @param progress 进度
     */
    public static void broadcastProgress(Progress progress) {
        if (progress == null || progressChannel == null) {
            return;
        }
        for (Object entry : onlinePlayers()) {
            sendProgress((EntityPlayerMP) entry, progress);
        }
    }

    /**
     * 服务端建造进度（S2C，realtime，可丢弃）。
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
                    progress.getProjectionId(),
                    nextProgressSequence(),
                    System.currentTimeMillis(),
                    payload);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn(
                "Could not send blueprint projection progress for " + progress.getProjectionId(),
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
            QzArchitect.LOG.warn("Discarding non-binary Architect projection message");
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
            QzArchitect.proxy.onProjectionProgress(
                progress.getProjectionId(),
                progress.getDone(),
                progress.getTotal());
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Discarding invalid Architect projection progress frame", failure);
        }
    }

    private static void dispatchOnMainThread(byte[] frame, NetSide side, Object sender) {
        try {
            int kind = BlueprintPlacementProtocol.messageKind(frame);
            if (side == NetSide.SERVER && kind == BlueprintPlacementProtocol.KIND_PROJECTION_CREATE) {
                if (!(sender instanceof EntityPlayerMP)) {
                    QzArchitect.LOG.warn("Discarding projection create without EntityPlayerMP sender");
                    return;
                }
                final EntityPlayerMP requester = (EntityPlayerMP) sender;
                ServerProjectionRegistry.getInstance()
                    .create(requester, BlueprintPlacementProtocol.decodeCreate(frame), receipt -> sendReceipt(requester, receipt));
                return;
            }
            if (side == NetSide.SERVER && kind == BlueprintPlacementProtocol.KIND_PROJECTION_OPERATION) {
                if (!(sender instanceof EntityPlayerMP)) {
                    QzArchitect.LOG.warn("Discarding projection operation without EntityPlayerMP sender");
                    return;
                }
                final EntityPlayerMP requester = (EntityPlayerMP) sender;
                ServerProjectionRegistry.getInstance()
                    .operate(requester, BlueprintPlacementProtocol.decodeOperation(frame), receipt -> sendReceipt(requester, receipt));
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
            if (side == NetSide.CLIENT && kind == BlueprintPlacementProtocol.KIND_PROJECTION_RECEIPT) {
                QzArchitect.proxy.onProjectionReceipt(BlueprintPlacementProtocol.decodeReceipt(frame));
                return;
            }
            if (side == NetSide.CLIENT && kind == BlueprintPlacementProtocol.KIND_PROJECTION_VIEW) {
                QzArchitect.proxy.onProjectionView(BlueprintPlacementProtocol.decodeView(frame));
                return;
            }
            if (side == NetSide.CLIENT && kind == BlueprintPlacementProtocol.KIND_LIMIT_RESULT) {
                QzArchitect.proxy.onBlueprintLimitResult(BlueprintPlacementProtocol.decodeLimitResult(frame));
                return;
            }
            QzArchitect.LOG.warn("Discarding projection message with invalid direction: side={} kind={}", side, kind);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Discarding invalid Architect projection message", failure);
        }
    }

    private static void sendSafely(EntityPlayerMP player, String what, FrameEncoder encoder) {
        try {
            channel.toPlayer(player).sendBinary(encoder.encode());
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not send blueprint projection " + what, failure);
        }
    }

    private static int nextProgressSequence() {
        return progressSequence.updateAndGet(value -> value >= Integer.MAX_VALUE ? 0 : value + 1);
    }

    private static void requireRegistered() {
        if (channel == null) {
            throw new IllegalStateException("Architect projection network channel is not registered");
        }
    }

    /** 延迟到发送点才编码，避免调用方为异常处理付出重复样板。 */
    private interface FrameEncoder {

        byte[] encode() throws IOException;
    }
}
