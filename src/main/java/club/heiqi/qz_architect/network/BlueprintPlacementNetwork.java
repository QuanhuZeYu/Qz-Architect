package club.heiqi.qz_architect.network;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateIntent;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.OperationRequest;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ShardFrame;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.UploadStatus;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionInvalidation;
import club.heiqi.qz_architect.server.ObservationInvalidation;
import club.heiqi.qz_architect.server.ServerBlueprintLimitRegistry;
import club.heiqi.qz_architect.server.ServerProjectionRegistry;
import club.heiqi.qz_architect.server.ServerSessionRegistry;
import club.heiqi.qz_architect.server.ServerUploadInbox;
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
    private static volatile ServerUploadInbox<EntityPlayerMP> uploadInbox;
    private static volatile Path uploadRoot;

    /** 收件箱的回发端口：把"回状态 / 交付 / 拒绝"接到本类的通道与业务注册表上。 */
    private static final ServerUploadInbox.Uplink<EntityPlayerMP> UPLINK =
        new ServerUploadInbox.Uplink<EntityPlayerMP>() {

        @Override
        public String ownerOf(EntityPlayerMP player) {
            // 用 UUID 而不是显示名：改名会让同一个人变成两个身份键，而仓内投影归属与限额注册表
            // 一律以 getUniqueID() 为键（对齐既有约定）。
            return player.getUniqueID().toString();
        }

        @Override
        public int effectiveLimitBytes(EntityPlayerMP player) {
            // 与创建受理同一条判据，只提前到收字节之前——否则客户端会白传完整份字节才被服务端拒
            return ServerBlueprintLimitRegistry.getInstance().effectiveLimitFor(player);
        }

        @Override
        public void status(EntityPlayerMP player, UploadStatus status) {
            sendUploadStatus(player, status);
        }

        @Override
        public void deliver(EntityPlayerMP player, CreateRequest request) {
            ServerProjectionRegistry.getInstance()
                .create(player, request, receipt -> sendReceipt(player, receipt));
        }

        @Override
        public void reject(EntityPlayerMP player, long requestId, Status status) {
            sendReceipt(player, Receipt.created(status, 0L, requestId));
        }
    };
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
     * 客户端提交创建<b>意图</b>（C2S）：只有放置参数与内容标识，没有蓝图字节。
     *
     * <p>字节走 {@link #sendShard}。2026-09-20 实机日志实证：整包发送 27,047,028 字节撞上 UILib 普通逻辑
     * 消息的 16 MiB 上限，{@code requireLogicalMessageSize} 抛
     * {@code IllegalArgumentException}，提交当场失败（日志里是
     * {@code [ERROR] Could not send the projection create request} 加那条异常——它被
     * {@code submitPlacement} 的 catch 接住了，<b>没有</b>崩客户端）。这条路径因此不再有"帧有多大"
     * 这个概念——它恒为百字节量级。</p>
     *
     * @param intent 创建意图
     */
    public static void sendCreateIntent(CreateIntent intent) {
        requireRegistered();
        try {
            channel.toServer().sendBinary(BlueprintPlacementProtocol.encodeCreate(intent));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not encode projection create intent", exception);
        }
    }

    /**
     * 客户端送达一片蓝图字节（C2S）。
     *
     * @param shard 分片
     */
    public static void sendShard(ShardFrame shard) {
        requireRegistered();
        try {
            channel.toServer().sendBinary(BlueprintPlacementProtocol.encodeShard(shard));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not encode a blueprint upload shard", exception);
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
     * 服务端回发一次上传的答复（S2C）。
     *
     * <p>这是<b>传输控制</b>帧：丢一次只会让客户端多等一轮重发 begin，不改变任何业务结论，因此与视图同步
     * 同一条规则——通道没就绪就静默丢弃。</p>
     *
     * @param player 接收玩家
     * @param status 上传答复
     */
    public static void sendUploadStatus(EntityPlayerMP player, UploadStatus status) {
        if (player == null || status == null || channel == null) {
            return;
        }
        sendSafely(player, "upload status", new FrameEncoder() {

            @Override
            public byte[] encode() throws IOException {
                return BlueprintPlacementProtocol.encodeUploadStatus(status);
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

    /** 服务端向一个已绑定连接代的玩家发送局部观察失效。 */
    public static void sendInvalidation(EntityPlayerMP player, ObservationInvalidation invalidation) {
        if (player == null || invalidation == null || channel == null
            || invalidation.getConnectionEpoch() <= 0L) return;
        sendSafely(player, "projection invalidation", new FrameEncoder() {
            @Override
            public byte[] encode() throws IOException {
                return BlueprintPlacementProtocol.encodeInvalidation(toWireInvalidation(invalidation));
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
     * 每帧都带运行身份（世代 + 投影 + 操作 + 批次），客户端据此把进度画到正确的运行上
     * （见 {@code RunSnapshot}）。</p>
     *
     * @param snapshot 运行快照
     */
    public static void broadcastProgress(RunSnapshot snapshot) {
        if (snapshot == null || progressChannel == null) {
            return;
        }
        for (Object entry : onlinePlayers()) {
            sendProgress((EntityPlayerMP) entry, snapshot);
        }
    }

    /**
     * 服务端建造进度（S2C，realtime，可丢弃）。
     *
     * @param player   接收玩家
     * @param snapshot 运行快照
     */
    public static void sendProgress(EntityPlayerMP player, RunSnapshot snapshot) {
        if (player == null || snapshot == null || progressChannel == null) {
            return;
        }
        long projectionId = snapshot.getIdentity().getProjectionId();
        try {
            byte[] payload = BlueprintPlacementProtocol.encodeProgressPayload(snapshot);
            progressChannel.toPlayer(player)
                .sendFrame(projectionId, nextProgressSequence(), System.currentTimeMillis(), payload);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn(
                "Could not send blueprint projection progress for " + projectionId, failure);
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

    /** 客户端会话代号：重连/换世界后，上一会话排队进主线程的入站任务必须作废。 */
    private static final SessionEpochs clientSession = new SessionEpochs();

    /**
     * 会话换代：由连接生命周期（换世界、断线、玩家登出/登入）调用。
     *
     * <p>上游 {@code NetReceiveContext} 不提供会话标识，所以换代只能由业务仓显式推进；
     * 换代之后，上一会话排队进主线程的任务在<b>执行前</b>被丢弃，不会污染新会话的观察水位。
     * 服务端按玩家持有会话代号（{@link ServerSessionRegistry}），登出即作废。</p>
     */
    public static void advanceClientSession() {
        clientSession.advance();
    }

    /**
     * 客户端声明本端内容能力（C2S），每个连接至少一次；服务端据此协商并决定是否受理创建。
     *
     * <p>清单与服务端同一构造：两端各自以本进程冻结的规则快照声明，环境事实当前没有运行期来源，
     * 如实声明为未知（未知不是通配符，协商也不以它放行）。</p>
     */
    public static void sendCapabilityDeclaration() {
        requireRegistered();
        try {
            channel.toServer().sendBinary(BlueprintPlacementProtocol.encodeCapabilityDeclaration(
                CapabilityManifest.serverCapabilities(EnvironmentManifest.unknown(), MinecraftContributions.snapshot())));
        } catch (IOException exception) {
            throw new IllegalStateException("Could not encode the capability declaration", exception);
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
        final SessionGuard guard = captureSession(side, sender);
        context.runOnMainThread(new Runnable() {

            @Override
            public void run() {
                if (!guard.isCurrent()) {
                    QzArchitect.LOG.warn("Discarding inbound frame queued by a previous session");
                    return;
                }
                dispatchOnMainThread(frame, side, sender);
            }
        });
    }

    private static void handleProgress(NetRealtimeMessage message, NetReceiveContext context) {
        if (message == null || context == null) {
            return;
        }
        final byte[] payload = message.getPayload();
        final int sequence = message.getSequence();
        final SessionGuard guard = captureSession(context.getSide(), context.getSenderPlayer());
        context.runOnMainThread(new Runnable() {

            @Override
            public void run() {
                if (!guard.isCurrent()) {
                    return;
                }
                dispatchProgress(payload, sequence);
            }
        });
    }

    /**
     * 在网络线程捕获发送方当前会话代号。
     *
     * <p>服务端按发送玩家取代号；没有玩家身份的服务端帧在分发处本就被丢弃，这里不为它建会话。</p>
     */
    private static SessionGuard captureSession(NetSide side, Object sender) {
        if (side != NetSide.SERVER) {
            final ConnectionEpoch epoch = clientSession.current();
            return () -> clientSession.isCurrent(epoch);
        }
        if (!(sender instanceof EntityPlayerMP)) {
            return () -> true;
        }
        final UUID player = ((EntityPlayerMP) sender).getUniqueID();
        if (player == null) {
            return () -> true;
        }
        // 会话已属于同一玩家的另一个实例（旧连接的迟到帧）时代号为 null，isCurrent 必然为假，帧被丢弃
        final ConnectionEpoch epoch = ServerSessionRegistry.getInstance().epochOf(player, sender);
        return () -> ServerSessionRegistry.getInstance().isCurrent(player, epoch);
    }

    /** 入站任务执行前的会话校验。 */
    private interface SessionGuard {

        boolean isCurrent();
    }

    private static void dispatchProgress(byte[] payload, int sequence) {
        try {
            RunSnapshot snapshot = BlueprintPlacementProtocol.decodeProgressPayload(payload);
            QzArchitect.proxy.onProjectionProgress(snapshot, sequence);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Discarding invalid Architect projection progress frame", failure);
        }
    }

    private static ProjectionInvalidation toWireInvalidation(ObservationInvalidation invalidation) {
        ProjectionInvalidation.InvalidationReason reason = ProjectionInvalidation.InvalidationReason.valueOf(
            invalidation.getReason().name());
        if (invalidation.isProjectionInvalidation()) {
            return ProjectionInvalidation.projection(invalidation.getProjectionId(), invalidation.getDimension(),
                reason, invalidation.getSequence(), invalidation.getConnectionEpoch());
        }
        if (invalidation.isChunkInvalidation()) {
            return ProjectionInvalidation.chunk(invalidation.getProjectionId(), invalidation.getDimension(),
                invalidation.getChunk().getX(), invalidation.getChunk().getZ(), reason,
                invalidation.getSequence(), invalidation.getConnectionEpoch());
        }
        return ProjectionInvalidation.cell(invalidation.getProjectionId(), invalidation.getDimension(),
            invalidation.getCell().getX(), invalidation.getCell().getY(), invalidation.getCell().getZ(), reason,
            invalidation.getSequence(), invalidation.getConnectionEpoch());
    }

    private static ObservationInvalidation fromWireInvalidation(ProjectionInvalidation invalidation) {
        ObservationInvalidation.InvalidationReason reason = ObservationInvalidation.InvalidationReason.valueOf(
            invalidation.getReason().name());
        ObservationInvalidation result;
        if (invalidation.getScope() == ProjectionInvalidation.Scope.PROJECTION) {
            result = ObservationInvalidation.projection(invalidation.getProjectionId(), invalidation.getDimension(),
                reason, invalidation.getSequence());
        } else if (invalidation.getScope() == ProjectionInvalidation.Scope.CHUNK) {
            result = ObservationInvalidation.chunk(invalidation.getProjectionId(),
                new ObservationInvalidation.ChunkPos(invalidation.getDimension(), invalidation.getChunkX(),
                    invalidation.getChunkZ()), reason, invalidation.getSequence());
        } else {
            result = ObservationInvalidation.cell(invalidation.getProjectionId(),
                new ObservationInvalidation.CellKey(invalidation.getDimension(), invalidation.getCellX(),
                    invalidation.getCellY(), invalidation.getCellZ()), reason, invalidation.getSequence());
        }
        return result.forConnection(invalidation.getConnectionEpoch());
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
                final CreateIntent intent = BlueprintPlacementProtocol.decodeCreate(frame);
                String refusal = ServerSessionRegistry.getInstance().refusal(requester.getUniqueID());
                if (refusal != null) {
                    // 能力未协商通过：内容语义两端不一致时受理创建就是在猜，拒绝并保留原因
                    QzArchitect.LOG.warn("Refusing projection create from {}: {}",
                        requester.getCommandSenderName(), refusal);
                    sendReceipt(requester, Receipt.created(Status.CAPABILITY_REJECTED, 0L, intent.getRequestId()));
                    return;
                }
                final ServerUploadInbox<EntityPlayerMP> inbox = uploadInbox();
                if (inbox == null) {
                    // 世界目录都定位不到（服务端还没起来 / 存档目录不可用）：受理就是撒谎，只能当场拒绝
                    sendReceipt(
                        requester, Receipt.created(Status.SERVER_STORAGE_UNAVAILABLE, 0L, intent.getRequestId()));
                    return;
                }
                inbox.begin(requester, intent);
                return;
            }
            if (side == NetSide.SERVER && kind == BlueprintPlacementProtocol.KIND_UPLOAD_SHARD) {
                if (!(sender instanceof EntityPlayerMP)) {
                    QzArchitect.LOG.warn("Discarding blueprint upload shard without EntityPlayerMP sender");
                    return;
                }
                final ShardFrame shard = BlueprintPlacementProtocol.decodeShard(frame);
                final ServerUploadInbox<EntityPlayerMP> inbox = uploadInbox();
                if (inbox == null) {
                    return;
                }
                inbox.acceptShard((EntityPlayerMP) sender, shard);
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
            if (side == NetSide.SERVER && kind == BlueprintPlacementProtocol.KIND_CAPABILITY_DECLARE) {
                if (!(sender instanceof EntityPlayerMP) || ((EntityPlayerMP) sender).getUniqueID() == null) {
                    QzArchitect.LOG.warn("Discarding capability declaration without a player identity");
                    return;
                }
                ServerSessionRegistry.getInstance().declare(((EntityPlayerMP) sender).getUniqueID(),
                    BlueprintPlacementProtocol.decodeCapabilityDeclaration(frame));
                return;
            }
            if (side == NetSide.CLIENT && kind == BlueprintPlacementProtocol.KIND_PROJECTION_RECEIPT) {
                QzArchitect.proxy.onProjectionReceipt(BlueprintPlacementProtocol.decodeReceipt(frame));
                return;
            }
            if (side == NetSide.CLIENT && kind == BlueprintPlacementProtocol.KIND_PROJECTION_INVALIDATION) {
                try {
                    QzArchitect.proxy.onProjectionInvalidation(fromWireInvalidation(
                        BlueprintPlacementProtocol.decodeInvalidation(frame)));
                } catch (IOException | RuntimeException failure) {
                    QzArchitect.LOG.warn("Discarding invalid Architect projection invalidation frame", failure);
                }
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
            if (side == NetSide.CLIENT && kind == BlueprintPlacementProtocol.KIND_UPLOAD_STATUS) {
                QzArchitect.proxy.onBlueprintUploadStatus(BlueprintPlacementProtocol.decodeUploadStatus(frame));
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

    /**
     * 收件箱是<b>惰性</b>建的：它的根目录来自世界目录，而世界目录在服务端起来之前不存在。
     *
     * @return 收件箱；世界目录不可用时返回 null（调用方按"服务端侧不可用"处理）
     */
    private static synchronized ServerUploadInbox<EntityPlayerMP> uploadInbox() {
        Path worldDirectory = worldDirectory();
        if (worldDirectory == null) {
            return null;
        }
        Path root = worldDirectory.resolve(QzArchitect.MODID).resolve("upload-cache");
        // 根目录要比较而不是"建一次就永久记住"：单机换存档后世界目录会变，继续用旧收件箱
        // 会在旧世界的目录里重新 createDirectories，缓存与在途会话都落在已经不该写的位置。
        // 对齐 ServerBlueprintLibrary「root 变了就重建」的既有约定。
        ServerUploadInbox<EntityPlayerMP> inbox = uploadInbox;
        if (inbox != null && root.equals(uploadRoot)) {
            return inbox;
        }
        inbox = ServerUploadInbox.open(root, UPLINK);
        uploadInbox = inbox;
        uploadRoot = root;
        return inbox;
    }

    private static Path worldDirectory() {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || server.worldServers == null || server.worldServers.length == 0) {
            return null;
        }
        try {
            return server.worldServers[0].getSaveHandler().getWorldDirectory().toPath();
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Could not locate the world directory for blueprint uploads", failure);
            return null;
        }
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
