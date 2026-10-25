package club.heiqi.qz_architect.network;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import club.heiqi.qz_architect.QzArchitect;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import cpw.mods.fml.relauncher.Side;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.INetHandler;
import net.minecraft.network.NetworkManager;
import net.minecraft.util.ChatComponentText;

/**
 * Architect 自有业务传输。Forge 只承载短帧；这里不解析 QZBP、不划分 cell、也不接触执行段。
 * 业务片仍由原有 ShardHeader / ShardReceptionDriver / ServerUploadInbox 管理。
 *
 * <p>bootstrap 在 preInit 调用一次；serverStarted / serverStopped、clientConnected /
 * clientDisconnected 对称管理运行态，serverTick / clientTick 只能由对应主线程 END tick 调用。
 * Netty 线程只校验短帧并排队，业务处理与请求完成回调均回所属主线程。
 * 同一连接同一路由保序，不同路由轮转；可靠事务与可丢读数使用独立 Forge 通道。</p>
 */
public final class ArchitectTransport {

    static final long REQUEST_TIMEOUT_MILLIS = 30L * 60L * 1000L;
    private static final long FRAGMENT_TIMEOUT_NANOS = 2L * 60L * 1_000_000_000L;
    private static final int FRAGMENT_BYTES = 24 * 1024;
    private static final int WIRE_HEADER_BYTES = 42;
    private static final int CONTROL_BYTES = 64 * 1024;
    private static final int FAILURE_BYTES = 4096;
    private static final int PLACEMENT_BYTES = 16 * 1024 * 1024;
    private static final int STREAM_BYTES = 1 << 30;
    private static final int MAX_PENDING = 128;
    private static final int MAX_TRANSFERS = 128;
    private static final int MAX_OUTGOING = 512;
    private static final int MAX_PEERS = 1024;
    private static final int FRAMES_PER_TICK = 32;
    private static final int MAX_READINGS = 256;
    private static final byte MESSAGE = 0, REQUEST = 1, RESPONSE = 2, FAILURE = 3, CANCEL = 4, READING = 5;

    enum Route {
        CAPTURE(0), LIBRARY(1), PLACEMENT(2), CAPTURE_PROGRESS(3), PLACEMENT_PROGRESS(4);
        final int wire;
        RequestHandler requestHandler;
        MessageHandler messageHandler;
        ReadingHandler readingHandler;
        Route(int wire) { this.wire = wire; }
        boolean isReading() { return this == CAPTURE_PROGRESS || this == PLACEMENT_PROGRESS; }
        private static final Route[] BY_WIRE = values();
        static Route fromWire(int wire) {
            return wire >= 0 && wire < BY_WIRE.length ? BY_WIRE[wire] : null;
        }
    }

    interface RequestHandler { void accept(byte[] frame, RequestContext context); }
    interface MessageHandler { void accept(byte[] frame, Side side, EntityPlayerMP sender); }
    interface ReadingHandler { void accept(byte[] payload, int sequence); }

    private static final AtomicLong IDS = new AtomicLong();
    private static final State SERVER = new State(Side.SERVER);
    private static final State CLIENT = new State(Side.CLIENT);
    private static SimpleNetworkWrapper reliable;
    private static SimpleNetworkWrapper readings;
    private static long nextProbeNanos;
    /** 两端组装共用单物化线程；预算仍由各端 incoming 负责，空闲后释放线程。 */
    private static final ThreadPoolExecutor MATERIALIZER = new ThreadPoolExecutor(0, 1, 30L, TimeUnit.SECONDS,
        new LinkedBlockingQueue<Runnable>(MAX_TRANSFERS * 2), action -> {
            Thread thread = new Thread(action, "qz-architect-frame");
            thread.setDaemon(true);
            return thread;
        });

    private ArchitectTransport() {}

    /** 双端同序注册；不读取客户端单例，也不启动线程或游戏。 */
    public static synchronized void bootstrap() {
        if (reliable != null) return;
        reliable = NetworkRegistry.INSTANCE.newSimpleChannel("qza-business");
        reliable.registerMessage(new ReliableHandler(), Packet.class, 0, Side.SERVER);
        reliable.registerMessage(new ReliableHandler(), Packet.class, 0, Side.CLIENT);
        readings = NetworkRegistry.INSTANCE.newSimpleChannel("qza-readings");
        readings.registerMessage(new ReadingPacketHandler(), Packet.class, 0, Side.CLIENT);
    }

    static synchronized void registerRequest(Route route, RequestHandler handler) {
        bootstrap();
        if (route != Route.CAPTURE && route != Route.LIBRARY) throw new IllegalArgumentException("Not a request route");
        route.requestHandler = Objects.requireNonNull(handler, "handler");
    }

    static synchronized void registerMessages(Route route, MessageHandler handler) {
        bootstrap();
        if (route != Route.PLACEMENT) throw new IllegalArgumentException("Not a message route");
        route.messageHandler = Objects.requireNonNull(handler, "handler");
    }

    static synchronized void registerReadings(Route route, ReadingHandler handler) {
        bootstrap();
        if (!route.isReading()) throw new IllegalArgumentException("Not a reading route");
        route.readingHandler = Objects.requireNonNull(handler, "handler");
    }

    public static void serverStarted() { SERVER.reset(true, null, null); }
    public static void serverStopped() {
        SERVER.reset(false, null, null);
        BlueprintPlacementNetwork.releaseServerTransport();
    }

    /**
     * 从 ClientConnectedToServerEvent 立即传入 event.handler 与 event.manager，不能延后一 tick 才开放入站。
     * 可从连接事件线程调用：这里只重置传输所有权，业务观察代的推进排在新连接第一个主线程任务。
     */
    public static void clientConnected(INetHandler connection, NetworkManager manager) {
        synchronized (CLIENT) {
            CLIENT.reset(true, Objects.requireNonNull(connection, "connection"), Objects.requireNonNull(manager, "manager"));
            CLIENT.scheduler.offer(CLIENT.epoch, 0, BlueprintPlacementNetwork::advanceClientSession);
            CaptureDownloadSession.connected(CLIENT.epoch);
        }
    }

    public static void clientDisconnected() {
        synchronized (CLIENT) {
            CLIENT.reset(false, null, null);
            CaptureDownloadSession.disconnected(CLIENT.epoch);
        }
    }

    /** 玩家离场只失效该玩家实例的传输；已落盘的业务片仍按原有续收责任保留。 */
    public static void playerDisconnected(EntityPlayerMP player) {
        if (player == null) return;
        synchronized (SERVER) {
            Peer peer = SERVER.peers.get(player.playerNetServerHandler);
            if (peer != null) SERVER.release(peer);
        }
    }

    public static void serverTick() { tick(SERVER); }
    public static void clientTick() { tick(CLIENT); }
    static Executor clientExecutor() { return CLIENT.scheduler.executor(); }
    static void clientTask(Runnable action) { CLIENT.scheduler.executeOrRun(action); }
    static void scheduleClient(long delayMillis, Runnable action) { CLIENT.scheduler.schedule(delayMillis, action); }

    static Call call(Route route, byte[] frame, long timeoutMillis, int maxResponseBytes) {
        return call(route, frame, timeoutMillis, maxResponseBytes, null);
    }

    static Call call(Route route, byte[] frame, long timeoutMillis, int maxResponseBytes, Call connection) {
        if (route != Route.CAPTURE && route != Route.LIBRARY) throw new IllegalArgumentException("Not a request route");
        if (timeoutMillis <= 0L) {
            throw new IllegalArgumentException("Invalid Architect request timeout");
        }
        if (maxResponseBytes <= 0 || maxResponseBytes > STREAM_BYTES) throw new IllegalArgumentException("Invalid response byte limit");
        synchronized (CLIENT) {
            Peer peer = CLIENT.requireClient();
            if (connection != null && connection.peer != peer) throw new IllegalStateException("Architect request connection changed");
            if (CLIENT.pending.size() >= MAX_PENDING) throw new IllegalStateException("Architect request queue is full");
            long id = nextId();
            Call call = new Call(peer, route, id, Math.min(timeoutMillis, REQUEST_TIMEOUT_MILLIS), maxResponseBytes);
            CLIENT.pending.put(id, call);
            try {
                CLIENT.enqueue(new Outgoing(peer, route, REQUEST, id, 0, frame));
            } catch (RuntimeException failure) {
                CLIENT.pending.remove(id);
                throw failure;
            }
            return call;
        }
    }

    static void sendToServer(Route route, byte[] frame) {
        synchronized (CLIENT) {
            CLIENT.enqueue(new Outgoing(CLIENT.requireClient(), route, MESSAGE, 0L, 0, frame));
        }
    }

    static void sendToPlayer(Route route, EntityPlayerMP player, byte[] frame) {
        synchronized (SERVER) {
            Peer peer = SERVER.serverPeer(player.playerNetServerHandler, player, player.playerNetServerHandler.netManager);
            if (peer == null || !peer.current()) throw new IllegalStateException("Architect player connection is closed");
            SERVER.enqueue(new Outgoing(peer, route, MESSAGE, 0L, 0, frame));
        }
    }

    static void sendReading(Route route, EntityPlayerMP player, long streamId, int sequence, byte[] payload) {
        synchronized (SERVER) {
            Peer peer = SERVER.serverPeer(player.playerNetServerHandler, player, player.playerNetServerHandler.netManager);
            if (peer == null || !peer.current()) return;
            Packet packet = new Packet(route, READING, nextId(), 0L, 0, payload.length, 0, streamId, sequence, payload);
            if (!packet.valid()) throw new IllegalArgumentException("Invalid Architect reading");
            Key key = new Key(peer, route, streamId);
            if (!SERVER.latest.containsKey(key) && SERVER.latest.size() >= MAX_READINGS) return;
            SERVER.latest.put(key, packet);
        }
    }

    static final class Response {
        private final int status;
        private final byte[] body;
        private Response(int status, byte[] body) { this.status = status; this.body = body; }
        boolean isOk() { return status == 200; }
        byte[] body() { return body; }
        String text() { return new String(body, StandardCharsets.UTF_8); }
    }

    static final class Call {
        private final Peer peer;
        private final Route route;
        private final long id;
        private final long deadline;
        private final int maxResponseBytes;
        private final CompletableFuture<Response> result = new CompletableFuture<Response>();
        private Call(Peer peer, Route route, long id, long timeoutMillis, int maxResponseBytes) {
            this.peer = peer;
            this.route = route;
            this.id = id;
            this.maxResponseBytes = maxResponseBytes;
            deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        }
        CompletableFuture<Response> future() { return result; }
        boolean isCurrentConnection() { return peer.current(); }
        void closeConnection(String reason) { peer.close(reason); }
        Executor clientExecutor() { return CLIENT.scheduler.executor(peer.epoch); }
        void scheduleClient(long delayMillis, Runnable action) { CLIENT.scheduler.schedule(peer.epoch, delayMillis, action); }
        boolean cancel() {
            synchronized (CLIENT) {
                if (CLIENT.pending.remove(id) != this) return false;
                CLIENT.cancelTransfers(peer, route, id);
                CLIENT.sendCancel(peer, route, id);
                CLIENT.cancelled++;
                return result.cancel(false);
            }
        }
    }

    static final class RequestContext {
        private final Peer peer;
        private final Route route;
        private final long id;
        private final long deadline = System.nanoTime() + REQUEST_TIMEOUT_MILLIS * 1_000_000L;
        private volatile boolean cancelled;
        private boolean answered;
        private RequestContext(Peer peer, Route route, long id) { this.peer = peer; this.route = route; this.id = id; }
        EntityPlayerMP player() { return peer.player; }
        boolean isCancelled() { return cancelled || !peer.current(); }
        void reply(byte[] body) { respond(RESPONSE, 200, body); }
        void reject(int status, String text) {
            if (status < 400 || status > 599) throw new IllegalArgumentException("Invalid business error code");
            respond(RESPONSE, status, text.getBytes(StandardCharsets.UTF_8));
        }
        void fail(Throwable failure) {
            // 跨端只发有界原因，服务端具体堆栈仍由业务门面记录。
            respond(FAILURE, 0, "Architect server request failed".getBytes(StandardCharsets.UTF_8));
        }
        private void respond(byte type, int status, byte[] body) {
            synchronized (SERVER) {
                if (answered || isCancelled()) return;
                SERVER.enqueue(new Outgoing(peer, route, type, id, status, body));
                answered = true;
                SERVER.requests.remove(new Key(peer, route, id), this);
            }
        }
    }

    private static void tick(State state) {
        state.scheduler.drain();
        final List<Key> completed;
        synchronized (state) { completed = new ArrayList<Key>(state.completedLanes.keySet()); }
        for (Key lane : completed) drainCompleted(state, lane.peer, lane.route);
        synchronized (state) {
            if (!state.scheduler.isCurrent(state.epoch)) return;
            state.expire();
            for (int count = 0; count < FRAMES_PER_TICK && !state.outgoing.isEmpty(); count++) {
                Map.Entry<Key, ArrayDeque<Outgoing>> entry = state.outgoing.entrySet().iterator().next();
                Key lane = entry.getKey();
                ArrayDeque<Outgoing> queue = entry.getValue();
                state.outgoing.remove(lane);
                Outgoing next = queue.peekFirst();
                if (!next.peer.current()) {
                    for (Outgoing abandoned : queue) state.releaseOutgoing(abandoned);
                    continue;
                }
                try {
                    Packet packet = next.fragment();
                    if (state.side == Side.SERVER) reliable.sendTo(packet, next.peer.player);
                    else reliable.sendToServer(packet);
                    state.sent++;
                    if (next.finished()) {
                        queue.removeFirst();
                        state.releaseOutgoing(next);
                    }
                    if (!queue.isEmpty()) state.outgoing.put(lane, queue);
                } catch (RuntimeException failure) {
                    for (Outgoing abandoned : queue) state.releaseOutgoing(abandoned);
                    state.warn("可靠帧发送失败，关闭所属连接");
                    next.peer.close("Architect reliable transport failed");
                }
            }
            Iterator<Map.Entry<Key, Packet>> latest = state.latest.entrySet().iterator();
            while (latest.hasNext()) {
                Map.Entry<Key, Packet> entry = latest.next();
                Peer peer = entry.getKey().peer;
                Packet packet = entry.getValue();
                latest.remove();
                if (!peer.current()) continue;
                try {
                    readings.sendTo(packet, peer.player);
                } catch (RuntimeException failure) {
                    state.warn("进度读数发送失败");
                }
            }
        }
        probe();
    }

    private static void receive(Packet packet, MessageContext context, boolean reading) {
        State state = context.side == Side.SERVER ? SERVER : CLIENT;
        final Peer peer;
        synchronized (state) {
            if (!state.scheduler.isCurrent(state.epoch)) return;
            if (context.side == Side.CLIENT) {
                peer = state.client;
                if (peer == null || context.netHandler != peer.identity) return;
            } else {
                // 只携带连接身份；不在 Netty 线程访问世界、投影或作业集合。
                peer = state.serverPeer(context.netHandler, context.getServerHandler().playerEntity,
                    context.getServerHandler().netManager);
            }
            if (peer == null || peer.closed) return;
            if (!packet.valid() || reading != (packet.type == READING) || !packet.direction(context.side)) {
                state.warn("拒绝非法承载帧");
                peer.close("Malformed Architect transport frame");
                return;
            }
            state.received++;
        }
        if (reading) {
            Key key = new Key(peer, packet.route, packet.streamId);
            synchronized (state) {
                Integer previous = state.readingSequences.get(key);
                long advance = previous == null ? 1L : ((long) packet.sequence - previous.intValue()) & 0x7FFFFFFFL;
                if (previous != null && (advance == 0L || advance > 0x40000000L)) return;
                if (!state.readingSequences.containsKey(key) && state.readingSequences.size() >= MAX_READINGS) {
                    state.readingSequences.remove(state.readingSequences.keySet().iterator().next());
                }
                state.readingSequences.put(key, Integer.valueOf(packet.sequence));
            }
            state.scheduler.reading(peer.epoch, key, () -> {
                if (peer.current() && packet.route.readingHandler != null) {
                    packet.route.readingHandler.accept(packet.payload, packet.sequence);
                }
            });
            return;
        }
        if (!state.scheduler.offer(peer.epoch, packet.payload.length, () -> {
            if (peer.current()) accept(state, peer, packet);
        }) && state.scheduler.isCurrent(peer.epoch)) {
            // 可靠输入不静默丢帧，也不在过载时退回网络线程执行业务。
            synchronized (state) { state.warn("可靠接收队列达到限额"); }
            peer.close("Architect receive queue capacity exceeded");
        }
    }

    private static void accept(State state, Peer peer, Packet packet) {
        final Packet identity;
        synchronized (state) {
            Key key = new Key(peer, packet.route, packet.messageId);
            Assembly assembly = state.incoming.get(key);
            // 已开组装先锁定首帧身份，必须早于 pending、预算和取消分派。
            // 否则后片可沿用 A 的 messageId、伪造 B 的 callId 和超 B 预算的 totalBytes，误取消 B。
            if (assembly != null && !assembly.matches(packet)) {
                if (assembly.complete) assembly.cancel();
                else { state.incoming.remove(key); state.incomingBytes -= assembly.bytes; }
                rejectTransfer(state, peer, assembly.first, "Out-of-order or mismatched fragment");
                return;
            }
            identity = assembly == null ? packet : assembly.first;
            if (identity.type == CANCEL) {
                RequestContext request = state.requests.remove(new Key(peer, identity.route, identity.callId));
                if (request != null) request.cancelled = true;
                state.cancelTransfers(peer, identity.route, identity.callId);
                state.cancelled++;
                return;
            }
            if (state.side == Side.CLIENT && (identity.type == RESPONSE || identity.type == FAILURE)) {
                Call pending = state.pending.get(identity.callId);
                if (pending == null || pending.route != identity.route || pending.peer != peer) return;
                if (identity.type == RESPONSE && identity.status == 200 && identity.totalBytes > pending.maxResponseBytes) {
                    rejectTransfer(state, peer, identity, "Business response exceeds receive byte budget");
                    return;
                }
            }
            if (assembly == null) {
                if (packet.offset != 0 || state.incoming.size() >= MAX_TRANSFERS) {
                    rejectTransfer(state, peer, identity, "Unexpected fragment start");
                    return;
                }
                if (identity.type == MESSAGE) {
                    try {
                        requirePlacementEnvelope(identity, state.side);
                    } catch (IOException malformed) {
                        rejectTransfer(state, peer, identity, malformed.getMessage());
                        return;
                    }
                }
                assembly = new Assembly(identity);
                state.incoming.put(key, assembly);
            }
            if (packet.payload.length > STREAM_BYTES - state.incomingBytes) {
                state.incoming.remove(key);
                state.incomingBytes -= assembly.bytes;
                rejectTransfer(state, peer, identity, "Oversized fragment");
                return;
            }
            assembly.append(packet.payload);
            state.incomingBytes += packet.payload.length;
            if (assembly.bytes != identity.totalBytes) return;
            assembly.complete = true;
            Key lane = new Key(peer, identity.route, 0L);
            ArrayDeque<Assembly> completed = state.completedLanes.get(lane);
            if (completed == null) { completed = new ArrayDeque<Assembly>(); state.completedLanes.put(lane, completed); }
            completed.addLast(assembly);
            if (assembly.fragments.size() > 1) materialize(state, key, assembly);
            else { assembly.body = assembly.fragments.get(0); assembly.ready = true; }
        }
        drainCompleted(state, peer, identity.route);
    }

    private static void dispatch(State state, Peer peer, Packet identity, byte[] body) {
        if (identity.type == MESSAGE) {
            if (identity.route.messageHandler != null) identity.route.messageHandler.accept(body, state.side, peer.player);
        } else if (identity.type == REQUEST) {
            final RequestContext request = new RequestContext(peer, identity.route, identity.callId);
            synchronized (state) {
                Key key = new Key(peer, identity.route, identity.callId);
                if (state.requests.size() >= MAX_PENDING || state.requests.containsKey(key)) {
                    request.fail(new IOException("Architect server request queue is full"));
                    return;
                }
                state.requests.put(key, request);
            }
            try {
                if (identity.route.requestHandler == null) throw new IllegalStateException("Architect route is unregistered");
                identity.route.requestHandler.accept(body, request);
            } catch (RuntimeException failure) {
                QzArchitect.LOG.error("Architect 业务请求失败", failure);
                request.fail(failure);
            }
        } else {
            Call call;
            synchronized (state) { call = state.pending.remove(identity.callId); }
            if (call == null) return;
            if (identity.type == FAILURE) call.result.completeExceptionally(new IOException(new String(body, StandardCharsets.UTF_8)));
            else call.result.complete(new Response(identity.status, body));
        }
    }

    /** 完整组装先冻结并留在 incoming 记账；大正文只由有界 worker 物化。 */
    private static void materialize(final State state, final Key key, final Assembly assembly) {
        FutureTask<byte[]> task = new FutureTask<byte[]>(assembly::finish) {
            @Override protected void done() {
                byte[] bytes = null;
                Throwable failure = null;
                try {
                    bytes = get();
                } catch (CancellationException | ExecutionException problem) {
                    failure = problem;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    failure = interrupted;
                }
                final byte[] body = bytes;
                final Throwable problem = failure;
                try {
                    // 零额外字节权重：正文仍由 incomingBytes 记账，不能再套短帧队列的 64MiB 上限。
                    state.scheduler.postCallback(key.peer.epoch, () -> acceptMaterialized(state, key, assembly, body, problem));
                } catch (RuntimeException rejected) {
                    synchronized (state) {
                        state.warn("正文完成回执队列达到限额");
                        // worker 已退出复制，下一 tick 可释放登记；终结连接，绝不后台执行业务回调。
                        assembly.invalid = true;
                        assembly.ready = true;
                        assembly.materialization = null;
                    }
                    key.peer.close("Architect materialization completion queue is full");
                }
            }
        };
        assembly.materialization = task;
        try {
            MATERIALIZER.execute(task);
        } catch (RuntimeException rejected) {
            assembly.materializationFailure = rejected;
            task.cancel(false);
        }
    }

    private static void acceptMaterialized(State state, Key key, Assembly assembly, byte[] body, Throwable failure) {
        synchronized (state) {
            if (state.incoming.get(key) != assembly) return;
            assembly.materialization = null;
            assembly.body = body;
            if (failure != null) assembly.materializationFailure = failure;
            assembly.ready = true;
        }
        drainCompleted(state, key.peer, key.route);
    }

    /** 后续短正文也等前一条后台物化完成，保持每连接/路由的可靠业务顺序。 */
    private static void drainCompleted(State state, Peer peer, Route route) {
        Key lane = new Key(peer, route, 0L);
        while (true) {
            final Assembly assembly;
            final byte[] body;
            synchronized (state) {
                ArrayDeque<Assembly> completed = state.completedLanes.get(lane);
                if (completed == null || completed.isEmpty() || !completed.peekFirst().ready) return;
                assembly = completed.removeFirst();
                if (completed.isEmpty()) state.completedLanes.remove(lane);
                Key key = new Key(peer, route, assembly.first.messageId);
                if (state.incoming.remove(key) != assembly) continue;
                state.incomingBytes -= assembly.bytes;
                if (assembly.invalid || !peer.current()) continue;
                if (state.side == Side.CLIENT && (assembly.first.type == RESPONSE || assembly.first.type == FAILURE)) {
                    Call call = state.pending.get(assembly.first.callId);
                    if (call == null || call.peer != peer || call.route != route) continue;
                }
                if (assembly.materializationFailure != null) {
                    rejectTransfer(state, peer, assembly.first, "Architect frame materialization failed");
                    continue;
                }
                body = assembly.body;
                state.completed++;
            }
            dispatch(state, peer, assembly.first, body);
        }
    }

    /** 在完整正文分配前按业务 kind 收紧预算；QZBP / NBT 解码仍交原有策略与扫描器。 */
    private static void requirePlacementEnvelope(Packet packet, Side side) throws IOException {
        int kind = BlueprintPlacementProtocol.messageKind(packet.payload);
        int limit;
        if (side == Side.SERVER) {
            switch (kind) {
                case BlueprintPlacementProtocol.KIND_PROJECTION_CREATE:
                    limit = BlueprintPlacementProtocol.MAX_CREATE_HEADER_BYTES + CONTROL_BYTES;
                    break;
                case BlueprintPlacementProtocol.KIND_UPLOAD_SHARD:
                    limit = BlueprintPlacementProtocol.MAX_UPLOAD_SHARD_BYTES + 256;
                    break;
                case BlueprintPlacementProtocol.KIND_PROJECTION_OPERATION:
                    limit = CONTROL_BYTES;
                    break;
                case BlueprintPlacementProtocol.KIND_LIMIT_REQUEST:
                    limit = 10;
                    break;
                case BlueprintPlacementProtocol.KIND_CAPABILITY_DECLARE:
                    limit = PLACEMENT_BYTES;
                    break;
                default: throw new IOException("Invalid C2S placement message kind");
            }
        } else {
            switch (kind) {
                case BlueprintPlacementProtocol.KIND_PROJECTION_VIEW:
                    limit = PLACEMENT_BYTES;
                    break;
                case BlueprintPlacementProtocol.KIND_PROJECTION_RECEIPT:
                case BlueprintPlacementProtocol.KIND_UPLOAD_STATUS:
                case BlueprintPlacementProtocol.KIND_PROJECTION_INVALIDATION:
                    limit = CONTROL_BYTES;
                    break;
                case BlueprintPlacementProtocol.KIND_LIMIT_RESULT:
                    limit = 10;
                    break;
                default: throw new IOException("Invalid S2C placement message kind");
            }
        }
        if (packet.totalBytes > limit) throw new IOException("Placement frame exceeds its business decode budget");
    }

    private static void rejectTransfer(State state, Peer peer, Packet packet, String reason) {
        state.warn(reason);
        if (packet.callId <= 0L) return;
        // 失败归属只取首帧锁定的 (连接、路由、callId)，后片不能借改写 callId 伤及另一请求。
        state.cancelTransfers(peer, packet.route, packet.callId);
        if (state.side == Side.CLIENT) {
            Call call = state.pending.get(packet.callId);
            if (call != null && call.peer == peer && call.route == packet.route) {
                state.pending.remove(packet.callId);
                state.sendCancel(peer, packet.route, packet.callId);
                call.result.completeExceptionally(new IOException(reason));
            }
        } else if (packet.type == REQUEST) {
            RequestContext previous = state.requests.remove(new Key(peer, packet.route, packet.callId));
            if (previous != null) previous.cancelled = true;
            new RequestContext(peer, packet.route, packet.callId).fail(new IOException(reason));
        }
    }

    /** 短帧反序列化在任何分配前检查字节数；正文限额再按业务路由判定。 */
    public static final class Packet implements IMessage {
        private Route route;
        private byte type;
        private long messageId, callId, streamId;
        private int status, totalBytes, offset, sequence;
        private byte[] payload;
        public Packet() {}
        private Packet(Route route, byte type, long messageId, long callId, int status,
            int totalBytes, int offset, long streamId, int sequence, byte[] payload) {
            this.route = route; this.type = type; this.messageId = messageId; this.callId = callId;
            this.status = status; this.totalBytes = totalBytes; this.offset = offset;
            this.streamId = streamId; this.sequence = sequence; this.payload = payload;
        }
        @Override
        public void fromBytes(ByteBuf input) {
            int length = input.readableBytes();
            if (length < WIRE_HEADER_BYTES || length > WIRE_HEADER_BYTES + FRAGMENT_BYTES) {
                input.skipBytes(length);
                return;
            }
            route = Route.fromWire(input.readUnsignedByte());
            type = input.readByte(); messageId = input.readLong(); callId = input.readLong();
            status = input.readInt(); totalBytes = input.readInt(); offset = input.readInt();
            streamId = input.readLong(); sequence = input.readInt();
            payload = new byte[input.readableBytes()];
            input.readBytes(payload);
        }
        @Override
        public void toBytes(ByteBuf output) {
            output.writeByte(route.wire); output.writeByte(type); output.writeLong(messageId); output.writeLong(callId);
            output.writeInt(status); output.writeInt(totalBytes); output.writeInt(offset);
            output.writeLong(streamId); output.writeInt(sequence); output.writeBytes(payload);
        }
        private boolean valid() {
            if (route == null || payload == null || payload.length > FRAGMENT_BYTES || messageId <= 0L
                || type < MESSAGE || type > READING || offset < 0 || totalBytes < 0 || offset > totalBytes
                || payload.length > totalBytes - offset || (payload.length == 0 && totalBytes != 0)) return false;
            if (type == READING) return route.isReading() && callId == 0L && offset == 0 && totalBytes == payload.length
                && status == 0 && sequence >= 0 && payload.length <= readingLimit(route);
            if (route.isReading() || streamId != 0L || sequence != 0) return false;
            if (type == MESSAGE) return route == Route.PLACEMENT && callId == 0L && status == 0 && totalBytes <= PLACEMENT_BYTES;
            if (route != Route.CAPTURE && route != Route.LIBRARY || callId <= 0L) return false;
            if (type == CANCEL) return status == 0 && totalBytes == 0 && offset == 0;
            if (type == REQUEST) return status == 0 && totalBytes <= CONTROL_BYTES;
            if (type == FAILURE) return status == 0 && totalBytes <= FAILURE_BYTES;
            return type == RESPONSE && (status == 200 && totalBytes <= STREAM_BYTES
                || status >= 400 && status <= 599 && totalBytes <= FAILURE_BYTES);
        }
        private boolean direction(Side side) {
            if (type == MESSAGE) return true;
            if (type == REQUEST || type == CANCEL) return side == Side.SERVER;
            return side == Side.CLIENT;
        }
    }

    public static final class ReliableHandler implements IMessageHandler<Packet, IMessage> {
        @Override public IMessage onMessage(Packet packet, MessageContext context) {
            receive(packet, context, false);
            return null;
        }
    }
    public static final class ReadingPacketHandler implements IMessageHandler<Packet, IMessage> {
        @Override public IMessage onMessage(Packet packet, MessageContext context) {
            receive(packet, context, true);
            return null;
        }
    }

    private static int readingLimit(Route route) {
        return route == Route.CAPTURE_PROGRESS ? BlueprintCaptureProtocol.PROGRESS_PAYLOAD_MAX_BYTES
            : BlueprintPlacementProtocol.PROGRESS_PAYLOAD_MAX_BYTES;
    }
    private static long nextId() {
        long id = IDS.incrementAndGet();
        if (id <= 0L) throw new IllegalStateException("Architect transport identity exhausted");
        return id;
    }

    private static final class Peer {
        final State state;
        final INetHandler identity;
        final EntityPlayerMP player;
        final NetworkManager manager;
        final long epoch;
        volatile boolean closed;
        Peer(State state, INetHandler identity, EntityPlayerMP player, NetworkManager manager) {
            this.state = state; this.identity = identity; this.player = player; this.manager = manager;
            epoch = state.epoch;
        }
        boolean current() {
            return !closed && state.scheduler.isCurrent(epoch) && manager.isChannelOpen()
                && (player == null || player.playerNetServerHandler == identity
                    && player.playerNetServerHandler.playerEntity == player);
        }
        void close(String reason) {
            closed = true;
            manager.closeChannel(new ChatComponentText(reason));
        }
    }

    /** Key 的连接身份按实例隔离；同一 UUID 的不同连接绝不共用在途资源。 */
    private static final class Key {
        final Peer peer;
        final Route route;
        final long id;
        Key(Peer peer, Route route, long id) { this.peer = peer; this.route = route; this.id = id; }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key)) return false;
            Key key = (Key) other;
            return peer == key.peer && route == key.route && id == key.id;
        }
        @Override public int hashCode() {
            return 31 * (31 * System.identityHashCode(peer) + route.wire) + Long.hashCode(id);
        }
    }

    private static final class Assembly {
        final Packet first;
        final List<byte[]> fragments = new ArrayList<byte[]>();
        long touched = System.nanoTime();
        int bytes;
        boolean complete, ready;
        byte[] body;
        volatile boolean invalid;
        FutureTask<byte[]> materialization;
        Throwable materializationFailure;
        Assembly(Packet first) { this.first = first; }
        boolean matches(Packet packet) {
            return packet.type == first.type && packet.callId == first.callId && packet.status == first.status
                && packet.totalBytes == first.totalBytes && packet.offset == bytes;
        }
        void append(byte[] fragment) { fragments.add(fragment); bytes += fragment.length; touched = System.nanoTime(); }
        void cancel() {
            invalid = true;
            if (materialization != null && MATERIALIZER.remove(materialization)) {
                // 尚未开始可立即终结；已在复制的任务只标invalid，由其实际退出后回接释放预算。
                materialization.cancel(false);
            }
        }
        byte[] finish() {
            if (invalid) throw new CancellationException("Architect frame was invalidated");
            if (fragments.size() == 1) return fragments.get(0);
            // 声明长度不换取分配：实际收到且累计通过限额之后，才分配完整业务片。
            byte[] body = new byte[bytes];
            int cursor = 0;
            for (byte[] fragment : fragments) {
                if (invalid) throw new CancellationException("Architect frame was invalidated");
                System.arraycopy(fragment, 0, body, cursor, fragment.length);
                cursor += fragment.length;
            }
            return body;
        }
    }

    private static final class Outgoing {
        final Peer peer;
        final Route route;
        final byte type;
        final long id = nextId();
        final long callId;
        final int status;
        final byte[] body;
        int offset;
        boolean sent;
        Outgoing(Peer peer, Route route, byte type, long callId, int status, byte[] body) {
            this.peer = peer; this.route = route; this.type = type; this.callId = callId; this.status = status;
            this.body = Objects.requireNonNull(body, "body");
            Packet first = new Packet(route, type, id, callId, status, body.length, 0, 0L, 0,
                new byte[Math.min(FRAGMENT_BYTES, body.length)]);
            if (!first.valid()) throw new IllegalArgumentException("Architect logical frame exceeds its route limit");
        }
        Packet fragment() {
            int length = Math.min(FRAGMENT_BYTES, body.length - offset);
            byte[] payload = new byte[length];
            System.arraycopy(body, offset, payload, 0, length);
            Packet packet = new Packet(route, type, id, callId, status, body.length, offset, 0L, 0, payload);
            offset += length;
            sent = true;
            return packet;
        }
        boolean finished() { return sent && offset == body.length; }
    }

    private static final class State {
        final Side side;
        final ArchitectNetworkScheduler scheduler = new ArchitectNetworkScheduler();
        final Map<INetHandler, Peer> peers = new IdentityHashMap<INetHandler, Peer>();
        final Map<Long, Call> pending = new LinkedHashMap<Long, Call>();
        final Map<Key, RequestContext> requests = new LinkedHashMap<Key, RequestContext>();
        final Map<Key, Assembly> incoming = new LinkedHashMap<Key, Assembly>();
        final Map<Key, ArrayDeque<Assembly>> completedLanes = new LinkedHashMap<Key, ArrayDeque<Assembly>>();
        final Map<Key, ArrayDeque<Outgoing>> outgoing = new LinkedHashMap<Key, ArrayDeque<Outgoing>>();
        final Map<Key, Packet> latest = new LinkedHashMap<Key, Packet>();
        final Map<Key, Integer> readingSequences = new LinkedHashMap<Key, Integer>(16, 0.75F, true);
        Peer client;
        long epoch, incomingBytes, outgoingBytes;
        int outgoingCount;
        long sent, received, completed, cancelled, timeouts, rejected, nextWarning;
        State(Side side) { this.side = side; }
        synchronized void reset(boolean active, INetHandler identity, NetworkManager manager) {
            for (RequestContext context : requests.values()) context.cancelled = true;
            for (Peer peer : peers.values()) peer.closed = true;
            if (client != null) client.closed = true;
            epoch = scheduler.reset(active);
            for (Call call : pending.values()) call.result.completeExceptionally(new IOException("Architect connection changed"));
            for (Assembly assembly : incoming.values()) assembly.cancel();
            pending.clear(); requests.clear(); peers.clear(); incoming.clear(); completedLanes.clear(); outgoing.clear(); latest.clear(); readingSequences.clear();
            incomingBytes = 0L; outgoingBytes = 0L; outgoingCount = 0;
            client = identity == null ? null : new Peer(this, identity, null, manager);
        }
        Peer requireClient() {
            if (reliable == null || client == null || !client.current()) throw new IllegalStateException("Architect client connection is not ready");
            return client;
        }
        Peer serverPeer(INetHandler identity, EntityPlayerMP player, NetworkManager manager) {
            if (!scheduler.isCurrent(epoch) || player == null || manager == null || !manager.isChannelOpen()) return null;
            if (player.playerNetServerHandler != identity || player.playerNetServerHandler.playerEntity != player) return null;
            Peer peer = peers.get(identity);
            // 原版重生可能沿用 handler / manager 但替换玩家实例；旧实例排队事件不能借新玩家执行。
            if (peer != null && !peer.closed && peer.player != player) {
                release(peer);
                peer = new Peer(this, identity, player, manager);
                peers.put(identity, peer);
            }
            if (peer == null && peers.size() < MAX_PEERS) {
                peer = new Peer(this, identity, player, manager);
                peers.put(identity, peer);
            }
            return peer;
        }
        void enqueue(Outgoing frame) {
            if (!frame.peer.current()) throw new IllegalStateException("Architect connection is closed");
            int countLimit = frame.type == CANCEL ? MAX_OUTGOING + MAX_PENDING : MAX_OUTGOING;
            if (outgoingCount >= countLimit || frame.body.length > STREAM_BYTES - outgoingBytes) {
                if (side == Side.SERVER) frame.peer.close("Architect send queue capacity exceeded");
                throw new IllegalStateException("Architect outgoing queue is full");
            }
            Key lane = new Key(frame.peer, frame.route, 0L);
            ArrayDeque<Outgoing> queue = outgoing.get(lane);
            if (queue == null) { queue = new ArrayDeque<Outgoing>(); outgoing.put(lane, queue); }
            if (frame.type == CANCEL) queue.addFirst(frame);
            else queue.addLast(frame);
            outgoingBytes += frame.body.length;
            outgoingCount++;
        }
        void releaseOutgoing(Outgoing frame) { outgoingBytes -= frame.body.length; outgoingCount--; }
        void sendCancel(Peer peer, Route route, long id) {
            if (!peer.current()) return;
            try {
                enqueue(new Outgoing(peer, route, CANCEL, id, 0, new byte[0]));
            } catch (RuntimeException failure) {
                warn("取消控制队列达到限额");
                peer.close("Architect cancellation transport failed");
            }
        }
        void cancelTransfers(Peer peer, Route route, long callId) {
            Iterator<Map.Entry<Key, Assembly>> assemblies = incoming.entrySet().iterator();
            while (assemblies.hasNext()) {
                Map.Entry<Key, Assembly> entry = assemblies.next();
                if (entry.getKey().peer == peer && entry.getKey().route == route && entry.getValue().first.callId == callId) {
                    Assembly assembly = entry.getValue();
                    if (assembly.complete) assembly.cancel();
                    else { incomingBytes -= assembly.bytes; assemblies.remove(); }
                }
            }
            Iterator<Map.Entry<Key, ArrayDeque<Outgoing>>> lanes = outgoing.entrySet().iterator();
            while (lanes.hasNext()) {
                Map.Entry<Key, ArrayDeque<Outgoing>> lane = lanes.next();
                if (lane.getKey().peer != peer || lane.getKey().route != route) continue;
                Iterator<Outgoing> frames = lane.getValue().iterator();
                while (frames.hasNext()) {
                    Outgoing frame = frames.next();
                    if (frame.callId == callId) { releaseOutgoing(frame); frames.remove(); }
                }
                if (lane.getValue().isEmpty()) lanes.remove();
            }
        }
        void release(Peer peer) {
            peer.closed = true;
            Iterator<Map.Entry<Key, RequestContext>> contexts = requests.entrySet().iterator();
            while (contexts.hasNext()) {
                Map.Entry<Key, RequestContext> entry = contexts.next();
                if (entry.getKey().peer == peer) { entry.getValue().cancelled = true; contexts.remove(); }
            }
            Iterator<Map.Entry<Key, Assembly>> assemblies = incoming.entrySet().iterator();
            while (assemblies.hasNext()) {
                Map.Entry<Key, Assembly> entry = assemblies.next();
                if (entry.getKey().peer == peer) {
                    Assembly assembly = entry.getValue();
                    if (assembly.complete) assembly.cancel();
                    else { incomingBytes -= assembly.bytes; assemblies.remove(); }
                }
            }
            Iterator<Map.Entry<Key, ArrayDeque<Outgoing>>> lanes = outgoing.entrySet().iterator();
            while (lanes.hasNext()) {
                Map.Entry<Key, ArrayDeque<Outgoing>> lane = lanes.next();
                if (lane.getKey().peer == peer) {
                    for (Outgoing frame : lane.getValue()) releaseOutgoing(frame);
                    lanes.remove();
                }
            }
            latest.keySet().removeIf(key -> key.peer == peer);
            readingSequences.keySet().removeIf(key -> key.peer == peer);
        }
        void expire() {
            long now = System.nanoTime();
            List<Call> expiredCalls = new ArrayList<Call>();
            Iterator<Call> calls = pending.values().iterator();
            while (calls.hasNext()) {
                Call call = calls.next();
                if (!call.peer.current() || call.deadline - now <= 0L) { calls.remove(); expiredCalls.add(call); }
            }
            for (Call call : expiredCalls) {
                cancelTransfers(call.peer, call.route, call.id);
                sendCancel(call.peer, call.route, call.id);
                timeouts++;
                call.result.completeExceptionally(new TimeoutException("Architect request timed out"));
            }
            Iterator<Map.Entry<Key, RequestContext>> contexts = requests.entrySet().iterator();
            while (contexts.hasNext()) {
                RequestContext context = contexts.next().getValue();
                if (!context.peer.current() || context.deadline - now <= 0L) {
                    context.cancelled = true; contexts.remove(); timeouts++;
                }
            }
            Iterator<Map.Entry<Key, Assembly>> assemblies = incoming.entrySet().iterator();
            while (assemblies.hasNext()) {
                Map.Entry<Key, Assembly> entry = assemblies.next();
                Assembly assembly = entry.getValue();
                if (!assembly.invalid && (!entry.getKey().peer.current() || now - assembly.touched >= FRAGMENT_TIMEOUT_NANOS)) {
                    if (assembly.complete) assembly.cancel();
                    else { incomingBytes -= assembly.bytes; assemblies.remove(); }
                    timeouts++;
                }
            }
            Iterator<Peer> connections = peers.values().iterator();
            while (connections.hasNext()) {
                Peer peer = connections.next();
                if (!peer.manager.isChannelOpen()) { release(peer); connections.remove(); }
            }
        }
        void warn(String reason) {
            rejected++;
            long now = System.nanoTime();
            if (nextWarning == 0L || now - nextWarning >= 0L) {
                nextWarning = now + 5L * 1_000_000_000L;
                QzArchitect.LOG.warn("Architect 网络拒绝：side={} reason={} cumulative={}", side, reason, rejected);
            }
        }
        synchronized String snapshot() {
            return side + "{rx=" + received + ",tx=" + sent + ",complete=" + completed + ",cancel=" + cancelled
                + ",timeout=" + timeouts + ",reject=" + rejected + ",pending=" + pending.size()
                + ",requests=" + requests.size() + ",assembling=" + incoming.size() + ",incomingBytes=" + incomingBytes
                + ",outgoing=" + outgoingCount + ",outgoingBytes=" + outgoingBytes + ",readings=" + latest.size()
                + "," + scheduler.snapshot() + "}";
        }
    }

    /** 给运行时探针与运维脚本读取的有界快照，不含玩家、世界或正文内容。 */
    public static String probeSnapshot() { return SERVER.snapshot() + " " + CLIENT.snapshot() + " " + CaptureDownloadSession.probeSnapshot(); }
    private static synchronized void probe() {
        if (!Boolean.getBoolean("qz.architect.runtimeProbe")) return;
        long now = System.nanoTime();
        if (nextProbeNanos != 0L && now - nextProbeNanos < 0L) return;
        nextProbeNanos = now + 5L * 1_000_000_000L;
        QzArchitect.LOG.info("[ArchitectRuntimeProbe] transport {}", probeSnapshot());
    }
}
