package club.heiqi.qz_architect.network;

import java.io.IOException;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Result;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.server.ServerBlueprintPlacementManager;
import club.heiqi.uilib.net.api.NetChannel;
import club.heiqi.uilib.net.api.NetChannelId;
import club.heiqi.uilib.net.api.NetMessage;
import club.heiqi.uilib.net.api.NetReceiveContext;
import club.heiqi.uilib.net.api.NetService;
import club.heiqi.uilib.net.transport.NetSide;
import net.minecraft.entity.player.EntityPlayerMP;

/** Side-neutral Architect placement route over the already bootstrapped Qz-UILib transport. */
public final class BlueprintPlacementNetwork {

    private static NetChannel channel;

    private BlueprintPlacementNetwork() {}

    public static synchronized void register() {
        if (channel != null) {
            return;
        }
        channel = NetService.getInstance()
            .channel(NetChannelId.of(QzArchitect.MODID, "placement-v1"))
            .onReceive(new NetChannel.NetChannelHandler() {

                @Override
                public void onReceive(NetMessage message, NetReceiveContext context) {
                    handleInbound(message, context);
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

    public static void sendResult(EntityPlayerMP player, long requestId, Status status, long changedBlocks) {
        if (player == null) {
            return;
        }
        requireRegistered();
        try {
            channel.toPlayer(player)
                .sendBinary(BlueprintPlacementProtocol.encodeResult(new Result(requestId, status, changedBlocks)));
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Could not send blueprint placement result " + status + " for " + requestId, failure);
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

    private static void dispatchOnMainThread(byte[] frame, NetSide side, Object sender) {
        try {
            int kind = BlueprintPlacementProtocol.messageKind(frame);
            if (side == NetSide.SERVER && kind == BlueprintPlacementProtocol.KIND_REQUEST) {
                if (!(sender instanceof EntityPlayerMP)) {
                    QzArchitect.LOG.warn("Discarding placement request without EntityPlayerMP sender");
                    return;
                }
                ServerBlueprintPlacementManager.getInstance()
                    .submit((EntityPlayerMP) sender, BlueprintPlacementProtocol.decodeRequest(frame));
                return;
            }
            if (side == NetSide.CLIENT && kind == BlueprintPlacementProtocol.KIND_RESULT) {
                Result result = BlueprintPlacementProtocol.decodeResult(frame);
                QzArchitect.proxy.onPlacementResult(
                    result.getRequestId(), result.getStatus().getCode(), result.getChangedBlocks());
                return;
            }
            QzArchitect.LOG.warn("Discarding placement message with invalid direction: side={} kind={}", side, kind);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Discarding invalid Architect placement message", failure);
        }
    }

    private static void requireRegistered() {
        if (channel == null) {
            throw new IllegalStateException("Architect placement network channel is not registered");
        }
    }
}
