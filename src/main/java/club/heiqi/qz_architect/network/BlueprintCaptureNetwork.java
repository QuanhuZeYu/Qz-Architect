package club.heiqi.qz_architect.network;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.library.BlueprintEntry;
import club.heiqi.qz_architect.client.capture.CaptureReception;
import club.heiqi.qz_architect.client.capture.ShardReceptionDriver;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyProgress;
import net.minecraft.entity.player.EntityPlayerMP;

/**
 * 捕获请求与元数据回执的 Forge 接入；事务始终由服务端主线程管理器裁定。
 * 业务片的缺片补齐、CRC / 整体摘要、暂存续收和取消仍由 ShardReceptionDriver / CaptureReception 管理。
 */
public final class BlueprintCaptureNetwork {

    private static boolean registered;
    private static final AtomicInteger progressSequence = new AtomicInteger();

    private BlueprintCaptureNetwork() {}

    public static synchronized void register() {
        if (registered) return;
        ArchitectTransport.registerRequest(ArchitectTransport.Route.CAPTURE, BlueprintCaptureNetwork::handleRequest);
        ArchitectTransport.registerReadings(ArchitectTransport.Route.CAPTURE_PROGRESS,
            (payload, sequence) -> dispatchProgress(payload));
        registered = true;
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
        if (player == null || progress == null || !registered) {
            return;
        }
        try {
            ArchitectTransport.sendReading(ArchitectTransport.Route.CAPTURE_PROGRESS, player,
                progress.getRequestId(), nextProgressSequence(), BlueprintCaptureProtocol.encodeProgressPayload(progress));
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn(
                "Could not send capture supply progress for request " + progress.getRequestId(), failure);
        }
    }

    /**
     * 发起一次服务端权威捕获（S7-3 / S7-4）。
     *
     * <p><b>接收侧是「暂存会话 + 缺片补齐」而不是一次性拼装</b>：片一旦收到就落进 {@code gameDirectory}
     * 下的暂存目录（{@link CaptureReception}），同一蓝图 id 重开会从已落盘的片重建进度，只请求缺失片；
     * 片级失败按 {@link QzArchitectClientConfig#shardRetryPolicy()} 退避重试。</p>
     *
     * <p><b>收口语义</b>：全部片到齐 → 整体摘要（SHA-256）校验 → 通过才交付整份字节并删除暂存；摘要不符
     * 或拼接失败 → 暂存整体丢弃，绝不交付半成品；重试用尽 → 保留暂存（同一蓝图 id 可续收），以
     * {@code NETWORK_FAILED} 收口。</p>
     *
     * @param request       捕获请求
     * @param gameDirectory 客户端游戏目录（暂存会话落在其 {@code qz_architect/capture-pending} 下）
     * @param progress      下载进度回调（{@code null} = 不关心）；身份是服务端给的蓝图 id
     * @param completion    终态回调
     * @return 可取消句柄；在线显式取消停止在途与后续请求并删除暂存，断线时保留暂存供续收
     */
    public static CaptureCall request(
        Request request, File gameDirectory, final Progress progress, final Completion completion) {
        if (!registered) {
            throw new IllegalStateException("Architect capture network is not registered");
        }
        if (gameDirectory == null) {
            throw new IllegalArgumentException("gameDirectory must not be null");
        }
        final ArchitectTransport.Call call;
        try {
            call = ArchitectTransport.call(ArchitectTransport.Route.CAPTURE,
                BlueprintCaptureProtocol.encodeRequest(request), ArchitectTransport.REQUEST_TIMEOUT_MILLIS,
                CaptureDownloadBudget.metadataLimit());
        } catch (IOException failure) {
            throw new IllegalStateException("Could not encode capture request", failure);
        }
        return CaptureDownloadSession.start(request.getRequestId(), gameDirectory, call, progress, completion);
    }

    /** 供给读数只从主线程交给 proxy；畸形载荷不进入 UI 状态。 */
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

    private static void handleRequest(byte[] frame, final ArchitectTransport.RequestContext context) {
        final Request decoded;
        try {
            decoded = BlueprintCaptureProtocol.decodeRequest(frame);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Discarding invalid Architect capture request", failure);
            replyFailure(context, Status.INVALID_REQUEST);
            return;
        }
        EntityPlayerMP sender = context.player();
        if (sender == null) {
            replyFailure(context, Status.OWNER_ONLY);
            return;
        }
        ServerBlueprintCaptureManager.getInstance().submit(sender, decoded, context::isCancelled, result -> {
            try {
                if (result.getStatus() == Status.SUCCESS) {
                    BlueprintEntry entry = ServerBlueprintCaptureManager.getInstance().storedEntry();
                    if (entry == null) {
                        replyFailure(context, Status.CAPTURE_FAILED);
                        return;
                    }
                    context.reply(BlueprintCaptureProtocol.encodeMetadata(new BlueprintCaptureProtocol.CaptureMetadata(
                        decoded.getRequestId(), entry.id(), entry.shardCount(), entry.digestBytes(), entry.headerBytes())));
                } else {
                    replyFailure(context, result.getStatus(), result.getDetail());
                }
            } catch (IOException | RuntimeException failure) {
                QzArchitect.LOG.error("Could not reply to server-authoritative capture " + decoded.getRequestId(), failure);
                failContext(context, failure);
            }
        });
    }

    private static void replyFailure(ArchitectTransport.RequestContext context, Status status) {
        replyFailure(context, status, ResultDetail.none());
    }

    private static void replyFailure(ArchitectTransport.RequestContext context, Status status, ResultDetail detail) {
        try {
            context.reject(BlueprintCaptureProtocol.errorCode(status), BlueprintCaptureProtocol.encodeFailure(status, detail));
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Could not send server-authoritative capture failure " + status, failure);
            failContext(context, failure);
        }
    }

    private static void failContext(ArchitectTransport.RequestContext context, Throwable failure) {
        try {
            context.fail(failure);
        } catch (RuntimeException failFailure) {
            QzArchitect.LOG.error("Could not terminate failed server-authoritative capture request", failFailure);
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
