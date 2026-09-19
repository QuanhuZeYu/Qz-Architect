package club.heiqi.qz_architect.network;

import java.io.IOException;
import java.time.Duration;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager;
import club.heiqi.uilib.net.api.NetBody;
import club.heiqi.uilib.net.api.NetEndpointId;
import club.heiqi.uilib.net.api.NetRequest;
import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;
import club.heiqi.uilib.net.api.NetResponse;
import club.heiqi.uilib.net.api.NetService;
import club.heiqi.uilib.net.api.NetStreamCall;
import club.heiqi.uilib.net.api.NetStreamEndpoint;
import club.heiqi.uilib.net.transport.NetSide;
import net.minecraft.entity.player.EntityPlayerMP;

/** C2S capture request and streamed S2C authoritative QZBP response. */
public final class BlueprintCaptureNetwork {

    private static final long STREAM_API_MAX_BYTES = 1L << 30;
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

    public static CaptureCall request(Request request, final Completion completion) {
        if (endpoint == null) {
            throw new IllegalStateException("Architect capture stream endpoint is not registered");
        }
        final long requestId = request.getRequestId();
        final NetStreamCall call;
        try {
            call = endpoint.call(NetRequest.binary(BlueprintCaptureProtocol.encodeRequest(request)));
        } catch (IOException failure) {
            throw new IllegalStateException("Could not encode capture request", failure);
        }
        call.future().whenCompleteAsync((response, failure) -> {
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
                fetchShard(metadata, 0, assembledBuffer(metadata), completion);
            } catch (IOException | RuntimeException invalidResponse) {
                completion.complete(requestId, Status.NETWORK_FAILED, null, invalidResponse);
            }
        }, NetService.mainThreadExecutor(NetSide.CLIENT));
        return new CaptureCall() {

            @Override
            public boolean cancel() {
                return call.cancel();
            }
        };
    }

    /**
     * 组装缓冲：QZBP header 在前，其后逐片追加 cell 字节（S7-3）。
     *
     * <p>整份字节不再一次送达——用户 2026-09-19 裁定「每片一次 request/response」；全部片到齐后
     * 按元数据里的整份摘要（SHA-256）做整体校验，不一致整体丢弃，不产出半成品档案。</p>
     */
    private static java.io.ByteArrayOutputStream assembledBuffer(
        BlueprintCaptureProtocol.CaptureMetadata metadata) {
        java.io.ByteArrayOutputStream assembled = new java.io.ByteArrayOutputStream();
        byte[] headerBytes = metadata.getHeaderBytes();
        assembled.write(headerBytes, 0, headerBytes.length);
        return assembled;
    }

    /**
     * 拉取第 {@code shardIndex} 片；到齐后整体校验并回报。
     *
     * <p>片级重传与退避、断点续收属 S7-4；本批先把"逐片 + 组装 + 整体校验"跑通。任一环节失败都
     * 以 {@code NETWORK_FAILED} 收口，不把半成品交给上层。</p>
     */
    private static void fetchShard(
        final BlueprintCaptureProtocol.CaptureMetadata metadata,
        final int shardIndex,
        final java.io.ByteArrayOutputStream assembled,
        final Completion completion) {
        final long requestId = metadata.getRequestId();
        if (shardIndex >= metadata.getShardCount()) {
            byte[] bytes = assembled.toByteArray();
            if (!java.util.Arrays.equals(sha256(bytes), metadata.getDigest())) {
                completion.complete(requestId, Status.NETWORK_FAILED, null,
                    new IOException("Assembled blueprint digest does not match"));
                return;
            }
            completion.complete(requestId, Status.SUCCESS, bytes, null);
            return;
        }
        final NetStreamCall shardCall;
        try {
            shardCall = endpoint.call(NetRequest.binary(BlueprintCaptureProtocol.encodeShardRequest(
                new BlueprintCaptureProtocol.ShardRequest(requestId, shardIndex))));
        } catch (IOException failure) {
            completion.complete(requestId, Status.NETWORK_FAILED, null, failure);
            return;
        }
        shardCall.future().whenCompleteAsync((response, failure) -> {
            if (failure != null) {
                completion.complete(requestId, Status.NETWORK_FAILED, null, failure);
                return;
            }
            try {
                if (!response.isOk() || !response.getContentType().isBinary()) {
                    completion.complete(requestId, Status.NETWORK_FAILED, null,
                        new IOException("Capture shard " + shardIndex + " was rejected"));
                    return;
                }
                byte[] payload = ShardHeader.payloadOf(response.getBody().getBytes());
                assembled.write(payload, 0, payload.length);
            } catch (IOException | RuntimeException invalidShard) {
                completion.complete(requestId, Status.NETWORK_FAILED, null, invalidShard);
                return;
            }
            fetchShard(metadata, shardIndex + 1, assembled, completion);
        }, NetService.mainThreadExecutor(NetSide.CLIENT));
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
