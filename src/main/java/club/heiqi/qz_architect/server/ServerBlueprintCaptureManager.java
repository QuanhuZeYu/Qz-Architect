package club.heiqi.qz_architect.server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.capture.BlueprintCaptureAdapters;
import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.io.QzbpBinaryCodec;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.job.BlueprintJobStage;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.MinecraftWorldCaptureSource;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.WorldServer;

/** Incrementally generates one authoritative QZBP snapshot from the integrated server world. */
public final class ServerBlueprintCaptureManager {

    private static final int MIN_WORLD_XZ = -30_000_000;
    private static final int MAX_WORLD_XZ_EXCLUSIVE = 30_000_000;
    private static final int CHUNKS_PER_TICK = 1024;
    private static final ServerBlueprintCaptureManager INSTANCE = new ServerBlueprintCaptureManager();

    private final LegacyBlockStateAdapter stateAdapter = new LegacyBlockStateAdapter();
    private final MinecraftTileEntityDataAdapter tileEntityAdapter = new MinecraftTileEntityDataAdapter();
    private boolean registered;
    private CaptureJob activeJob;

    private ServerBlueprintCaptureManager() {}

    public static ServerBlueprintCaptureManager getInstance() {
        return INSTANCE;
    }

    public synchronized void register() {
        if (registered) {
            return;
        }
        FMLCommonHandler.instance().bus().register(this);
        registered = true;
    }

    public void submit(
        EntityPlayerMP player,
        Request request,
        long maxResponseBytes,
        Cancellation cancellation,
        Completion completion) {
        if (activeJob != null) {
            completion.complete(Result.failure(Status.CAPTURE_FAILED));
            return;
        }
        Status scopeFailure = scopeFailure(player, request);
        if (scopeFailure != null) {
            completion.complete(Result.failure(scopeFailure));
            return;
        }
        if (!validBounds(request)) {
            completion.complete(Result.failure(Status.INVALID_REQUEST));
            return;
        }
        try {
            activeJob = new CaptureJob(player, request, maxResponseBytes, cancellation, completion);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not start server-authoritative capture " + request.getRequestId(), failure);
            completion.complete(Result.failure(Status.CAPTURE_FAILED));
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.START || activeJob == null) {
            return;
        }
        activeJob.step();
        if (activeJob.isDone()) {
            activeJob = null;
        }
    }

    public void onServerStopping() {
        if (activeJob != null) {
            activeJob.stop();
            activeJob = null;
        }
    }

    private final class CaptureJob {

        // 阶段改由统一生命周期枚举表达（捕获侧只有 SCANNING / ENCODING / 终态三种取值）

        private final EntityPlayerMP player;
        private final Request request;
        private final Cancellation cancellation;
        private final Completion completion;
        private final WorldServer world;
        private final BlueprintHeader header;
        private final QzbpBinaryCodec.CubicCellSource source;
        private final LimitedOutputStream output;
        private final QzbpCodec.StreamingWriter writer;
        private final int minChunkX;
        private final int maxChunkX;
        private final int minChunkZ;
        private final int maxChunkZ;

        private final JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        private int chunkX;
        private int chunkZ;
        private long cellIndex;

        private CaptureJob(
            EntityPlayerMP player,
            final Request request,
            long maxResponseBytes,
            Cancellation cancellation,
            Completion completion) throws IOException {
            this.player = player;
            this.request = request;
            this.cancellation = cancellation;
            this.completion = completion;
            world = (WorldServer) player.worldObj;
            header = new BlueprintHeader(
                ContentId.parse(request.getBlueprintId()),
                request.getBlueprintName(),
                size(request.getMinX(), request.getMaxX()),
                size(request.getMinY(), request.getMaxY()),
                size(request.getMinZ(), request.getMaxZ()),
                // 原点来自捕获请求（客户端第一角的局部坐标），服务端只做域校验不重算
                request.getOriginX(),
                request.getOriginY(),
                request.getOriginZ());
            // 平台侧读取收拢到 MinecraftWorldCaptureSource（此前是与客户端逐字重复的匿名实现）；
            // 坐标语义仍由本处给：服务端只做 int 溢出检查，客户端那版还带区域范围检查
            MinecraftWorldCaptureSource captureSource = new MinecraftWorldCaptureSource(
                world,
                stateAdapter::read,
                tileEntityAdapter::capture,
                new MinecraftWorldCaptureSource.LocalToWorld() {

                    @Override
                    public int x(long localX) {
                        return coordinate(request.getMinX(), localX);
                    }

                    @Override
                    public int y(long localY) {
                        return coordinate(request.getMinY(), localY);
                    }

                    @Override
                    public int z(long localZ) {
                        return coordinate(request.getMinZ(), localZ);
                    }
                });
            // 采集口径交给创建扩展点决定（第三方可接管；无人接管才回落内置的原版实现）
            QzbpBinaryCodec.CubicCellSource cells = BlueprintCaptureAdapters.capture(
                header, captureSource.stateSource(), captureSource.tileEntitySource());
            if (cells == null) {
                // 冻结后内置实现总在链上，取不到只可能是加载期没接上——如实报错，不猜一个来源
                throw new IOException("No blueprint capture adapter accepted the capture request");
            }
            source = cells;
            output = new LimitedOutputStream(maxResponseBytes);
            writer = QzbpCodec.streamingWriter(header, output);
            minChunkX = request.getMinX() >> 4;
            maxChunkX = request.getMaxX() >> 4;
            minChunkZ = request.getMinZ() >> 4;
            maxChunkZ = request.getMaxZ() >> 4;
            chunkX = minChunkX;
            chunkZ = minChunkZ;
            // 作业一建好就进入扫描阶段（CREATED 不停留）；此后每次状态迁移都是取消的受理点
            lifecycle.advanceTo(BlueprintJobStage.SCANNING);
        }

        private void step() {
            if (lifecycle.isTerminal()) {
                return;
            }
            if (cancellation.isCancelled()) {
                // 迁移点受理取消：仍是静默结束（不回报终态）——本批只把「阶段」换成显式生命周期，
                // 行为不变；「取消必须回报终态」属协议面，留给后续批次与 wire 一起改
                lifecycle.advanceTo(BlueprintJobStage.CANCELLED);
                return;
            }
            Status scopeFailure = scopeFailure(player, request);
            if (scopeFailure != null) {
                finish(Result.failure(scopeFailure));
                return;
            }
            try {
                if (lifecycle.stage() == BlueprintJobStage.SCANNING) {
                    checkChunks();
                } else {
                    captureCell();
                }
            } catch (IOException | RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("Server-authoritative blueprint capture failed for request "
                    + request.getRequestId(), failure);
                finish(Result.failure(Status.CAPTURE_FAILED));
            }
        }

        private void checkChunks() {
            if (world.getChunkProvider() == null) {
                finish(Result.failure(Status.CHUNK_UNLOADED));
                return;
            }
            int processed = 0;
            while (processed < CHUNKS_PER_TICK && chunkX <= maxChunkX) {
                if (!world.getChunkProvider().chunkExists(chunkX, chunkZ)) {
                    finish(Result.failure(Status.CHUNK_UNLOADED));
                    return;
                }
                if (chunkZ == maxChunkZ) {
                    chunkX++;
                    chunkZ = minChunkZ;
                } else {
                    chunkZ++;
                }
                processed++;
            }
            if (chunkX > maxChunkX) {
                lifecycle.advanceTo(BlueprintJobStage.ENCODING);
            }
        }

        private void captureCell() throws IOException {
            if (cellIndex == header.getCellCount()) {
                writer.complete();
                finish(Result.success(output.toByteArrayOwned()));
                return;
            }
            if (!cellChunksLoaded(cellIndex)) {
                finish(Result.failure(Status.CHUNK_UNLOADED));
                return;
            }
            CubicCell cell = source.get(cellIndex);
            writer.append(cell);
            cellIndex++;
        }

        private boolean cellChunksLoaded(long index) {
            long localMinX = header.getCellX(index) * CubicCell.EDGE;
            long localMinZ = header.getCellZ(index) * CubicCell.EDGE;
            int worldMinX = coordinate(request.getMinX(), localMinX);
            int worldMinZ = coordinate(request.getMinZ(), localMinZ);
            int worldMaxX = coordinate(
                request.getMinX(),
                Math.min(header.getSizeX() - 1L, localMinX + CubicCell.EDGE - 1L));
            int worldMaxZ = coordinate(
                request.getMinZ(),
                Math.min(header.getSizeZ() - 1L, localMinZ + CubicCell.EDGE - 1L));
            for (int x = worldMinX >> 4; x <= worldMaxX >> 4; x++) {
                for (int z = worldMinZ >> 4; z <= worldMaxZ >> 4; z++) {
                    if (!world.getChunkProvider().chunkExists(x, z)) {
                        return false;
                    }
                }
            }
            return true;
        }

        private void stop() {
            if (!lifecycle.isTerminal()) {
                finish(Result.failure(Status.CAPTURE_FAILED));
            }
        }

        private void finish(Result result) {
            if (lifecycle.isTerminal()) {
                return;
            }
            // 成功与失败分别落到两个终态（此前都写成 DONE，从状态上区分不开）；成功必经 FINALIZING 收口
            // （本作业的收口点是 writer.complete() ＋ 交出整份字节）。这条规则由 JobLifecycle.finish 持有：
            // S9-1 首版把收口写在调用方、漏掉后成功路径 100% 失败（异常被 step 的 catch 吞成 CAPTURE_FAILED）
            // 而单测全绿——留在调用方就只能靠端到端复现才发现。
            lifecycle.finish(result.getStatus() == Status.SUCCESS);
            completion.complete(result);
        }

        private boolean isDone() {
            return lifecycle.isTerminal();
        }
    }

    private static Status scopeFailure(EntityPlayerMP player, Request request) {
        if (player == null || player.mcServer == null) {
            return Status.OWNER_ONLY;
        }
        MinecraftServer server = player.mcServer;
        String owner = server.getServerOwner();
        if (!server.isSinglePlayer()
            || owner == null
            || !owner.equalsIgnoreCase(player.getCommandSenderName())) {
            return Status.OWNER_ONLY;
        }
        if (!(player.worldObj instanceof WorldServer)
            || player.dimension != request.getDimension()
            || player.worldObj.provider == null
            || player.worldObj.provider.dimensionId != request.getDimension()
            || player.isDead
            || server.getConfigurationManager() == null
            || !server.getConfigurationManager().playerEntityList.contains(player)) {
            return Status.WORLD_CHANGED;
        }
        return null;
    }

    private static boolean validBounds(Request request) {
        return request.getMinX() >= MIN_WORLD_XZ
            && request.getMaxX() < MAX_WORLD_XZ_EXCLUSIVE
            && request.getMinZ() >= MIN_WORLD_XZ
            && request.getMaxZ() < MAX_WORLD_XZ_EXCLUSIVE
            && request.getMinY() >= 0
            && request.getMaxY() < 256;
    }

    private static long size(int minimum, int maximum) {
        return (long) maximum - minimum + 1L;
    }

    private static int coordinate(int minimum, long local) {
        return Math.toIntExact((long) minimum + local);
    }

    public interface Cancellation {

        boolean isCancelled();
    }

    public interface Completion {

        void complete(Result result);
    }

    public static final class Result {

        private final Status status;
        private final byte[] qzbp;

        private Result(Status status, byte[] qzbp) {
            this.status = status;
            this.qzbp = qzbp;
        }

        public static Result success(byte[] qzbp) {
            return new Result(Status.SUCCESS, qzbp);
        }

        public static Result failure(Status status) {
            if (status == Status.SUCCESS) {
                throw new IllegalArgumentException("Failure result cannot use SUCCESS");
            }
            return new Result(status, null);
        }

        public Status getStatus() {
            return status;
        }

        public byte[] takeQzbp() {
            return qzbp;
        }
    }

    private static final class LimitedOutputStream extends OutputStream {

        private final long maxBytes;
        private final ByteArrayOutputStream delegate = new ByteArrayOutputStream();
        private long size;

        private LimitedOutputStream(long maxBytes) {
            if (maxBytes < 1L) {
                throw new IllegalArgumentException("Capture response envelope must be positive");
            }
            this.maxBytes = maxBytes;
        }

        @Override
        public void write(int value) throws IOException {
            requireCapacity(1);
            delegate.write(value);
            size++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            if (bytes == null || offset < 0 || length < 0 || offset > bytes.length - length) {
                throw new IndexOutOfBoundsException();
            }
            requireCapacity(length);
            delegate.write(bytes, offset, length);
            size += length;
        }

        private void requireCapacity(int additional) throws IOException {
            if (additional > maxBytes - size) {
                throw new IOException("QZBP exceeds the Qz-UILib Stream response envelope");
            }
        }

        private byte[] toByteArrayOwned() {
            return delegate.toByteArray();
        }
    }
}
