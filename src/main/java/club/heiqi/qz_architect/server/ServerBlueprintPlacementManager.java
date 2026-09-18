package club.heiqi.qz_architect.server;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException;
import club.heiqi.qz_architect.blueprint.io.MalformedBlueprintException;
import club.heiqi.qz_architect.blueprint.job.BlueprintJobStage;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementCancelPolicy;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.ScopedPlacementCursor;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.DecodeLimits;
import club.heiqi.qz_architect.integration.minecraft.BlockIdentityResolver;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.MinecraftBlockIdentity;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementStateResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.InventoryVerdict;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapterFactory;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import club.heiqi.qz_architect.integration.minecraft.RollbackNoticeStore;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Cancel;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CancelRejected;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.LayerSpec;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.PreflightDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Progress;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Result;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.world.WorldServer;

/** 持有唯一的仅房主放置事务，并在服务端线程上推进它。 */
public final class ServerBlueprintPlacementManager {

    /**
     * 每 tick 的时间预算（纳秒）：阶段推进的实际速率交给「这一 tick 花了多久」，
     * 而不是写死的格数。
     *
     * <p><b>为什么改时间预算</b>：格的代价不是常数——TE NBT 恢复远贵于空气格，固定格数在混合内容
     * 下会让单 tick 时长爆炸（4096 格全是带 NBT 的容器与全是空气，耗时差几个数量级）；
     * 反过来在快机器上固定格数又白等几十个 tick。时间预算自适应：机器快则推进多、慢则让出，
     * 天然不卡服。这与客户端预览既有做法同源（见 {@code BlueprintPreviewRenderer} 的
     * {@code GHOST_SCAN_BUDGET_NANOS}）。</p>
     *
     * <p><b>仍然保留格数上限</b>：预算是"最长用时"，不是"最多格数"。若单格极快（例如纯空气），
     * 光看时间会把一整份巨构塞进一个 tick，导致 tick 内其它工作被饿死、也让取消请求迟迟排不上队。
     * 因此再加一道"单 tick 最多推进多少格"的兜底，两者取先到者。</p>
     *
     * <p>取值待实机标定（设计稿第七节第 1 条）；标定前按保守值给，不写死"永远正确"的假设。</p>
     */
    private static final long STAGE_BUDGET_NANOS = 5_000_000L;

    /** 单 tick 最多推进的格数（与 {@link #STAGE_BUDGET_NANOS} 取先到者）。 */
    private static final int PREFLIGHT_PER_TICK = 8192;
    private static final int APPLY_PER_TICK = 2048;
    private static final int VERIFY_PER_TICK = 8192;
    private static final int ROLLBACK_PER_TICK = 2048;
    private static final int NOTIFY_PER_TICK = 8192;

    /** 阶段未变化时的进度发送间隔（tick）；阶段变化必发。 */
    private static final int PROGRESS_TICKS_PER_FRAME = 5;
    private static final ServerBlueprintPlacementManager INSTANCE = new ServerBlueprintPlacementManager();

    private final LegacyBlockStateAdapter stateAdapter = new LegacyBlockStateAdapter();
    private final MinecraftTileEntityDataAdapter tileEntityAdapter = new MinecraftTileEntityDataAdapter();
    private boolean registered;
    private PlacementJob activeJob;

    private ServerBlueprintPlacementManager() {}

    public static ServerBlueprintPlacementManager getInstance() {
        return INSTANCE;
    }

    public synchronized void register() {
        if (registered) {
            return;
        }
        FMLCommonHandler.instance().bus().register(this);
        registered = true;
    }

    /**
     * 受理一次放置请求。
     *
     * <p>终态与拒绝都经 {@code completion} 回报（与捕获侧 {@code ServerBlueprintCaptureManager.submit}
     * 同形）：服务端层只产出结果，怎么送由调用方决定。此前这些回执在方法内部直连网络层，仓内因此
     * 拿不到任何受理级证据——受理/拒绝语义（作用域、队忙、上限、区块、账本建立失败）全是空白。</p>
     *
     * @param completion 终态回报端口（调用方接网络层；用例接记录器）
     */
    public void submit(EntityPlayerMP player, Request request, Completion completion) {
        Status scopeFailure = scopeFailure(player, request.getDimension());
        if (scopeFailure != null) {
            completion.complete(new Result(request.getRequestId(), scopeFailure, 0L));
            return;
        }
        if (activeJob != null) {
            completion.complete(new Result(request.getRequestId(), Status.BUSY, 0L));
            return;
        }

        byte[] qzbp = request.getQzbp();
        // 受理点只认该玩家的生效上限（C2S 夹取结果）；从未提交过偏好的玩家回落服务端上限
        int effectiveLimit = ServerBlueprintLimitRegistry.getInstance().effectiveLimitFor(player);
        if (effectiveLimit <= 0 || qzbp.length > effectiveLimit) {
            QzArchitect.LOG.warn(
                "Rejected blueprint placement request {}: qzbp is {} bytes, above the effective blueprint"
                    + " limit {} (client preference clamped by the server maxQzbpBytes limit)",
                Long.valueOf(request.getRequestId()),
                Integer.valueOf(qzbp.length),
                Integer.valueOf(effectiveLimit));
            completion.complete(new Result(request.getRequestId(), Status.BLUEPRINT_TOO_LARGE, 0L));
            return;
        }

        try {
            // 这里必须用**整份物化**解码，不能用按需解码（LazyBlueprint）——原因见下：
            //
            // 放置的五阶段都按「变换后线性序」推进，而 cell 在 QZBP 里的存储序与之不同构
            // （变换还会把该序进一步打乱）。按需解码只向前扫、回退即重开流，在这种访问模式下
            // 会退化成"每个 cell 都可能触发一次从头重扫"：独立审查实测 256×32×256 蓝图
            // 从 65 ms 放大到 102.5 s（约 4000×），256³ 外推 8.8–140 小时，单 tick 冻结 0.4–3 s。
            //
            // 本仓取向是「框架正确 > 动态化 > 运行效率 > 内存占用」：用 4000× 的时间换 32 MiB
            // 内存是本末倒置。按需解码的正确用法是「段内顺序消费」（设计稿 2.9 的段流水线），
            // 在段划分落地之前，放置路径继续整份解码。
            Blueprint blueprint = PlacementBlueprints.decode(qzbp, ServerPlacementConfig.decodePolicy());
            TransformedPlacementCursor transformed = new TransformedPlacementCursor(
                blueprint, request.getTransform(), stateAdapter);
            // 层规格只收缩遍历范围与事务边界；origin 始终是完整变换后 AABB 的 min 角
            PlacementScope scope = resolveScope(request.getLayer(), transformed.getDimensions());
            ScopedPlacementCursor cursor = new ScopedPlacementCursor(transformed, scope);
            PlacementBounds bounds = PlacementBounds.at(
                request.getOriginX() + (int) scope.offsetX(),
                request.getOriginY() + (int) scope.offsetY(),
                request.getOriginZ() + (int) scope.offsetZ(),
                cursor.getDimensions().getSizeX(),
                cursor.getDimensions().getSizeY(),
                cursor.getDimensions().getSizeZ());
            WorldServer world = (WorldServer) player.worldObj;
            if (!allChunksLoaded(world, bounds)) {
                completion.complete(new Result(request.getRequestId(), Status.CHUNK_UNLOADED, 0L));
                return;
            }
            try {
                activeJob = new PlacementJob(
                    player,
                    request,
                    world,
                    cursor,
                    bounds,
                    MinecraftBlockIdentity.INSTANCE,
                    stateAdapter,
                    tileEntityAdapter,
                    PlacementModeAdapterFactory.forPlayer(player),
                    new PlacementItemCostResolver(),
                    completion);
            } catch (IOException failure) {
                // 回滚依据（溢出账本）建不出来 = 这次放置没有安全网，**必须拒绝**。
                // 单独状态码：文案指向"服务端存储"而不是"蓝图无效"，否则玩家会反复缩小蓝图重试
                QzArchitect.LOG.error(
                    "Rejected blueprint placement request " + request.getRequestId()
                        + ": could not create the rollback ledger under the world directory",
                    failure);
                completion.complete(new Result(request.getRequestId(), Status.SERVER_STORAGE_UNAVAILABLE, 0L));
                return;
            }
            // 受理回执是控制域的一帧，但**它的失败不得改变请求结论**：此前它直连网络层，通道未就绪时
            // requireRegistered() 抛出的异常会被 submit 的兜底捕获成 BLUEPRINT_INVALID——玩家看到
            // 「蓝图无效」的假拒绝，而作业其实已经在队列里跑，随后还会再收到一条终态回执
            // （第 48 路审查 I1 实测：reports=[BLUEPRINT_INVALID, PLACEMENT_FAILED]、activeJob 非空）。
            try {
                BlueprintPlacementNetwork.sendAccepted(player, request.getRequestId());
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("Could not send the placement acceptance for request "
                    + request.getRequestId() + "; the job keeps running", failure);
            }
        } catch (StackOverflowError failure) {
            QzArchitect.LOG.warn(
                "Rejected blueprint placement request {}: blueprint decoding blew the stack"
                    + " (if the server runs low on memory, lower maxQzbpBytes / maxNbtDepth)",
                Long.valueOf(request.getRequestId()),
                failure);
            completion.complete(new Result(request.getRequestId(), Status.MALFORMED_BLUEPRINT, 0L));
        } catch (BlueprintTooLargeException failure) {
            QzArchitect.LOG.warn(
                "Rejected blueprint placement request {}: exceeds the server decode budget"
                    + " (if the server runs low on memory, lower maxQzbpBytes / maxNbtDepth)",
                Long.valueOf(request.getRequestId()),
                failure);
            completion.complete(new Result(request.getRequestId(), Status.BLUEPRINT_TOO_LARGE, 0L));
        } catch (MalformedBlueprintException failure) {
            QzArchitect.LOG.warn(
                "Rejected blueprint placement request {}: malformed blueprint payload"
                    + " (if the server runs low on memory, lower maxQzbpBytes / maxNbtDepth)",
                Long.valueOf(request.getRequestId()),
                failure);
            completion.complete(new Result(request.getRequestId(), Status.MALFORMED_BLUEPRINT, 0L));
        } catch (IOException | RuntimeException | LinkageError failure) {
            // 层规格越界同样落在这里：PlacementScope.of 抛 IllegalArgumentException -> OUT_OF_BOUNDS
            Status status = failure instanceof IllegalArgumentException
                ? Status.OUT_OF_BOUNDS
                : Status.BLUEPRINT_INVALID;
            QzArchitect.LOG.warn("Rejected blueprint placement request " + request.getRequestId(), failure);
            completion.complete(new Result(request.getRequestId(), status, 0L));
        }
    }

    /**
     * 客户端请求中止（C2S，控制域）。
     *
     * <p>判定顺序：<b>无在途作业或非发起者</b> / id 不符 / 已越过写入边界 → 回 CANCEL_REJECTED；
     * 否则标记取消，由作业在下一个 {@code step} 开头以 CANCELLED 终结（零写入，符合 I2）。</p>
     *
     * <p><b>为什么「非发起者」与「无作业」合并成同一回执</b>：对外既不越权、也不泄露「别人正在放置」；
     * 服务端另记一条 WARN 供运维观察试探行为。归属判据见 {@code PlacementJob.matchesOwner}。</p>
     *
     * @param player 发起玩家
     * @param cancel 中止请求
     */
    public void cancel(EntityPlayerMP player, Cancel cancel, CancelRejection rejection) {
        PlacementJob job = activeJob;
        if (job == null || !job.matchesOwner(player)) {
            if (job != null) {
                // 越权取消：对外仍回「没有在途作业」（不泄露别人正在放置），但服务端必须留痕
                // ——信任边界拒绝若静默，运维在日志里看不到有人在试探别人的作业（第 50 路审查 O-5）。
                QzArchitect.LOG.warn("Rejected a cancel for blueprint placement job " + job.requestId()
                    + " from " + player.getCommandSenderName() + " (not the owner)");
            }
            rejection.rejected(new CancelRejected(cancel.getRequestId(), PlacementCancelPolicy.REASON_NO_JOB));
            return;
        }
        if (!job.matchesRequest(cancel.getRequestId())) {
            rejection.rejected(
                new CancelRejected(cancel.getRequestId(), PlacementCancelPolicy.REASON_ID_MISMATCH));
            return;
        }
        if (job.requestCancel()) {
            return;
        }
        rejection.rejected(new CancelRejected(cancel.getRequestId(), PlacementCancelPolicy.REASON_WRITTEN));
    }

    /**
     * 解析层规格为服务端作用域。
     *
     * <p>wire 上不带尺寸：尺寸一律以服务端自己的变换结果为准；越界由 {@link PlacementScope#of}
     * 抛 IllegalArgumentException，经 submit 的兜底分支映射为 OUT_OF_BOUNDS（请求级、零写入）。</p>
     *
     * @param layer      wire 层规格；null 表示未指定
     * @param dimensions 服务端解析出的变换后尺寸
     * @return 作用域
     */
    private static PlacementScope resolveScope(LayerSpec layer, TransformedDimensions dimensions) {
        if (layer == null) {
            return PlacementScope.full(dimensions.getSizeX(), dimensions.getSizeY(), dimensions.getSizeZ());
        }
        return PlacementScope.of(
            layer.getAxis(),
            layer.getStart(),
            layer.getEnd(),
            dimensions.getSizeX(),
            dimensions.getSizeY(),
            dimensions.getSizeZ());
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.START || activeJob == null) {
            return;
        }
        activeJob.step();
        if (activeJob.isDone()) {
            // 作业终结即释放溢出件：它不是持久账本，留着只会积累垃圾文件
            activeJob.closeLedger();
            activeJob = null;
        }
    }

    /**
     * 停机回滚抛出时的兜底留痕。
     *
     * <p>停机路径不能抛——抛出会让"停服"本身失败；同时必须①如实进日志（带 requestId 与作用域，
     * 否则运维定位不到是哪次放置）、②**补一条留痕**，否则玩家下次登录看到地形被改回去过却收不到任何
     * 告知，属静默数据变更。</p>
     *
     * <p>抽成独立方法是为了让这条兜底分支<b>可被仓内用例直接驱动</b>：第 48 路审查 I2 实测，把
     * {@code incompleteRollbackNotice()} 换成 {@code null} 后全仓用例零反应——分支零覆盖就等于没有防线。</p>
     */
    static RollbackNotice incompleteStopNotice(PlacementJob job, Throwable failure) {
        QzArchitect.LOG.error(
            "Server-stop rollback for blueprint placement {} threw (scope {}..{});"
                + " marking the rollback as incomplete",
            new Object[] {
                Long.valueOf(job.requestId()),
                job.scopeDescription(),
                failure
            });
        return job.incompleteRollbackNotice();
    }

    /**
     * 服务端启动时清扫上一次运行残留的账本临时件（见 {@link RollbackLedger#cleanOrphanedSpillFiles}）。
     *
     * <p>此时进程内不可能有活跃作业（账本生命周期是"作业建立到终结"），因此凡是匹配前缀的
     * 临时件都可安全删除。取不到世界目录时静默跳过——启动清扫是卫生工作，不该挡开服。</p>
     *
     * @param server 当前服务端；为 null 时不做任何事
     */
    public void cleanOrphanedLedgers(MinecraftServer server) {
        if (server == null) {
            return;
        }
        try {
            java.io.File worldDirectory = server.worldServers == null || server.worldServers.length == 0
                ? null
                : server.worldServers[0].getSaveHandler().getWorldDirectory();
            if (worldDirectory != null) {
                RollbackLedger.cleanOrphanedSpillFiles(worldDirectory.toPath());
            }
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.warn("Could not clean orphaned rollback ledgers at server start", failure);
        }
    }

    /**
     * 停机：同步回滚在途作业，并把「发生过回滚」留痕到世界目录。
     *
     * <p>回滚本身只写日志，而发起作业的玩家此刻多半已经离线；留痕在玩家下次登录时按名字匹配告知
     * （见 {@link #onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent)}），否则玩家只会看到地形被改
     * 回去过而不知道原因。</p>
     */
    public void onServerStopping() {
        PlacementJob job = activeJob;
        if (job == null) {
            return;
        }
        File worldDirectory = job.worldDirectory();
        RollbackNotice notice = null;
        try {
            notice = job.rollbackImmediatelyForServerStop();
        } catch (RuntimeException | LinkageError failure) {
            notice = incompleteStopNotice(job, failure);
        } finally {
            job.closeLedger();
            activeJob = null;
        }
        if (notice != null && !RollbackNoticeStore.append(worldDirectory, notice)) {
            // 留痕写不进去 = 玩家下次登录收不到告知（属静默数据变更），必须留 ERROR（第 50 路审查 O-2）
            QzArchitect.LOG.error("Could not persist the server-stop rollback notice under " + worldDirectory
                + "; the affected player will not be told");
        }
    }

    /**
     * 登录：取走该玩家名下的停服回滚留痕并告知。
     *
     * <p>存的是世界目录下的独立 NBT（见 {@link RollbackNoticeStore}），与存档保存时机无关；
     * 通知属尽力而为，失败只在日志留痕，不挡登录。</p>
     */
    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.player instanceof EntityPlayerMP)) {
            return;
        }
        EntityPlayerMP player = (EntityPlayerMP) event.player;
        WorldServer world = player.mcServer == null ? null : player.mcServer.worldServerForDimension(0);
        if (world == null) {
            return;
        }
        for (RollbackNotice notice : RollbackNoticeStore.drainFor(
            world.getSaveHandler().getWorldDirectory(), player.getCommandSenderName())) {
            try {
                deliverRollbackNotice(player, notice);
            } catch (RuntimeException | LinkageError failure) {
                // 通知是尽力而为（见方法 javadoc），但 drainFor **一取即从盘上删除**：投递失败若逃出去，
                // 该条留痕就永久静默丢失、且循环中断会让后面几条一起丢。这里只记 WARN 并写回，下次登录再试。
                QzArchitect.LOG.warn("Could not deliver the rollback notice to "
                    + player.getCommandSenderName(), failure);
                if (!RollbackNoticeStore.append(world.getSaveHandler().getWorldDirectory(), notice)) {
                    // 写回**报告失败**时必须留 ERROR。口径（第 50 路审查 O-2）：append 返回 true 只代表
                    // NBT 原子换名成功——内部 read 失败会隔离旧文件、旧条目随之消失，而且没有 fsync。
                    // 所以这里的增益是「失败可见」，不是「数据一定不丢」。
                    QzArchitect.LOG.error("Could not keep the undelivered rollback notice for the next login;"
                        + " it is lost for " + player.getCommandSenderName());
                }
            }
        }
    }

    /** 单条停服回滚留痕的投递（文案里带维度与作用域 AABB，见 {@link #onPlayerLoggedIn}）。 */
    private static void deliverRollbackNotice(EntityPlayerMP player, RollbackNotice notice) {
        player.addChatComponentMessage(new ChatComponentTranslation(
            notice.isIncomplete()
                ? "qz_architect.placement.rollback.notice_incomplete"
                : "qz_architect.placement.rollback.notice",
            // 维度要进文案：跨维度建造时只说坐标，玩家无法判断这组范围属于哪个世界
            // （该字段若只落盘不显示，就是「存了不用」）。
            Integer.valueOf(notice.getDimensionId()),
            Integer.valueOf(notice.getMinX()),
            Integer.valueOf(notice.getMinY()),
            Integer.valueOf(notice.getMinZ()),
            Integer.valueOf(notice.getMaxX()),
            Integer.valueOf(notice.getMaxY()),
            Integer.valueOf(notice.getMaxZ()),
            Long.valueOf(notice.getRestoredBlocks())));
    }

    private static Status scopeFailure(EntityPlayerMP player, int requestedDimension) {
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
            || player.dimension != requestedDimension
            || player.worldObj.provider == null
            || player.worldObj.provider.dimensionId != requestedDimension
            || player.isDead
            || server.getConfigurationManager() == null
            || !server.getConfigurationManager().playerEntityList.contains(player)) {
            return Status.WORLD_CHANGED;
        }
        return null;
    }

    private static boolean allChunksLoaded(WorldServer world, PlacementBounds bounds) {
        if (world == null || world.getChunkProvider() == null) {
            return false;
        }
        for (int chunkX = bounds.minChunkX(); chunkX <= bounds.maxChunkX(); chunkX++) {
            for (int chunkZ = bounds.minChunkZ(); chunkZ <= bounds.maxChunkZ(); chunkZ++) {
                if (!world.getChunkProvider().chunkExists(chunkX, chunkZ)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * 结果码 → 终止语义。相位 {@code DONE} 只负责「结束了」，方式由这张映射定；
     * 取消与停机放弃在统一终态上同为 {@code CANCELLED}，但语义不同（见 {@link Settlement}）。
     */
    static Settlement settlementOf(Status status) {
        if (status == Status.SUCCESS) {
            return Settlement.SUCCESS;
        }
        if (status == Status.CANCELLED) {
            return Settlement.CANCELLED;
        }
        return Settlement.FAILURE;
    }

    /**
     * <b>作业的终止语义</b>——相位 {@code DONE} 只说明「结束了」，说明不了「以什么方式结束」。
     *
     * <p>为什么要单独命名：{@code complete(Status)} 一个入口承担了三种语义（成功收口 / 失败收口 / 取消），
     * 而<b>停机路径根本不经过它</b>（服务端停止时同步回滚、不回报执，直接置相位 DONE）。独立审查实测：
     * 若不把这四种语义拆开，映射表会把停机路径投影成 {@code SCANNING/ENCODING/ROLLING_BACK -> DONE}，
     * 在真实路径上抛非法迁移。四种语义与统一终态的对应关系由 {@link #terminalStage(Settlement)} 给出并有用例钉住。</p>
     */
    enum Settlement {

        /** 成功收口：走完通知相位、材料已扣减。 */
        SUCCESS,

        /** 失败收口：预检 / 写入 / 回滚链的失败。 */
        FAILURE,

        /** 取消：受理过的取消请求（受理点已保证未越过写入边界）。 */
        CANCELLED,

        /**
         * 停机放弃：服务端停止时同步回滚，不回报执、只落留痕。
         *
         * <p><b>回滚不完整时不用本语义</b>：那种情况世界停在中间态，按 {@link #FAILURE} 收口（见
         * {@code PlacementJob.abandonForServerStop(boolean)}）——「已还原、只是没回执」与「没还原」不能混为一谈。</p>
         */
        ABANDONED;
    }

    /**
     * 终止语义 → 统一终态。
     *
     * <p>成功与失败走 {@link club.heiqi.qz_architect.blueprint.job.JobLifecycle#finish(boolean)}（成功必经收口
     * 阶段）；取消与停机放弃都是 {@code CANCELLED}——停机时世界已被同步回滚，玩家没拿到回执，把它记成「失败」
     * 会与真实失败混淆。放置侧的取消在统一语义里只有一种终态，这里不额外发明状态码。</p>
     */
    static BlueprintJobStage terminalStage(Settlement settlement) {
        if (settlement == null) {
            throw new IllegalArgumentException("Settlement must not be null");
        }
        switch (settlement) {
            case SUCCESS:
                return BlueprintJobStage.DONE;
            case FAILURE:
                return BlueprintJobStage.FAILED;
            case CANCELLED:
            case ABANDONED:
                return BlueprintJobStage.CANCELLED;
            default:
                throw new IllegalStateException("Unmapped settlement: " + settlement);
        }
    }

    /**
     * 终态回报端口：作业只<b>产出</b>终态，怎么送由服务端层决定（与捕获侧
     * {@code ServerBlueprintCaptureManager.Completion} 同形）。
     *
     * <p>为什么必须把它从作业里抽出来：此前作业收口时直接调
     * {@code BlueprintPlacementNetwork.sendResult}，终态码只活在那个 S2C 包里，仓内纯 JVM 用例只能读到
     * 「回滚前的失败码」{@code failureStatus}——于是「回滚没还原时如实报 {@link Status#ROLLBACK_FAILED}」
     * 这条分支在仓内<b>无法被断言</b>（独立审查实测：把终态码写死成 {@code failureStatus}，全仓用例零反应）。
     * 抽出端口后，用例把真实作业接进真实消费链读终态，接回网络层仍由 {@code submit} 一步完成。</p>
     */
    public interface Completion {

        void complete(Result result);
    }

    /**
     * 控制域拒绝回执端口：与 {@link Completion} 同形——受理层只产出「拒绝结论 + 原因码」，
     * 怎么送由调用方决定。
     *
     * <p>为什么必须抽出来：{@code CANCEL_REJECTED} 的原因码此前只活在发往客户端的那一帧里，
     * 仓内没有任何用例能断言三条分支（无在途作业 / id 不符 / 已越过写入边界）各自报的是哪个码——
     * 第 48 路审查 I3 实测：把 {@code REASON_ID_MISMATCH} 换成 {@code REASON_NO_JOB}、
     * {@code REASON_NO_JOB} 换成 {@code REASON_WRITTEN}，全仓用例零反应，而真实后果是客户端按错误原因
     * 给玩家提示（「没有在途作业」与「id 不符」对玩家的下一步动作完全不同）。</p>
     */
    public interface CancelRejection {

        void rejected(CancelRejected rejected);
    }

    // 可见性为包内：同包用例（PlacementStageWireCodeTest）要按名字核对线上码表，
    // 那是跨端契约，必须能被独立核对（同包新增调用点仍需评审，生产代码不要绕开 submit 入口）
    static final class PlacementJob {

        /**
         * 放置作业的阶段。
         *
         * <p><b>线上码是跨端契约，因此不再用 {@code ordinal()}</b>：阶段码会以字节发给客户端
         * （{@code Progress.stage} 与 {@code ResultDetail.STAGE}），客户端再用
         * {@code PlacementStatusKeys.stageKey(code)} 映射成语言键。用 {@code ordinal()} 意味着
         * 「将来在枚举中间插入一个阶段」会静默改变所有跨端取值——线上契约不该由声明顺序决定。
         * 每个阶段现在显式声明自己的码，且<b>取值与既有线上值逐一相同</b>（本类不改协议）。</p>
         */
        enum Stage {
            PREFLIGHT(0),
            SNAPSHOT(1),
            APPLY(2),
            FINALIZE(3),
            VERIFY(4),
            NOTIFY(5),
            ROLLBACK(6),
            ROLLBACK_FINALIZE(7),
            ROLLBACK_VERIFY(8),
            ROLLBACK_NOTIFY(9),
            DONE(10);

            private final int wireCode;

            Stage(int wireCode) {
                this.wireCode = wireCode;
            }

            /** @return 发给客户端的稳定阶段码；与 {@code PlacementStatusKeys.stageKey} 一一对应 */
            int wireCode() {
                return wireCode;
            }

            /** @return 是否是终态相位（只有 {@link #DONE}） */
            boolean isTerminalPhase() {
                return this == DONE;
            }

            /**
             * <b>推进相位</b>投影到统一生命周期的哪个阶段。
             *
             * <p><b>相位 ≠ 阶段</b>：相位是给客户端看的细粒度读数（跨端契约，见 {@link #wireCode()}），统一
             * 阶段是流水线迁移的唯一控制面。放置的推进相位按语义收拢——预检/快照是「读世界」、写入是
             * 「产出数据」、终局化/校验/通知都是「收口」、四个 {@code ROLLBACK_*} 都是回滚。</p>
             *
             * <p><b>为什么 {@link #DONE} 不在这张表里</b>：独立审查实测，按「每个相位都投影成它的统一阶段」
             * 接线会在真实路径上抛 10 处非法迁移（{@code SCANNING -> DONE} / {@code ENCODING -> DONE} /
             * {@code ROLLING_BACK -> DONE}）——因为 {@code DONE} 只说明「结束了」，<b>不说明以什么方式结束</b>。
             * 终止方式由 {@link Settlement} 表达（成功收口 / 失败收口 / 取消 / 停机放弃），停机路径甚至不经过
             * {@code complete()}，无法靠相位特判。因此终态相位在这里显式拒绝，逼接线方去想「这次是怎么结束的」。</p>
             */
            BlueprintJobStage unifiedProgress() {
                switch (this) {
                    case PREFLIGHT:
                    case SNAPSHOT:
                        return BlueprintJobStage.SCANNING;
                    case APPLY:
                        return BlueprintJobStage.ENCODING;
                    case FINALIZE:
                    case VERIFY:
                    case NOTIFY:
                        return BlueprintJobStage.FINALIZING;
                    case ROLLBACK:
                    case ROLLBACK_FINALIZE:
                    case ROLLBACK_VERIFY:
                    case ROLLBACK_NOTIFY:
                        return BlueprintJobStage.ROLLING_BACK;
                    case DONE:
                        throw new IllegalStateException(
                            "DONE is a terminal phase: settle with a Settlement instead of projecting it");
                    default:
                        throw new IllegalStateException("Unmapped placement phase: " + this);
                }
            }
        }

        private final EntityPlayerMP player;
        private final Request request;
        private final WorldServer world;
        private final PlacementBounds bounds;
        private final ScopedPlacementCursor cursor;
        private final PlacementStateResolver stateAdapter;
        /** 账本的方块身份解析（计账要用稳定注册名，见 {@link BlockIdentityResolver}）。 */
        private final BlockIdentityResolver blockIdentity;
        private final MinecraftTileEntityDataAdapter tileEntityAdapter;
        private final PlacementModeAdapter modeAdapter;
        private final PlacementItemCostResolver itemCostResolver;
        /** 终态回报端口；生产侧接网络层，用例侧接记录器（见 {@link Completion}）。 */
        private final Completion completion;
        /**
         * 回滚依据：<b>有界存储</b>（整页溢出到临时文件），内存与作用域体积解耦。
         *
         * <p>它必须为整个作用域保留（回滚的唯一数据来源），因此不能像解码产物那样"用过即丢"；
         * 唯一可行的做法是分页 + 溢出（见 {@link RollbackLedger}）。本作业对该账本的每一次使用都是
         * <b>整段顺序遍历</b>，与有界存储的访问模式一致。</p>
         *
         * <p>构造期创建：世界目录取不到或临时件建不出来时，作业压根不该开始（回滚依据缺失 =
         * 失败事务无法还原），因此这一失败必须挡在受理点。</p>
         */
        private final RollbackLedger originals;
        /**
         * 材料需求：<b>按身份聚合</b>，条目数与物品种类同阶，与可放置格数无关。
         *
         * <p>原实现是"每格一个 {@code RequiredItemStack}"再在消费处聚合——巨构下那是与体积同阶的
         * 对象数（设计稿 2.9 点名的同阶内存之一）。需求的三处消费方（物品栏预检、材料明细、扣减）
         * 本来就只用聚合结果，因此没有理由先攒逐格对象。</p>
         */
        private final MaterialRequirements requiredItems = new MaterialRequirements();

        private Stage stage = Stage.PREFLIGHT;
        /** 迁移的唯一控制面：相位是给客户端看的细粒度读数，见 {@link Stage#unifiedProgress()}。 */
        private final JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        private Status failureStatus;
        private Stage failureStage;
        private ResultDetail failureDetail = ResultDetail.none();
        private long positionIndex;
        /**
         * 回滚/校验游标。**必须是 long**：账本 `size()` 是 long，而作用域格数可以超过 int 域
         * （巨构下 2^31 格并非天文数字）。用 int 会在超过 2^31 格时静默回绕成负数、
         * 让回滚在半途“结束”——这是数据安全缺陷，不是性能问题。
         */
        private long originalIndex;
        private long changedBlocks;
        private boolean writesStarted;
        private boolean rollbackFailed;
        private boolean cancelRequested;
        private long actionableSlots;
        private int unsupportedSkipped;
        private Stage lastProgressStage;
        private int progressTicks;

        // 可见性为包内（而非 private）：同包的 PlacementJobTest 要构造真实作业并注入状态解析端口，
        // 才能在没有方块注册表的纯 JVM 里驱动整条流水线。生产代码只有 submit 一个构造点；
        // 同包新增调用点必须走评审——绕过 submit 就绕过了作用域 / 上限 / 队忙 / 区块预检。
        PlacementJob(
            EntityPlayerMP player,
            Request request,
            WorldServer world,
            ScopedPlacementCursor cursor,
            PlacementBounds bounds,
            BlockIdentityResolver blockIdentity,
            PlacementStateResolver stateAdapter,
            MinecraftTileEntityDataAdapter tileEntityAdapter,
            PlacementModeAdapter modeAdapter,
            PlacementItemCostResolver itemCostResolver,
            Completion completion) throws IOException {
            this.player = player;
            this.request = request;
            this.world = world;
            this.bounds = bounds;
            this.blockIdentity = blockIdentity;
            this.cursor = cursor;
            this.stateAdapter = stateAdapter;
            this.tileEntityAdapter = tileEntityAdapter;
            this.modeAdapter = modeAdapter;
            this.itemCostResolver = itemCostResolver;
            this.completion = completion;
            // 回滚依据的溢出件在作业建立时就创建：拿不到世界目录或建不出临时件时**不该开始作业**
            // （回滚依据缺失 = 失败事务无法还原），这一失败挡在受理点，由 submit 的兜底映射成状态码
            this.originals = new RollbackLedger(world.getSaveHandler().getWorldDirectory().toPath(), blockIdentity);
            // 作业一建好就进入读世界阶段（与捕获侧同形：CREATED 不停留）
            lifecycle.advanceTo(BlueprintJobStage.SCANNING);
        }

        void closeLedger() {
            try {
                originals.close();
            } catch (IOException failure) {
                QzArchitect.LOG.warn("Could not release the blueprint rollback ledger", failure);
            }
        }

        void step() {
            try {
                if (cancelRequested) {
                    // 受理点已确认未越过写入边界，且取消与 tick 同在服务端主线程：此处无需再判定
                    complete(Status.CANCELLED);
                    return;
                }
                if (stage != Stage.ROLLBACK
                    && stage != Stage.ROLLBACK_FINALIZE
                    && stage != Stage.ROLLBACK_VERIFY
                    && stage != Stage.ROLLBACK_NOTIFY
                    && stage != Stage.DONE) {
                    Status scopeFailure = ServerBlueprintPlacementManager.scopeFailure(player, request.getDimension());
                    if (scopeFailure != null) {
                        fail(scopeFailure, null);
                        return;
                    }
                    if (player.worldObj != world) {
                        fail(Status.WORLD_CHANGED, null);
                        return;
                    }
                    if (!ServerBlueprintPlacementManager.allChunksLoaded(world, bounds)) {
                        fail(Status.CHUNK_UNLOADED, null);
                        return;
                    }
                }

                advanceStage();
                publishProgress();
            } catch (StackOverflowError failure) {
                fail(Status.MALFORMED_BLUEPRINT, failure);
            } catch (IOException failure) {
                // 回滚依据的读写在快照与回滚链上都会发生；两者失败都必须变成可解释的终态，
                // 而不是让异常逃出 tick 循环（那会让作业卡在中间阶段、无人清理临时件）
                fail(Status.PLACEMENT_FAILED, failure);
            } catch (RuntimeException | LinkageError failure) {
                fail(rejectionStatus(failure), failure);
            }
        }

        /**
         * 在一个 tick 内尽量推进当前阶段：按时间预算重复调用单批推进，直到阶段变化或预算用尽。
         *
         * <p><b>结构为什么是"外层计时 + 内层单批"</b>而不是把截止时刻塞进每个阶段循环：
         * 单批推进（{@code *_PER_TICK} 格）本来就是一个语义完整的推进单元，阶段方法无需知道
         * "时间"这个概念；预算只决定"这一 tick 重复几批"。这样既拿到自适应速率，
         * 又不改动五个阶段各自的推进与收敛判据（也就不用逐个复核它们的边界语义）。</p>
         *
         * <p><b>先做一批、再看时间</b>：与客户端 {@code compileUntil} 同款——保证即使预算极小
         * 也一定有进展，不会出现"永远推进 0 格"的活锁。阶段变化（含失败进入回滚、取消终结）时
         * 立即退出，不把新阶段的批次也算进本阶段预算。</p>
         *
         * <p><b>循环依赖的契约（新增阶段时必须遵守）</b>：单批调用必须<b>要么推进（游标前进）、
         * 要么改阶段</b>，不得原地空转。已核对现有九个阶段分支都满足：五个前向阶段与四个回滚分支
         * 各自在批内推进游标，走完即改阶段或 {@code complete()}（置 {@link Stage#DONE}）；
         * {@code NOTIFY} 在索引已到末尾时直接收口成终态。若将来新增的阶段有"本批无事可做但也不改
         * 阶段"的返回路径，本循环会烧满预算空转——那种阶段必须在返回前改阶段或显式告知无进展。</p>
         */
        private void advanceStage() throws IOException {
            if (stage == Stage.DONE) {
                // 终态没有可推进的东西。若不留这个早退，下面的 do-while 会把整个时间预算
                // 空转到截止（DONE 永远等于 entered）——白烧 5 ms 主线程时间
                return;
            }
            long deadline = System.nanoTime() + STAGE_BUDGET_NANOS;
            Stage entered = stage;
            do {
                advanceStageOnce();
            } while (stage == entered && System.nanoTime() - deadline < 0L);
        }

        /** 单批推进：推进 {@code *_PER_TICK} 格（语义与改动前的每次 tick 调用完全一致）。 */
        private void advanceStageOnce() throws IOException {
            switch (stage) {
                case PREFLIGHT:
                    preflight(PREFLIGHT_PER_TICK);
                    return;
                case SNAPSHOT:
                    snapshot(PREFLIGHT_PER_TICK);
                    return;
                case APPLY:
                    apply(APPLY_PER_TICK);
                    return;
                case FINALIZE:
                    finalizeStates(APPLY_PER_TICK);
                    return;
                case VERIFY:
                    verify(VERIFY_PER_TICK);
                    return;
                case NOTIFY:
                    notifyChanges(NOTIFY_PER_TICK, true);
                    return;
                case ROLLBACK:
                    rollback(ROLLBACK_PER_TICK);
                    return;
                case ROLLBACK_FINALIZE:
                    finalizeRollback(ROLLBACK_PER_TICK);
                    return;
                case ROLLBACK_VERIFY:
                    verifyRollback(VERIFY_PER_TICK);
                    return;
                case ROLLBACK_NOTIFY:
                    notifyChanges(NOTIFY_PER_TICK, false);
                    return;
                case DONE:
                    return;
                default:
                    throw new AssertionError(stage);
            }
        }

        /**
         * 观测域进度：阶段变化必发，阶段内每 {@code PROGRESS_TICKS_PER_FRAME} tick 发一次。
         * 丢帧、跳号、乱序都不影响作业正确性（I4）：客户端只把它当读数。
         */
        private void publishProgress() {
            if (stage == lastProgressStage) {
                progressTicks++;
                if (progressTicks < PROGRESS_TICKS_PER_FRAME) {
                    return;
                }
            }
            progressTicks = 0;
            lastProgressStage = stage;
            BlueprintPlacementNetwork.sendProgress(player, new Progress(
                request.getRequestId(), stage.wireCode(), positionIndex, cursor.getVolume()));
        }

        private boolean matchesRequest(long requestId) {
            return request.getRequestId() == requestId;
        }

        /**
         * @return true 表示受理取消（作业将在下一个 step 开头以 CANCELLED 终结）
         */
        private boolean requestCancel() {
            if (!PlacementCancelPolicy.accepts(writesStarted)) {
                return false;
            }
            cancelRequested = true;
            return true;
        }

        /**
         * 把作业期异常归类成状态码。
         *
         * <p><b>必须与 {@code submit} 的 catch 链同源</b>：同一个异常在"受理期解码"与"作业期解码"
         * 两个时点抛出，不能给出两种状态码。此前只认 {@link MalformedBlueprintException}，
         * 于是 {@link BlueprintTooLargeException}（调大限额可解决）在作业期被降级成
         * {@code PLACEMENT_FAILED}，玩家看到的文案从"蓝图超限"变成"放置失败/已回滚"——
         * 与受理期对同一份蓝图给出的结论自相矛盾。</p>
         */
        private static Status rejectionStatus(Throwable failure) {
            for (Throwable current = failure; current != null; current = current.getCause()) {
                if (current instanceof MalformedBlueprintException) {
                    return Status.MALFORMED_BLUEPRINT;
                }
                if (current instanceof BlueprintTooLargeException) {
                    return Status.BLUEPRINT_TOO_LARGE;
                }
                if (current instanceof BlueprintFormatException) {
                    return Status.BLUEPRINT_INVALID;
                }
            }
            return Status.PLACEMENT_FAILED;
        }

        private boolean isDone() {
            return stage == Stage.DONE;
        }

        private void preflight(int budget) {
            long limit = Math.min(cursor.getVolume(), positionIndex + budget);
            while (positionIndex < limit) {
                PlacementSlot slot = slot(positionIndex);
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                if (!slot.isSupported()) {
                    if (request.getMode() == PlacementMode.STRICT) {
                        failAt(Status.UNSUPPORTED_TRANSFORM, null, x, y, z);
                        return;
                    }
                    unsupportedSkipped++;
                    positionIndex++;
                    continue;
                }
                if (!world.blockExists(x, y, z)) {
                    failAt(Status.CHUNK_UNLOADED, null, x, y, z);
                    return;
                }
                if (!request.isForce() && !world.isAirBlock(x, y, z)) {
                    failAt(Status.CONFLICT, null, x, y, z);
                    return;
                }
                validateTileEntityData(slot);
                if (request.isForce() || !slot.getState().isEmpty()) {
                    if (!modeAdapter.canEditAt(player, world, x, y, z)) {
                        failAt(Status.ADVENTURE_DENIED, null, x, y, z);
                        return;
                    }
                    actionableSlots++;
                    try {
                        RequiredItemStack requiredItem =
                            itemCostResolver.resolve(desired(slot), slot.getTileEntityData());
                        // null 表示该位置没有物品形态：免费放置，无需求且不消耗
                        //（所有游戏模式一致）。注意这里直接进聚合集合：逐格对象会与体积同阶
                        if (requiredItem != null) {
                            requiredItems.add(requiredItem);
                        }
                    } catch (IOException failure) {
                        throw new IllegalStateException("Could not resolve placement item cost", failure);
                    }
                }
                positionIndex++;
            }
            if (positionIndex == cursor.getVolume()) {
                if (actionableSlots == 0L) {
                    fail(Status.NOTHING_PLACEABLE, null);
                    return;
                }
                InventoryVerdict inventoryVerdict = modeAdapter.preflightInventory(player, requiredItems);
                // 明细与缺料判定同源同刻：两者用同一份 aggregate 与同一份物品栏快照
                sendPreflightDetail();
                if (!inventoryVerdict.isSufficient()) {
                    QzArchitect.LOG.warn(
                        "Blueprint placement {} rejected for missing items: {}",
                        Long.valueOf(request.getRequestId()),
                        inventoryVerdict.getDescription());
                    fail(Status.NOT_ENOUGH_ITEMS, null);
                    return;
                }
                positionIndex = 0L;
                enterPhase(Stage.SNAPSHOT);
            }
        }

        /**
         * 发一次预检明细快照（观测域，一次性）。
         *
         * <p>只在预检遍历走完时调用：中途失败的快照是不完整的，会误导「缺什么」的判断；
         * 那种情况下 RESULT 已带坐标。条目超过上限即截断并置 {@code truncated}。</p>
         */
        private void sendPreflightDetail() {
            List<PreflightDetail.Entry> entries = new ArrayList<PreflightDetail.Entry>();
            boolean truncated = false;
            for (PlacementModeAdapter.MaterialLine line : modeAdapter.materialDetail(player, requiredItems)) {
                if (entries.size() >= BlueprintPlacementProtocol.PREFLIGHT_DETAIL_MAX_ENTRIES) {
                    truncated = true;
                    break;
                }
                entries.add(new PreflightDetail.Entry(
                    line.getName(),
                    line.getDamage(),
                    line.isNbtMatched(),
                    line.getNeed(),
                    line.getHave()));
            }
            BlueprintPlacementNetwork.sendPreflightDetail(player, new PreflightDetail(
                request.getRequestId(),
                (int) Math.min(actionableSlots, Integer.MAX_VALUE),
                unsupportedSkipped,
                truncated,
                entries));
        }

        private void snapshot(int budget) throws IOException {
            long limit = Math.min(cursor.getVolume(), positionIndex + budget);
            while (positionIndex < limit) {
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                if (!world.blockExists(x, y, z)) {
                    failAt(Status.CHUNK_UNLOADED, null, x, y, z);
                    return;
                }
                originals.capture(world, x, y, z);
                PlacementSlot slot = slot(positionIndex);
                if (slot.isSupported() && !matchesDesired(slot, x, y, z, true)) {
                    changedBlocks++;
                }
                positionIndex++;
            }
            if (positionIndex == cursor.getVolume()) {
                positionIndex = 0L;
                enterPhase(Stage.APPLY);
            }
        }

        private void apply(int budget) {
            writesStarted = true;
            long limit = Math.min(cursor.getVolume(), positionIndex + budget);
            while (positionIndex < limit) {
                PlacementSlot slot = slot(positionIndex);
                if (!slot.isSupported()) {
                    positionIndex++;
                    continue;
                }
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                if (!world.blockExists(x, y, z)) {
                    failAt(Status.CHUNK_UNLOADED, null, x, y, z);
                    return;
                }
                if (!request.isForce() && !world.isAirBlock(x, y, z)) {
                    failAt(Status.CONFLICT, null, x, y, z);
                    return;
                }

                club.heiqi.qz_architect.blueprint.model.BlueprintState targetState = slot.getState();
                if (!request.isForce() && targetState.isEmpty()) {
                    positionIndex++;
                    continue;
                }
                ResolvedState desired = desired(slot);
                TileEntityData desiredTileEntity = slot.getTileEntityData();
                Block currentBlock = world.getBlock(x, y, z);
                int currentMetadata = world.getBlockMetadata(x, y, z);
                if (currentBlock != desired.getBlock()
                    || currentMetadata != desired.getMetadata()
                    || !matchesTileEntity(x, y, z, desiredTileEntity)) {
                    if (currentBlock != desired.getBlock() || currentMetadata != desired.getMetadata()) {
                        world.setBlock(x, y, z, desired.getBlock(), desired.getMetadata(), 0);
                    }
                    if (world.getBlock(x, y, z) != desired.getBlock()) {
                        fail(Status.PLACEMENT_FAILED, null);
                        return;
                    }
                }
                positionIndex++;
            }
            if (positionIndex == cursor.getVolume()) {
                positionIndex = 0L;
                enterPhase(Stage.FINALIZE);
            }
        }

        private void finalizeStates(int budget) {
            long limit = Math.min(cursor.getVolume(), positionIndex + budget);
            while (positionIndex < limit) {
                PlacementSlot slot = slot(positionIndex);
                if (!slot.isSupported()) {
                    positionIndex++;
                    continue;
                }
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                club.heiqi.qz_architect.blueprint.model.BlueprintState targetState = slot.getState();
                if (!request.isForce() && targetState.isEmpty()) {
                    positionIndex++;
                    continue;
                }
                ResolvedState desired = desired(slot);
                if (world.getBlock(x, y, z) != desired.getBlock()) {
                    fail(Status.PLACEMENT_FAILED, null);
                    return;
                }
                if (world.getBlockMetadata(x, y, z) != desired.getMetadata()) {
                    world.setBlockMetadataWithNotify(x, y, z, desired.getMetadata(), 0);
                }
                TileEntityData desiredTileEntity = slot.getTileEntityData();
                if (modeAdapter.restoreTileEntityData(
                    desired.getBlock(), desired.getMetadata(), desiredTileEntity)) {
                    if (!applyTileEntity(x, y, z, desiredTileEntity)
                        || !matches(world, x, y, z, desired, desiredTileEntity)) {
                        fail(Status.PLACEMENT_FAILED, null);
                        return;
                    }
                } else if (world.getBlock(x, y, z) != desired.getBlock()
                    || world.getBlockMetadata(x, y, z) != desired.getMetadata()) {
                    fail(Status.PLACEMENT_FAILED, null);
                    return;
                }
                positionIndex++;
            }
            if (positionIndex == cursor.getVolume()) {
                positionIndex = 0L;
                enterPhase(Stage.VERIFY);
            }
        }

        private void verify(int budget) throws IOException {
            long limit = Math.min(cursor.getVolume(), positionIndex + budget);
            while (positionIndex < limit) {
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                PlacementSlot slot = slot(positionIndex);
                boolean matches = slot.isSupported()
                    ? matchesDesired(slot, x, y, z, false)
                    : originals.get(Math.toIntExact(positionIndex)).matchesStable(world);
                if (!world.blockExists(x, y, z) || !matches) {
                    fail(Status.PLACEMENT_FAILED, null);
                    return;
                }
                positionIndex++;
            }
            if (positionIndex == cursor.getVolume()) {
                originalIndex = 0;
                enterPhase(Stage.NOTIFY);
            }
        }

        /**
         * 账本读/还原失败的日志口径（第 47 路审查 F5）：<b>只对第一条打完整栈</b>。
         *
         * <p>巨构故障下逐条打栈会把主线程拖在日志 I/O 上（64 格实测 256 条 ERROR+堆栈集中在 4 个 tick），
         * 而作业此时已经注定以 {@code ROLLBACK_FAILED} 收口——后续记录只需计数。</p>
         */
        private static void logLedgerFailure(String what, long index, Throwable failure) {
            QzArchitect.LOG.error("Blueprint " + what + " could not process ledger record " + index, failure);
        }

        /** 同一批里被跳过的账本记录数（>1 时才补一条汇总，避免逐条打日志）。 */
        private static void logSkippedLedgerRecords(String what, int unreadable) {
            if (unreadable > 1) {
                QzArchitect.LOG.error("Blueprint " + what + " skipped " + (unreadable - 1)
                    + " further unreadable ledger record(s) in this batch (total " + unreadable + ")");
            }
        }

        /** 同一批里没能通知的方块数（>1 时才补一条汇总）。 */
        private static void logUnnotifiedBlocks(int unnotified) {
            if (unnotified > 1) {
                QzArchitect.LOG.warn("Skipped " + (unnotified - 1)
                    + " further blueprint block update notification(s) in this batch (total " + unnotified + ")");
            }
        }

        private void rollback(int budget) throws IOException {
            int processed = 0;
            int unreadable = 0;
            while (originalIndex >= 0L && processed < budget) {
                // **账本读取必须在 try 内**（审查报的 P9）。读失败若逃出本方法，会撞上 step() 的 catch
                // → failWithDetail 的回滚系早退：它只置 rollbackFailed 就返回，本 tick 到此为止。游标虽靠
                // originalIndex-- 前进了一格，但**本方法的批次预算被彻底绕过**——回滚链退化成每条记录各烧
                // 一个 tick（实测 8 条记录：32 条异常栈严格 4N，处理 tick 32 个 + 相位切换 4 个 = 36 tick；
                // 第 47 路审查独立复现 64 格为 256 条栈 / 260 tick。巨构下与永不终结等价）。
                // 移进 try 后，读失败与还原失败同等对待：如实记 rollbackFailed 并在批内走完。
                long readIndex = originalIndex--;
                try {
                    RollbackLedger.Record original = originals.get(readIndex);
                    if (!original.restoreBlock(world)) {
                        rollbackFailed = true;
                    }
                } catch (IOException | RuntimeException | LinkageError failure) {
                    rollbackFailed = true;
                    if (unreadable++ == 0) {
                        logLedgerFailure("rollback", readIndex, failure);
                    }
                }
                processed++;
            }
            logSkippedLedgerRecords("rollback", unreadable);
            if (originalIndex < 0) {
                originalIndex = originals.size() - 1;
                enterPhase(Stage.ROLLBACK_FINALIZE);
            }
        }

        private void finalizeRollback(int budget) throws IOException {
            int processed = 0;
            int unreadable = 0;
            while (originalIndex >= 0L && processed < budget) {
                long readIndex = originalIndex--;   // 同上（P9）：读失败必须在批内处理，别让预算被绕过
                try {
                    RollbackLedger.Record original = originals.get(readIndex);
                    if (!original.restoreData(world)) {
                        rollbackFailed = true;
                    }
                } catch (IOException | RuntimeException | LinkageError failure) {
                    rollbackFailed = true;
                    if (unreadable++ == 0) {
                        logLedgerFailure("rollback finalization", readIndex, failure);
                    }
                }
                processed++;
            }
            logSkippedLedgerRecords("rollback finalization", unreadable);
            if (originalIndex < 0) {
                originalIndex = 0;
                enterPhase(Stage.ROLLBACK_VERIFY);
            }
        }

        private void verifyRollback(int budget) throws IOException {
            int unreadable = 0;
            long limit = Math.min(originals.size(), originalIndex + budget);
            while (originalIndex < limit) {
                long readIndex = originalIndex++;
                try {
                    RollbackLedger.Record original = originals.get(readIndex);
                    if (!original.matchesStable(world)) {
                        rollbackFailed = true;
                        QzArchitect.LOG.error("Blueprint rollback verification failed at " + original.coordinates());
                    }
                } catch (IOException | RuntimeException | LinkageError failure) {
                    rollbackFailed = true;
                    if (unreadable++ == 0) {
                        logLedgerFailure("rollback verification", readIndex, failure);
                    }
                }
            }
            logSkippedLedgerRecords("rollback verification", unreadable);
            if (originalIndex == originals.size()) {
                originalIndex = 0;
                enterPhase(Stage.ROLLBACK_NOTIFY);
            }
        }

        private void notifyChanges(int budget, boolean committed) throws IOException {
            int unnotified = 0;
            long limit = Math.min(originals.size(), originalIndex + budget);
            while (originalIndex < limit) {
                // 本相位的读取同样必须在 try 内（P9 的第四个也是最后一个点，独立收尾时实测漏在这里）：
                // 读失败逃出去会撞上 step() 的 catch——成功路径上它会**把一个已成功的放置拖进回滚链**
                // （failWithDetail 在 NOTIFY 相位不早退），回滚路径上则退化成每条记录一个 tick。
                // 语义上通知相位只做 markBlockForUpdate：本相位既有的容错口径就是「提交路径容忍通知失败、
                // 回滚路径记为回滚不完整」，读取失败沿用同一口径，不再影响终态选择。
                long readIndex = originalIndex++;
                try {
                    RollbackLedger.Record original = originals.get(readIndex);
                    if (world.getChunkProvider().chunkExists(original.getX() >> 4, original.getZ() >> 4)) {
                        world.markBlockForUpdate(original.getX(), original.getY(), original.getZ());
                    } else if (!committed) {
                        rollbackFailed = true;
                    }
                } catch (IOException | RuntimeException | LinkageError failure) {
                    if (!committed) {
                        rollbackFailed = true;
                    }
                    if (unnotified++ == 0) {
                        QzArchitect.LOG.warn("Could not notify blueprint block update at record " + readIndex,
                            failure);
                    }
                }
            }
            logUnnotifiedBlocks(unnotified);
            if (originalIndex != originals.size()) {
                return;
            }
            if (committed) {
                // 此点之后不再存在失败路径：consume 抛出的异常在内部被还原，
                // 并传播到 fail(PLACEMENT_FAILED) -> 回滚链。
                modeAdapter.consume(player, requiredItems);
                complete(Status.SUCCESS);
            } else {
                complete(rollbackFailed ? Status.ROLLBACK_FAILED : failureStatus);
            }
        }

        private void fail(Status status, Throwable failure) {
            failWithDetail(status, failure, ResultDetail.none());
        }

        private void failAt(Status status, Throwable failure, int x, int y, int z) {
            failWithDetail(status, failure, ResultDetail.position(request.getDimension(), x, y, z));
        }

        /**
         * 失败收口：记录首个失败阶段与定位载荷，并按 I2 决定「未写入即终态」还是「回滚链」。
         *
         * @param status  失败码
         * @param failure 原始异常（可为 null）
         * @param detail  定位载荷；无定位时用 {@link ResultDetail#none()}
         */
        private void failWithDetail(Status status, Throwable failure, ResultDetail detail) {
            if (stage == Stage.DONE) {
                return;
            }
            if (failure != null) {
                QzArchitect.LOG.error("Blueprint placement job " + request.getRequestId() + " failed", failure);
            }
            if (stage == Stage.ROLLBACK
                || stage == Stage.ROLLBACK_FINALIZE
                || stage == Stage.ROLLBACK_VERIFY
                || stage == Stage.ROLLBACK_NOTIFY) {
                rollbackFailed = true;
                return;
            }
            if (failureStage == null) {
                failureStage = stage;
                failureDetail = detail;
            }
            failureStatus = status;
            if (!writesStarted) {
                complete(status);
                return;
            }
            originalIndex = originals.size() - 1;
            enterPhase(Stage.ROLLBACK);
        }


        /**
         * 进入一个推进相位：相位照常记录给客户端，同时把统一生命周期推到对应阶段。
         *
         * <p>终态相位（{@code DONE}）不从这里进——它只说明「结束了」，以什么方式结束由 {@link Settlement} 决定
         * （独立审查实测：把 DONE 当普通相位投影会在停机路径上抛非法迁移）。</p>
         */
        private void enterPhase(Stage next) {
            if (next.isTerminalPhase()) {
                throw new IllegalStateException("Terminal phase must be settled, not entered: " + next);
            }
            stage = next;
            BlueprintJobStage unified = next.unifiedProgress();
            if (lifecycle.stage() != unified) {
                lifecycle.advanceTo(unified);
            }
        }

        /**
         * 终止语义 → 统一终态。同一语义重复结算是幂等的；<b>语义不一致则如实报错</b>
         * （静默覆盖会让「这次到底是怎么结束的」永远查不出来）。
         */
        private void settle(Settlement settlement) {
            BlueprintJobStage terminal = ServerBlueprintPlacementManager.terminalStage(settlement);
            if (lifecycle.isTerminal()) {
                if (lifecycle.stage() != terminal) {
                    throw new IllegalStateException(
                        "Job already settled as " + lifecycle.stage() + ", cannot settle as " + settlement);
                }
                return;
            }
            if (terminal == BlueprintJobStage.DONE) {
                lifecycle.finish(true);
            } else if (terminal == BlueprintJobStage.FAILED) {
                lifecycle.finish(false);
            } else {
                lifecycle.advanceTo(terminal);
            }
        }

        /**
         * 停机放弃：世界已被同步回滚、玩家拿不到回执。
         *
         * <p><b>回滚不完整时不能记成「放弃」</b>：{@code worldRestored == false} 意味着世界停在中间态，
         * 那与「已还原、只是没回执」是两回事——前者按失败收口才诚实。</p>
         */
        private void abandonForServerStop(boolean worldRestored) {
            stage = Stage.DONE;
            if (lifecycle.isTerminal()) {
                return;
            }
            settle(worldRestored ? Settlement.ABANDONED : Settlement.FAILURE);
        }

        private void complete(Status status) {
            // 终态先落定，再投影到统一生命周期，最后回报。两件事解耦（第 47 路审查 F2/F4）：
            // 生命周期投影是内部记账、回报是作业结论，任何一方失败都不该吞掉另一方。
            // **口径订正（第 48 路审查 I4 实测）**：不吞回报异常时，异常只穿出**当前这一个 tick**——
            // 下一 tick 的 onServerTick 照常 closeLedger + 释放 activeJob（实测 escaped=1、firstEscapeTick=0、
            // activeJob=NULL），所以此前写的「永久 BUSY + 账本临时件泄漏」是把后果说满了。真实代价是
            // ①服务端零日志（玩家只能等客户端 30 s 本地超时）、②那一帧终态回执永久丢失、
            // ③异常穿进 tick 循环本身就不该发生。
            stage = Stage.DONE;
            try {
                settle(settlementOf(status));
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("Blueprint placement job " + request.getRequestId()
                    + " could not project " + status + " onto the unified lifecycle", failure);
            }
            reportQuietly(status);
        }

        /**
         * 回报终态。<b>回报只是通知调用方</b>：它的失败绝不能改变作业结论，也不能让异常穿出 tick 循环
         * （见 {@link #complete(Status)} 的说明）。生产实现（{@code BlueprintPlacementNetwork.sendResult}）
         * 在通道未注册时会抛 {@code IllegalStateException}——此时世界已改、材料已扣，服务端至少要留一条
         * ERROR，而不是让玩家只能等客户端 30 s 本地超时（第 47 路审查 F2 实测「零日志」）。
         */
        private void reportQuietly(Status status) {
            try {
                completion.complete(new Result(request.getRequestId(), status, changedBlocks, detailFor(status)));
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("Could not report the terminal state of blueprint placement job "
                    + request.getRequestId() + " (" + status + ")", failure);
            }
        }

        /**
         * 终态级（PLACEMENT_FAILED / ROLLBACK_FAILED）给失败阶段；其余失败码沿用失败当时的定位载荷。
         *
         * @param status 终态码
         * @return 定位载荷
         */
        private ResultDetail detailFor(Status status) {
            if (status == Status.PLACEMENT_FAILED || status == Status.ROLLBACK_FAILED) {
                return failureStage == null ? ResultDetail.none() : ResultDetail.stage(failureStage.wireCode());
            }
            return failureDetail;
        }

        private ResolvedState desired(PlacementSlot slot) {
            try {
                return stateAdapter.resolve(slot.getState());
            } catch (IOException failure) {
                throw new IllegalStateException("Transformed placement state cannot be resolved", failure);
            }
        }

        private boolean matchesDesired(PlacementSlot slot, int x, int y, int z, boolean exactTileEntity) {
            club.heiqi.qz_architect.blueprint.model.BlueprintState targetState = slot.getState();
            if (!request.isForce() && targetState.isEmpty()) {
                return world.isAirBlock(x, y, z) && world.getTileEntity(x, y, z) == null;
            }
            TileEntityData data = slot.getTileEntityData();
            ResolvedState target = desired(slot);
            return world.getBlock(x, y, z) == target.getBlock()
                && world.getBlockMetadata(x, y, z) == target.getMetadata()
                && (exactTileEntity
                    ? matchesTileEntity(x, y, z, data)
                    : (world.getTileEntity(x, y, z) != null) == (data != null));
        }

        private int worldX(long index) {
            return (int) ((long) bounds.minX() + cursor.domainX(index));
        }

        private int worldY(long index) {
            return (int) ((long) bounds.minY() + cursor.domainY(index));
        }

        private int worldZ(long index) {
            return (int) ((long) bounds.minZ() + cursor.domainZ(index));
        }

        /**
         * 停机时的同步回滚。
         *
         * @return 需要留给玩家的回滚留痕；未写入过方块（无需回滚）时返回 {@code null}
         */
        RollbackNotice rollbackImmediatelyForServerStop() {
            if (!writesStarted) {
                abandonForServerStop(true);
                return null;
            }
            boolean failed = false;
            for (int index = (int) originals.size() - 1; index >= 0; index--) {
                // 读取进 try（与作业内四个相位同一条口径）：停机路径的账本 I/O 失败必须变成
                // 「回滚不完整 + 如实留痕」，而不是让异常穿出停服流程
                try {
                    RollbackLedger.Record original = originals.get(index);
                    if (!original.restoreBlock(world)) {
                        failed = true;
                    }
                } catch (IOException | RuntimeException | LinkageError failure) {
                    failed = true;
                    QzArchitect.LOG.error(
                        "Server-stop blueprint rollback could not process ledger record " + index, failure);
                }
            }
            for (int index = (int) originals.size() - 1; index >= 0; index--) {
                try {
                    RollbackLedger.Record original = originals.get(index);
                    if (!original.restoreData(world)) {
                        failed = true;
                    }
                } catch (IOException | RuntimeException | LinkageError failure) {
                    failed = true;
                    QzArchitect.LOG.error(
                        "Server-stop blueprint rollback finalization could not process ledger record " + index,
                        failure);
                }
            }
            // 按索引遍历（而不是 for-each）：有界账本不提供迭代器——它只承诺"按下标顺序读"，
            // 因为整页可能在两次取值之间被溢出/回读，迭代器的语义在这里没有意义
            for (long index = 0; index < originals.size(); index++) {
                try {
                    RollbackLedger.Record original = originals.get(index);
                    if (!original.matchesStable(world)) {
                        failed = true;
                    }
                    if (world.getChunkProvider().chunkExists(original.getX() >> 4, original.getZ() >> 4)) {
                        world.markBlockForUpdate(original.getX(), original.getY(), original.getZ());
                    }
                } catch (IOException | RuntimeException | LinkageError failure) {
                    failed = true;
                    QzArchitect.LOG.error(
                        "Server-stop blueprint rollback verification could not process ledger record " + index,
                        failure);
                }
            }
            if (failed) {
                QzArchitect.LOG.error("Server-stop rollback for blueprint placement {} was incomplete",
                    Long.valueOf(request.getRequestId()));
            } else {
                QzArchitect.LOG.info("Server-stop rollback restored {} blocks for blueprint placement {}",
                    Integer.valueOf(Math.toIntExact(originals.size())), Long.valueOf(request.getRequestId()));
            }
            abandonForServerStop(!failed);
            // 留痕带作用域 AABB（与事务 bounds 同义）与尝试还原的格数，incomplete 如实透出。
            return new RollbackNotice(
                player.getCommandSenderName(),
                request.getDimension(),
                bounds.minX(),
                bounds.minY(),
                bounds.minZ(),
                bounds.maxX(),
                bounds.maxY(),
                bounds.maxZ(),
                // 取 SNAPSHOT 阶段统计的「需要改变的格数」，而不是 originals.size()（= 作用域体积）：
                // 快照对每个位置都记录，体积远大于真正动过的方块数，读起来像「还原了 N 格」。
                changedBlocks,
                failed,
                System.currentTimeMillis());
        }

        /** @return 该作业所在世界的存档目录（回滚留痕落在其下的 qz_architect/） */
        /** @return 本次作业的请求 id（停机日志用：没有它就无法定位是哪次放置） */
        /**
         * @return 该作业是否属于这个发起者（取消归属判定）。
         *
         * <p>按 UUID 比而不是按名字：名字比较大小写不敏感、且依赖服务端设置的名字字符串；UUID 是登录握手
         * 给出的稳定身份（与 {@code ServerBlueprintLimitRegistry} 的按玩家状态同一口径）。</p>
         *
         * <p><b>与 {@code submit} 的口径差（第 50 路审查 O-3 要求写明）</b>：{@code submit} 的 OWNER_ONLY
         * 闸门比的是<b>房主显示名</b>（{@code equalsIgnoreCase}），这里比的是<b>账号 UUID</b>。二者在
         * 1.7.10 的生产路径上不会打架——{@code getUniqueID()} 恒非 null 且同一账号稳定（审查已按源码核实），
         * 因此不存在「能提交却取消不了」的现实组合；唯一理论组合是离线模式下的同名不同大小写，那种情况下
         * 提交会先被队忙挡下、作业下一 tick 又因 {@code WORLD_CHANGED} 自愈。</p>
         */
        boolean matchesOwner(EntityPlayerMP requester) {
            return requester != null && player != null
                && player.getUniqueID() != null && player.getUniqueID().equals(requester.getUniqueID());
        }

        private long requestId() {
            return request.getRequestId();
        }

        /** @return 作用域 AABB 的可读描述（停机日志用） */
        private String scopeDescription() {
            return bounds.minX() + "," + bounds.minY() + "," + bounds.minZ()
                + " .. " + bounds.maxX() + "," + bounds.maxY() + "," + bounds.maxZ();
        }

        /**
         * 记账本读不回来时的**不完整回滚留痕**。
         *
         * <p>用于停机回滚中途因账本 I/O 失败而中断的分支：此时可能已经还原了若干格，但作业
         * 没走到收口，因此没有正常留痕。这条记录的价值不是"报告成功"，而是让玩家下次登录
         * 知道世界被改回去过、且**回滚不完整**（{@code incomplete=true}），可以自行核对。</p>
         *
         * @return 标记为不完整的留痕
         */
        private RollbackNotice incompleteRollbackNotice() {
            return new RollbackNotice(
                player.getCommandSenderName(),
                request.getDimension(),
                bounds.minX(),
                bounds.minY(),
                bounds.minZ(),
                bounds.maxX(),
                bounds.maxY(),
                bounds.maxZ(),
                changedBlocks,
                true,
                System.currentTimeMillis());
        }

        private File worldDirectory() {
            return world.getSaveHandler().getWorldDirectory();
        }

        private boolean matches(
            WorldServer world,
            int x,
            int y,
            int z,
            ResolvedState desired,
            TileEntityData tileEntityData) {
            return world.getBlock(x, y, z) == desired.getBlock()
                && world.getBlockMetadata(x, y, z) == desired.getMetadata()
                && matchesTileEntity(x, y, z, tileEntityData);
        }

        private PlacementSlot slot(long index) {
            try {
                return cursor.get(index);
            } catch (IOException failure) {
                throw new IllegalStateException("Could not transform blueprint placement state", failure);
            }
        }

        private void validateTileEntityData(PlacementSlot slot) {
            try {
                TileEntityData data = slot.getTileEntityData();
                // 限额在此按当下运行态取一次，供本次 validate 内部使用（用户口径：改内存即生效）；
                // 后续 apply/matches 是**另外的调用**，各自再读当下运行态——同一格前后取到不同限额是
                // 预期行为（设计稿 §4.3），这里刻意不为它们冻结一份快照
                int[] limits = DecodeLimits.current();
                tileEntityAdapter.validate(data, limits[0], limits[1]);
                ResolvedState state = desired(slot);
                if (data == null && state.getBlock().hasTileEntity(state.getMetadata())) {
                    throw new IllegalArgumentException("Blueprint omits required TileEntity NBT");
                }
            } catch (IOException failure) {
                throw new IllegalArgumentException("Blueprint TileEntity NBT is invalid", failure);
            }
        }

        private boolean applyTileEntity(int x, int y, int z, TileEntityData data) {
            try {
                return tileEntityAdapter.apply(world, x, y, z, data);
            } catch (IOException failure) {
                throw new IllegalStateException("Could not apply blueprint TileEntity NBT", failure);
            }
        }

        private boolean matchesTileEntity(int x, int y, int z, TileEntityData data) {
            try {
                return tileEntityAdapter.matches(world, x, y, z, data);
            } catch (IOException failure) {
                throw new IllegalStateException("Could not verify blueprint TileEntity NBT", failure);
            }
        }
    }
}
