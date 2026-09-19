package club.heiqi.qz_architect.network;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.library.BlueprintAccess;
import club.heiqi.qz_architect.blueprint.library.BlueprintEntry;
import club.heiqi.qz_architect.blueprint.library.BlueprintLibrary;
import club.heiqi.qz_architect.blueprint.library.VisibilityChange;
import club.heiqi.qz_architect.client.capture.ShardReceptionDriver;
import club.heiqi.qz_architect.server.ServerBlueprintLibrary;
import club.heiqi.uilib.net.api.NetBody;
import club.heiqi.uilib.net.api.NetEndpointId;
import club.heiqi.uilib.net.api.NetRequest;
import club.heiqi.uilib.net.api.NetResponse;
import club.heiqi.uilib.net.api.NetService;
import club.heiqi.uilib.net.api.NetStreamCall;
import club.heiqi.uilib.net.api.NetStreamEndpoint;
import club.heiqi.uilib.net.transport.NetSide;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;

/**
 * 库端点（{@code library-v1}）：服务端按 id 提供列表 / 取件 / 逐片 / 可见性切换，客户端按 id 下载
 * （设计裁定 §四；用户 2026-09-19 裁定 ①②）。
 *
 * <p><b>服务端是唯一真源</b>（不变量 I3）：每一个请求都在服务端用 {@link ServerBlueprintLibrary#viewerOf}
 * 把玩家翻成 {@link BlueprintAccess.Viewer}，再由库的权限化读取面判定——客户端只渲染服务端给的结果，
 * 拿不到「它本来不该看到」的任何东西。不可见与不存在回同一个码（{@link BlueprintLibraryProtocol.Status#NOT_FOUND}），
 * 否则这个端点就成了存在性探测接口。</p>
 *
 * <p><b>片仍然是「一次 request/response」</b>（沿用 2026-09-19 裁定）：客户端逐片请求、片级超时 +
 * single-shot 回执由本类承载；编排（缺片补齐、退避、整体校验）仍在 {@link ShardReceptionDriver}，
 * 它只换了身份来源（一次性 requestId → 稳定 id）。</p>
 *
 * <p><b>客户端侧的覆盖面</b>：目前只接「逐片下载」（捕获完成后立刻下载的那条路）。列表与可见性切换的
 * 客户端封装随它们的消费者（库界面批次）一起落地——没有消费者的客户端 API 只是死代码。</p>
 *
 * <p><b>已知边界（永久声明，不再作为发现重复登记）</b>：{@code handleFrame} / {@code replyFailure} /
 * {@code failContext} 与 UILib {@code NetStreamRequestContext} 的活往返无法在纯 JVM 里驱动——障碍不是
 * 它 final（final 构造链仓内已有办法绕开），而是回包要经进程级 {@link NetService} 单例落进 chunk 注册表，
 * 没有替身可用；仓内不打算为测试加生产接缝。可测的那一半已全部抽出来：整请求判定（含「玩家 → 请求方身份」）在 {@link #serve}，逐片结果在
 * {@link #resolveShard}，两者都由 {@code BlueprintLibraryNetworkDispatchTest} 直接驱动。</p>
 */
public final class BlueprintLibraryNetwork {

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

    private BlueprintLibraryNetwork() {}

    public static synchronized void register() {
        if (endpoint != null) {
            return;
        }
        endpoint = NetService.getInstance()
            .stream(NetEndpointId.of(QzArchitect.MODID, "library-v1"))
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
     * 按 id 取一片（下载侧）。
     *
     * <p>片级单次超时 + single-shot 回执：正常回执与超时兜底谁先到谁生效，后到的被丢弃——driver 的
     * Reply 契约要求「只回调一次」。端点调用同步抛出的未检查异常同样走 failure 通道（第 68 路 O2）。</p>
     *
     * @param blueprintId   蓝图 id（服务端权威的稳定身份）
     * @param shardIndex    片号
     * @param reply         回执（帧或失败）
     * @param timeoutMillis 单次超时（毫秒）
     */
    public static void requestShardFrame(
        final String blueprintId, final int shardIndex, final ShardReceptionDriver.Reply reply, long timeoutMillis) {
        Objects.requireNonNull(blueprintId, "blueprintId");
        Objects.requireNonNull(reply, "reply");
        if (endpoint == null) {
            reply.failure(new IllegalStateException("Architect library stream endpoint is not registered"));
            return;
        }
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
                    reply.failure(new IOException("Blueprint shard " + shardIndex
                        + " timed out after " + timeoutMillis + " ms"));
                }
            }
        });
        final NetStreamCall call;
        try {
            call = endpoint.call(NetRequest.binary(BlueprintLibraryProtocol.encodeRequest(
                BlueprintLibraryProtocol.Request.shard(blueprintId, shardIndex))));
        } catch (IOException | RuntimeException failure) {
            // 未检查异常也要收成这一片的失败：逃逸出去会让重试/续收路径静默停摆（异常被 CompletableFuture
            // 吞掉或退到主线程），该片只能等超时看门狗拉回（第 68 路 O2）。
            once.failure(failure);
            return;
        }
        call.future().whenCompleteAsync((response, failure) -> {
            if (failure != null) {
                once.failure(failure);
                return;
            }
            try {
                if (!response.isOk() || !response.getContentType().isBinary()) {
                    throw new IOException("Blueprint shard " + shardIndex + " was rejected");
                }
                once.frame(response.getBody().getBytes());
            } catch (IOException | RuntimeException rejected) {
                once.failure(rejected);
            }
        }, NetService.mainThreadExecutor(NetSide.CLIENT));
    }

    private static void handleRequest(NetRequest request, NetStreamEndpoint.NetStreamRequestContext context) {
        if (request == null || context == null || !request.getContentType().isBinary()) {
            replyFailure(context, BlueprintLibraryProtocol.Status.INVALID_REQUEST);
            return;
        }
        handleFrame(request.getBody().getBytes(), context);
    }

    private static void handleFrame(byte[] frame, final NetStreamEndpoint.NetStreamRequestContext context) {
        if (frame == null || !BlueprintLibraryProtocol.isLibraryRequest(frame)) {
            replyFailure(context, BlueprintLibraryProtocol.Status.INVALID_REQUEST);
            return;
        }
        final BlueprintLibraryProtocol.Request request;
        try {
            request = BlueprintLibraryProtocol.decodeRequest(frame);
        } catch (IOException | RuntimeException malformed) {
            QzArchitect.LOG.warn("Discarding invalid Architect library request", malformed);
            replyFailure(context, BlueprintLibraryProtocol.Status.INVALID_REQUEST);
            return;
        }
        final Object sender = context.getReceiveContext().getSenderPlayer();
        context.getReceiveContext().runOnMainThread(new Runnable() {

            @Override
            public void run() {
                if (!(sender instanceof EntityPlayerMP) || !(((EntityPlayerMP) sender).worldObj instanceof WorldServer)) {
                    replyFailure(context, BlueprintLibraryProtocol.Status.INVALID_REQUEST);
                    return;
                }
                EntityPlayerMP player = (EntityPlayerMP) sender;
                try {
                    WorldServer world = (WorldServer) player.worldObj;
                    Path worldDirectory = world.getSaveHandler().getWorldDirectory().toPath();
                    BlueprintLibrary library = ServerBlueprintLibrary.libraryFor(worldDirectory);
                    LibraryReply reply = serve(request, player, library);
                    if (reply.status != BlueprintLibraryProtocol.Status.SUCCESS) {
                        replyFailure(context, reply.status);
                        return;
                    }
                    context.reply(NetResponse.binary(reply.frame));
                } catch (IOException | RuntimeException failure) {
                    QzArchitect.LOG.error("Could not serve Architect library request " + request.kind(), failure);
                    failContext(context, failure instanceof RuntimeException
                        ? (RuntimeException) failure
                        : new IllegalStateException(failure));
                }
            }
        });
    }

    /**
     * 库请求的判定核心（纯逻辑、零端点依赖）：玩家 → 请求方身份 → 权限化读取面 → 回执载荷。
     *
     * <p><b>为什么把「取请求方身份」也算进判定层</b>：裁定 ② 的「服主 / OP 不受限」只有在这里才落到真实
     * 接入面——端点方法（{@code handleFrame}）认不出「用的是谁的身份」，而本方法可以直接被用例驱动。</p>
     *
     * <p><b>读失败必须响亮</b>：库内容缺失属于库损坏（见 {@link #resolveShard}），由本方法抛出，交给端点层
     * 终结该次流，绝不回一个让客户端静默重试的拒绝码。</p>
     */
    static LibraryReply serve(
        BlueprintLibraryProtocol.Request request,
        EntityPlayerMP player,
        BlueprintLibrary library) throws IOException {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(library, "library");
        BlueprintAccess.Viewer viewer = ServerBlueprintLibrary.viewerOf(player);
        switch (request.kind()) {
            case LIST: {
                List<BlueprintEntry> entries = library.visible(viewer);
                return LibraryReply.ok(BlueprintLibraryProtocol.encodeList(entries));
            }
            case HEAD: {
                BlueprintEntry entry = library.findVisible(request.blueprintId(), viewer);
                return entry == null
                    ? LibraryReply.refused(BlueprintLibraryProtocol.Status.NOT_FOUND)
                    : LibraryReply.ok(BlueprintLibraryProtocol.encodeEntry(entry));
            }
            case SHARD: {
                ShardResolution resolution = resolveShard(request, new ShardLookup() {

                    @Override
                    public byte[] readShard(String blueprintId, int shardIndex) throws IOException {
                        return library.readShardFrame(blueprintId, shardIndex, viewer);
                    }
                });
                return resolution.status != BlueprintLibraryProtocol.Status.SUCCESS
                    ? LibraryReply.refused(resolution.status)
                    : LibraryReply.ok(resolution.frame);
            }
            case SET_VISIBILITY: {
                VisibilityChange change = library.setVisibility(
                    request.blueprintId(), request.visibility(), viewer);
                if (change != VisibilityChange.CHANGED) {
                    return LibraryReply.refused(change == VisibilityChange.FORBIDDEN
                        ? BlueprintLibraryProtocol.Status.FORBIDDEN
                        : BlueprintLibraryProtocol.Status.NOT_FOUND);
                }
                BlueprintEntry updated = library.findVisible(request.blueprintId(), viewer);
                return LibraryReply.ok(BlueprintLibraryProtocol.encodeEntry(updated));
            }
            default:
                throw new IllegalStateException("Unhandled library request kind: " + request.kind());
        }
    }

    /** 片读取来源：生产 = 权限化的库读取；用例 = 任意实现。这就是本类可分派的那一半接缝。 */
    interface ShardLookup {

        /**
         * @param blueprintId 蓝图 id
         * @param shardIndex  片号
         * @return 片帧；蓝图不存在或对请求方不可见时返回 null
         * @throws IndexOutOfBoundsException 片号越界
         * @throws IOException               库内容读失败（损坏，不静默降级）
         */
        byte[] readShard(String blueprintId, int shardIndex) throws IOException;
    }

    /** 库请求的判定结果：SUCCESS = 带一次完整回执帧；其余 = 一个明确的拒绝码。 */
    static final class LibraryReply {

        final BlueprintLibraryProtocol.Status status;
        final byte[] frame;

        private LibraryReply(BlueprintLibraryProtocol.Status status, byte[] frame) {
            this.status = status;
            this.frame = frame;
        }

        static LibraryReply ok(byte[] frame) {
            return new LibraryReply(BlueprintLibraryProtocol.Status.SUCCESS, frame);
        }

        static LibraryReply refused(BlueprintLibraryProtocol.Status status) {
            return new LibraryReply(status, null);
        }
    }

    /** 逐片请求的判定结果：状态 + 片帧（成功时非空）。 */
    static final class ShardResolution {

        final BlueprintLibraryProtocol.Status status;
        final byte[] frame;

        private ShardResolution(BlueprintLibraryProtocol.Status status, byte[] frame) {
            this.status = status;
            this.frame = frame;
        }

        static ShardResolution ok(byte[] frame) {
            return new ShardResolution(BlueprintLibraryProtocol.Status.SUCCESS, frame);
        }

        static ShardResolution failure(BlueprintLibraryProtocol.Status status) {
            return new ShardResolution(status, null);
        }
    }

    /**
     * 逐片请求的判定核心（纯逻辑、零端点依赖）：请求类型 / 可见性 / 越界 / 内容读失败四类结果分开。
     *
     * <p><b>为什么单独抽出来</b>：第 64/65/66/68 路连续登记「端点翻译层零覆盖」——端点翻译无法在纯 JVM
     * 里驱动，但「非逐片请求 → INVALID_REQUEST；不可见 → NOT_FOUND；越界 → OUT_OF_RANGE；正常 → 片帧」
     * 这段判定可以。抽成静态函数后端点侧只剩「把结果翻成一次回包」。</p>
     *
     * <p><b>读失败必须响亮</b>：库内容缺失属于库损坏，不是「无效请求」——它由本方法抛出，交给端点层
     * 终结该次流（{@code fail}），绝不回一个让客户端静默重试的拒绝码。</p>
     *
     * @param request 已解码的库请求（不可信输入）
     * @param lookup  片读取来源
     * @return 判定结果
     * @throws IOException 库内容读失败
     */
    static ShardResolution resolveShard(BlueprintLibraryProtocol.Request request, ShardLookup lookup)
        throws IOException {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(lookup, "lookup");
        if (request.kind() != BlueprintLibraryProtocol.Kind.SHARD) {
            return ShardResolution.failure(BlueprintLibraryProtocol.Status.INVALID_REQUEST);
        }
        try {
            byte[] frame = lookup.readShard(request.blueprintId(), request.shardIndex());
            return frame == null
                ? ShardResolution.failure(BlueprintLibraryProtocol.Status.NOT_FOUND)
                : ShardResolution.ok(frame);
        } catch (IndexOutOfBoundsException outOfRange) {
            return ShardResolution.failure(BlueprintLibraryProtocol.Status.OUT_OF_RANGE);
        }
    }

    /**
     * 退避/超时等待的适配：定时器线程等待，任务回到客户端主线程执行。
     *
     * <p><b>不该有「执行器拒绝」兜底</b>（第 68 路 F2 实测）：UILib 的主线程执行器是排队派发器，
     * 对 {@code NetSide.CLIENT} 只在专用服务端上静默丢弃并告警一次，<b>不抛异常</b>；本类的接收侧只在
     * 客户端使用，因此不存在可捕获的拒绝。</p>
     *
     * <p><b>外层 catch 的触发条件如实写明</b>：只有调度器本身已关停（本类无关停调用，属退出竞态）时
     * {@code schedule} 才抛 {@code RejectedExecutionException}；此时就地执行发生在<b>调用线程</b>——真实
     * 链路里就是客户端主线程（首次请求来自回执回调，重试来自主线程排空的任务）。保留它的唯一理由是
     * 终止性：无论调度器发生什么，driver 都必须收到退避任务。</p>
     */
    static void scheduleOnClientThread(long delayMillis, final Runnable task) {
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

    private static void replyFailure(
        NetStreamEndpoint.NetStreamRequestContext context, BlueprintLibraryProtocol.Status status) {
        try {
            context.reply(NetResponse.of(BlueprintLibraryProtocol.errorCode(status), NetBody.text(status.name())));
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Could not send library failure " + status, failure);
            failContext(context, failure);
        }
    }

    private static void failContext(NetStreamEndpoint.NetStreamRequestContext context, RuntimeException failure) {
        try {
            context.fail(failure);
        } catch (RuntimeException failFailure) {
            QzArchitect.LOG.error("Could not terminate failed library Stream", failFailure);
        }
    }
}
