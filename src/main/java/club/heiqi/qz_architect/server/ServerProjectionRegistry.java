package club.heiqi.qz_architect.server;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.ScopedPlacementCursor;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.DecodeLimits;
import club.heiqi.qz_architect.integration.minecraft.BlockIdentityResolver;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.MinecraftBlockIdentity;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementStateResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapterFactory;
import club.heiqi.qz_architect.integration.minecraft.material.MaterialSources;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import club.heiqi.qz_architect.integration.minecraft.RollbackNoticeStore;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.blueprint.placement.LayerSpan;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.blueprint.projection.MaterialManifest;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ExpectedActual;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.FirstFailure;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.OperationRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProgressStage;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWait;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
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

/**
 * 服务端投影表：持有全部已创建投影，并在服务端线程上推进它们。
 *
 * <p><b>为什么不再是"唯一的仅房主放置事务"</b>：业务语义已改为"蓝图放下 = 创建一份跨会话持久的投影"
 * （用户 2026-09-18 裁定）。一份投影有归属者、有虚拟容器、有独立生命周期，多份投影并存互不干扰——
 * 因此旧模型里的全局唯一 {@code activeJob} 与"仅房主可放置"的限制一起取消，取而代之的是以投影 id
 * 为键的投影表 + 每份投影各自的建造执行器。</p>
 *
 * <p><b>线程模型</b>：全部状态只在服务端主线程读写（{@code create} / {@code operate} 由网络层
 * {@code runOnMainThread} 投递，{@code onServerTick} 也在主线程），因此投影与执行器都不做同步。</p>
 */
public final class ServerProjectionRegistry {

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
    static final long STAGE_BUDGET_NANOS = 5_000_000L;

    /** 单 tick 最多推进的格数（与 {@link #STAGE_BUDGET_NANOS} 取先到者）。 */
    private static final int PREFLIGHT_PER_TICK = 8192;
    static final int APPLY_PER_TICK = 2048;
    static final int VERIFY_PER_TICK = 8192;
    static final int ROLLBACK_PER_TICK = 2048;
    private static final int NOTIFY_PER_TICK = 8192;

    /** 多投影并存时单个执行器的预算下限（纳秒）：低于 1 ms 时分片推进几乎不动。 */
    static final long MIN_STAGE_BUDGET_NANOS = 1_000_000L;

    /** 阶段未变化时的进度发送间隔（tick）；阶段变化必发。 */
    static final int PROGRESS_TICKS_PER_FRAME = 5;
    private static final ServerProjectionRegistry INSTANCE = new ServerProjectionRegistry();

    /**
     * 运行受理序号：每受理一次变更操作（填充 / 移除 / 移动）分配一个，充当那次运行的运行身份。
     *
     * <p><b>为什么不复用填充的批次号</b>：批次号是填充的<b>幂等键</b>（客户端递增、只对填充存在），
     * 而移除与移动根本没有批次号——拿它当身份时，同一份投影的第二次移除会与第一次撞成<b>同一个</b>
     * 身份，旧运行的迟到读数于是又能画到新运行上。受理序号对三种操作一律分配，因此每次都唯一。</p>
     *
     * <p>只在服务端主线程读写（{@code create} / {@code operate} 与 {@code onServerTick} 都在主线程），
     * 因此不做同步。</p>
     */
    private long nextAttempt;

    /** @return 新的运行受理序号（严格递增、恒为正） */
    private long allocateAttempt() {
        return ++nextAttempt;
    }

    /**
     * 观测序号：服务端主线程单调递增。
     *
     * <p><b>为什么需要它</b>：同一次运行的读数可以从两条通道到达客户端——可靠视图（查询）与可丢的
     * realtime 帧。没有共同水位时两条通道只能互相覆盖：一条迟到的 realtime 帧会把可靠查询给出的相位
     * 退回，反过来也一样。相位枚举本身不构成全序（回滚相位与各阶段的计数不能简单比大小），
     * 因此必须由服务端在"产生一次可观测读数"时发一个序号；RunSnapshot 与 View 都带上它，
     * 客户端只接受更大的那个。</p>
     *
     * <p>只在服务端主线程推进（放置推进的唯一线程），因此不需要同步。</p>
     */
    static final class ObservationClock {

        private long value;

        /** @return 下一个观测序号（严格递增） */
        long tick() {
            return ++value;
        }
    }

    private final ObservationClock observations = new ObservationClock();

    /** 一份投影的最新运行：身份在受理时冻结，终态在收口时补上。 */
    private static final class RunRecord {

        private final RunIdentity identity;
        private RunOutcome outcome;

        RunRecord(RunIdentity identity) {
            this.identity = identity;
        }
    }

    /**
     * 记下这次运行的终态。
     *
     * <p>查询与视图都靠它把"上一次是怎么结束的"留在会话里；记录不存在时说明这次运行从未被受理
     * （例如执行器还没建立身份就收口），此时不需要补一条假记录。</p>
     */
    private void recordOutcome(long projectionId, RunOutcome outcome) {
        RunRecord record = runRecords.get(Long.valueOf(projectionId));
        if (record != null) {
            record.outcome = outcome;
        }
    }

    /**
     * 终态回执出口。
     *
     * <p><b>为什么是端口</b>：纯 JVM 里没有网络通道（{@code BlueprintPlacementNetwork.channel} 恒 null），
     * 直接调用发送路径会抛异常并被吞掉。独立变异实测：把终态回执那一行删掉，全仓用例全绿——
     * 而它是玩家获知"这次填充最终怎么了"（材料不足 / 冲突 / 回滚失败）的唯一通道。
     * 端口让这条链路在仓内可断言。</p>
     */
    interface TerminalReceipt {

        void send(EntityPlayerMP player, Receipt receipt);
    }

    /** 生产出口：走已注册的网络通道。 */
    private static final TerminalReceipt NETWORK_TERMINAL_RECEIPT = new TerminalReceipt() {

        @Override
        public void send(EntityPlayerMP player, Receipt receipt) {
            BlueprintPlacementNetwork.sendReceipt(player, receipt);
        }
    };

    /**
     * 终态回执出口；同包用例可替换。<b>null ＝ 未注入</b>（此时由
     * {@link #effectiveTerminalReceipt()} 回落网络层出口）。
     *
     * <p><b>为什么默认实现不是字段初值</b>：{@link #INSTANCE} 是静态字段，它在任何"默认实例字段"
     * 之前构造，那一刻读到的值还是 null——生产因此拿到一个 null 端口，每一次终态收口都抛 NPE 并被
     * {@link #notifySettled} 吞成 ERROR（独立审查实测：{@code terminalReceipt=null
     * DEFAULT=...@b9b00e0 same=false}）。所有用例都靠注入记录器，因此两边都全绿。
     * 现在改成"取值时回落"，与初始化顺序无关。</p>
     */
    private TerminalReceipt terminalReceipt;

    /**
     * @return 当前生效的终态回执出口：注入口优先，未注入时回落网络层出口——<b>恒不为 null</b>
     *
     * <p>包内可见是为了让用例能直接钉住"不注入时也一定有出口"：这条缺陷的形态是"用例全绿而生产
     * 每次收口都失败"，光靠"调用不抛"抓不到（异常在 {@link #notifySettled} 内部就被吞了）。</p>
     */
    TerminalReceipt effectiveTerminalReceipt() {
        TerminalReceipt port = terminalReceipt;
        return port != null ? port : NETWORK_TERMINAL_RECEIPT;
    }

    private final LegacyBlockStateAdapter stateAdapter = new LegacyBlockStateAdapter();
    private final MinecraftTileEntityDataAdapter tileEntityAdapter = new MinecraftTileEntityDataAdapter();
    private boolean registered;
    /**
     * 投影表：以投影 id 为键（蓝图 §4.1）。
     *
     * <p>{@code LinkedHashMap} 保持插入顺序，视图同步因此天然稳定——同一批投影的次序不随
     * {@code HashMap} 的内部布局抖动，客户端面板不会每次刷新都重排。</p>
     */
    private final Map<Long, Projection> projections = new LinkedHashMap<Long, Projection>();
    /** 在途建造执行器：只有 {@link ProjectionState#BUILDING} 的投影会出现在这里。 */
    private final Map<Long, ProjectionJob> jobs = new LinkedHashMap<Long, ProjectionJob>();
    /**
     * 每个投影的最新运行记录（只在内存，不持久化、不引入跨重启恢复）。
     *
     * <p><b>为什么作业表不够</b>：终态一到，执行器就被从 {@code jobs} 摘掉；若身份与终态只活在那一次
     * 回执里，玩家关掉界面之后就再也查不到"这次是怎么结束的、哪一格、期望什么、实际什么"。
     * 记录的有效期就是这一次会话，所以内存足够，不需要落盘。</p>
     *
     * <p><b>生命周期与投影表、作业表完全一致</b>：它们是同一个"世界会话"的三张表。装载
     * （loadProjections）与停机（onServerStopping）都必须一起清空——注册表是静态单例，同 JVM 换世界时
     * 若只清前两张，旧世界的运行身份与终态就会配给新世界里复用的投影 id。</p>
     */
    private final Map<Long, RunRecord> runRecords = new LinkedHashMap<Long, RunRecord>();
    /**
     * 下一个投影 id。
     *
     * <p>启动装载时取"已用最大值 + 1"。<b>已知取舍</b>：若某次运行删光了全部投影再重启，id 会从 1 重新
     * 开始分配——旧 id 的投影此时已不存在于任何一端（客户端每次收到视图都是全量替换），因此不会与
     * 残留引用混淆。真要做"永不重用"需要一个额外的 id 计数器文件，当前不值得。</p>
     */
    private long nextProjectionId = 1L;
    /** 投影存档所在的世界目录；服务端启动时装填。 */
    private File worldDirectory;

    private ServerProjectionRegistry() {}

    public static ServerProjectionRegistry getInstance() {
        return INSTANCE;
    }

    /**
     * 服务端启动：定位世界目录、清扫上一次运行残留的账本临时件、装载投影。
     *
     * <p>投影跨会话持久（不变量 P1）：断线、重登、重启都不销毁投影，只有显式的取消/移除才终结它。</p>
     *
     * @param server 当前服务端；为 null 时不做任何事
     */
    public void onServerStarted(MinecraftServer server) {
        if (server == null) {
            return;
        }
        try {
            worldDirectory = server.worldServers == null || server.worldServers.length == 0
                ? null
                : server.worldServers[0].getSaveHandler().getWorldDirectory();
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Could not locate the world directory for blueprint projections", failure);
            worldDirectory = null;
        }
        if (worldDirectory != null) {
            RollbackLedger.cleanOrphanedSpillFiles(worldDirectory.toPath());
        }
        loadProjections();
    }

    /**
     * 从世界目录装载投影表（损坏文件按既有"隔离旧文件"口径处理，见 {@link ProjectionStore}）。
     *
     * <p><b>装载时必须把在途态退回 {@code MARKED}</b>：执行器<b>不跨重启</b>——它绑着世界、回滚账本与
     * 发起玩家，进程一停就没了。磁盘上的 {@code BUILDING} / {@code REMOVING} / {@code MOVING} 因此只说明
     * "上次没走正常停机"；若原样装载，那份投影既没有执行器推进、又过不了 {@link #fill} 的状态闸门，
     * 玩家只能取消它（而取消按不变量 P4 保留已放置的方块、不退材料）。退回待填充后可以重新操作。</p>
     *
     * <p>三种在途态用同一判据收口（{@link #isInFlight}）：它们表达的都是"有执行器正在动它"，
     * 而执行器一个都不跨重启。</p>
     *
     * <p>进度读数（done/total）同时归零：它是<b>运行态</b>读数，重启后没有可续的执行位置。
     * 留着一个上一轮的数字比清零更容易误导——面板会显示"建造中 128/4096"，而其实什么都没在跑。</p>
     */
    private void loadProjections() {
        projections.clear();
        // 装载 = 换了一个世界会话：旧世界的运行身份与终态绝不能配给新世界里复用的投影 id
        runRecords.clear();
        long highest = 0L;
        int interrupted = 0;
        int rebounded = 0;
        for (Projection projection : ProjectionStore.loadAll(worldDirectory)) {
            // 存档格式只做加法：VERSION 2 之前没有世界范围。补算一次并写回，此后不再重算——
            // 否则每次启动都要为每份投影整份解码 qzbp（几十 MB 级），那是白付的启动成本。
            if (projection.getBounds() == null && rebuildBounds(projection)) {
                rebounded++;
                persist(projection, "backfilling the world box on load");
            }
            if (isInFlight(projection.getState())) {
                projection.setState(ProjectionState.MARKED);
                projection.setProgress(0L, 0L);
                interrupted++;
                persist(projection, "resetting an interrupted job on load");
            }
            projections.put(Long.valueOf(projection.getId()), projection);
            highest = Math.max(highest, projection.getId());
        }
        nextProjectionId = highest + 1L;
        if (interrupted > 0) {
            QzArchitect.LOG.warn("Reset " + interrupted + " blueprint projection(s) that were still in an"
                + " in-flight state when the server last stopped; they are back to awaiting fill");
        }
        if (rebounded > 0) {
            QzArchitect.LOG.info("Rebuilt the world box of " + rebounded
                + " blueprint projection(s) saved by an older format version");
        }
        if (!projections.isEmpty()) {
            QzArchitect.LOG.info("Loaded " + projections.size() + " blueprint projection(s) from the world save");
        }
    }

    /**
     * 按投影自己的参数重算世界范围，供旧存档补算用。
     *
     * <p>与受理点算的是同一件事（变换后尺寸经层规格收缩，再加锚点偏移）：变换、层规格、蓝图尺寸的
     * 语义只在 {@link PlacementScope} / {@link PlacementBounds} 里各有一份实现，这里与本类其余三处
     * （受理 / 移除 / 移动）都是把同一串调用按相同顺序再走一遍——重复的是调用序列，不是语义。
     * 抽成一个 {@code boundsOf(...)} helper 是挂起项（见工作站台账），它要同时改三条核心路径。</p>
     *
     * @param projection 投影
     * @return 是否算出来了；蓝图读不出来时返回 false 并保持未知（该投影仍列出，只是画不出框）
     */
    private boolean rebuildBounds(Projection projection) {
        try {
            Blueprint blueprint =
                PlacementBlueprints.decode(projection.getQzbp(), ServerPlacementConfig.decodePolicy());
            TransformedPlacementCursor transformed = new TransformedPlacementCursor(
                blueprint, projection.getTransform(), stateAdapter);
            PlacementScope scope = resolveScope(projection.getLayer(), transformed.getDimensions());
            PlacementBounds bounds = PlacementBounds.at(
                projection.getOriginX() + (int) scope.offsetX(),
                projection.getOriginY() + (int) scope.offsetY(),
                projection.getOriginZ() + (int) scope.offsetZ(),
                scope.sizeX(),
                scope.sizeY(),
                scope.sizeZ());
            projection.setBounds(bounds);
            return true;
        } catch (StackOverflowError failure) {
            // 与其余五处解码调用点同口径：解码是递归的，深度上限由运行态配置驱动（跨重启会变），
            // "创建时解得开的 qzbp、载入时炸栈"不是纯理论。这里漏捕的代价远不止这一份投影没框——
            // Error 会从 loadProjections 逃出去，注册表停在装了一半的状态，而 nextProjectionId 还
            // 停在 1，随后任何一次 create 都会用同一个 id 覆盖磁盘上的老投影。
            QzArchitect.LOG.warn("Could not rebuild the world box of projection " + projection.getId()
                + ": blueprint decoding blew the stack; it stays listed but has no box in the world",
                failure);
            return false;
        } catch (IOException | RuntimeException | LinkageError failure) {
            QzArchitect.LOG.warn("Could not rebuild the world box of projection " + projection.getId()
                + ": its blueprint cannot be read back; it stays listed but has no box in the world", failure);
            return false;
        }
    }

    /** @return 该状态是否表示"有执行器正在动这份投影"（这类状态都不跨重启） */
    private static boolean isInFlight(ProjectionState state) {
        return state == ProjectionState.BUILDING
            || state == ProjectionState.REMOVING
            || state == ProjectionState.MOVING;
    }

    /**
     * @return 这份投影是否已经填充建造过（曾经受理过一次填充）。
     *
     * <p><b>判据为什么取「曾经受理过填充」</b>：不变量 P3 明确不追踪已放置块，服务端手上没有
     * 「哪些块是它放的」这份事实，唯一持久可信的记录就是受理过的填充批次（{@code lastBatchId}，
     * 受理成功当刻就落盘）。因此判据偏保守——预检期失败、一个方块都没写的投影也会被判为「已建造」，
     * 这是刻意的：宁可让玩家重新投影，也不让参数追着已建块跑。</p>
     */
    private static boolean hasBeenBuilt(Projection projection) {
        return projection.getLastBatchId() > 0L;
    }

    /** @return 失败留痕里的位置后缀（无定位时为空串） */
    private static String describeDetail(ResultDetail detail) {
        return detail.isPositioned()
            ? " at " + detail.getX() + ", " + detail.getY() + ", " + detail.getZ()
            : "";
    }

    /**
     * @param detail 首失败载荷；可为 null
     * @return 失败现场的日志后缀（未采集时为空串）
     *
     * <p>服务端日志是现场唯一的可检索去处：回执只到玩家那一台，而运维翻的是服务端日志。
     * 摘要本身有界（{@link ExpectedActual#MAX_SUMMARY_BYTES}），不会把日志拖成 MiB 级。</p>
     */
    private static String describeSummary(ResultDetail detail) {
        FirstFailure failure = detail == null ? null : detail.getFailure();
        ExpectedActual states = failure == null ? null : failure.getExpectedActual();
        if (states == null) {
            return "";
        }
        return " (expected " + states.getExpected() + ", actual " + states.getActual() + ")";
    }

    /**
     * 落盘一份投影，失败时如实记 ERROR。
     *
     * <p><b>返回值必须检查</b>：落盘失败意味着内存与磁盘分叉——内存里已经 COMPLETE/MARKED，
     * 磁盘上还停在 BUILDING，下次启动会按 {@link #loadProjections()} 的口径把它退回"待填充"。
     * 不记日志的话这次分叉在服务端毫无痕迹（{@link ProjectionStore} 内部那条 ERROR 说明不了
     * 它影响的是哪一份投影、发生在哪一步）。</p>
     *
     * @return 是否写盘成功
     */
    private boolean persist(Projection projection, String what) {
        if (ProjectionStore.save(worldDirectory, projection)) {
            return true;
        }
        QzArchitect.LOG.error("Could not persist blueprint projection " + projection.getId()
            + " after " + what + "; the in-memory state is ahead of the world save");
        return false;
    }

    public synchronized void register() {
        if (registered) {
            return;
        }
        FMLCommonHandler.instance().bus().register(this);
        registered = true;
    }

    /**
     * 创建一份投影（C2S 指令域）。
     *
     * <p><b>创建 ≠ 建造</b>：这一步只解析蓝图、算出变换后作用域，然后把投影<b>持久化成标记</b>；
     * 真正的建造由「填充」驱动（蓝图 §1.1）。因此这里<b>不校验区块是否加载</b>：标记是纯数据操作，
     * 玩家在别处也能标记；区块校验属于填充（那时才碰世界）。</p>
     *
     * <p>回执经 {@code sink} 回报：服务端层只产出结论，怎么送由网络层决定（与捕获侧
     * {@code ServerBlueprintCaptureManager} 同形），仓内用例因此能直接断言受理语义。</p>
     *
     * @param player  创建者（即投影归属者）
     * @param request 创建请求
     * @param sink    回执端口
     */
    public void create(EntityPlayerMP player, CreateRequest request, ReceiptSink sink) {
        Status scopeFailure = scopeFailure(player, request.getDimension());
        if (scopeFailure != null) {
            receiptQuietly(sink, Receipt.created(scopeFailure, 0L, request.getRequestId()));
            return;
        }

        byte[] qzbp = request.getQzbp();
        // 受理点只认该玩家的生效上限（C2S 夹取结果）；从未提交过偏好的玩家回落服务端上限
        int effectiveLimit = ServerBlueprintLimitRegistry.getInstance().effectiveLimitFor(player);
        if (effectiveLimit <= 0 || qzbp.length > effectiveLimit) {
            QzArchitect.LOG.warn(
                "Rejected projection create {}: qzbp is {} bytes, above the effective blueprint"
                    + " limit {} (client preference clamped by the server maxQzbpBytes limit)",
                Long.valueOf(request.getRequestId()),
                Integer.valueOf(qzbp.length),
                Integer.valueOf(effectiveLimit));
            receiptQuietly(sink, Receipt.created(Status.BLUEPRINT_TOO_LARGE, 0L, request.getRequestId()));
            return;
        }

        try {
            // 这里必须用**整份物化**解码，不能用按需解码（LazyBlueprint）——原因见下：
            //
            // 建造的五阶段都按「变换后线性序」推进，而 cell 在 QZBP 里的存储序与之不同构
            // （变换还会把该序进一步打乱）。按需解码只向前扫、回退即重开流，在这种访问模式下
            // 会退化成"每个 cell 都可能触发一次从头重扫"：独立审查实测 256×32×256 蓝图
            // 从 65 ms 放大到 102.5 s（约 4000×）。按需解码的正确用法是「段内顺序消费」，
            // 在段划分落地之前，创建路径继续整份解码。
            Blueprint blueprint = PlacementBlueprints.decode(qzbp, ServerPlacementConfig.decodePolicy());
            TransformedPlacementCursor transformed = new TransformedPlacementCursor(
                blueprint, request.getTransform(), stateAdapter);
            // 层规格只收缩作用域；origin 始终是完整变换后 AABB 的 min 角。
            // 越界由 PlacementScope.of 抛 IllegalArgumentException，落到下面的兜底分支映射成 OUT_OF_BOUNDS。
            PlacementScope scope = resolveScope(request.getLayer(), transformed.getDimensions());
            PlacementBounds bounds = PlacementBounds.at(
                request.getOriginX() + (int) scope.offsetX(),
                request.getOriginY() + (int) scope.offsetY(),
                request.getOriginZ() + (int) scope.offsetZ(),
                scope.sizeX(),
                scope.sizeY(),
                scope.sizeZ());
            // AABB 本身要能算出来才谈得上"标记"：坐标溢出（加偏移后越界）在这里就会抛，
            // 由兜底分支拒绝，而不是等到填充时才发现这份投影根本摆不下
            if (bounds.sizeX() <= 0 || bounds.sizeY() <= 0 || bounds.sizeZ() <= 0) {
                receiptQuietly(sink, Receipt.created(Status.OUT_OF_BOUNDS, 0L, request.getRequestId()));
                return;
            }

            Projection projection = new Projection(
                nextProjectionId,
                ownerIdOf(player),
                player.getCommandSenderName(),
                request.getDimension(),
                request.getOriginX(),
                request.getOriginY(),
                request.getOriginZ(),
                request.getTransform(),
                request.getLayer(),
                request.getMode(),
                request.isForce(),
                qzbp,
                System.currentTimeMillis());
            // 世界范围随投影一起落定：它是"这里有一份投影"在世界里的唯一可见依据（客户端据此画框），
            // 也是 moveTo 之外唯一写它的地方
            projection.setBounds(bounds);
            // 落盘失败 = 投影没有跨会话保障，受理就是撒谎：必须拒绝，且用独立状态码，
            // 否则玩家会以为是自己的蓝图有问题而反复重试（真因在服务端存储）
            if (!persist(projection, "create")) {
                receiptQuietly(sink, Receipt.created(Status.SERVER_STORAGE_UNAVAILABLE, 0L, request.getRequestId()));
                return;
            }
            nextProjectionId++;
            projections.put(Long.valueOf(projection.getId()), projection);
            receiptQuietly(sink, Receipt.created(Status.SUCCESS, projection.getId(), request.getRequestId()));
            broadcastView();
        } catch (StackOverflowError failure) {
            QzArchitect.LOG.warn(
                "Rejected projection create {}: blueprint decoding blew the stack"
                    + " (if the server runs low on memory, lower maxQzbpBytes / maxNbtDepth)",
                Long.valueOf(request.getRequestId()),
                failure);
            receiptQuietly(sink, Receipt.created(Status.MALFORMED_BLUEPRINT, 0L, request.getRequestId()));
        } catch (BlueprintTooLargeException failure) {
            QzArchitect.LOG.warn("Rejected projection create {}: exceeds the server decode budget",
                Long.valueOf(request.getRequestId()), failure);
            receiptQuietly(sink, Receipt.created(Status.BLUEPRINT_TOO_LARGE, 0L, request.getRequestId()));
        } catch (MalformedBlueprintException failure) {
            QzArchitect.LOG.warn("Rejected projection create {}: malformed blueprint payload",
                Long.valueOf(request.getRequestId()), failure);
            receiptQuietly(sink, Receipt.created(Status.MALFORMED_BLUEPRINT, 0L, request.getRequestId()));
        } catch (IOException | RuntimeException | LinkageError failure) {
            // 层规格越界同样落在这里：PlacementScope.of 抛 IllegalArgumentException -> OUT_OF_BOUNDS
            Status status = failure instanceof IllegalArgumentException
                ? Status.OUT_OF_BOUNDS
                : Status.BLUEPRINT_INVALID;
            QzArchitect.LOG.warn("Rejected projection create " + request.getRequestId(), failure);
            receiptQuietly(sink, Receipt.created(status, 0L, request.getRequestId()));
        }
    }

    /**
     * 投影操作（C2S 指令域）。
     *
     * <p>五个操作码在协议里一次定义完整（蓝图 §3.2），<b>执行体已全部落地</b>：填充建造、取消投影、
     * 移除投影（匹配式遍历清扫 + 材料掉落返还）、再编辑、移动（投影连同已建造的块一起搬）。
     * 拒绝一律带原因，不静默丢弃。</p>
     *
     * @param player  发起玩家
     * @param request 操作请求
     * @param sink    回执端口
     */
    public void operate(EntityPlayerMP player, OperationRequest request, ReceiptSink sink) {
        Projection projection = projections.get(Long.valueOf(request.getProjectionId()));
        if (projection == null) {
            receiptQuietly(sink, operationReceipt(
                request.getOperation(), Status.PROJECTION_NOT_FOUND, request.getProjectionId()));
            return;
        }
        switch (request.getOperation()) {
            case FILL:
                fill(player, projection, request, sink);
                return;
            case CANCEL:
                cancelProjection(player, projection, sink);
                return;
            case REEDIT:
                reedit(player, projection, sink);
                return;
            case REMOVE:
                remove(player, projection, sink);
                return;
            case MOVE:
                move(player, projection, request, sink);
                return;
            default:
                throw new AssertionError(request.getOperation());
        }
    }

    /**
     * 填充建造：给这份投影启动一次建造执行。
     *
     * <p><b>材料在预检扫完之后一次性托管</b>：需求全知后把「需求 − 容器已有」的差额搬进投影容器并
     * 落盘；实际扣减按 APPLY 真正动过手的格结算（开工即消耗），不是按预检需求——两者在跨 tick 竞态下
     * 会分叉，理由见 {@code consumedItems} 的说明。</p>
     *
     * <p><b>可填充档位 = 待填充 + 已完成</b>：后者是补建入口（已经匹配的格零写零费）。建造中 / 移除中 /
     * 移动中仍然拒绝：那三种状态的含义是「有执行器正在动它」，再填充会让两个执行器抢同一份投影。</p>
     *
     * <p>幂等键 = 投影 id + 递增批次号：重复投递的旧批次回 {@link Status#STALE_BATCH}，
     * 不产生第二次建造。</p>
     */
    private void fill(EntityPlayerMP player, Projection projection, OperationRequest request, ReceiptSink sink) {
        // 可填充档位 = 待填充 + 已完成：后者是「补建」入口——流式契约下失败只保留现场，玩家靠再次
        // 填充把没建成的部分补上（匹配的格由判定顺序跳过、不计费）。建造中 / 移除中 / 移动中仍然拒绝：
        // 那三种状态的含义是「有执行器正在动它」，再填充会让两个执行器抢同一份投影。
        ProjectionState state = projection.getState();
        if (state != ProjectionState.MARKED && state != ProjectionState.COMPLETE) {
            receiptQuietly(sink, operationReceipt(Operation.FILL, Status.STATE_NOT_ALLOWED, projection.getId()));
            return;
        }
        if (request.getBatchId() <= projection.getLastBatchId()) {
            receiptQuietly(sink, operationReceipt(Operation.FILL, Status.STALE_BATCH, projection.getId()));
            return;
        }
        if (player.worldObj == null
            || player.dimension != projection.getDimension()
            || !(player.worldObj instanceof WorldServer)) {
            receiptQuietly(sink, operationReceipt(Operation.FILL, Status.WORLD_CHANGED, projection.getId()));
            return;
        }
        final WorldServer world = (WorldServer) player.worldObj;
        final long projectionId = projection.getId();
        try {
            Blueprint blueprint = PlacementBlueprints.decode(projection.getQzbp(), ServerPlacementConfig.decodePolicy());
            TransformedPlacementCursor transformed = new TransformedPlacementCursor(
                blueprint, projection.getTransform(), stateAdapter);
            PlacementScope scope = resolveScope(projection.getLayer(), transformed.getDimensions());
            ScopedPlacementCursor cursor = new ScopedPlacementCursor(transformed, scope);
            PlacementBounds bounds = PlacementBounds.at(
                projection.getOriginX() + (int) scope.offsetX(),
                projection.getOriginY() + (int) scope.offsetY(),
                projection.getOriginZ() + (int) scope.offsetZ(),
                cursor.getDimensions().getSizeX(),
                cursor.getDimensions().getSizeY(),
                cursor.getDimensions().getSizeZ());
            // 区块可用性不在这里判：缺列不是「拒绝受理」的理由，而是「还没轮到」——执行器会用
            // PlacementChunkGate 把整个足迹备齐再动手。1.7.10 的视距装不下 501×92×501 的投影
            // （实机那份是 1024 列、玩家周围只有 625 列），在这里一票否决等于巨构永远放不下。
            // 适配器取一次并显式传给两处（托管端口与执行器）：同一份作业必须用同一个模式口径，
            // 靠"工厂返回单例"来保证只是巧合。
            final PlacementModeAdapter modeAdapter = PlacementModeAdapterFactory.forPlayer(player);
            final long batchId = request.getBatchId();
            // 运行身份在这里分配一次，随后交给执行器（实时读数）、受理帧与终态回调（终态回执）——
            // 同一个不可变对象一路传下去，避免在几个地方各自组装出"看起来一样"的身份。
            // batchId 只继续充当幂等键，两者不是同一件事（见 RunIdentity 的说明）
            final RunIdentity identity = new RunIdentity(
                EPOCH, projectionId, Operation.FILL.getCode(), allocateAttempt());
            ProjectionJob job = new BuildJob(
                player,
                projection,
                world,
                cursor,
                bounds,
                identity,
                observations,
                MinecraftBlockIdentity.INSTANCE,
                stateAdapter,
                tileEntityAdapter,
                modeAdapter,
                new PlacementItemCostResolver(),
                new MaterialEscrow() {

                    @Override
                    public Status escrow(Projection target, MaterialRequirements required) {
                        return escrowAndPersist(
                            target,
                            required,
                            (escrowPlayer, escrowRequired, escrowBuffer) -> {
                                // 材料来源扩展点优先：接管的来源排在默认物品栏语义之前
                                //（蓝图 §3 第 7 项；全部来源都不接管时才回落当前 GameType）
                                PlacementModeAdapter.Escrow provided = MaterialSources.provide(
                                    escrowPlayer, escrowRequired, escrowBuffer);
                                return provided != null ? provided : modeAdapter.escrowMaterials(
                                    escrowPlayer, escrowRequired, escrowBuffer);
                            },
                            player,
                            new PersistSink() {

                                @Override
                                public boolean persist(Projection projection) {
                                    // 显式限定外部实例：匿名类里的同名方法会遮蔽注册表的 persist
                                    return ServerProjectionRegistry.this.persist(
                                        projection, "escrowing the materials of fill " + batchId);
                                }
                            });
                    }
                },
                new ProjectionSettled() {

                    @Override
                    public void settled(Status status, long changedBlocks, ResultDetail detail) {
                        onBuildSettled(player, projectionId, status, changedBlocks, detail, state, identity);
                    }
                });
            // 回滚依据（溢出账本）建不出来 = 这次建造没有安全网，**必须拒绝**。
            // 独立状态码：文案指向"服务端存储"而不是"蓝图无效"，否则玩家会反复缩小蓝图重试
            jobs.put(Long.valueOf(projectionId), job);
            long previousBatchId = projection.getLastBatchId();
            projection.setLastBatchId(request.getBatchId());
            projection.setState(ProjectionState.BUILDING);
            if (!persist(projection, "accepting fill " + request.getBatchId())) {
                // 回退必须是**整份**的：只退 state 不退幂等键会留下部分提交——
                // 磁盘上没有这次填充，内存里却记着"这个批次已经受理过"
                jobs.remove(Long.valueOf(projectionId));
                job.closeLedger();
                // **恢复进入前的状态**，而不是硬写 MARKED：可填充档位现在包含「已完成」，被拒绝的补建
                // 若把内存降级成 MARKED 而盘上仍是 COMPLETE，就制造了一次状态分叉——玩家只看到
                // 「服务端存储不可用」，投影却悄悄掉了一档。
                projection.setState(state);
                projection.setLastBatchId(previousBatchId);
                receiptQuietly(sink, operationReceipt(Operation.FILL, Status.SERVER_STORAGE_UNAVAILABLE, projectionId));
                return;
            }
            // 受理帧带运行身份：客户端据此把随后的 realtime 读数绑到"这一次"运行上，
            // 上一轮迟到的帧因此再也画不到新运行上
            // 受理成立：冻结这次运行的身份。受理帧、随后的读数与终态查询都绑到"这一次"上，
            // 上一轮迟到的帧再也画不到新运行上
            runRecords.put(Long.valueOf(projectionId), new RunRecord(identity));
            // 受理帧带观测序号：受理是一条生命周期事实，必须与清单/读数放在同一个水位上，
            // 否则一份"在受理之前生成、却比上一个清单新"的迟到清单就会把刚受理的运行当作"不在途"清掉
            receiptQuietly(sink, Receipt.accepted(
                Operation.FILL, Status.SUCCESS, projectionId, identity, observations.tick()));
            broadcastView();
        } catch (StackOverflowError failure) {
            QzArchitect.LOG.warn("Rejected fill for projection " + projectionId + ": decoding blew the stack", failure);
            receiptQuietly(sink, operationReceipt(Operation.FILL, Status.MALFORMED_BLUEPRINT, projectionId));
        } catch (IOException | RuntimeException | LinkageError failure) {
            // 账本建不出来（IOException）与层规格越界（IllegalArgumentException）都在这里收口：
            // 前者是服务端存储问题，后者是投影自己的参数问题，两者的玩家动作完全不同
            if (failure instanceof IllegalArgumentException) {
                receiptQuietly(sink, operationReceipt(Operation.FILL, Status.OUT_OF_BOUNDS, projectionId));
                return;
            }
            QzArchitect.LOG.error("Rejected fill for projection " + projectionId, failure);
            receiptQuietly(sink, operationReceipt(Operation.FILL, Status.SERVER_STORAGE_UNAVAILABLE, projectionId));
        }
    }

    /**
     * 取消投影：投影消失，<b>世界里一个方块都不动</b>（不变量 P4）。
     *
     * <p>建造进行中取消时，已放置的块<b>留在原地</b>（蓝图 §1.2 明确定案）——因此这里只把执行器停掉
     * 并释放回滚账本，<b>不走回滚链</b>：回滚会把已经建好的部分还原，那是"取消作业"的语义，不是
     * "取消投影"的语义。</p>
     *
     * <p>归属者专属：权限默认开放指的是"参与建造/填充"，终结一份投影是破坏性操作，
     * 只能由归属者发起（不变量 P2 的另一面）。</p>
     */
    private void cancelProjection(EntityPlayerMP player, Projection projection, ReceiptSink sink) {
        if (!projection.getOwnerId().equals(ownerIdOf(player))) {
            QzArchitect.LOG.warn("Rejected a projection cancel for " + projection.getId() + " from "
                + player.getCommandSenderName() + " (not the owner)");
            receiptQuietly(sink, operationReceipt(Operation.CANCEL, Status.OWNER_ONLY, projection.getId()));
            return;
        }
        // **先接管，再删档**：接管现在会把状态归一为 MARKED 并**落盘**（见 abortInFlight），沿用
        // "先删档"的顺序会让那次落盘把刚删掉的档案写回去——重启后投影复活，不变量 P4「取消 ＝
        // 投影消失」被撤销（独立审查第 59 路探针实测：本仓 files=1 state=MARKED，上一提交 files=0）。
        // 归一同时消除了"先删档"原本要避免的僵尸：接手后状态是 MARKED、执行器已拔、世界已按作业
        // 自己的中止语义处理（建造保留已写、移除 / 移动整份还原），删档失败时"表里 / 盘上 / 内存"
        // 三者一致，玩家可以重试取消或直接重填（归一自身的落盘若也失败，盘上会停在受理时的
        // 在途态——由下次装载的归一收口，语义无害：第 60 路 R60-O4 登记的注释精度）。
        abortInFlight(projection);
        if (!ProjectionStore.delete(worldDirectory, projection.getId())) {
            receiptQuietly(sink, operationReceipt(
                Operation.CANCEL, Status.SERVER_STORAGE_UNAVAILABLE, projection.getId()));
            return;
        }
        // **容器里的材料不退还**（蓝图 §1.2 定案：取消投影对材料"不动"）。取消是"我不要了"，
        // 返还材料属于「移除投影」的语义（批 B）。这里如实销毁，并在回执文案里写明，不让玩家
        // 以为材料还在。已知取舍：权限默认开放意味着任何玩家都能用自己的材料填充他人的投影，
        // 而取消只能由归属者发起——填充者的材料因此可能被归属者一并取消掉（容器条目按需求身份
        // 记账，不记提供者）。要让材料收得回来，走「移除投影」而不是「取消投影」。
        projections.remove(Long.valueOf(projection.getId()));
        // 投影已经不存在：它的运行记录随之失效（视图不会再列出它，查询也没有对象可归属）
        runRecords.remove(Long.valueOf(projection.getId()));
        receiptQuietly(sink, operationReceipt(Operation.CANCEL, Status.SUCCESS, projection.getId()));
        broadcastView();
    }

    /**
     * 再编辑：把投影取回为可编辑（蓝图 §1.2）。
     *
     * <p><b>只对从未填充过的投影开放</b>（用户 2026-09-20 裁定）：再编辑会把投影参数（锚点 / 姿态 /
     * 层规格）搬到"已经写出去的块"旁边，世界里的已建部分与新的定义就此对不上。判据是投影已经受理过
     * 一次填充（{@code lastBatchId > 0}），刻意保守——预检期失败、一个方块都没写的投影同样算"已建造"。
     * 要改参数只能取消投影后重新投影。</p>
     *
     * <p><b>对世界与材料都"不动"</b>：已建造的方块留在原处，容器里的材料原样留着——再编辑只改投影
     * 自身的状态（→ 待填充），让玩家可以重新调整位置与姿态，然后再次填充建造。</p>
     *
     * <p><b>在途执行器先停</b>：执行器不跨调用存活，若只把状态改回 {@code MARKED} 而让它继续跑，
     * 它会一边写世界一边推进一份"已退回待填充"的投影——状态与事实分叉。中止与取消同口径：
     * 已放置的块不回滚（蓝图明确定案"不管"）。</p>
     *
     * <p><b>归属者专属</b>：与取消同级。再编辑改的是投影定义（位置 / 姿态 / 层规格），会影响正在
     * 参与建造的其他人；权限默认开放指的是"可以填充、可以参与建造"，不是"可以改别人的投影"。</p>
     */
    private void reedit(EntityPlayerMP player, Projection projection, ReceiptSink sink) {
        if (!projection.getOwnerId().equals(ownerIdOf(player))) {
            QzArchitect.LOG.warn("Rejected a projection re-edit for " + projection.getId() + " from "
                + player.getCommandSenderName() + " (not the owner)");
            receiptQuietly(sink, operationReceipt(Operation.REEDIT, Status.OWNER_ONLY, projection.getId()));
            return;
        }
        // 参数冻结：已经开始过建造的投影不允许再编辑（用户 2026-09-20 裁定）。理由与判据见
        // Status.ALREADY_BUILT；已建成的块留在世界里，追着它们改参数只会让定义与事实分叉。
        if (hasBeenBuilt(projection)) {
            QzArchitect.LOG.info("Rejected a projection re-edit for " + projection.getId()
                + ": it has already been built");
            receiptQuietly(sink, operationReceipt(Operation.REEDIT, Status.ALREADY_BUILT, projection.getId()));
            return;
        }
        abortInFlight(projection);
        if (projection.getState() != ProjectionState.MARKED) {
            projection.setState(ProjectionState.MARKED);
            // 进度是运行态读数：没有执行器在推进了，留着上一轮的数字只会误导
            projection.setProgress(0L, 0L);
            if (!persist(projection, "re-editing")) {
                // 这里的落盘失败没有实际后果：磁盘上仍是 BUILDING，而重启装载本来就会把
                // BUILDING 退回 MARKED——两条路殊途同归。但分叉本身要留痕，否则它会掩盖别的问题。
                QzArchitect.LOG.error("Blueprint projection " + projection.getId()
                    + " was re-edited in memory but the world save still holds the building state;"
                    + " a restart resolves it the same way (BUILDING is reset to awaiting fill),"
                    + " but the divergence itself is worth investigating");
            }
        }
        receiptQuietly(sink, operationReceipt(Operation.REEDIT, Status.SUCCESS, projection.getId()));
        broadcastView();
    }

    /**
     * 移除投影：清扫已建造的块并把材料掉落返还（蓝图 §1.2 / §1.5）。
     *
     * <p><b>与取消投影的区别</b>：取消是"投影消失、世界不动、材料不返还"；移除是"投影消失、
     * 匹配到的块被清掉、材料掉落返还"。两者都是终结操作，都归归属者（破坏性操作，见不变量 P2 的另一面）。</p>
     *
     * <p><b>先停执行器再清扫</b>：建造中直接清扫会让执行器一边摆块一边被拆——状态与事实分叉，
     * 且账本里的回滚依据会指向已经被清掉的位置。</p>
     */
    private void remove(EntityPlayerMP player, Projection projection, ReceiptSink sink) {
        if (!projection.getOwnerId().equals(ownerIdOf(player))) {
            QzArchitect.LOG.warn("Rejected a projection removal for " + projection.getId() + " from "
                + player.getCommandSenderName() + " (not the owner)");
            receiptQuietly(sink, operationReceipt(Operation.REMOVE, Status.OWNER_ONLY, projection.getId()));
            return;
        }
        if (player.worldObj == null
            || player.dimension != projection.getDimension()
            || !(player.worldObj instanceof WorldServer)) {
            receiptQuietly(sink, operationReceipt(Operation.REMOVE, Status.WORLD_CHANGED, projection.getId()));
            return;
        }
        final WorldServer world = (WorldServer) player.worldObj;
        final long projectionId = projection.getId();
        try {
            Blueprint blueprint = PlacementBlueprints.decode(projection.getQzbp(), ServerPlacementConfig.decodePolicy());
            TransformedPlacementCursor transformed = new TransformedPlacementCursor(
                blueprint, projection.getTransform(), stateAdapter);
            PlacementScope scope = resolveScope(projection.getLayer(), transformed.getDimensions());
            ScopedPlacementCursor cursor = new ScopedPlacementCursor(transformed, scope);
            PlacementBounds bounds = PlacementBounds.at(
                projection.getOriginX() + (int) scope.offsetX(),
                projection.getOriginY() + (int) scope.offsetY(),
                projection.getOriginZ() + (int) scope.offsetZ(),
                cursor.getDimensions().getSizeX(),
                cursor.getDimensions().getSizeY(),
                cursor.getDimensions().getSizeZ());
            // 区块可用性交给执行器（见 fill 的同款说明）：受理点只判「谁能做、能不能做完」这类
            // 与规模无关的事，缺列属于「还没轮到」。
            // **接管放在全部校验之后**：受理成立才动在途作业。反过来的话，一次被拒绝的移除
            //（世界变更 / 区块没加载）也会把建造中的执行器拔掉——投影停在 BUILDING 而没有任何
            // 执行器推进它，fill 的状态闸门又把它挡在外面（独立审查第 58 路 I1 探针实测）。
            abortInFlight(projection);
            final RunIdentity identity = new RunIdentity(
                EPOCH, projectionId, Operation.REMOVE.getCode(), allocateAttempt());
            RemovalJob job = new RemovalJob(
                player,
                projection,
                world,
                cursor,
                bounds,
                identity,
                observations,
                MinecraftBlockIdentity.INSTANCE,
                stateAdapter,
                new PlacementItemCostResolver(),
                new PersistSink() {

                    @Override
                    public boolean persist(Projection target) {
                        // 交付结算（清空容器）必须落盘，删档失败重试才幂等（F3）
                        return ServerProjectionRegistry.this.persist(target, "settling the materials of a removal");
                    }
                },
                new ProjectionSettled() {

                    @Override
                    public void settled(Status status, long changedBlocks, ResultDetail detail) {
                        onRemovalSettled(player, projectionId, status, changedBlocks, detail, identity);
                    }
                });
            jobs.put(Long.valueOf(projectionId), job);
            ProjectionState previous = projection.getState();
            projection.setState(ProjectionState.REMOVING);
            if (!persist(projection, "accepting a removal")) {
                // 回退必须整份：只退 jobs 会把"移除中"留在磁盘上，重启后装载逻辑无从判断它是否还在跑
                jobs.remove(Long.valueOf(projectionId));
                job.closeLedger();
                projection.setState(previous);
                receiptQuietly(sink, operationReceipt(
                    Operation.REMOVE, Status.SERVER_STORAGE_UNAVAILABLE, projectionId));
                return;
            }
            // 与填充同一条口径：成功受理就是"这次运行有了身份"，三种操作不允许两种受理形态
            runRecords.put(Long.valueOf(projectionId), new RunRecord(identity));
            receiptQuietly(sink, Receipt.accepted(
                Operation.REMOVE, Status.SUCCESS, projectionId, identity, observations.tick()));
            broadcastView();
        } catch (StackOverflowError failure) {
            QzArchitect.LOG.warn("Rejected removal of projection " + projectionId + ": decoding blew the stack",
                failure);
            receiptQuietly(sink, operationReceipt(Operation.REMOVE, Status.MALFORMED_BLUEPRINT, projectionId));
        } catch (IOException | RuntimeException | LinkageError failure) {
            if (failure instanceof IllegalArgumentException) {
                receiptQuietly(sink, operationReceipt(Operation.REMOVE, Status.OUT_OF_BOUNDS, projectionId));
                return;
            }
            QzArchitect.LOG.error("Rejected removal of projection " + projectionId, failure);
            receiptQuietly(sink, operationReceipt(
                Operation.REMOVE, Status.SERVER_STORAGE_UNAVAILABLE, projectionId));
        }
    }

    /**
     * 移动投影：把投影连同它已经建造出来的块一起搬到新位置（蓝图 §1.2）。
     *
     * <p><b>逐格冲突检查不在这里</b>：那是几十万格的遍历，放在受理点会卡住主线程——它属于执行器的
     * 预检相位（与建造把逐格冲突检查放进 PREFLIGHT 同一条理由）。受理点只做三件便宜的事：
     * 重叠检测（两次 AABB 相交判断）、新区块加载、以及把状态落盘。</p>
     *
     * <p><b>重叠为什么直接拒绝</b>：搬运逐格进行，重叠时"先搬哪一格"会改变结果——把 A 格搬到 B 格
     * 而 B 格还没搬走，B 的内容就被覆盖了。给不出单一正确解的操作不该被受理；玩家可以分几步移。</p>
     */
    private void move(
        EntityPlayerMP player, Projection projection, OperationRequest request, ReceiptSink sink) {
        if (!projection.getOwnerId().equals(ownerIdOf(player))) {
            QzArchitect.LOG.warn("Rejected a projection move for " + projection.getId() + " from "
                + player.getCommandSenderName() + " (not the owner)");
            receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.OWNER_ONLY, projection.getId()));
            return;
        }
        // 参数冻结：已经开始过建造的投影不允许再移动（用户 2026-09-20 裁定）。移动会把锚点搬走、
        // 而世界里已经写出去的那部分留在原地——单锚点表达不了这种分叉（见 MovingJob 的半搬禁令）。
        if (hasBeenBuilt(projection)) {
            QzArchitect.LOG.info("Rejected a projection move for " + projection.getId()
                + ": it has already been built");
            receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.ALREADY_BUILT, projection.getId()));
            return;
        }
        if (player.worldObj == null
            || player.dimension != projection.getDimension()
            || !(player.worldObj instanceof WorldServer)) {
            receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.WORLD_CHANGED, projection.getId()));
            return;
        }
        final WorldServer world = (WorldServer) player.worldObj;
        final long projectionId = projection.getId();
        try {
            Blueprint blueprint = PlacementBlueprints.decode(projection.getQzbp(), ServerPlacementConfig.decodePolicy());
            // 源作用域：投影当前的位置
            TransformedPlacementCursor sourceTransformed = new TransformedPlacementCursor(
                blueprint, projection.getTransform(), stateAdapter);
            PlacementScope sourceScope = resolveScope(projection.getLayer(), sourceTransformed.getDimensions());
            ScopedPlacementCursor sourceCursor = new ScopedPlacementCursor(sourceTransformed, sourceScope);
            PlacementBounds sourceBounds = PlacementBounds.at(
                projection.getOriginX() + (int) sourceScope.offsetX(),
                projection.getOriginY() + (int) sourceScope.offsetY(),
                projection.getOriginZ() + (int) sourceScope.offsetZ(),
                sourceCursor.getDimensions().getSizeX(),
                sourceCursor.getDimensions().getSizeY(),
                sourceCursor.getDimensions().getSizeZ());
            // 目标作用域：请求给的位置（尺寸一律以服务端自己的变换结果为准）
            // 目标姿态与层规格一律取投影**当前**值（受理点抓一次快照）：移动只改位置（蓝图 1.2）。
            // 把这两项交给请求，等于让客户端决定「移动顺带换姿态 / 换层」——服务端权威面不该靠
            // 客户端自觉维持（独立审查第 58 路 O7）。
            final OrthogonalTransform targetTransform = projection.getTransform();
            final LayerSpan targetLayer = projection.getLayer();
            TransformedPlacementCursor targetTransformed = new TransformedPlacementCursor(
                blueprint, targetTransform, stateAdapter);
            PlacementScope targetScope = resolveScope(targetLayer, targetTransformed.getDimensions());
            ScopedPlacementCursor targetCursor = new ScopedPlacementCursor(targetTransformed, targetScope);
            PlacementBounds targetBounds = PlacementBounds.at(
                request.getOriginX() + (int) targetScope.offsetX(),
                request.getOriginY() + (int) targetScope.offsetY(),
                request.getOriginZ() + (int) targetScope.offsetZ(),
                targetCursor.getDimensions().getSizeX(),
                targetCursor.getDimensions().getSizeY(),
                targetCursor.getDimensions().getSizeZ());
            if (intersects(sourceBounds, targetBounds)) {
                receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.MOVE_OVERLAP, projectionId));
                return;
            }
            // 区块可用性交给执行器：搬运的源与目标两份足迹都由它自己的闸门备齐
            // **接管放在全部校验之后**：受理成立才动在途作业——一次被拒绝的移动（重叠）不该把正在
            // 建造的执行器拔掉（第 58 路 I1 探针实测：被拒绝的 MOVE_OVERLAP 也会杀作业）。
            abortInFlight(projection);
            // 移动成功后回到「移动前那一档」（已建成的仍是已完成、待填充的仍是待填充）。接管刚把在途态
            // 归一为待填充，因此这里取到的就是「作业被中止后的事实档」。
            final ProjectionState previousState = projection.getState();
            final RunIdentity identity = new RunIdentity(
                EPOCH, projectionId, Operation.MOVE.getCode(), allocateAttempt());
            MovingJob job = new MovingJob(
                player,
                projection,
                world,
                sourceBounds,
                sourceCursor,
                targetBounds,
                targetCursor,
                identity,
                observations,
                MinecraftBlockIdentity.INSTANCE,
                stateAdapter,
                tileEntityAdapter,
                new ProjectionSettled() {

                    @Override
                    public void settled(Status status, long movedBlocks, ResultDetail detail) {
                        onMoveSettled(
                            player,
                            projectionId,
                            status,
                            movedBlocks,
                            detail,
                            request.getOriginX(),
                            request.getOriginY(),
                            request.getOriginZ(),
                            targetTransform,
                            targetLayer,
                            targetBounds,
                            previousState,
                            identity);
                    }
                });
            jobs.put(Long.valueOf(projectionId), job);
            projection.setState(ProjectionState.MOVING);
            if (!persist(projection, "accepting a move")) {
                jobs.remove(Long.valueOf(projectionId));
                job.closeLedger();
                projection.setState(previousState);
                receiptQuietly(sink, operationReceipt(
                    Operation.MOVE, Status.SERVER_STORAGE_UNAVAILABLE, projectionId));
                return;
            }
            runRecords.put(Long.valueOf(projectionId), new RunRecord(identity));
            receiptQuietly(sink, Receipt.accepted(
                Operation.MOVE, Status.SUCCESS, projectionId, identity, observations.tick()));
            broadcastView();
        } catch (StackOverflowError failure) {
            QzArchitect.LOG.warn("Rejected move of projection " + projectionId + ": decoding blew the stack",
                failure);
            receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.MALFORMED_BLUEPRINT, projectionId));
        } catch (IOException | RuntimeException | LinkageError failure) {
            if (failure instanceof IllegalArgumentException) {
                receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.OUT_OF_BOUNDS, projectionId));
                return;
            }
            QzArchitect.LOG.error("Rejected move of projection " + projectionId, failure);
            receiptQuietly(sink, operationReceipt(
                Operation.MOVE, Status.SERVER_STORAGE_UNAVAILABLE, projectionId));
        }
    }

    /**
     * 一次移动执行的终态。
     *
     * <p><b>成功 = 块已在新位置 ⇒ 更新投影的锚点 / 姿态 / 层规格 / 世界范围并落盘</b>，状态回到
     * 移动前那一档
     *（已建成的仍是已完成，待填充的仍是待填充）。</p>
     *
     * <p><b>失败 = 世界已回滚 ⇒ 投影参数一个字都不改</b>，状态退回"待填充"：块还在原处，
     * 玩家可以重试或改走别的操作。</p>
     */
    private void onMoveSettled(
        EntityPlayerMP player,
        long projectionId,
        Status status,
        long movedBlocks,
        ResultDetail detail,
        int originX,
        int originY,
        int originZ,
        OrthogonalTransform transform,
        LayerSpan layer,
        PlacementBounds targetBounds,
        ProjectionState previousState,
        RunIdentity identity) {
        ProjectionJob job = jobs.remove(Long.valueOf(projectionId));
        if (job != null) {
            job.closeLedger();
        }
        Projection projection = projections.get(Long.valueOf(projectionId));
        if (projection == null || projection.getState() != ProjectionState.MOVING) {
            return;
        }
        if (status == Status.SUCCESS) {
            projection.moveTo(originX, originY, originZ, transform, layer, targetBounds);
            projection.setState(previousState);
        } else {
            QzArchitect.LOG.warn("Move of projection " + projectionId + " ended with " + status);
            projection.setState(ProjectionState.MARKED);
        }
        projection.setProgress(0L, 0L);
        if (!persist(projection, "settling a move as " + status)) {
            QzArchitect.LOG.error("Projection " + projectionId + " settled a move as " + status
                + " but the world save still holds the in-flight state; a restart resolves it the same"
                + " way (in-flight states are reset to awaiting fill), but the divergence is worth"
                + " investigating");
        }
        RunOutcome outcome = terminalOutcome(Operation.MOVE, status, detail, identity);
        recordOutcome(projectionId, outcome);
        broadcastView();
        notifySettled(player, Operation.MOVE, projectionId, status, detail, outcome);
    }

    /** 两个作用域 AABB 是否相交（含边界相接——相接时搬运同样会自我覆盖）。 */
    private static boolean intersects(PlacementBounds first, PlacementBounds second) {
        return first.minX() <= second.maxX() && second.minX() <= first.maxX()
            && first.minY() <= second.maxY() && second.minY() <= first.maxY()
            && first.minZ() <= second.maxZ() && second.minZ() <= first.maxZ();
    }

    /**
     * 一次移除执行的终态。
     *
     * <p><b>成功 = 清扫完成、材料已掉落 ⇒ 投影消失</b>。删档在移出表之前：反过来的话，删档失败会留下
     * "表里没有、磁盘上还有"的复活体——下次启动它又回来了，而块已经被清掉、材料已经掉过。</p>
     *
     * <p><b>失败 = 世界已回滚 ⇒ 投影退回"待填充"</b>：块还在原处，玩家可以重试或改走别的操作。</p>
     */
    private void onRemovalSettled(
        EntityPlayerMP player,
        long projectionId,
        Status status,
        long changedBlocks,
        ResultDetail detail,
        RunIdentity identity) {
        ProjectionJob job = jobs.remove(Long.valueOf(projectionId));
        if (job != null) {
            job.closeLedger();
        }
        Projection projection = projections.get(Long.valueOf(projectionId));
        if (projection == null || projection.getState() != ProjectionState.REMOVING) {
            return;
        }
        if (status == Status.SUCCESS && ProjectionStore.delete(worldDirectory, projectionId)) {
            projections.remove(Long.valueOf(projectionId));
            // 投影已经不存在了：它的运行记录随之失效（视图不会再列出它，查询也没有对象可归属）
            runRecords.remove(Long.valueOf(projectionId));
            broadcastView();
            notifySettled(player, Operation.REMOVE, projectionId, status, detail,
                terminalOutcome(Operation.REMOVE, status, detail, identity));
            return;
        }
        Status reported = status == Status.SUCCESS ? Status.SERVER_STORAGE_UNAVAILABLE : status;
        if (status != Status.SUCCESS) {
            QzArchitect.LOG.warn("Removal of projection " + projectionId + " ended with " + status);
        }
        projection.setState(ProjectionState.MARKED);
        projection.setProgress(0L, 0L);
        if (!persist(projection, "a removal that did not complete")) {
            // 磁盘上仍停在 REMOVING（+ 未扣的容器）：重启装载会把它退回待填充，因此后果有限，
            // 但分叉要留痕——与建造终态同一条口径。
            QzArchitect.LOG.error("Removal of projection " + projectionId
                + " did not complete and the fallback state could not be written; the world save"
                + " still holds the in-flight state");
        }
        // 终态码要用**如实的那一个**：删档失败时它已经从 SUCCESS 改写为 SERVER_STORAGE_UNAVAILABLE，
        // 身份不是把它退回原值的理由
        RunOutcome outcome = terminalOutcome(Operation.REMOVE, reported, detail, identity);
        recordOutcome(projectionId, outcome);
        broadcastView();
        notifySettled(player, Operation.REMOVE, projectionId, reported, detail, outcome);
    }

    /**
     * 中止一份在途作业（被另一个投影级操作接管时）。
     *
     * <p><b>为什么不回滚</b>：这是既定裁定——取消投影不动世界、已建造的块留在原地。</p>
     *
     * <p><b>为什么必须留痕</b>：中止不回滚也不发终态回执，若连日志都没有，"移动被中途打断"留下的
     * 半搬世界、"移除被中途打断"留下的已清扫区块就没有任何记录（独立审查把这列为重要项）。
     * 这里至少把作业种类、作用域与请求 id 记进日志，让运维能定位停在中间态的那一次操作。</p>
     *
     * <p><b>为什么接管后要归一状态</b>：作业被拔掉之后，投影再停在 {@code BUILDING} / {@code REMOVING} /
     * {@code MOVING} 就是状态与事实分叉——那三个状态的含义是"有执行器正在动它"。归一为"待填充"是
     * 事实档：世界已按作业自己的中止语义处理（建造保留已写、移除 / 移动整份还原），玩家可以重新填充。</p>
     */
    private void abortInFlight(Projection projection) {
        ProjectionJob running = jobs.remove(Long.valueOf(projection.getId()));
        if (running == null) {
            return;
        }
        QzArchitect.LOG.warn("Projection " + projection.getId() + " had an in-flight job ("
            + running.getClass().getSimpleName() + ", scope " + running.scopeDescription()
            + ", request " + running.requestId() + ") aborted by a new operation");
        RollbackNotice notice = running.abortForTakeover();
        running.closeLedger();
        if (notice != null && !RollbackNoticeStore.append(worldDirectory, notice)) {
            // 留痕写不进去 = 玩家收不到告知（属静默数据变更），与停机留痕同一条口径
            QzArchitect.LOG.error("Could not persist the takeover-abort notice under " + worldDirectory
                + "; the affected player will not be told");
        }
        // 作业已被拔掉，状态必须跟着事实走：BUILDING / REMOVING / MOVING 的含义是"有执行器正在动它"，
        // 没有执行器推进时它既不会前进、fill 的状态闸门又把它挡在外面（第 58 路 I1 探针实测：
        // 一次被拒绝的 MOVE 也会走到这里）。世界已由作业自己的中止语义处理（建造保留已写、
        // 移除 / 移动整份还原），因此事实档就是"待填充"。
        if (isInFlight(projection.getState())) {
            projection.setState(ProjectionState.MARKED);
            projection.setProgress(0L, 0L);
            if (!persist(projection, "a takeover that aborted an in-flight job")) {
                QzArchitect.LOG.error("Projection " + projection.getId() + " was normalized to awaiting fill"
                    + " in memory after a takeover, but the world save could not be updated; a restart"
                    + " resolves it the same way (in-flight states are reset to awaiting fill)");
            }
            broadcastView();
        }
    }

    /**
     * 一次建造执行的终态：更新投影状态、落盘、刷新视图。
     *
     * <p>失败与中止都把状态退回 {@link ProjectionState#MARKED}——投影本身没被销毁（不变量 P1），
     * 玩家可以再填充一次重试（已经匹配的格零写零费），而不是被迫重新标记。参数此时已经冻结
     * （{@code lastBatchId} 已落定）：想改位置或姿态只能取消后重新投影。</p>
     *
     * <p><b>例外：{@code NOTHING_PLACEABLE}</b>——它表示「这一轮没有任何要放的东西」（零变更），
     * 不是失败。此时必须保持进入前的档位：一份已经建成的投影再次填充本来就会走到这里，
     * 若照旧退回 {@code MARKED}，就等于因为「无事可做」把 {@code COMPLETE} 降了级。</p>
     */
    private void onBuildSettled(
        EntityPlayerMP player,
        long projectionId,
        Status status,
        long changedBlocks,
        ResultDetail detail,
        ProjectionState previousState,
        RunIdentity identity) {
        ProjectionJob job = jobs.remove(Long.valueOf(projectionId));
        RunSnapshot finalSnapshot = null;
        if (job != null) {
            // 终态回执要带这次运行的计数与身份，所以在丢弃执行器之前取一次快照
            try {
                finalSnapshot = job.snapshot(observations.tick());
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.warn(
                    "Could not read the final run snapshot of projection " + projectionId, failure);
            }
            job.closeLedger();
        }
        Projection projection = projections.get(Long.valueOf(projectionId));
        if (projection == null || projection.getState() != ProjectionState.BUILDING) {
            return;
        }
        if (status != Status.SUCCESS) {
            // 失败终态必须留痕，不再要求「有位置」才打：终态码本身（含 ROLLBACK_FAILED）与首失败定位
            // 都是「这次建造为什么结束」的凭据，二者缺一就会退化成 2026-09-20 那种「只看到回滚未完整」。
            QzArchitect.LOG.warn("Blueprint build for projection " + projectionId + " ended with " + status
                + describeDetail(detail));
        }
        ProjectionState next = status == Status.SUCCESS
            ? ProjectionState.COMPLETE
            : status == Status.NOTHING_PLACEABLE ? previousState : ProjectionState.MARKED;
        projection.setState(next);
        if (!persist(projection, "settling a build as " + status)) {
            // 这一步没有可用补偿：世界已经写完、材料已经按收口扣完，回滚链也不能用
            //（它会把建好的部分还原，而这次建造本身已经有结论）。磁盘上因此仍是 BUILDING 与
            // 扣减前的容器，重启时 loadProjections 会把它退回"待填充"——玩家再填充一次，
            // 收口就会**再扣一次**材料。如实记 ERROR，让这次分叉可被定位。
            QzArchitect.LOG.error("Blueprint projection " + projectionId + " settled as " + status
                + " but the world save still holds the pre-build state; after a restart it returns to"
                + " 'awaiting fill' with the container intact, and filling it again charges the"
                + " materials a second time");
        }
        // 终态帧的 status / detail 与 outcome 同源（Receipt 构造器强制引用相等），不会出现
        // "回执说放置失败、终态说回滚失败"这种同帧自相矛盾。身份用受理时冻结的那一个：
        // 末次快照可能读不出来，身份不该跟着它一起丢
        RunOutcome outcome = new RunOutcome(
            identity,
            // 已知语义毛刺：NOTHING_PLACEABLE（"这一轮没有要放的东西"，不是失败）在这里与真正的失败
            // 一起落成 FAILED——它照抄的是既有 settlementOf 的口径（该状态在统一生命周期里同样走
            // Settlement.FAILURE）。2B 收口新结果语义时一并处理，本批不擅自改执行结论。
            status == Status.SUCCESS ? RunPhase.DONE : RunPhase.FAILED,
            status,
            detail,
            finalSnapshot != null ? finalSnapshot.getCounters() : RunCounters.unknown());
        recordOutcome(projectionId, outcome);
        broadcastView();
        notifySettled(player, Operation.FILL, projectionId, status, detail, outcome);
    }

    /**
     * 把一次建造的终态回执发给发起填充的玩家。
     *
     * <p><b>为什么视图广播不够</b>：视图是观测域，它只表达"这份投影回到了待填充"；而终态回执带<b>原因</b>
     * （材料不足 / 冲突 / 回滚失败）。受理回执在 {@code fill} 里已经发过一帧——那是"已受理"，
     * 不是"建好了"，没有这第二帧玩家就只能看到一个退回待填充的投影和一条服务端日志。</p>
     *
     * <p>发送失败不回退业务结论（受理已经成立、世界已经改完），但必须留 ERROR：
     * 否则玩家只能等客户端本地超时，服务端零痕迹（与 {@code receiptQuietly} 同一条口径）。</p>
     */
    /**
     * 一次运行的终态载荷：身份 = 世代 + 投影 + 操作 + 批次。
     *
     * <p><b>三种操作各自占用一个受理序号</b>：移除与移动没有批次号，若拿投影当前的填充批次
     * 当身份，同一份投影"先 BUILD 后 REMOVE"会被认成同一次运行，同一操作的第二次也会与第一次
     * 撞成同一个身份（见 {@link RunIdentity} 的比较规则）。</p>
     *
     * <p><b>2A 的终态相位只有成功与失败两种</b>：{@code COMPLETE_WITH_SKIPS} / {@code PARTIAL_ERROR} /
     * {@code INTERRUPTED} 要等执行语义切换之后才有产生点——本批绝不能用它们去描述一个仍会回滚的失败
     * （那会把"失败并还原了世界"说成"失败但保留了现场"）。</p>
     */
    private RunOutcome terminalOutcome(
        Operation operation, Status status, ResultDetail detail, RunIdentity identity) {
        return new RunOutcome(
            identity,
            status == Status.SUCCESS ? RunPhase.DONE : RunPhase.FAILED,
            status,
            detail,
            // 移除 / 移动没有材料件数账：报未知而不是编一个 0
            RunCounters.unknown());
    }

    private void notifySettled(EntityPlayerMP player, Operation operation, long projectionId,
        Status status, ResultDetail detail, RunOutcome outcome) {
        try {
            effectiveTerminalReceipt().send(player, outcome == null
                ? Receipt.settled(operation, status, projectionId, detail)
                // 终态同样是生命周期事件：带同源序号，客户端才能判断"这份清单是否比这次结束更新"
                : Receipt.settled(operation, projectionId, outcome, observations.tick()));
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Could not deliver the terminal receipt of " + operation
                + " for projection " + projectionId + " (" + status + ")", failure);
        }
    }

    /** 广播当前投影视图（观测域；通道未就绪时静默丢弃，见 {@link BlueprintPlacementNetwork#broadcastView}）。 */
    private void broadcastView() {
        BlueprintPlacementNetwork.broadcastView(buildView());
    }

    /** @return 服务端权威的投影视图（投影是唯一真源，客户端不自行推断） */
    View buildView() {
        // 整份清单共享一个观测序号：客户端据此判断"这份清单是否比已知事实更新"，
        // 否则一份迟到的旧清单会被理解成"这些投影已经不在了"
        long revision = observations.tick();
        List<ProjectionReadout> readouts = new ArrayList<ProjectionReadout>(projections.size());
        for (Projection projection : projections.values()) {
            readouts.add(readoutOf(projection, revision));
        }
        return new View(readouts, revision);
    }

    /**
     * @param projection 投影
     * @return 该投影的世界范围；服务端算不出这份范围时为 null（旧档补算失败），客户端因此不画框，
     *         但读数照旧下发——投影是玩家资产，看不见框不等于可以把它从列表里抹掉
     */
    private static ProjectionBox boxOf(Projection projection) {
        PlacementBounds bounds = projection.getBounds();
        return bounds == null ? null
            : new ProjectionBox(
                bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ());
    }

    /**
     * 一份投影的读数：状态、进度与<b>材料读数</b>（需求 / 容器存量逐身份配对）。
     *
     * <p><b>材料行按身份取并集</b>：清单里有而容器空的条目表示"还缺"；容器里有而清单没有再列出的条目
     * （需求变更后留下的存量）也必须让玩家看到——只列清单会让这部分材料在界面上凭空消失，
     * 而它恰恰是玩家取消投影时能拿回来的东西。</p>
     *
     * <p>超过 {@link BlueprintPlacementProtocol#VIEW_MAX_MATERIAL_ENTRIES} 时截断并置 truncated：
     * 条目数与物品种类同阶（不是格数），但跨端帧必须有一个上界。</p>
     */

    /**
     * @return 该投影当前在途运行的快照；不在途、或执行器此刻读不出快照时为 null
     *
     * <p><b>读不出快照不等于"没有运行"</b>：调用方必须用运行记录里的身份补上归属。
     * 把身份绑在快照的成功与否上，就会让一次读数失败被客户端理解成"这次运行不存在"，
     * 于是后续读数全被拒——一次观测故障被放大成整轮读数丢失。</p>
     */
    private RunSnapshot snapshotOf(long projectionId, long revision) {
        ProjectionJob job = jobs.get(Long.valueOf(projectionId));
        if (job == null) {
            return null;
        }
        try {
            return job.snapshot(revision);
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.warn("Could not read the run snapshot of projection " + projectionId, failure);
            return null;
        }
    }

    private ProjectionReadout readoutOf(Projection projection, long revision) {
        MaterialManifest manifest = projection.getManifest();
        MaterialBuffer buffer = projection.getBuffer();
        List<ProjectionReadout.MaterialLine> lines =
            new ArrayList<ProjectionReadout.MaterialLine>(manifest.size() + buffer.size());
        boolean truncated = false;
        if (!manifest.isEmpty() || !buffer.isEmpty()) {
            Set<MaterialKey> keys = new LinkedHashSet<MaterialKey>();
            for (MaterialManifest.Entry entry : manifest.entries()) {
                keys.add(entry.getKey());
            }
            for (MaterialBuffer.Entry entry : buffer.entries()) {
                keys.add(entry.getKey());
            }
            for (MaterialKey key : keys) {
                if (lines.size() >= BlueprintPlacementProtocol.VIEW_MAX_MATERIAL_ENTRIES) {
                    truncated = true;
                    break;
                }
                lines.add(new ProjectionReadout.MaterialLine(
                    key.getName(),
                    key.getDamage(),
                    key.getNbtFingerprint() != null,
                    manifest.needOf(key),
                    buffer.amountOf(key)));
            }
        }
        // 在途读执行器的快照；读不出来时仍然交出已冻结的身份（读数可以缺失，身份不可以）。
        // 终态之后作业早已从在途表摘掉，身份与终态由运行记录给出——查询因此不会在收口那一刻失明。
        RunSnapshot run = snapshotOf(projection.getId(), revision);
        RunRecord record = runRecords.get(Long.valueOf(projection.getId()));
        RunIdentity identity = run != null ? run.getIdentity()
            : record == null ? null : record.identity;
        RunOutcome outcome = run == null && record != null ? record.outcome : null;
        return new ProjectionReadout(
            projection.getId(),
            projection.getOwnerName(),
            projection.getState(),
            projection.getDimension(),
            projection.getOriginX(),
            projection.getOriginY(),
            projection.getOriginZ(),
            boxOf(projection),
            projection.getTransform(),
            projection.getLayer(),
            projection.getDone(),
            projection.getTotal(),
            truncated,
            lines,
            run,
            outcome,
            identity);
    }

    /**
     * 送一帧回执，<b>端口的异常不得改变业务结论</b>。
     *
     * <p>回执只是通知：受理已经成立（投影已建好 / 已取消 / 已开始建造）。让端口的异常穿出受理点，
     * 会把"成功"变成"看起来失败"，而玩家随后还会收到一帧真实回执——第 47/48 路审查实测过这条链的
     * 代价：假拒绝 + 服务端零日志 + 真实终态重复下发。这里吞掉异常但必须留 ERROR，
     * 否则玩家只能等客户端超时而服务端毫无痕迹。</p>
     */
    /**
     * 操作回执的帧种类：填充、移除、移动是异步作业，成功接下时只发送受理帧。
     *
     * <p>取消与再编辑即时完成；请求拒绝也在本次请求内收口。不能把异步作业的成功受理
     * 标成已完成，否则世界还在处理时客户端就会提示结束。</p>
     */
    private static Receipt operationReceipt(Operation operation, Status status, long projectionId) {
        // 只有"已接下并开始执行"才是受理帧；拒绝同样是终态（这次操作到此结束，不会再发第二帧）
        return status == Status.SUCCESS
            && (operation == Operation.FILL || operation == Operation.REMOVE || operation == Operation.MOVE)
            ? Receipt.operated(operation, status, projectionId)
            : Receipt.settled(operation, status, projectionId, ResultDetail.none());
    }

    private static void receiptQuietly(ReceiptSink sink, Receipt receipt) {
        try {
            sink.receipt(receipt);
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Could not deliver the projection receipt "
                + receipt.getOperation() + "/" + receipt.getStatus()
                + " for projection " + receipt.getProjectionId(), failure);
        }
    }

    private static String ownerIdOf(EntityPlayerMP player) {
        return player.getUniqueID() == null
            ? player.getCommandSenderName()
            : player.getUniqueID().toString();
    }

    /**
     * 解析层规格为服务端作用域。
     *
     * <p>wire 上不带尺寸：尺寸一律以服务端自己的变换结果为准；越界由 {@link PlacementScope#of}
     * 抛 IllegalArgumentException，经 create / fill 的兜底分支映射为 OUT_OF_BOUNDS（请求级、零写入）。</p>
     *
     * @param layer      层规格；null 表示满域
     * @param dimensions 服务端解析出的变换后尺寸
     * @return 作用域
     */
    private static PlacementScope resolveScope(LayerSpan layer, TransformedDimensions dimensions) {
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

    /**
     * 推进全部在途建造。
     *
     * <p><b>多投影下的预算分配</b>：单投影的预算（{@link #STAGE_BUDGET_NANOS}）是"这一 tick 最多花多久"，
     * 若 N 份投影各拿满额，一 tick 的最坏总耗时就是 N 倍——投影越多越卡服，与"无上限受理"直接矛盾。
     * 因此把总预算按在途数量均分，并设 1 ms 下限（低于 1 ms 时"先做一批再看时间"的循环仍有进展，
     * 只是每 tick 推进得更少）。<b>已知取舍</b>：这是均分而不是按剩余量加权，巨构与小投影并存时
     * 小投影会分到多余的预算；等实机暴露了再定（蓝图 R3 记录的风险）。</p>
     */
    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.START || jobs.isEmpty()) {
            return;
        }
        long share = Math.max(MIN_STAGE_BUDGET_NANOS, STAGE_BUDGET_NANOS / jobs.size());
        for (ProjectionJob job : new ArrayList<ProjectionJob>(jobs.values())) {
            job.setStageBudgetNanos(share);
            job.step();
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
    static RollbackNotice incompleteStopNotice(ProjectionJob job, Throwable failure) {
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
     * 停机：同步回滚在途作业，并把「发生过回滚」留痕到世界目录。
     *
     * <p>回滚本身只写日志，而发起作业的玩家此刻多半已经离线；留痕在玩家下次登录时按名字匹配告知
     * （见 {@link #onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent)}），否则玩家只会看到地形被改
     * 回去过而不知道原因。</p>
     */
    public void onServerStopping() {
        for (ProjectionJob job : new ArrayList<ProjectionJob>(jobs.values())) {
            rollbackOnServerStop(job);
        }
        jobs.clear();
        // 停机同样是世界会话的终点。**同步恢复必须先照旧跑完**，再清运行记录——
        // 为了清理而提前跳过恢复契约，会把"回滚过"这件事从世界上抹掉。
        runRecords.clear();
    }

    /**
     * 停机时回滚一份在途建造，并把"发生过回滚"留痕到世界目录。
     *
     * <p>回滚本身只写日志，而发起建造的玩家此刻多半已经离线；留痕在玩家下次登录时按名字匹配告知
     * （见 {@link #onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent)}），否则玩家只会看到地形被改回去过
     * 而不知道原因。</p>
     *
     * <p><b>投影不随停机消亡</b>（不变量 P1）：世界已被同步回滚，因此状态退回"待填充"——玩家下次登录
     * 看到的是同一份投影，可以重新填充，而不是一份"建造中"却永远不会再动的僵尸投影。</p>
     */
    private void rollbackOnServerStop(ProjectionJob job) {
        File directory = job.worldDirectory();
        RollbackNotice notice = null;
        try {
            notice = job.rollbackImmediatelyForServerStop();
        } catch (RuntimeException | LinkageError failure) {
            notice = incompleteStopNotice(job, failure);
        } finally {
            job.closeLedger();
        }
        Projection projection = projections.get(Long.valueOf(job.requestId()));
        // 三种在途态用同一判据：停机回滚把作业拔掉之后状态必须跟着事实走。原先只认 BUILDING，
        // 于是 REMOVING / MOVING 会把"移除中 / 移动中"原样留在内存与磁盘上，直到下次装载才归一
        // ——独立审查第 58 路 O1 实测（P2：afterStop=REMOVING onDisk=REMOVING）。
        if (projection != null && isInFlight(projection.getState())) {
            projection.setState(ProjectionState.MARKED);
            projection.setProgress(0L, 0L);
            persist(projection, "the server-stop rollback");
        }
        if (notice != null && !RollbackNoticeStore.append(directory, notice)) {
            // 留痕写不进去 = 玩家下次登录收不到告知（属静默数据变更），必须留 ERROR（第 50 路审查 O-2）
            QzArchitect.LOG.error("Could not persist the server-stop rollback notice under " + directory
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
        // 登录即同步一次投影视图：投影跨会话持久（不变量 P1），客户端刚上线时本地没有任何投影读数，
        // 而它需要立刻知道"世界上还有哪些我（或别人）标记过的投影"
        BlueprintPlacementNetwork.sendView(player, buildView());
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

    /**
     * 作用域预检：这名玩家此刻能不能对这个维度发起投影操作。
     *
     * <p><b>为什么不再要求"单人游戏的房主"</b>：用户 2026-09-18 裁定的权限口径是"默认开放"，批次 A 的
     * 定点验收也明确要求"两个玩家各一个投影互不干扰"。旧模型的"仅房主可放置"是单机原型期的限制，
     * 在多人服务端上会让除房主以外的所有人连投影都建不了。</p>
     *
     * <p><b>归属者判据不在这里</b>：它是"能不能动<b>这一份</b>投影"，属于投影级判定
     * （见 {@code cancelProjection}），与"能不能在这个维度操作"是两件事。</p>
     */
    static Status scopeFailure(EntityPlayerMP player, int requestedDimension) {
        if (player == null || player.mcServer == null) {
            return Status.WORLD_CHANGED;
        }
        MinecraftServer server = player.mcServer;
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

    /**
     * 服务端世代：进程启动时生成一次。
     *
     * <p><b>为什么需要它</b>：客户端手里的进度读数可能来自上一代服务端进程（重启后序号水位从 0 重新开始）。
     * 没有世代时，重启后的第 3 号帧会被当成"上一代第 5 号之后的新帧"画到玩家眼前。
     * 世代不同即"不是同一次服务端会话的读数"，两端都不得互相比较。</p>
     */
    static final int EPOCH = new java.util.Random().nextInt();

    /**
     * 统一生命周期阶段 → 跨端运行相位。
     *
     * <p>三个作业各自的内部相位（BUILD 的 11 个 {@code Stage}、MOVE/REMOVE 自己的阶段）都投影到这张表上，
     * 客户端因此不必知道每种作业自己的相位名。{@link BlueprintJobStage#TRANSFERRING} 当前没有放置侧产生点，
     * 映射到 {@link RunPhase#PREPARING} 而不是抛错——真接上传送阶段时这里要一并复核。</p>
     */
    static RunPhase runPhaseOf(BlueprintJobStage stage) {
        switch (stage) {
            case CREATED:
                return RunPhase.ACCEPTED;
            case SCANNING:
            case TRANSFERRING:
                return RunPhase.PREPARING;
            case ENCODING:
                return RunPhase.INSTALLING;
            case FINALIZING:
                return RunPhase.FINALIZING;
            case ROLLING_BACK:
                return RunPhase.ROLLING_BACK;
            case PAUSED:
                return RunPhase.PAUSED;
            case DONE:
                return RunPhase.DONE;
            case CANCELLED:
                return RunPhase.CANCELLED;
            case FAILED:
                return RunPhase.FAILED;
            default:
                // 静默兜底会让新阶段悄悄被当成"失败"：显式列出全部取值，新增阶段时必须回来接线
                //（与 BuildJob.Stage.unifiedProgress() 同一条做法）
                throw new IllegalStateException("Unmapped blueprint job stage: " + stage);
        }
    }

    /**
     * 结果码 → 终止语义。相位 {@code DONE} 只负责「结束了」，方式由这张映射定；
     * 取消与停机放弃在统一终态上同为 {@code CANCELLED}，但语义不同（见 {@link Settlement}）。
     */
    static Settlement settlementOf(Status status) {
        return status == Status.SUCCESS ? Settlement.SUCCESS : Settlement.FAILURE;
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

        /**
         * 停机放弃：服务端停止时同步回滚，不回报执、只落留痕。
         *
         * <p><b>回滚不完整时不用本语义</b>：那种情况世界停在中间态，按 {@link #FAILURE} 收口（见
         * {@code BuildJob.abandonForServerStop(boolean)}）——「已还原、只是没回执」与「没还原」不能混为一谈。</p>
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
            case ABANDONED:
                return BlueprintJobStage.CANCELLED;
            default:
                throw new IllegalStateException("Unmapped settlement: " + settlement);
        }
    }

    /**
     * 回执端口：注册表只<b>产出</b>结论（创建成功的新投影 id / 操作结果码），怎么送由网络层决定
     * （与捕获侧 {@code ServerBlueprintCaptureManager.Completion} 同形）。
     *
     * <p>把它抽出来的理由与捕获侧一致：回执此前只活在发往客户端的那一帧里，仓内纯 JVM 用例无法断言
     * 受理语义（无权限 / 投影不存在 / 状态不允许 / 材料不足 / 参数非法各自回什么码）。</p>
     */
    public interface ReceiptSink {

        void receipt(Receipt receipt);
    }

    /**
     * 一次建造执行的终态端口：注册表据此更新投影状态（完成 / 退回待填充）、落盘并刷新视图。
     *
     * <p>建造执行器<b>不直接改投影状态</b>：状态跃迁是投影表的职责，执行器只报告"这次推进以什么方式
     * 结束"。这样同一份执行器可以服务于将来的重试、分段与并发调度，而不必知道投影表的组织方式。</p>
     */
    /**
     * 在途投影作业的公共面：注册表的推进、取消与停机回滚都只经这里。
     *
     * <p><b>为什么要有它</b>：投影作业已有三类——建造（{@link BuildJob}）、移除（{@link RemovalJob}）
     * 与移动（{@link MovingJob}）——而注册表对"在途作业"做的事与作业种类无关：按预算推进、
     * 被别的投影级操作接管时中止、停机时同步回滚并留痕。让 {@code jobs} 表存这个接口，
     * 注册表就不必为每种作业各写一份调度代码。</p>
     */
    interface ProjectionJob {

        /** 推进一步（注册表每 tick 调用）。 */
        void step();

        /**
         * 取一次运行快照：这次运行的身份、相位、处理量与计数。
         *
         * <p><b>它是观测的唯一出口</b>：realtime 进度帧与投影视图都从这里取数，因此两个通道看到的
         * "这次跑到哪了"必然同源。作业自己不知道谁在问、什么时候问——{@code step()} 之外的查询
         * 不该改变作业的任何状态。</p>
         *
         * @return 当前快照
         */
        /**
         * @param revision 本次观测的序号（由注册表给出；可靠视图与 realtime 共用同一水位）
         * @return 当前运行快照
         */
        RunSnapshot snapshot(long revision);

        /** 写入本 tick 的时间预算（注册表按在途作业数均分后调用）。 */
        void setStageBudgetNanos(long budgetNanos);

        /** 中止推进且<b>不回滚</b>已写入的世界（作业内部使用；接管中止走 {@link #abortForTakeover()}）。 */
        void abortWithoutRollback();

        /**
         * 被另一个投影级操作接管时中止：<b>已完成的部分要不要回滚由作业自己决定</b>。
         *
         * <p>建造保留已写的块（用户裁定「取消投影不动世界」）；移除与移动<b>必须回滚</b>——它们中止时
         * 世界停在"清扫 / 搬运了一半"的中间态，那不是任何人想要的终局，而投影随后还会被别的操作改写
         * 锚点（独立审查实测：REMOVING 中受理 MOVE 会留下"锚点已改、状态仍在移除中"的投影）。</p>
         *
         * @return 需要留给玩家的留痕；null 表示这次中止不必告知（例如世界从头到尾没被碰过）
         */
        RollbackNotice abortForTakeover();

        /** 释放回滚账本的临时件。 */
        void closeLedger();

        /** @return 作业的请求 id（停机日志用） */
        long requestId();

        /** @return 作用域的可读描述（停机日志用） */
        String scopeDescription();

        /** 停机时的同步回滚；没有写过世界时返回 null。 */
        RollbackNotice rollbackImmediatelyForServerStop();

        /** @return 停机回滚不完整时的留痕 */
        RollbackNotice incompleteRollbackNotice();

        /** @return 该作业所在世界的存档目录（停机留痕落在其下的 qz_architect/） */
        File worldDirectory();
    }

    interface ProjectionSettled {

        void settled(Status status, long changedBlocks, ResultDetail detail);
    }

    /**
     * 材料托管端口：需求要等 PREFLIGHT 扫完才全知，材料因此只能在那时搬进容器。
     *
     * <p>端口由受理点（{@code fill}）提供而不是执行器自己做，因为它同时要负责<b>写材料清单并落盘</b>：
     * 容器内容一变就必须落盘，否则崩服会留下"已经从背包扣走、却不在存档里"的材料——
     * 玩家背包少了一份，投影这边什么都没有。</p>
     */
    interface MaterialEscrow {

        /**
         * 把「需求 − 容器已有」的差额托管进容器，并把容器状态落盘。
         *
         * @param projection 目标投影（容器与清单都在它身上）
         * @param required   需求（按身份聚合）
         * @return null 表示托管成立；否则是让本次填充失败的状态码，
         *         且材料与容器都已回到调用前状态
         */
        Status escrow(Projection projection, MaterialRequirements required);
    }

    /**
     * 材料托管入口：把差额材料搬进容器并给出撤销凭据。
     *
     * <p>它把"材料从哪来"抽成一个函数面：默认实现是当前 GameType 的物品栏语义；材料来源扩展点
     *（{@link MaterialSources}）接管的则是别的来源（箱子 / 抽屉 / ME 网络，蓝图 §3 第 7 项）。</p>
     */
    interface MaterialProvider {

        PlacementModeAdapter.Escrow provide(
            EntityPlayerMP player, MaterialRequirements required, MaterialBuffer buffer);
    }

    /** 落盘入口：生产实现写世界存档目录；用例可注入恒定失败以覆盖撤销分支。 */
    interface PersistSink {

        boolean persist(Projection projection);
    }

    /**
     * 托管材料并把容器状态落盘——<b>这两步必须一起成败</b>。
     *
     * <p><b>为什么不能只做前一步</b>：材料在这两步之间已经离开玩家背包。落盘失败若不撤销，
     * 崩服或断电后重启按磁盘重建，会得到"材料既不在容器、也不在背包"的结果——玩家凭空损失。
     * 因此这里与 create / 受理点同口径：<b>落盘失败 = 这次动作当作没发生</b>（材料原样退回）。</p>
     *
     * <p>抽成静态方法是为了让这条撤销分支可被仓内用例直接驱动：生产侧的 {@code fill} 在纯 JVM 里
     * 走不到托管（逐格状态解析要方块注册表），而"托管 + 落盘 + 失败撤销"本身与注册表无关。</p>
     *
     * @param projection  目标投影（容器与清单都在它身上）
     * @param required    需求（按身份聚合）
     * @param provider 材料来源（默认物品栏语义，或扩展点接管的来源）
     * @param player   发起填充的玩家
     * @param persist  落盘入口
     * @return null 表示托管成立；否则是让本次填充失败的状态码
     */
    static Status escrowAndPersist(
        Projection projection,
        MaterialRequirements required,
        MaterialProvider provider,
        EntityPlayerMP player,
        PersistSink persist) {
        // 清单先记：它表达"这份投影需要什么"，与这次是否搬得动无关——
        // 缺料时玩家正是靠它在面板上看到还差多少
        MaterialIdentities.recordManifest(projection.getManifest(), required);
        PlacementModeAdapter.Escrow outcome =
            provider.provide(player, required, projection.getBuffer());
        if (!outcome.getVerdict().isSufficient()) {
            QzArchitect.LOG.warn(
                "Blueprint projection {} was not filled: {}",
                Long.valueOf(projection.getId()),
                outcome.getVerdict().getDescription());
            return Status.NOT_ENOUGH_ITEMS;
        }
        if (!persist.persist(projection)) {
            outcome.undo();
            return Status.SERVER_STORAGE_UNAVAILABLE;
        }
        return null;
    }

    // 可见性为包内：同包用例（而非 private）：同包用例要驱动真实的建造阶段机（注入状态解析端口），
    // 才能在没有方块注册表的纯 JVM 里跑完整条流水线。生产代码只有 fill 一个构造点；
    static final class BuildJob implements ProjectionJob {

        /** 建造执行相位：控制事务顺序；同名观测阶段只用于解释读数，不驱动迁移。 */
        enum Stage {
            PREFLIGHT,
            SNAPSHOT,
            APPLY,
            FINALIZE,
            VERIFY,
            NOTIFY,
            ROLLBACK,
            ROLLBACK_FINALIZE,
            ROLLBACK_VERIFY,
            ROLLBACK_NOTIFY,
            DONE;

            /** @return 是否是终态相位（只有 {@link #DONE}） */
            boolean isTerminalPhase() {
                return this == DONE;
            }

            /**
             * <b>推进相位</b>投影到统一生命周期的哪个阶段。
             *
             * <p><b>相位 ≠ 统一阶段</b>：相位是建造执行内部的细粒度推进单位，统一阶段
             * （{@link BlueprintJobStage}）是流水线迁移的唯一控制面。放置的推进相位按语义收拢——预检/快照是「读世界」、写入是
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
        private final Projection projection;
        private final WorldServer world;
        private final PlacementBounds bounds;
        /** 这次运行的受理序号：实时读数与终态回执都靠它归属（见 {@link RunIdentity}）。 */
        private final RunIdentity identity;
        /** 观测序号来源：可靠视图与 realtime 共用同一水位（见 {@link ObservationClock}）。 */
        private final ObservationClock observations;
        /** 区块闸门：整个足迹先备齐再碰世界（理由见 PlacementChunkGate 类注释）。 */
        private final PlacementChunkGate chunks;
        private final ScopedPlacementCursor cursor;
        private final PlacementStateResolver stateAdapter;
        /** 账本的方块身份解析（计账要用稳定注册名，见 {@link BlockIdentityResolver}）。 */
        private final BlockIdentityResolver blockIdentity;
        private final MinecraftTileEntityDataAdapter tileEntityAdapter;
        private final PlacementModeAdapter modeAdapter;
        private final PlacementItemCostResolver itemCostResolver;
        /** 材料托管端口（见 {@link MaterialEscrow}）。 */
        private final MaterialEscrow escrow;
        /** 终态端口；生产侧接注册表（更新投影状态），用例侧接记录器（见 {@link ProjectionSettled}）。 */
        private final ProjectionSettled settled;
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
        /**
         * <b>实际消费</b>：APPLY 真正动手的格才往里累加（开工即消耗），收口扣减用它而不是预检需求。
         *
         * <p>预检需求（{@code requiredItems}）只决定「要托管多少差额」；把它同时当扣减依据会制造两个窗口：
         * 预检时欠建、动手前被别人建好的格会被跳过却照样扣费；预检时已匹配、动手前被拆掉的格会补写却欠费。
         * 两者都来自「决策时点」与「结算时点」用了不同的判据。</p>
         */
        private final MaterialRequirements consumedItems = new MaterialRequirements();

        private Stage stage = Stage.PREFLIGHT;
        /** 迁移的唯一控制面：相位是给客户端看的细粒度读数，见 {@link Stage#unifiedProgress()}。 */
        private final JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        private Status failureStatus;
        /**
         * 首个失败相位：<b>只用于日志与用例诊断</b>。
         *
         * <p>首个失败相位保留在服务端诊断；实时阶段只描述当前工作——
         * 同一条 {@code PLACEMENT_FAILED} 出在读世界、写世界还是收口，运维的动作完全不同。</p>
         */
        private Stage failureStage;
        /**
         * 首个失败的完整根因载荷（原始码 + 阶段 + 可选坐标 + 可选期望/实际）；从未失败过时为 null。
         *
         * <p><b>为什么必须与 {@link #failureStatus} 分开存</b>：后者记的是"最近一次非回滚失败"的码
         * （回滚链上的失败在 {@code failWithDetail} 里直接早退，不写它），并且最终被收口点用来选择终态
         * ——回滚彻底失败时那里选 {@code ROLLBACK_FAILED}。原始码因此需要第二个去处，否则
         * 「最初为什么失败」会在收口那一刻被永久丢掉。</p>
         */
        private ResultDetail firstFailure;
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
        /** 投影被取消：终态已在 {@link #abortWithoutRollback()} 落定，推进不再继续。 */
        private boolean aborted;
        /**
         * 本执行器这一 tick 的时间预算（纳秒）。默认 {@link #STAGE_BUDGET_NANOS}，多投影并存时由注册表
         * 按在途数量均分后写进来（见 {@code onServerTick}）。
         */
        private long stageBudgetNanos = STAGE_BUDGET_NANOS;
        private final CellWorkBudget workBudget = new CellWorkBudget();
        private long actionableSlots;
        /**
         * 蓝图<b>非空</b>且「世界已经达成目标」的格数。用于把「无事可做的成功」与「蓝图本来就没内容」
         * 分开：前者是玩家把建好的投影再填一次，应当成功收口；后者才是 {@code NOTHING_PLACEABLE}。
         */
        private long matchedContentSlots;
        private int unsupportedSkipped;
        private Stage lastProgressStage;
        private boolean lastProgressWaiting;
        private int progressTicks;
        /** 本批未推进一分格：区块供给还没轮到（供 {@code advanceStage} 提前退出用）。 */
        private boolean stalled;

        // 可见性为包内（而非 private）：同包的 BuildJobTest 要构造真实作业并注入状态解析端口，
        // 才能在没有方块注册表的纯 JVM 里驱动整条流水线。生产代码只有 fill 一个构造点；
        // 同包新增调用点必须走评审——绕过 fill 就绕过了投影表 / 状态闸门 / 幂等键 / 区块预检。
        BuildJob(
            EntityPlayerMP player,
            Projection projection,
            WorldServer world,
            ScopedPlacementCursor cursor,
            PlacementBounds bounds,
            RunIdentity identity,
            ObservationClock observations,
            BlockIdentityResolver blockIdentity,
            PlacementStateResolver stateAdapter,
            MinecraftTileEntityDataAdapter tileEntityAdapter,
            PlacementModeAdapter modeAdapter,
            PlacementItemCostResolver itemCostResolver,
            MaterialEscrow escrow,
            ProjectionSettled settled) throws IOException {
            this.player = player;
            this.projection = projection;
            this.world = world;
            this.bounds = bounds;
            this.identity = identity;
            this.observations = observations;
            this.chunks = PlacementChunkGate.open(world, bounds);
            this.blockIdentity = blockIdentity;
            this.cursor = cursor;
            this.stateAdapter = stateAdapter;
            this.tileEntityAdapter = tileEntityAdapter;
            this.modeAdapter = modeAdapter;
            this.itemCostResolver = itemCostResolver;
            this.escrow = escrow;
            this.settled = settled;
            // 回滚依据的溢出件在作业建立时就创建：拿不到世界目录或建不出临时件时**不该开始作业**
            // （回滚依据缺失 = 失败事务无法还原），这一失败挡在受理点，由 fill 的兜底映射成状态码
            this.originals = new RollbackLedger(world.getSaveHandler().getWorldDirectory().toPath(), blockIdentity);
            // 作业一建好就进入读世界阶段（与捕获侧同形：CREATED 不停留）
            lifecycle.advanceTo(BlueprintJobStage.SCANNING);
        }

        /** 写入本 tick 的时间预算（注册表按在途投影数均分后调用）。 */
        public void setStageBudgetNanos(long budgetNanos) {
            this.stageBudgetNanos = Math.max(MIN_STAGE_BUDGET_NANOS, budgetNanos);
        }

        /**
         * 立即中止推进，<b>不回滚</b>已放置的块。
         *
         * <p><b>与"取消作业"的区别</b>：旧模型的取消要求尚未越过写入边界，越过了就拒绝——它的目标是
         * "这次放置当作没发生"。投影级的中止（取消投影 / 再编辑）是另一回事：蓝图 §1.2 明确定案
         * "已建造的块留在原地"，因此这里直接落终态，不经过 fail/rollback 链。
         * 回滚的依据（溢出账本）由调用方随后释放。</p>
         */
        public void abortWithoutRollback() {
            if (stage == Stage.DONE) {
                return;
            }
            stage = Stage.DONE;
            aborted = true;
            try {
                settle(Settlement.ABANDONED);
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("Blueprint build job " + projection.getId()
                    + " could not project its cancellation onto the unified lifecycle", failure);
            }
        }

        @Override
        public RollbackNotice abortForTakeover() {
            // 建造的中止是既定裁定：已建造的块留在原地、材料留在容器里，世界不需要回滚；
            // 玩家那边投影已经退回待填充，也没有新消息要补。
            abortWithoutRollback();
            return null;
        }

        public void closeLedger() {
            try {
                originals.close();
            } catch (IOException failure) {
                QzArchitect.LOG.warn("Could not release the blueprint rollback ledger", failure);
            }
        }

        public void step() {
            workBudget.start(stageBudgetNanos);
            try {
                if (aborted) {
                    // 投影已取消：终态在 abortForProjectionCancel() 里落定，这里不再推进
                    return;
                }
                // 区块供给每 tick 恰好推进一次（限额按 tick 计）。它放在相位守卫**之前**：四个回滚
                // 相位同样要读写世界，同样必须让供给层把列备齐。推进的是**当前活动的那一侧**：
                // 还原链走恢复侧，前向走前向侧（两侧各推一次会把这个旋钮变成两倍，见闸门类注释）。
                chunks.advance(restoring());
                if (stage == Stage.ROLLBACK
                    || stage == Stage.ROLLBACK_FINALIZE
                    || stage == Stage.ROLLBACK_VERIFY) {
                    // 恢复侧给不出列 = 回滚确实做不下去：如实按不完整回滚收口（而不是无限等待，
                    // 也不是把这一列跳过去继续——跳过去就留下了未还原的格子）
                    Status restoreFailure = chunks.failureStatus(true);
                    if (restoreFailure != null) {
                        QzArchitect.LOG.error("Blueprint build job " + projection.getId()
                            + " could not prepare a chunk for its rollback: " + restoreFailure);
                        complete(Status.ROLLBACK_FAILED);
                        return;
                    }
                } else if (stage != Stage.ROLLBACK_NOTIFY && stage != Stage.DONE) {
                    // 区块给不出来只在**前向相位**里算失败：回滚相位必须能跑完，否则失败本身会让
                    // 作业永远进不了回滚、也永远结算不了（独立实测：把这条判据放在守卫之前时，
                    // 失败一旦成立就每 tick 在这里早退，ROLLBACK 一次都不跑、终态帧永远不发）
                    Status chunkFailure = chunks.failureStatus(false);
                    if (chunkFailure != null) {
                        failAt(chunkFailure, null, chunks.failureX(false), bounds.minY(), chunks.failureZ(false));
                        return;
                    }
                    Status scopeFailure = ServerProjectionRegistry.scopeFailure(player, projection.getDimension());
                    if (scopeFailure != null) {
                        fail(scopeFailure, null);
                        return;
                    }
                    if (player.worldObj != world) {
                        fail(Status.WORLD_CHANGED, null);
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
         * 在共享 step 预算内推进当前相位；批次保留计数上界，时间在每格开始前检查。
         *
         * <p>首格的最小进展由 {@link CellWorkBudget} 保证，不随批次重新赠送。缺列时 stalled
         * 立即退出且游标不动；相位变化时也立即退出，完整 APPLY → FINALIZE → VERIFY 不交错。
         * 阶段末尾的材料结算仍是完整操作，不在逐格可抢占边界内。</p>
         */
        private void advanceStage() throws IOException {
            if (stage == Stage.DONE) {
                // 终态没有可推进的东西。若不留这个早退，下面的 do-while 会把整个时间预算
                // 空转到截止（DONE 永远等于 entered）——白烧 5 ms 主线程时间
                return;
            }
            Stage entered = stage;
            do {
                stalled = false;
                advanceStageOnce();
            } while (stage == entered && !stalled && workBudget.hasTimeLeft());
        }

        /** 单批至多推进 {@code *_PER_TICK} 格；到期可在任意格边界提前让出。 */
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
            // 终态只走可靠回执/视图；不能在结算后再广播可丢帧使客户端复活。
            if (stage == Stage.DONE) return;
            if (stage == lastProgressStage && stalled == lastProgressWaiting) {
                progressTicks++;
                if (progressTicks < PROGRESS_TICKS_PER_FRAME) {
                    return;
                }
            }
            progressTicks = 0;
            lastProgressStage = stage;
            lastProgressWaiting = stalled;
            try {
                // 每次真正发布一次读数就取一个观测序号：可靠视图与 realtime 共用这个水位，
                // 客户端因此能判断两条通道里哪一份更新，而不是让它们互相覆盖
                RunSnapshot reading = progressReading(observations.tick());
                projection.setProgress(reading.getDone(), reading.getTotal());
                BlueprintPlacementNetwork.broadcastProgress(reading);
            } catch (RuntimeException | LinkageError | StackOverflowError observationFailure) {
                // **观测失败只降级读数，绝不改变业务结论**：本方法在 step 的业务 try 之内，
                // 让它抛出去会被那里的 catch 当成作业失败（甚至触发回滚）。读数读不出来、
                // 广播发不出去，都只是"这一次没看到进度"。
                QzArchitect.LOG.warn("Could not publish the reading of blueprint projection "
                    + projection.getId() + "; the job keeps running", observationFailure);
            }
        }

        @Override
        public RunSnapshot snapshot(long revision) {
            return progressReading(revision);
        }

        /** @return 这次运行的身份；受理那一刻冻结，此后只被读取 */
        RunIdentity runIdentity() {
            return identity;
        }

        /**
         * @return 运行计数
         *
         * <p><b>{@code charged} 报的是"真的从容器里扣掉了多少"</b>：{@code consumedItems} 记的是 APPLY
         * 动过手的格所<b>拟</b>结算的成本，而实际扣减只发生在成功收口那一刻。把拟结算成本报成"已消费"，
         * 就会在一次失败回滚之后显示一个正数——材料明明还完整留在容器里。成功提交前为 0，提交后等于
         * 真正扣掉的件数。</p>
         *
         * <p>{@code placed / lost} 给不出真实值，必须报未知——拿扫描量或 SNAPSHOT 的待修改数冒充，
         * 玩家会以为"已建成 N 格"。</p>
         */
        RunCounters counters() {
            return new RunCounters(
                committedMaterials, RunCounters.UNKNOWN, RunCounters.UNKNOWN);
        }

        /** 已真正从容器扣减的件数；只由成功收口写入，因此失败回滚之后它仍是 0。 */
        private long committedMaterials;

        /**
         * 是否正处于连续等待中。
         *
         * <p><b>为什么不用"起点为负"表达"尚未开始等待"</b>：System.nanoTime() 的合法返回值本身可正可负
         * （JVM 不规定基准点），拿它的符号当哨兵会让起点被反复重置、等待时长永远显示 0。
         * 表达状态就用状态本身，不要借值域里某个取值兼职。</p>
         */
        private boolean waiting;
        /** 当前连续等待的起点纳秒；只在等待标记为真时有效。 */
        private long waitingSinceNanos;

        /**
         * @return 当前连续等待已持续的毫秒数
         *
         * <p><b>必须用单调时钟</b>：墙上时钟会被校时回拨，回拨之后相减为负，而负时长过不了
         * {@code RunSnapshot} 的非负校验——一次校时就能把正常作业拖成"观测抛异常"。单调时钟只保证不回退，
         * 正好只干"量一段持续时间"这一件事。</p>
         *
         * <p><b>给时长、不给"开始时刻"</b>：专用服务器与客户端的时钟不同源，传时刻过去必然算错。</p>
         */
        long waitedMillis() {
            if (!stalled) {
                waiting = false;
                return 0L;
            }
            long now = System.nanoTime();
            if (!waiting) {
                waiting = true;
                waitingSinceNanos = now;
            }
            long elapsed = now - waitingSinceNanos;
            return elapsed <= 0L ? 0L : elapsed / 1_000_000L;
        }

        /**
         * 只读当前阶段的真实游标；快照的待修改数绝不能标成已放置。
         *
         * @param revision 本次观测的序号（可靠视图与 realtime 共用同一水位，客户端只接受更大的）
         */
        RunSnapshot progressReading(long revision) {
            if (stage == Stage.DONE) {
                // 终态：子相位留空、处理量按作用域封顶。这次运行"以什么方式结束"由 RunOutcome 表达，
                // 快照只回答"最后停在哪"——不能拿 DONE 去查 ProgressStage（它没有对应的子相位）
                return new RunSnapshot(runIdentity(), runPhaseOf(lifecycle.stage()), null, -1,
                    cursor.getVolume(), cursor.getVolume(), RunWait.NONE, 0L, counters(),
                    firstFailure == null ? ResultDetail.none() : firstFailure, revision);
            }
            BlueprintPlacementProtocol.ProgressStage phase =
                BlueprintPlacementProtocol.ProgressStage.valueOf(stage.name());
            long total;
            long done;
            switch (stage) {
                case ROLLBACK:
                case ROLLBACK_FINALIZE:
                    total = originals.size();
                    done = total - 1L - originalIndex;
                    break;
                case NOTIFY:
                case ROLLBACK_VERIFY:
                case ROLLBACK_NOTIFY:
                    total = originals.size();
                    done = originalIndex;
                    break;
                default:
                    total = cursor.getVolume();
                    done = positionIndex;
                    break;
            }
            return new RunSnapshot(
                runIdentity(),
                runPhaseOf(lifecycle.stage()),
                phase,
                // 本批还没有空间段：段序号用"尚无当前段"，不伪造一个 0
                -1,
                done,
                total,
                stalled ? RunWait.CHUNKS : RunWait.NONE,
                waitedMillis(),
                counters(),
                firstFailure == null ? ResultDetail.none() : firstFailure,
                revision);
        }

        /**
         * 把作业期异常归类成状态码。
         *
         * <p><b>必须与 {@code create} / {@code fill} 的 catch 链同源</b>：同一个异常在"受理期解码"与"作业期解码"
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

        /** @return 当前相位是否在还原链上（四个 {@code ROLLBACK_*} 相位）。 */
        private boolean restoring() {
            return stage == Stage.ROLLBACK
                || stage == Stage.ROLLBACK_FINALIZE
                || stage == Stage.ROLLBACK_VERIFY
                || stage == Stage.ROLLBACK_NOTIFY;
        }

        /**
         * 区块可用性判据：还原相位走<b>恢复侧</b>需求，前向相位走前向侧。
         *
         * <p>两侧必须分开：供给层对已结算失败的列是终态，复用它会让"一次前向失败"永久堵死回滚
         *（见 {@link PlacementChunkGate} 类注释「两套需求侧」）。</p>
         *
         * <p>前向缺列时顺带做一次<b>有界预取</b>（见 {@link PlacementChunkGate#prefetch}）：按足迹的列序
         * 登记接下来的 {@code chunksPerTick} 列，只登记需求、不读世界、不推进游标——这正是"调大配置真的
         * 提高吞吐"的落点。</p>
         */
        private boolean chunkReady(int x, int z) {
            if (restoring()) {
                return chunks.readyForRestore(x, z);
            }
            if (chunks.ready(x, z)) {
                return true;
            }
            chunks.prefetch(bounds, x, z, ServerPlacementConfig.getChunksPerTick());
            return false;
        }

        private void preflight(int budget) {
            long limit = Math.min(cursor.getVolume(), positionIndex + budget);
            while (positionIndex < limit && workBudget.tryStartCell()) {
                PlacementSlot slot = slot(positionIndex);
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                if (!slot.isSupported()) {
                    if (projection.getMode() == PlacementMode.STRICT) {
                        failAt(Status.UNSUPPORTED_TRANSFORM, null, x, y, z);
                        return;
                    }
                    unsupportedSkipped++;
                    positionIndex++;
                    continue;
                }
                if (!chunkReady(x, z)) {
                    // 这一列还没轮到（或刚发现已被原版卸掉并退回重新登记）：本 tick 让出，游标不动。
                    // 失败由 failureStatus() 在 step() 顶部收口——让出与失败是两件事
                    stalled = true;
                    return;
                }
                validateTileEntityData(slot);
                // **先判「这一格是不是已经达成目标」，再谈冲突与计费**（用户 2026-09-20 裁定）：
                // 旧顺序对所有 non-force 非空气先报 CONFLICT，于是「已经建好一部分」的投影再次填充时
                // 会在第一个已建成的格上被自己的成果挡住——补建永远走不到。
                // 达成目标的格零写、零费、也不查编辑权限（它不需要再动世界）。
                if (matchesDesired(slot, x, y, z, true)) {
                    // 「世界已经达成蓝图」与「蓝图本来就没内容」必须分开：前者是一次无事可做的**成功**
                    // （玩家把一份建好的投影再填一次），后者才是 NOTHING_PLACEABLE。只统计蓝图非空的格。
                    if (!slot.getState().isEmpty()) {
                        matchedContentSlots++;
                    }
                } else {
                    if (!projection.isForce() && !world.isAirBlock(x, y, z)) {
                        failAt(Status.CONFLICT, null, x, y, z);
                        return;
                    }
                    if (projection.isForce() || !slot.getState().isEmpty()) {
                        if (!modeAdapter.canEditAt(player, world, x, y, z)) {
                            failAt(Status.ADVENTURE_DENIED, null, x, y, z);
                            return;
                        }
                        // 只统计「真的需要写」的格：整份投影都已达成目标时它为 0 -> NOTHING_PLACEABLE，
                        // 而不是把一份已经建好的投影再从头收一次材料。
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
                }
                positionIndex++;
            }
            if (positionIndex == cursor.getVolume()) {
                if (actionableSlots == 0L) {
                    if (matchedContentSlots > 0L) {
                        // 边界全匹配：这一轮没有任何要动的东西，但世界已经达成蓝图。这是一次
                        // 「无事可做」的成功——不托管、不扣料、状态进 COMPLETE。玩家把建好的投影
                        // 再填一次，不该收到「没有可放置方块」；那会同时把失败语义和状态档位一起搞错。
                        complete(Status.SUCCESS);
                        return;
                    }
                    fail(Status.NOTHING_PLACEABLE, null);
                    return;
                }
                // 需求到这里才全知：材料在这一刻被托管进投影容器（不变量 P5 的唯一入口）。
                // 失败（材料不足 / 容器落盘不了）时整份拒绝，且此时**还没有写世界**（writesStarted 仍为 false），
                // 因此不需要回滚链——投影退回待填充，材料仍在物品栏（落盘失败时由托管方原样退回）。
                Status escrowFailure = escrow.escrow(projection, requiredItems);
                if (escrowFailure != null) {
                    fail(escrowFailure, null);
                    return;
                }
                positionIndex = 0L;
                enterPhase(Stage.SNAPSHOT);
            }
        }

        private void snapshot(int budget) throws IOException {
            long limit = Math.min(cursor.getVolume(), positionIndex + budget);
            while (positionIndex < limit && workBudget.tryStartCell()) {
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                if (!chunkReady(x, z)) {
                    // 这一列还没轮到（或刚发现已被原版卸掉并退回重新登记）：本 tick 让出，游标不动。
                    // 失败由 failureStatus() 在 step() 顶部收口——让出与失败是两件事
                    stalled = true;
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
            while (positionIndex < limit && workBudget.tryStartCell()) {
                PlacementSlot slot = slot(positionIndex);
                if (!slot.isSupported()) {
                    positionIndex++;
                    continue;
                }
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                if (!chunkReady(x, z)) {
                    // 这一列还没轮到（或刚发现已被原版卸掉并退回重新登记）：本 tick 让出，游标不动。
                    // 失败由 failureStatus() 在 step() 顶部收口——让出与失败是两件事
                    stalled = true;
                    return;
                }
                // 先判「是不是已经达成目标」：达成即零写跳过——这是补建的落点（预检与写入两处的判据同一份）。
                if (matchesDesired(slot, x, y, z, true)) {
                    positionIndex++;
                    continue;
                }
                if (!projection.isForce() && !world.isAirBlock(x, y, z)) {
                    failAt(Status.CONFLICT, null, x, y, z);
                    return;
                }

                club.heiqi.qz_architect.blueprint.model.BlueprintState targetState = slot.getState();
                if (!projection.isForce() && targetState.isEmpty()) {
                    positionIndex++;
                    continue;
                }
                // 跨 tick 复核编辑权限：PREFLIGHT 放行与真正动手之间世界可能已经变化（巨构下这两步
                // 相隔可能几分钟到几十分钟）。只在「确实要写」之前问一次，创造模式恒为 true、无额外代价。
                if (!modeAdapter.canEditAt(player, world, x, y, z)) {
                    failAt(Status.ADVENTURE_DENIED, null, x, y, z);
                    return;
                }
                ResolvedState desired = desired(slot);
                TileEntityData desiredTileEntity = slot.getTileEntityData();
                Block currentBlock = world.getBlock(x, y, z);
                int currentMetadata = world.getBlockMetadata(x, y, z);
                if (currentBlock != desired.getBlock()
                    || currentMetadata != desired.getMetadata()
                    || !matchesTileEntity(x, y, z, desiredTileEntity)) {
                    // **材料按「这一格真的动手」结算**：开工即消耗，且必须在 setBlock 之前记——
                    // 写入本身可能先改世界或产出掉落再失败，把材料记在写入之后会让那半次动作白拿。
                    // 预检需求只用于托管差额，扣减一律以这里累加的实际消费为准。
                    try {
                        RequiredItemStack charged =
                            itemCostResolver.resolve(desired, slot.getTileEntityData());
                        if (charged != null) {
                            consumedItems.add(charged);
                        }
                    } catch (IOException failure) {
                        throw new IllegalStateException("Could not resolve placement item cost", failure);
                    }
                    if (currentBlock != desired.getBlock() || currentMetadata != desired.getMetadata()) {
                        world.setBlock(x, y, z, desired.getBlock(), desired.getMetadata(), 0);
                    }
                    if (world.getBlock(x, y, z) != desired.getBlock()) {
                        failAt(Status.PLACEMENT_FAILED, null, x, y, z);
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
            while (positionIndex < limit && workBudget.tryStartCell()) {
                PlacementSlot slot = slot(positionIndex);
                if (!slot.isSupported()) {
                    positionIndex++;
                    continue;
                }
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                club.heiqi.qz_architect.blueprint.model.BlueprintState targetState = slot.getState();
                if (!projection.isForce() && targetState.isEmpty()) {
                    positionIndex++;
                    continue;
                }
                if (!chunkReady(x, z)) {
                    // 终局化同样读写世界（getBlock / setBlockMetadataWithNotify / applyTileEntity）：区块
                    // 没轮到就让出本 tick。第 92 路审查实测，这一相位此前是唯一没有闸门的读写相位
                    stalled = true;
                    return;
                }
                // **已完整达成目标的格零写**：FINALIZE 原来对所有 supported 非空格无条件 restore metadata +
                // applyTileEntity，于是「本来就匹配的 TE」会被 readFromNBT / validate / markDirty 重写一遍——
                // 既违背判定顺序修正的零写承诺，也让未通过 preflight 权限门控的格在跨 tick 变化后被顺手覆盖。
                // 判据与 PREFLIGHT / APPLY 用同一份 matchesDesired：APPLY 刚写过的格此时 TE 尚未恢复，
                // 精确比对必然不匹配，因此不会被这里跳过。
                if (matchesDesired(slot, x, y, z, true)) {
                    positionIndex++;
                    continue;
                }
                // 跨 tick 复核编辑权限：与 APPLY 同一条理由，只是这一步写的是 metadata 与 TE。
                if (!modeAdapter.canEditAt(player, world, x, y, z)) {
                    failAt(Status.ADVENTURE_DENIED, null, x, y, z);
                    return;
                }
                ResolvedState desired = desired(slot);
                if (world.getBlock(x, y, z) != desired.getBlock()) {
                    failAt(Status.PLACEMENT_FAILED, null, x, y, z);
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
                        failAt(Status.PLACEMENT_FAILED, null, x, y, z);
                        return;
                    }
                } else if (world.getBlock(x, y, z) != desired.getBlock()
                    || world.getBlockMetadata(x, y, z) != desired.getMetadata()) {
                    failAt(Status.PLACEMENT_FAILED, null, x, y, z);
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
            while (positionIndex < limit && workBudget.tryStartCell()) {
                int x = worldX(positionIndex);
                int y = worldY(positionIndex);
                int z = worldZ(positionIndex);
                if (!chunkReady(x, z)) {
                    // 校验同样要读世界：区块没轮到就让出本 tick。原来这里问的是 world.blockExists，
                    // 而它在判据之前就已读过方块（matchesDesired / matchesStable）——服务端读一个已卸载
                    // 的区块会惰性同步加载它，等于绕开 chunksPerTick 节流（机制见 PlacementChunkGate）
                    stalled = true;
                    return;
                }
                PlacementSlot slot = slot(positionIndex);
                boolean matches = slot.isSupported()
                    ? matchesDesired(slot, x, y, z, false)
                    : originals.get(Math.toIntExact(positionIndex)).matchesStable(world);
                if (!matches) {
                    failAt(Status.PLACEMENT_FAILED, null, x, y, z);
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
            while (originalIndex >= 0L && processed < budget && workBudget.tryStartCell()) {
                // **账本读取必须在 try 内**（审查报的 P9）。读失败若逃出本方法，会撞上 step() 的 catch
                // → failWithDetail 的回滚系早退：它只置 rollbackFailed 就返回，本 tick 到此为止。游标虽靠
                // originalIndex-- 前进了一格，但**本方法的批次预算被彻底绕过**——回滚链退化成每条记录各烧
                // 一个 tick（实测 8 条记录：32 条异常栈严格 4N，处理 tick 32 个 + 相位切换 4 个 = 36 tick；
                // 第 47 路审查独立复现 64 格为 256 条栈 / 260 tick。巨构下与永不终结等价）。
                // 移进 try 后，读失败与还原失败同等对待：如实记 rollbackFailed 并在批内走完。
                long readIndex = originalIndex;
                RollbackLedger.Record original;
                try {
                    original = originals.get(readIndex);
                } catch (IOException | RuntimeException | LinkageError failure) {
                    rollbackFailed = true;
                    if (unreadable++ == 0) {
                        logLedgerFailure("rollback", readIndex, failure);
                    }
                    // 读不回来的记录没法还原，游标只能前进——否则会永远卡在同一条上
                    originalIndex--;
                    processed++;
                    continue;
                }
                if (!chunks.readyForRestore(original.getX(), original.getZ())) {
                    // F1：这一列现在读不到（作业期间被原版卸掉 / 前向从未备齐）。还原绝不能跳过它——
                    // 跳过就等于把这一格留在被改过的状态。让出本 tick，**游标不动**，下一 tick 重试同一条。
                    stalled = true;
                    return;
                }
                originalIndex--;
                try {
                    if (!original.restoreBlock(world)) {
                        rollbackFailed = true;
                    }
                } catch (RuntimeException | LinkageError failure) {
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
            while (originalIndex >= 0L && processed < budget && workBudget.tryStartCell()) {
                long readIndex = originalIndex;   // 同上（P9）：读失败必须在批内处理，别让预算被绕过
                RollbackLedger.Record original;
                try {
                    original = originals.get(readIndex);
                } catch (IOException | RuntimeException | LinkageError failure) {
                    rollbackFailed = true;
                    if (unreadable++ == 0) {
                        logLedgerFailure("rollback finalization", readIndex, failure);
                    }
                    originalIndex--;
                    processed++;
                    continue;
                }
                if (!chunks.readyForRestore(original.getX(), original.getZ())) {
                    // 同 rollback：metadata 与 TE 的还原同样要在列可读时做，且游标不动
                    stalled = true;
                    return;
                }
                originalIndex--;
                try {
                    if (!original.restoreData(world)) {
                        rollbackFailed = true;
                    }
                } catch (RuntimeException | LinkageError failure) {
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
            while (originalIndex < limit && workBudget.tryStartCell()) {
                long readIndex = originalIndex;
                RollbackLedger.Record original;
                try {
                    original = originals.get(readIndex);
                } catch (IOException | RuntimeException | LinkageError failure) {
                    rollbackFailed = true;
                    if (unreadable++ == 0) {
                        logLedgerFailure("rollback verification", readIndex, failure);
                    }
                    originalIndex++;
                    continue;
                }
                if (!chunks.readyForRestore(original.getX(), original.getZ())) {
                    // 校验要读世界，列不可读时不能把它判成"还原失败"——让出本 tick，游标不动
                    stalled = true;
                    return;
                }
                originalIndex++;
                try {
                    if (!original.matchesStable(world)) {
                        rollbackFailed = true;
                        QzArchitect.LOG.error("Blueprint rollback verification failed at " + original.coordinates());
                    }
                } catch (RuntimeException | LinkageError failure) {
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
            while (originalIndex < limit && workBudget.tryStartCell()) {
                // 本相位的读取同样必须在 try 内（P9 的第四个也是最后一个点，独立收尾时实测漏在这里）：
                // 读失败逃出去会撞上 step() 的 catch——成功路径上它会**把一个已成功的放置拖进回滚链**
                // （failWithDetail 在 NOTIFY 相位不早退），回滚路径上则退化成每条记录一个 tick。
                // 语义上通知相位只做 markBlockForUpdate：本相位既有的容错口径就是「提交路径容忍通知失败、
                // 回滚路径记为回滚不完整」，读取失败沿用同一口径，不再影响终态选择。
                long readIndex = originalIndex++;
                try {
                    RollbackLedger.Record original = originals.get(readIndex);
                    if (chunks.loaded(original.getX(), original.getZ())) {
                        world.markBlockForUpdate(original.getX(), original.getY(), original.getZ());
                    } else {
                        // 通知是**尽力而为**：列不在内存就投递不出去。它不改变"世界已还原 / 已提交"的
                        // 结论——还原链的完整性由 ROLLBACK / ROLLBACK_FINALIZE / ROLLBACK_VERIFY 三个
                        // 相位各自等待列可用来保证（F1），通知相位不该把一次投递不到报成回滚失败。
                        unnotified++;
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
                // 此点之后不再存在失败路径：扣减失败会传播到 fail(PLACEMENT_FAILED) -> 回滚链。
                withdrawMaterials();
                complete(Status.SUCCESS);
            } else {
                complete(rollbackFailed ? Status.ROLLBACK_FAILED : failureStatus);
            }
        }

        /**
         * 收口扣减：把这份投影的需求从虚拟容器里扣掉（<b>提交路径上唯一的材料动作</b>）。
         *
         * <p>材料在 PREFLIGHT 就被托管进容器，这里不再回看物品栏——材料离开玩家只发生在填充那一次。
         * 扣不动说明容器与需求对不上（例如同一份投影被并发改过），必须抛出去走失败链：
         * 世界此时已经写好一部分，回滚会连它一起还原；静默吞掉会留下"建好了但账不平"的存档。</p>
         */
        private void withdrawMaterials() {
            MaterialBuffer buffer = projection.getBuffer();
            // **先全量预检、再扣减**：逐条扣减时中途失败会留下"已扣一部分"的账，而失败路径
            // （回滚、退回待填充）的语义是"材料留在容器里"——半扣的账既对不上整份需求，
            // 也说不清玩家还剩多少。预检把扣减变成不会中途失败的临界区（同一线程、单次收口调用）。
            //
            // 依据是 {@code consumedItems}（APPLY 真正动过手的格）而不是预检需求：两者在跨 tick 竞态下
            // 会分叉——预检欠建、动手前被别人建好的格会被跳过，不能再为它扣费；托管多出来的差额
            // 留在容器里，正是"未消费余额"的天然形态（下次填充按差额补，不会重复搬运）。
            for (MaterialRequirements.Entry entry : consumedItems.entries()) {
                MaterialKey key = MaterialIdentities.keyOf(entry.getRequirement());
                if (!buffer.covers(key, entry.getCount())) {
                    throw new IllegalStateException("Projection material buffer does not cover "
                        + entry.getCount() + "x " + key + " at the commit point");
                }
            }
            long withdrawn = 0L;
            for (MaterialRequirements.Entry entry : consumedItems.entries()) {
                MaterialKey key = MaterialIdentities.keyOf(entry.getRequirement());
                if (!buffer.withdraw(key, entry.getCount())) {
                    throw new IllegalStateException("Projection material withdrawal failed after a"
                        + " successful pre-check: " + entry.getCount() + "x " + key);
                }
                withdrawn += entry.getCount();
            }
            // 到这里才算真的扣了：观测层的 charged 只认这个数（上面任何一次抛出都不会走到这里）
            committedMaterials = withdrawn;
        }

        private void fail(Status status, Throwable failure) {
            failWithDetail(status, failure, ResultDetail.none());
        }

        private void failAt(Status status, Throwable failure, int x, int y, int z) {
            failWithDetail(status, failure, ResultDetail.position(x, y, z));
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
            boolean rollbackPhase = stage == Stage.ROLLBACK
                || stage == Stage.ROLLBACK_FINALIZE
                || stage == Stage.ROLLBACK_VERIFY
                || stage == Stage.ROLLBACK_NOTIFY;
            // 首次失败才是根因：后续失败（尤其是回滚链上的）不得覆盖它，
            // 无论定位、相位还是现场，玩家/运维要看的都是"第一处出问题的地方"
            boolean first = !rollbackPhase && failureStage == null;
            if (first) {
                // **先采现场、后置相位**：采集要读世界与实体 NBT，它自己可能抛（兜底列表见
                // captureFirstFailure）。若先把 failureStage 置上，逃出来的失败会让下一次 failWithDetail
                // 认为"首失败已经记过"——真正的原始码被诊断故障顶掉，detailFor 还会发一个空载荷。
                // 这正是本批要消灭的形态，两件事的顺序因此不能反。
                ResultDetail captured = captureFirstFailure(status, detail);
                failureStage = stage;
                firstFailure = captured;
            }
            if (failure != null) {
                QzArchitect.LOG.error("Blueprint build job " + projection.getId() + " failed at phase "
                    + stage + " (" + status + ")" + describeDetail(detail), failure);
            } else if (first || failureStage == null) {
                // 业务失败（CONFLICT / PLACEMENT_FAILED …）传进来的异常是 null。旧口径只在异常非 null 时
                // 打日志，于是「为什么失败」在服务端彻底无痕：2026-09-20 实机事故的日志里只有 5941 条
                // 回滚复核失败，原始失败码与坐标全丢。首失败必须有可检索的记录，与异常无关，
                // 现场摘要同样进日志——服务端日志是运维唯一能翻的地方。
                QzArchitect.LOG.warn("Blueprint build job " + projection.getId() + " failed at phase "
                    + stage + " (" + status + ")" + describeDetail(detail) + describeSummary(firstFailure));
            }
            if (rollbackPhase) {
                rollbackFailed = true;
                return;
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
            // 作业到此结束：把为它加载过的列标记卸载（幂等；只碰本作业自己加载的列，见闸门类注释）
            chunks.releaseAll();
            BlueprintJobStage terminal = ServerProjectionRegistry.terminalStage(settlement);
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
                QzArchitect.LOG.error("Blueprint placement job " + projection.getId()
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
                // 失败载荷随**终态回执**走：detailFor() 交给收口端口，由它构造 Receipt.settled 发给发起者。
                // 受理点在填充受理当刻已发过一帧，但那一帧只说明"请求被接下"；"这次填充最终怎么了"
                // 只能靠这一帧（见 notifySettled 的说明）——它和"投影是唯一真源"不冲突：真源说的是
                // 状态从投影表读，失败原因仍要有可靠通道送到玩家手上。
                settled.settled(status, changedBlocks, detailFor());
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("Could not report the terminal state of blueprint build job "
                    + projection.getId() + " (" + status + ")", failure);
            }
        }

        /**
         * @return 终态回执携带的载荷：首失败的完整根因（一次性采好，终态码改写也带得走）
         *
         * <p>旧口径在这里只带"位置"，且终态级失败（PLACEMENT_FAILED / ROLLBACK_FAILED）强制返回
         * {@code none}——玩家于是只看到「放置失败 / 回滚未完整」，而「哪一格、期望什么、实际什么」
         * 随首失败一起被丢掉（2026-09-20 实机事故的第二个信息缺口）。</p>
         */
        private ResultDetail detailFor() {
            return firstFailure == null ? ResultDetail.none() : firstFailure;
        }

        /**
         * 首失败载荷：原始码 + 阶段 + 坐标 + 现场摘要。
         *
         * <p><b>诊断失败不得覆盖根因</b>：摘要要读世界（可能触发区块加载、读实体 NBT），它自己失败时
         * 只留一条 WARN，首失败照样按"已知的码 / 阶段 / 坐标、未采集的现场"发出去。少了这条兜底，
         * 一次诊断故障会把 2026-09-20 那类"原始失败全丢"的事故原样重演一遍。</p>
         *
         * <p><b>{@link StackOverflowError} 必须与异常同等对待</b>：读实体 NBT 走的是嵌套结构反序列化，
         * 深层数据正是抛它的地方。它不属于 {@code Exception}/{@code RuntimeException}/{@code LinkageError}
         * 中的任何一类，漏在兜底列表外时会穿到 {@code step()} 的兜底，把终态码换成
         * {@code MALFORMED_BLUEPRINT}、原始码与坐标一起丢（已由定点用例实测）。</p>
         *
         * <p><b>兜底面 = 引擎自身的失败面，不是"所有 Error"</b>：这里接的四类与 {@code step()} 的兜底
         * 逐一对应；其余 {@code Error}（{@code AssertionError}、{@code VirtualMachineError} …）一律放行。
         * {@code AssertionError} 表示代码缺陷、{@code VirtualMachineError} 表示不可恢复状态，吞掉它们只会把
         * 必然暴露的问题变成一条"现场未采集"的 WARN。放行时不留半状态——见 {@code failWithDetail} 里
         * "先采现场、后置相位"的顺序。</p>
         */
        private ResultDetail captureFirstFailure(Status status, ResultDetail detail) {
            ProgressStage progress = progressStageOf(stage);
            ExpectedActual states = null;
            try {
                states = describeFailureStates(detail);
            } catch (IOException | RuntimeException | LinkageError | StackOverflowError diagnosticFailure) {
                QzArchitect.LOG.warn("Blueprint build job " + projection.getId()
                    + " could not summarize the failing cell; the first failure is still reported"
                    + " without its states", diagnosticFailure);
            }
            FirstFailure failure = new FirstFailure(status, progress, states);
            return detail.isPositioned()
                ? ResultDetail.failure(failure, detail.getX(), detail.getY(), detail.getZ())
                : ResultDetail.failure(failure);
        }

        /**
         * 失败现场：期望来自蓝图槽位，实际来自世界。
         *
         * <p><b>只有坐标确实对得上当前游标那一格时才采</b>：区块供给类失败的坐标是"卡住的那一列"，
         * 拿它去读蓝图槽位会得到一条张冠李戴的摘要——那比没有摘要更有害。对不上就返回 null
         * （= 现场未采集），根因照发。</p>
         */
        private ExpectedActual describeFailureStates(ResultDetail detail) throws IOException {
            if (!detail.isPositioned()) {
                return null;
            }
            long index = positionIndex;
            if (index < 0L || index >= cursor.getVolume()) {
                return null;
            }
            if (worldX(index) != detail.getX()
                || worldY(index) != detail.getY()
                || worldZ(index) != detail.getZ()) {
                return null;
            }
            PlacementSlot slot = slot(index);
            if (!slot.isSupported()) {
                // 不支持的槽位在 VERIFY 里的判据是"账本原状是否稳定"（{@code matchesStable}），不是"是否
                // 等于蓝图期望"——这类槽位根本没有目标状态（{@link PlacementSlot#getState()} 直接抛错），
                // 账本记录也不暴露方块身份。这里如实返回"未采集"：整段现场为 null 时客户端不显示
                // 期望/实际那一段（见 PlacementFailureText），而不是靠 catch 兜底，更不编一句
                // "期望 minecraft:air"把"变换无法表达"说成"世界该是空的"。
                return null;
            }
            ResolvedState target = desired(slot);
            TileEntityData data = slot.getTileEntityData();
            return ExpectedActual.of(
                describeExpected(target, data),
                describeActual(detail.getX(), detail.getY(), detail.getZ()));
        }

        /** 期望侧：蓝图槽位的规范形态；容器 NBT 被模式刻意忽略时明确写 ignored。 */
        private String describeExpected(ResolvedState target, TileEntityData data) throws IOException {
            String te;
            if (data == null) {
                te = "none";
            } else if (!modeAdapter.restoreTileEntityData(target.getBlock(), target.getMetadata(), data)) {
                // 生存/冒险对容器类刻意不恢复 NBT：被忽略的物品栏不是失败原因，摘要必须显式说明，
                // 否则玩家会照着一份"期望箱子里有 27 组东西"去排查一个与物品栏无关的故障。
                te = "ignored";
            } else {
                te = tileEntityAdapter.describe(data);
            }
            return blockName(target.getBlock()) + "/" + target.getMetadata() + " te=" + te;
        }

        /** 实际侧：世界当前的样子。 */
        private String describeActual(int x, int y, int z) {
            Block block = world.getBlock(x, y, z);
            if (block == null) {
                // null 方块只在空壳世界之外不该出现；"读不出来"与"是空气"必须分开报
                return world.isAirBlock(x, y, z) ? "minecraft:air/0 te=none" : "unknown";
            }
            String te = tileEntityAdapter.describe(world, x, y, z);
            return blockName(block) + "/" + world.getBlockMetadata(x, y, z)
                + " te=" + (te == null ? "none" : te);
        }

        private String blockName(Block block) {
            if (block == null) {
                return "minecraft:air";
            }
            String name = blockIdentity.nameOf(block);
            return name == null ? "unknown" : name;
        }

        /**
         * 执行相位 → 观测阶段的<b>显式</b>映射。
         *
         * <p>{@link Stage#DONE} 不在这张表里（它不是可观测阶段，见 {@link Stage#unifiedProgress()}）；
         * 首失败到达这里时相位一定不是终态——{@code failWithDetail} 在终态相位直接早退。</p>
         */
        private static ProgressStage progressStageOf(Stage phase) {
            switch (phase) {
                case PREFLIGHT:
                    return ProgressStage.PREFLIGHT;
                case SNAPSHOT:
                    return ProgressStage.SNAPSHOT;
                case APPLY:
                    return ProgressStage.APPLY;
                case FINALIZE:
                    return ProgressStage.FINALIZE;
                case VERIFY:
                    return ProgressStage.VERIFY;
                case NOTIFY:
                    return ProgressStage.NOTIFY;
                case ROLLBACK:
                    return ProgressStage.ROLLBACK;
                case ROLLBACK_FINALIZE:
                    return ProgressStage.ROLLBACK_FINALIZE;
                case ROLLBACK_VERIFY:
                    return ProgressStage.ROLLBACK_VERIFY;
                case ROLLBACK_NOTIFY:
                    return ProgressStage.ROLLBACK_NOTIFY;
                case DONE:
                default:
                    throw new IllegalStateException("Terminal phase cannot carry a first failure: " + phase);
            }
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
            if (!projection.isForce() && targetState.isEmpty()) {
                return world.isAirBlock(x, y, z) && world.getTileEntity(x, y, z) == null;
            }
            TileEntityData data = slot.getTileEntityData();
            ResolvedState target = desired(slot);
            // 精确比对必须先问「这个模式到底会不会把这份 TE 数据写进世界」：生存/冒险对容器类方块
            // 刻意不恢复 NBT（见 PlacementModeAdapter#restoreTileEntityData），建成后是一个空容器。
            // 若这里仍拿蓝图 NBT 去比，那些格子会永远被判成「没建成」，于是每次填充都重新收一次材料
            // ——把「已经建好的箱子」当成欠建项，是比重复收费更糟的语义错误。
            boolean exact = exactTileEntity
                && modeAdapter.restoreTileEntityData(target.getBlock(), target.getMetadata(), data);
            return world.getBlock(x, y, z) == target.getBlock()
                && world.getBlockMetadata(x, y, z) == target.getMetadata()
                && (exact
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
        public RollbackNotice rollbackImmediatelyForServerStop() {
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
                    // 停机不能跨 tick：还原前同步把列备到现在（F1）。备不出来就如实记不完整，
                    // 绝不"因为列不在内存就把这一格跳过"——跳过等于永久留在被改过的状态。
                    if (!chunks.restoreReadyNow(original.getX(), original.getZ())
                        || !original.restoreBlock(world)) {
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
                    if (!chunks.restoreReadyNow(original.getX(), original.getZ())
                        || !original.restoreData(world)) {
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
                    Long.valueOf(projection.getId()));
            } else {
                QzArchitect.LOG.info("Server-stop rollback restored {} blocks for blueprint placement {}",
                    Integer.valueOf(Math.toIntExact(originals.size())), Long.valueOf(projection.getId()));
            }
            abandonForServerStop(!failed);
            // 留痕带作用域 AABB（与事务 bounds 同义）与尝试还原的格数，incomplete 如实透出。
            return new RollbackNotice(
                player.getCommandSenderName(),
                projection.getDimension(),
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
         * 本执行器服务的投影 id。
         *
         * <p>可见性为包内（而非 private）：同包用例要按投影 id 把"停机回滚时账本归谁"核对清楚
         * （见 {@code PlacementJobTest}）。生产代码只有注册表一个调用点。</p>
         */
        public long requestId() {
            return projection.getId();
        }

        /** @return 作用域 AABB 的可读描述（停机日志用） */
        public String scopeDescription() {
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
        public RollbackNotice incompleteRollbackNotice() {
            return new RollbackNotice(
                player.getCommandSenderName(),
                projection.getDimension(),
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

        public File worldDirectory() {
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
