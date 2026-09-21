package club.heiqi.qz_architect.server;

import java.io.File;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.SupplySnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.DemandStatus;
import club.heiqi.qz_architect.blueprint.projection.SupplyMode;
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
import club.heiqi.qz_architect.blueprint.placement.AssemblyGroup;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.ScopedPlacementCursor;
import club.heiqi.qz_architect.blueprint.placement.SegmentGrid;
import club.heiqi.qz_architect.blueprint.placement.WorldSegment;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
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
import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.LayerSliceGrid;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.UnitChargeReceipt;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.blueprint.projection.MaterialManifest;
import club.heiqi.qz_architect.blueprint.projection.BudgetIdentity;
import club.heiqi.qz_architect.blueprint.projection.BudgetSnapshot;
import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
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
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWarnings;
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
    /** 每个投影的普通供料（NORMAL 模式）最大并发受理数。 */
    private static final int MAX_NORMAL_PENDING_PER_PROJECTION = 16;
    /** 每个投影的动态补料（REPLENISH 模式）最大并发受理数；高于普通供料，确保建造时的动态补料不被普通供料挤占队列。 */
    private static final int MAX_REPLENISH_PENDING_PER_PROJECTION = 32;

    /** 多投影并存时单个执行器的预算下限（纳秒）：低于 1 ms 时分片推进几乎不动。 */
    static final long MIN_STAGE_BUDGET_NANOS = 1_000_000L;

    /** 阶段未变化时的进度发送间隔（tick）；阶段变化必发。 */
    static final int PROGRESS_TICKS_PER_FRAME = 5;

    /**
     * H6 周期保存节拍（tick）：{@link #flushDirty()} 的调度周期（Q16 裁定为常量 20 tick）。
     *
     * <p>20 tick 按目标 20 TPS 约 1 秒；低 TPS 时实际时间更长。<b>取值待实机标定</b>，
     * 本批不引入新配置。段材料变化只标 dirty，由这个节拍合并落盘——不是每段、更不是每 tick 一份完整
     * encode + 写盘；终态仍立即尝试保存。</p>
     */
    static final int DIRTY_FLUSH_PERIOD_TICKS = 20;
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

    /** 世界回调和来源回调只能投递下一次变更，不能重入正在提交的材料/世界事务。 */
    private final java.util.ArrayDeque<Runnable> materialChanges = new java.util.ArrayDeque<Runnable>();
    private boolean changingMaterials;

    private void mutate(Runnable action) {
        materialChanges.addLast(action);
        if (changingMaterials) {
            return;
        }
        changingMaterials = true;
        try {
            // 本次入口只消化进入时已有的队列；回调持续重入不能占满主线程。
            int count = materialChanges.size();
            while (count-- > 0 && !materialChanges.isEmpty()) {
                materialChanges.removeFirst().run();
            }
        } finally {
            changingMaterials = false;
        }
    }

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
    /** 预算不是 BUILD 的尾扫；每投影至多一项，删除和世界会话结束时撤销。 */
    private final Map<Long, BudgetComputation> budgets = new LinkedHashMap<Long, BudgetComputation>();
    private final Map<Long, BudgetEnvironment.Snapshot> budgetChecks =
        new LinkedHashMap<Long, BudgetEnvironment.Snapshot>();
    private BudgetEnvironment budgetEnvironment = new BudgetEnvironment();
    private int ticksSinceBudgetView;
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
    /** 只保存每模式最后一次结果；在途队列有硬上界，不积累请求历史。 */
    private final Map<Long, java.util.EnumMap<SupplyMode, SupplyRun>> supplyRecords = new LinkedHashMap<>();
    private final List<SupplyRun> pendingSupplies = new ArrayList<SupplyRun>();
    private final Map<Long, BuildJob> demandPreparations = new LinkedHashMap<Long, BuildJob>();

    private static final class SupplyRun {
        final Projection projection;
        final EntityPlayerMP player;
        final long requestId;
        final SupplyMode mode;
        final RunIdentity identity;
        final ReceiptSink sink;
        RunOutcome outcome;
        long supplied;
        SupplyRun(Projection projection, EntityPlayerMP player, OperationRequest request,
            RunIdentity identity, ReceiptSink sink) {
            this.projection = projection;
            this.player = player;
            this.requestId = request.getRequestId();
            this.mode = request.getSupplyMode();
            this.identity = identity;
            this.sink = sink;
        }
    }
    /** 每投影最多一个接管续操作；先等 BUILD 未决凭据收敛，再执行旧操作语义。 */
    private final Map<Long, Runnable> pendingTakeovers = new LinkedHashMap<Long, Runnable>();
    /**
     * 下一个投影 id。
     *
     * <p>启动装载时取"已用最大值 + 1"。<b>已知取舍</b>：若某次运行删光了全部投影再重启，id 会从 1 重新
     * 开始分配——旧 id 的投影此时已不存在于任何一端（客户端每次收到视图都是全量替换），因此不会与
     * 残留引用混淆。真要做"永不重用"需要一个额外的 id 计数器文件，当前不值得。</p>
     */
    private long nextProjectionId = 1L;
    /**
     * H6 的 dirty 队列：按投影 id 至多一项，保存成功才清。
     *
     * <p><b>运行期集合，不持久化</b>（重启后材料账以磁盘为准，reserved 归零）。它把"段材料变化"从
     * "每次都完整重写内联 qzbp"降级为"周期合并 + 终态尝试保存 + 可查询故障"——这是已批准的持久化防线
     * 降级，必须与 {@code escrowForSegment} 的注释一起读。</p>
     */
    private final Set<Long> dirtyProjections = new LinkedHashSet<Long>();
    /**
     * 持久化健康事实（Q8 / Q16）：投影 id → 最近一次保存失败的可读原因。
     *
     * <p>它让"持久化不可靠"进入终态回执与可靠查询（{@link RunWarnings#getStorageFailure()}），
     * 而不是只写一行日志——H6 的防线降级必须是<b>可观测</b>的降级。保存成功即清除。</p>
     */
    private final Map<Long, String> storageFailures = new LinkedHashMap<Long, String>();
    /** 距上一次周期保存的 tick 数（H6 节拍，见 {@link #DIRTY_FLUSH_PERIOD_TICKS}）。 */
    private int ticksSinceDirtyFlush;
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
     * "上次没走正常停机"；若原样装载，那份投影既没有执行器推进、又过不了 {@link #build} 的状态闸门，
     * 玩家只能取消它（而取消按不变量 P4 保留已放置的方块、不退材料）。退回待填充后可以重新操作。</p>
     *
     * <p>三种在途态用同一判据收口（{@link #isInFlight}）：它们表达的都是"有执行器正在动它"，
     * 而执行器一个都不跨重启。</p>
     *
     * <p>进度读数（done/total）同时归零：它是<b>运行态</b>读数，重启后没有可续的执行位置。
     * 留着一个上一轮的数字比清零更容易误导——面板会显示"建造中 128/4096"，而其实什么都没在跑。</p>
     */
    private void loadProjections() {
        // 队列闭包携带旧玩家与请求，绝不能跨世界会话按复用 id 执行。
        materialChanges.clear();
        clearBudgets();
        projections.clear();
        // 装载 = 换了一个世界会话：旧世界的运行身份与终态绝不能配给新世界里复用的投影 id
        runRecords.clear();
        clearSupplies();
        long highest = 0L;
        int interrupted = 0;
        for (Projection projection : ProjectionStore.loadAll(worldDirectory)) {
            // 装载只恢复存档，不解码蓝图、校验预算或补框；未知范围在首次主动 FILL 时补齐。
            if (isInFlight(projection.getState())) {
                projection.setState(ProjectionState.MARKED);
                projection.setProgress(0L, 0L);
                interrupted++;
                persist(projection, "resetting an interrupted job on load");
            }
            projections.put(Long.valueOf(projection.getId()), projection);
            highest = Math.max(highest, projection.getId());
        }
        // **已占用 id 与合法投影是两个判据**（Q11，阻断级）：拒绝加载的旧版本档仍留在原路径，
        // 它的文件名就是 id，因此必须计入分配水位——否则新建同 id 会以 REPLACE_EXISTING 覆盖那份
        // "我们承诺不删"的存档。占用扫描只读文件名，与 loadAll 共用同一个 endsWith(SUFFIX) 判据。
        long occupied = ProjectionStore.highestOccupiedId(worldDirectory);
        long highestUsed = Math.max(highest, occupied);
        if (highestUsed >= Long.MAX_VALUE) {
            QzArchitect.LOG.error("Projection id space is exhausted; no new projection can be created"
                + " without overwriting an existing save file");
            nextProjectionId = Long.MAX_VALUE;
        } else {
            nextProjectionId = highestUsed + 1L;
        }
        if (interrupted > 0) {
            QzArchitect.LOG.warn("Reset " + interrupted + " blueprint projection(s) that were still in an"
                + " in-flight state when the server last stopped; they are back to awaiting fill");
        }
        if (!projections.isEmpty()) {
            QzArchitect.LOG.info("Loaded " + projections.size() + " blueprint projection(s) from the world save");
        }
    }

    /** 首次主动解码失败也留下 FAILED 读数；未知体积保持 0，绝不伪造扫描进度。 */
    private Blueprint decodeForActiveProjection(Projection projection) throws IOException {
        try {
            return PlacementBlueprints.decode(projection.getQzbp(), ServerPlacementConfig.decodePolicy());
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            if (projections.get(Long.valueOf(projection.getId())) != projection) {
                throw failure;
            }
            cancelBudget(projection.getId());
            projection.failBudget("unreadable-qzbp:" + projection.getQzbpDigest());
            markDirty(projection.getId());
            persist(projection, "failing an unreadable blueprint budget");
            throw failure;
        }
    }

    /** 创建持久受理后或首次主动 FILL 时检查身份；预算失败不外溢成 BUILD 失败。 */
    private void activateBudget(Projection projection, Blueprint decoded) {
        Long id = Long.valueOf(projection.getId());
        if (projections.get(id) != projection) {
            return;
        }
        String identity = "unverified-budget-environment";
        try {
            BudgetEnvironment.Snapshot environment = budgetEnvironment.current();
            // 外部签名回调可同步删除投影；回调后的身份检查先于任何新世代或保存责任。
            if (projections.get(id) != projection) {
                return;
            }
            identity = BudgetIdentity.create(projection.getQzbpDigest(), projection.getTransform(),
                environment.policy, environment.fingerprint);
            BudgetEnvironment.Snapshot previous = budgetChecks.put(id, environment);
            BudgetSnapshot saved = projection.getBudget();
            boolean same = saved.getIdentity().equals(identity) && (previous == null || previous == environment);
            if (same && saved.getStatus() == BudgetStatus.VALID) {
                return;
            }
            BudgetComputation running = budgets.get(id);
            if (same && running != null && !running.isDone() && !running.environmentChanged()) {
                return;
            }
            if (running != null) {
                running.cancel();
                budgets.remove(id);
            }
            Blueprint blueprint = decoded == null ? decodeForActiveProjection(projection) : decoded;
            if (projections.get(id) != projection) {
                return;
            }
            long volume = new club.heiqi.qz_architect.blueprint.placement.BlueprintStateCursor(blueprint).getVolume();
            if (!same || saved.getStatus() != BudgetStatus.PARTIAL || saved.getExpectedVolume() != volume) {
                projection.beginBudget(identity, volume);
                markDirty(projection.getId());
            }
            budgets.put(id, new BudgetComputation(projection, blueprint, stateAdapter, tileEntityAdapter,
                new PlacementItemCostResolver(), budgetEnvironment, environment));
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            if (projections.get(id) != projection) {
                return;
            }
            BudgetComputation running = budgets.remove(id);
            if (running != null) {
                running.cancel();
            }
            projection.failBudget(identity);
            markDirty(projection.getId());
            persist(projection, "failing budget activation");
            QzArchitect.LOG.warn("Could not activate blueprint budget for projection " + projection.getId(), failure);
        }
    }

    private void cancelBudget(long projectionId) {
        Long id = Long.valueOf(projectionId);
        BudgetComputation computation = budgets.remove(id);
        if (computation != null) {
            computation.cancel();
        }
        budgetChecks.remove(id);
    }

    private void clearBudgets() {
        for (BudgetComputation computation : budgets.values()) {
            computation.cancel();
        }
        budgets.clear();
        budgetChecks.clear();
        budgetEnvironment = new BudgetEnvironment();
        ticksSinceBudgetView = 0;
    }

    /** 预算使用独立有界片；P2 未决结算期间不发布会抢先保存材料中间账的预算提交。 */
    private void advanceBudgets(long share) {
        boolean changed = false;
        boolean completed = false;
        ticksSinceBudgetView++;
        for (BudgetComputation computation : new ArrayList<BudgetComputation>(budgets.values())) {
            Projection projection = computation.projection();
            Long id = Long.valueOf(projection.getId());
            if (projections.get(id) != projection || budgets.get(id) != computation) {
                computation.cancel();
                budgets.remove(id, computation);
                continue;
            }
            ProjectionJob job = jobs.get(id);
            if (job instanceof BuildJob && ((BuildJob) job).stage == BuildJob.Stage.SETTLING) {
                continue;
            }
            if (computation.environmentChanged()) {
                activateBudget(projection, null);
                changed = true;
                continue;
            }
            boolean committed = computation.step(share);
            if (projections.get(id) != projection || budgets.get(id) != computation) {
                continue;
            }
            if (committed) {
                markDirty(projection.getId());
                changed = true;
            }
            if (computation.isDone()) {
                budgets.remove(id);
                if (committed) {
                    // VALID 和 FAILED 都立即保存；partial 贡献与前缀由同一份 Projection checkpoint 保存。
                    persist(projection, "completing the independent blueprint budget");
                    completed = true;
                }
            }
        }
        if (changed && (completed || ticksSinceBudgetView >= PROGRESS_TICKS_PER_FRAME)) {
            ticksSinceBudgetView = 0;
            broadcastView();
        }
    }

    /** @return 该状态是否表示"有执行器正在动这份投影"（这类状态都不跨重启） */
    private static boolean isInFlight(ProjectionState state) {
        return state == ProjectionState.BUILDING
            || state == ProjectionState.REMOVING
            || state == ProjectionState.MOVING
            || state == ProjectionState.SUPPLYING;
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
        return projection.isBuildAccepted();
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
    /** 标脏一份投影（段材料变化 / 定义清单写定 / 终态档位变化）。 */
    void markDirty(long projectionId) {
        dirtyProjections.add(Long.valueOf(projectionId));
    }

    /**
     * 保存一份到期 dirty 投影（<b>每次调用最多一份</b>，见 {@link #onServerTick}）。
     *
     * <p>投影已被删除时直接清 dirty：否则周期任务会把已删档重新写出来。</p>
     */
    private void flushDirty() {
        if (dirtyProjections.isEmpty()) {
            return;
        }
        Long id = dirtyProjections.iterator().next();
        Projection projection = projections.get(id);
        if (projection == null) {
            dirtyProjections.remove(id);
            return;
        }
        ProjectionJob running = jobs.get(id);
        if (running instanceof BuildJob && ((BuildJob) running).stage == BuildJob.Stage.SETTLING) {
            // 结算全部提交前不保存收尾中间态，也不阻塞其他投影的周期保存。
            dirtyProjections.remove(id);
            dirtyProjections.add(id);
            return;
        }
        persist(projection, "the periodic dirty flush");
    }

    private boolean persist(Projection projection, String what) {
        if (ProjectionStore.save(worldDirectory, projection)) {
            dirtyProjections.remove(Long.valueOf(projection.getId()));
            storageFailures.remove(Long.valueOf(projection.getId()));
            return true;
        }
        // 普通保存失败**不停后续安装**（Q16）：原始世界与消费不撤回、首失败不被覆盖，
        // 只把"持久化不可靠"记进独立通道，让终态回执与可靠查询都能看到。
        // **失败必须保留 dirty 供后续周期重试**（§10）：此前若 dirty 已被周期 flush 清掉，
        // 一次终态保存失败就再也不会重试。先摘再插 = 移到队尾，避免一个长期失败的投影饿死其余投影。
        Long id = Long.valueOf(projection.getId());
        dirtyProjections.remove(id);
        dirtyProjections.add(id);
        storageFailures.put(id,
            "save failed after " + what + "; in-memory state is ahead of the world save");
        // 已知边界（本批登记降级）：完整 encode + 磁盘写仍在主线程、不可中断。flush 只保证"两次保存之间"
        // 让出主线程，不承诺单次写盘的 deadline 硬上界；此处不把它写成"已满足硬上界"。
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
    /**
     * 分配一个新的投影 id。
     *
     * <p><b>占用判据 + 路径兜底</b>（Q11）：{@code nextProjectionId} 起点已含"目录扫描到的最高占用 id"，
     * 这里再对每个候选做一次目标路径存在性检查（防"路径可解析但不在扫描集里"的漏网），直到空位。
     * 编号耗尽时返回 {@code -1} —— <b>明确拒绝，绝不回绕覆盖</b>。</p>
     */
    private long allocateProjectionId() {
        for (int guard = 0; guard < 1_000_000; guard++) {
            long candidate = nextProjectionId;
            if (candidate <= 0L || candidate >= Long.MAX_VALUE) {
                return -1L;
            }
            nextProjectionId = candidate + 1L;
            if (!ProjectionStore.exists(worldDirectory, candidate)) {
                return candidate;
            }
        }
        return -1L;
    }

    public void create(EntityPlayerMP player, CreateRequest request, ReceiptSink sink) {
        mutate(() -> createNow(player, request, sink));
    }

    private void createNow(EntityPlayerMP player, CreateRequest request, ReceiptSink sink) {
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
            // 创建始终覆盖全域；方向在薄层执行启用前不接受客户端配置。
            // 仍对完整变换后 AABB 检查坐标溢出与世界边界。
            PlacementScope scope = resolveScope(transformed.getDimensions());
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

            long allocatedId = allocateProjectionId();
            if (allocatedId <= 0L) {
                // 编号耗尽：明确拒绝而不是回绕覆盖既有文件（Q11）
                QzArchitect.LOG.error("Rejected projection create {}: the projection id space is exhausted",
                    Long.valueOf(request.getRequestId()));
                receiptQuietly(sink, Receipt.created(Status.SERVER_STORAGE_UNAVAILABLE, 0L, request.getRequestId()));
                return;
            }
            Projection projection = new Projection(
                allocatedId,
                ownerIdOf(player),
                player.getCommandSenderName(),
                request.getDimension(),
                request.getOriginX(),
                request.getOriginY(),
                request.getOriginZ(),
                request.getTransform(),
                request.getLayerOrder(),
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
            projections.put(Long.valueOf(projection.getId()), projection);
            activateBudget(projection, blueprint);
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
            // 完整蓝图超出世界边界时，PlacementBounds.at 的 IllegalArgumentException 映射为 OUT_OF_BOUNDS。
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
     * <p>FILL 只供料，BUILD 独立受理建造；取消、移除、再编辑和移动保留各自执行入口。
     * 所有操作与世界推进共用材料变更临界段，外部回调重入只排队。
     * 拒绝一律带原因，不静默丢弃。</p>
     *
     * @param player  发起玩家
     * @param request 操作请求
     * @param sink    回执端口
     */
    public void operate(EntityPlayerMP player, OperationRequest request, ReceiptSink sink) {
        ReceiptSink correlated = receipt -> receiptQuietly(sink, new Receipt(receipt.getOperation(),
            receipt.getStatus(), receipt.getProjectionId(), request.getRequestId(), receipt.getDetail(),
            receipt.getRun(), receipt.getOutcome(), receipt.isSettled(), receipt.getRevision(),
            request.getSupplyMode()));
        mutate(() -> operateNow(player, request, correlated));
    }

    private void operateNow(EntityPlayerMP player, OperationRequest request, ReceiptSink sink) {
        Projection projection = projections.get(Long.valueOf(request.getProjectionId()));
        if (projection == null) {
            if (request.getOperation() == Operation.FILL) {
                rejectSupply(request, sink, Status.PROJECTION_NOT_FOUND);
                return;
            }
            receiptQuietly(sink, operationReceipt(
                request.getOperation(), Status.PROJECTION_NOT_FOUND, request.getProjectionId()));
            return;
        }
        if (pendingTakeovers.containsKey(Long.valueOf(projection.getId()))) {
            if (request.getOperation() == Operation.FILL) {
                rejectSupply(request, sink, Status.STATE_NOT_ALLOWED);
                return;
            }
            receiptQuietly(sink, operationReceipt(
                request.getOperation(), Status.STATE_NOT_ALLOWED, projection.getId()));
            return;
        }
        switch (request.getOperation()) {
            case FILL:
                supply(player, projection, request, sink);
                return;
            case BUILD:
                build(player, projection, request, sink);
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

    /** 供料受理独立于安装：同一请求只复述结果，等待 NORMAL 不占据动态请求的队头。 */
    private void supply(EntityPlayerMP player, Projection projection, OperationRequest request, ReceiptSink sink) {
        Long id = Long.valueOf(projection.getId());
        java.util.EnumMap<SupplyMode, SupplyRun> records = supplyRecords.get(id);
        for (SupplyRun run : pendingSupplies) {
            if (run.projection == projection && run.requestId == request.getRequestId()) {
                if (run.mode == request.getSupplyMode()) replySupply(run, sink);
                else rejectSupply(request, sink, Status.STALE_BATCH);
                return;
            }
        }
        if (records != null) {
            SupplyRun previous = records.get(request.getSupplyMode());
            if (previous != null && previous.requestId == request.getRequestId()) {
                replySupply(previous, sink);
                return;
            }
        }
        if (request.getRequestId() <= projection.getLastSupplyRequestId()) {
            rejectSupply(request, sink, Status.STALE_BATCH);
            return;
        }
        ProjectionState state = projection.getState();
        if (state != ProjectionState.MARKED && state != ProjectionState.COMPLETE
            && state != ProjectionState.BUILDING && state != ProjectionState.SUPPLYING) {
            rejectSupply(request, sink, Status.STATE_NOT_ALLOWED);
            return;
        }
        if (scopeFailure(player, projection.getDimension()) != null) {
            rejectSupply(request, sink, Status.WORLD_CHANGED);
            return;
        }
        int count = 0;
        for (SupplyRun run : pendingSupplies) {
            if (run.projection == projection && run.mode == request.getSupplyMode()) count++;
        }
        int limit = request.getSupplyMode() == SupplyMode.REPLENISH
            ? MAX_REPLENISH_PENDING_PER_PROJECTION : MAX_NORMAL_PENDING_PER_PROJECTION;
        if (count >= limit) {
            rejectSupply(request, sink, Status.STATE_NOT_ALLOWED);
            return;
        }
        long previousId = projection.getLastSupplyRequestId();
        projection.setLastSupplyRequestId(request.getRequestId());
        if (state != ProjectionState.BUILDING) projection.setState(ProjectionState.SUPPLYING);
        if (!persist(projection, "accepting supply " + request.getRequestId())) {
            projection.setLastSupplyRequestId(previousId);
            projection.setState(state);
            rejectSupply(request, sink, Status.SERVER_STORAGE_UNAVAILABLE);
            return;
        }
        RunIdentity identity = new RunIdentity(EPOCH, projection.getId(), Operation.FILL.getCode(),
            allocateAttempt(), request.getSupplyMode());
        SupplyRun run = new SupplyRun(projection, player, request, identity, sink);
        if (records == null) {
            records = new java.util.EnumMap<SupplyMode, SupplyRun>(SupplyMode.class);
            supplyRecords.put(id, records);
        }
        records.put(run.mode, run);
        pendingSupplies.add(run);
        activateBudget(projection, null);
        replySupply(run, sink);
        broadcastView();
    }

    private void rejectSupply(OperationRequest request, ReceiptSink sink, Status status) {
        receiptQuietly(sink, new Receipt(Operation.FILL, status, request.getProjectionId(), request.getRequestId(),
            ResultDetail.none(), null, null, true, observations.tick(), request.getSupplyMode()));
    }

    private void replySupply(SupplyRun run, ReceiptSink sink) {
        RunOutcome outcome = run.outcome;
        receiptQuietly(sink, new Receipt(Operation.FILL, outcome == null ? Status.SUCCESS : outcome.getStatus(),
            run.projection.getId(), run.requestId, outcome == null ? ResultDetail.none() : outcome.getDetail(),
            run.identity, outcome, outcome != null, observations.tick(), run.mode));
    }

    private void advanceSupplies() {
        for (SupplyMode mode : new SupplyMode[] { SupplyMode.REPLENISH, SupplyMode.NORMAL }) {
            for (SupplyRun run : new ArrayList<SupplyRun>(pendingSupplies)) {
                if (run.mode != mode) continue;
                Projection projection = run.projection;
                Long id = Long.valueOf(projection.getId());
                if (projections.get(id) != projection || pendingTakeovers.containsKey(id)) {
                    finishSupply(run, Status.PROJECTION_NOT_FOUND);
                    continue;
                }
                try {
                    if (scopeFailure(run.player, projection.getDimension()) != null) {
                        finishSupply(run, Status.WORLD_CHANGED);
                        continue;
                    }
                    PendingMaterialDemand demand = null;
                    if (mode == SupplyMode.NORMAL) {
                        if (projection.getBudget().getStatus() == BudgetStatus.FAILED) {
                            finishSupply(run, Status.BLUEPRINT_INVALID);
                            continue;
                        }
                        if (projection.getBudget().getStatus() != BudgetStatus.VALID) continue;
                    } else {
                        ProjectionJob job = jobs.get(id);
                        if (job instanceof BuildJob) {
                            demand = ((BuildJob) job).demand;
                            if (!demand.isComplete()) continue;
                        } else {
                            BuildJob preparation = demandPreparations.get(id);
                            if (preparation == null) {
                                preparation = prepareDemand(run);
                                demandPreparations.put(id, preparation);
                            }
                            preparation.step();
                            if (preparation.stage == BuildJob.Stage.DONE) {
                                finishSupply(run, preparation.failureStatus == null
                                    ? Status.PLACEMENT_FAILED : preparation.failureStatus);
                                continue;
                            }
                            demand = preparation.demand;
                            if (!demand.isComplete()) continue;
                        }
                    }
                    final PendingMaterialDemand capturedDemand = demand;
                    final long revision = demand == null ? 0L : demand.revision();
                    Map<MaterialKey, Long> obligations = demand == null
                        ? Collections.<MaterialKey, Long>emptyMap() : demand.amounts();
                    Map<MaterialKey, Long> beforeSupply = projection.getSuppliedTotals();
                    Status result = transferSupply(projection, run.player, mode, obligations,
                        () -> projections.get(id) == projection && pendingSupplies.contains(run)
                            && (capturedDemand == null || capturedDemand.revision() == revision));
                    for (Map.Entry<MaterialKey, Long> entry : projection.getSuppliedTotals().entrySet()) {
                        // 这是跨身份的观测总数，不是资产账；超界饱和，不能把已持久成功的供料改报失败。
                        long delta = entry.getValue().longValue()
                            - beforeSupply.getOrDefault(entry.getKey(), Long.valueOf(0L)).longValue();
                        run.supplied = delta > Long.MAX_VALUE - run.supplied
                            ? Long.MAX_VALUE : run.supplied + delta;
                    }
                    finishSupply(run, result == null || result == Status.NOT_ENOUGH_ITEMS ? Status.SUCCESS : result);
                } catch (IOException | RuntimeException | LinkageError failure) {
                    QzArchitect.LOG.error("Could not supply projection " + projection.getId(), failure);
                    finishSupply(run, Status.PLACEMENT_FAILED);
                }
            }
        }
    }

    /** 复用段准备器，只打开首个有界窗口；不会启动 BUILD、清运行账或进入世界写阶段。 */
    private BuildJob prepareDemand(SupplyRun run) throws IOException {
        Projection projection = run.projection;
        Blueprint blueprint = decodeForActiveProjection(projection);
        TransformedPlacementCursor transformed = new TransformedPlacementCursor(blueprint,
            projection.getTransform(), stateAdapter);
        PlacementScope scope = resolveScope(transformed.getDimensions());
        ScopedPlacementCursor cursor = new ScopedPlacementCursor(transformed, scope, transformed);
        PlacementBounds bounds = PlacementBounds.at(projection.getOriginX(), projection.getOriginY(),
            projection.getOriginZ(), cursor.getDimensions().getSizeX(), cursor.getDimensions().getSizeY(),
            cursor.getDimensions().getSizeZ());
        return new BuildJob(run.player, projection, (WorldServer) run.player.worldObj, cursor, bounds,
            run.identity, observations, MinecraftBlockIdentity.INSTANCE, stateAdapter, tileEntityAdapter,
            PlacementModeAdapterFactory.forPlayer(run.player), new PlacementItemCostResolver(),
            (target, required) -> null, (status, phase, placed, detail) -> {}, BuildJob.Purpose.PREPARE_DEMAND);
    }

    private void clearSupplies() {
        for (BuildJob preparation : demandPreparations.values()) preparation.releaseResources();
        demandPreparations.clear();
        pendingSupplies.clear();
        supplyRecords.clear();
    }

    private void forgetSupplies(long projectionId) {
        Long id = Long.valueOf(projectionId);
        for (SupplyRun run : new ArrayList<SupplyRun>(pendingSupplies)) {
            if (run.projection.getId() == projectionId) finishSupply(run,
                projections.containsKey(id) ? Status.STATE_NOT_ALLOWED : Status.PROJECTION_NOT_FOUND);
        }
        supplyRecords.remove(id);
        BuildJob preparation = demandPreparations.remove(id);
        if (preparation != null) preparation.releaseResources();
    }

    private void finishSupply(SupplyRun run, Status status) {
        pendingSupplies.remove(run);
        Projection projection = run.projection;
        Long id = Long.valueOf(projection.getId());
        // NORMAL 的完成不拥有动态准备器，不能把跨 tick 的 D 准备反复清零。
        if (run.mode == SupplyMode.REPLENISH) {
            BuildJob preparation = demandPreparations.remove(id);
            if (preparation != null) preparation.releaseResources();
        }
        if (projections.get(id) == projection) {
            boolean pending = false;
            for (SupplyRun other : pendingSupplies) if (other.projection == projection) pending = true;
            if (!pending && projection.getState() == ProjectionState.SUPPLYING) {
                projection.setState(ProjectionState.MARKED);
            }
            if (!persist(projection, "settling supply " + run.requestId)) status = Status.SERVER_STORAGE_UNAVAILABLE;
        }
        run.outcome = new RunOutcome(run.identity, status == Status.SUCCESS ? RunPhase.DONE : RunPhase.FAILED,
            status, ResultDetail.none(), new RunCounters(0L, 0L, 0L, 0L, 0L, run.supplied),
            RunWarnings.none());
        replySupply(run, run.sink);
        broadcastView();
    }

    /** 同一来源提交同时服务显式供料和 BUILD 段末自动动态补料。 */
    private Status transferSupply(Projection projection, EntityPlayerMP player, SupplyMode mode,
        Map<MaterialKey, Long> demand, java.util.function.BooleanSupplier current) {
        if (scopeFailure(player, projection.getDimension()) != null) return Status.WORLD_CHANGED;
        if (!current.getAsBoolean()) return Status.PROJECTION_NOT_FOUND;
        Map<MaterialKey, Long> missing = new LinkedHashMap<MaterialKey, Long>();
        Set<MaterialKey> keys = new LinkedHashSet<MaterialKey>(demand.keySet());
        if (mode == SupplyMode.NORMAL) {
            for (MaterialManifest.Entry entry : projection.getManifest().entries()) keys.add(entry.getKey());
        }
        for (MaterialKey key : keys) {
            long amount = mode.missing(projection.getManifest().needOf(key),
                projection.getSuppliedTotals().getOrDefault(key, Long.valueOf(0L)).longValue(),
                demand.getOrDefault(key, Long.valueOf(0L)).longValue(), projection.getBuffer().amountOf(key));
            if (amount > 0L) missing.put(key, Long.valueOf(amount));
        }
        Status result = commitSupply(projection, missing, (sourcePlayer, gap) -> {
            PlacementModeAdapter.Escrow receipt = MaterialSources.provide(sourcePlayer, gap);
            return receipt != null ? receipt : PlacementModeAdapterFactory.forPlayer(sourcePlayer)
                .escrowMaterials(sourcePlayer, gap);
        }, player, value -> persist(value, "committing " + mode + " supply"),
            () -> current.getAsBoolean() && scopeFailure(player, projection.getDimension()) == null);
        return result == Status.PROJECTION_NOT_FOUND && scopeFailure(player, projection.getDimension()) != null
            ? Status.WORLD_CHANGED : result;
    }

    /**
     * 独立 BUILD：受理即冻结参数；供料不设置 buildAccepted。
     * PREFLIGHT 末尾按当前 D−B 自动动态供料并立即保存 S/B；安装单元首个世界副作用前消费。
     * MARKED、COMPLETE、SUPPLYING 可以开始一次建造，已运行的世界作业仍不能并发启动。
     * BUILD 使用自己的递增请求水位，供料的 mode/requestId 不参与建造幂等。
     */
    private void build(EntityPlayerMP player, Projection projection, OperationRequest request, ReceiptSink sink) {
        ProjectionState state = projection.getState();
        if (state != ProjectionState.MARKED && state != ProjectionState.COMPLETE
            && state != ProjectionState.SUPPLYING) {
            receiptQuietly(sink, operationReceipt(Operation.BUILD, Status.STATE_NOT_ALLOWED, projection.getId()));
            return;
        }
        if (request.getRequestId() <= projection.getLastBuildRequestId()) {
            receiptQuietly(sink, operationReceipt(Operation.BUILD, Status.STALE_BATCH, projection.getId()));
            return;
        }
        if (player.worldObj == null
            || player.dimension != projection.getDimension()
            || !(player.worldObj instanceof WorldServer)) {
            receiptQuietly(sink, operationReceipt(Operation.BUILD, Status.WORLD_CHANGED, projection.getId()));
            return;
        }
        final WorldServer world = (WorldServer) player.worldObj;
        BuildJob preparation = demandPreparations.remove(Long.valueOf(projection.getId()));
        if (preparation != null) preparation.releaseResources();
        final long projectionId = projection.getId();
        try {
            Blueprint blueprint = decodeForActiveProjection(projection);
            activateBudget(projection, blueprint);
            if (projections.get(Long.valueOf(projectionId)) != projection) {
                receiptQuietly(sink, operationReceipt(Operation.BUILD, Status.PROJECTION_NOT_FOUND, projectionId));
                return;
            }
            TransformedPlacementCursor transformed = new TransformedPlacementCursor(
                blueprint, projection.getTransform(), stateAdapter);
            PlacementScope scope = resolveScope(transformed.getDimensions());
            // 第三参必须给 transformed：它是唯一同时掌握源配对信息与目标坐标的一方
            //（{@code PlacementGroupSource}）。只传前两参会让 groupSource 恒 null ⇒
            // {@code groupOf()} 恒 none、{@code isGroupComplete()} 恒 true，有限组的整组语义
            //（整组单 token、一次收费、锚点先写、裁域残缺整组跳过）全部走不到。
            // 移除 / 移动路径不需要组语义，保持两参构造。
            ScopedPlacementCursor cursor = new ScopedPlacementCursor(transformed, scope, transformed);
            PlacementBounds bounds = PlacementBounds.at(
                projection.getOriginX() + (int) scope.offsetX(),
                projection.getOriginY() + (int) scope.offsetY(),
                projection.getOriginZ() + (int) scope.offsetZ(),
                cursor.getDimensions().getSizeX(),
                cursor.getDimensions().getSizeY(),
                cursor.getDimensions().getSizeZ());
            if (projection.getBounds() == null) {
                projection.setBounds(bounds);
                markDirty(projectionId);
            }
            // 区块可用性不在这里判：缺列不是「拒绝受理」的理由，而是「还没轮到」——执行器会用
            // PlacementChunkGate 把整个足迹备齐再动手。1.7.10 的视距装不下 501×92×501 的投影
            // （实机那份是 1024 列、玩家周围只有 625 列），在这里一票否决等于巨构永远放不下。
            // 适配器取一次并显式传给两处（托管端口与执行器）：同一份作业必须用同一个模式口径，
            // 靠"工厂返回单例"来保证只是巧合。
            final PlacementModeAdapter modeAdapter = PlacementModeAdapterFactory.forPlayer(player);
            final long batchId = request.getRequestId();
            // 运行身份在这里分配一次，随后交给执行器（实时读数）、受理帧与终态回调（终态回执）——
            // 同一个不可变对象一路传下去，避免在几个地方各自组装出"看起来一样"的身份。
            // batchId 只继续充当幂等键，两者不是同一件事（见 RunIdentity 的说明）
            final RunIdentity identity = new RunIdentity(
                EPOCH, projectionId, Operation.BUILD.getCode(), allocateAttempt());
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
                        BuildJob active = (BuildJob) jobs.get(Long.valueOf(target.getId()));
                        long revision = active.demand.revision();
                        return escrowForSegment(target, required,
                            (sourcePlayer, missing) -> {
                                PlacementModeAdapter.Escrow provided = MaterialSources.provide(sourcePlayer, missing);
                                return provided != null ? provided : modeAdapter.escrowMaterials(sourcePlayer, missing);
                            }, player, value -> persist(value, "committing automatic replenishment"),
                            () -> projections.get(Long.valueOf(target.getId())) == target
                                && jobs.get(Long.valueOf(target.getId())) == active
                                && active.demand.revision() == revision);
                    }
                },
                new ProjectionSettled() {

                    @Override
                    public void settled(Status status, RunPhase phase, long placedBlocks, ResultDetail detail) {
                        onBuildSettled(player, projectionId, status, phase, placedBlocks, detail, state, identity);
                    }
                });
            // 受理成立即把作业入表：BUILD 2B 不再持有溢出账本，也就没有"回滚依据建不出来"这条拒绝理由。
            // 下面 catch 里的 SERVER_STORAGE_UNAVAILABLE 服务的是受理落盘失败（文案指向服务端存储，
            // 而不是"蓝图无效"，否则玩家会反复缩小蓝图重试）。
            jobs.put(Long.valueOf(projectionId), job);
            long previousBatchId = projection.getLastBuildRequestId();
            projection.setLastBuildRequestId(request.getRequestId());
            boolean previouslyAccepted = projection.isBuildAccepted();
            projection.setBuildAccepted(true);
            projection.setState(ProjectionState.BUILDING);
            if (!persist(projection, "accepting fill " + request.getRequestId())) {
                // 回退必须是**整份**的：只退 state 不退幂等键会留下部分提交——
                // 磁盘上没有这次填充，内存里却记着"这个批次已经受理过"
                jobs.remove(Long.valueOf(projectionId));
                job.releaseResources();
                // **恢复进入前的状态**，而不是硬写 MARKED：可填充档位现在包含「已完成」，被拒绝的补建
                // 若把内存降级成 MARKED 而盘上仍是 COMPLETE，就制造了一次状态分叉——玩家只看到
                // 「服务端存储不可用」，投影却悄悄掉了一档。
                projection.setBuildAccepted(previouslyAccepted);
                projection.setState(state);
                projection.setLastBuildRequestId(previousBatchId);
                receiptQuietly(sink, operationReceipt(Operation.BUILD, Status.SERVER_STORAGE_UNAVAILABLE, projectionId));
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
                Operation.BUILD, Status.SUCCESS, projectionId, identity, observations.tick()));
            broadcastView();
        } catch (StackOverflowError failure) {
            QzArchitect.LOG.warn("Rejected fill for projection " + projectionId + ": decoding blew the stack", failure);
            receiptQuietly(sink, operationReceipt(Operation.BUILD, Status.MALFORMED_BLUEPRINT, projectionId));
        } catch (IOException | RuntimeException | LinkageError failure) {
            // 执行资源建不出来（IOException）与完整范围越界（IllegalArgumentException）都在这里收口：
            // 前者是服务端存储问题，后者是投影自己的参数问题，两者的玩家动作完全不同
            if (failure instanceof IllegalArgumentException) {
                receiptQuietly(sink, operationReceipt(Operation.BUILD, Status.OUT_OF_BOUNDS, projectionId));
                return;
            }
            QzArchitect.LOG.error("Rejected fill for projection " + projectionId, failure);
            receiptQuietly(sink, operationReceipt(Operation.BUILD, Status.SERVER_STORAGE_UNAVAILABLE, projectionId));
        }
    }

    /**
     * 取消投影：投影消失，<b>世界里一个方块都不动</b>（不变量 P4）。
     *
     * <p>建造进行中取消时，先停止新安装，等待未决收费单元结算；世界现场始终保留。
     * P2 中间态仍沿用删档并销毁最终余额的取消语义，向玩家交付余额归 P6。</p>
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
        if (!abortInFlight(projection, () -> cancelProjection(player, projection, sink))) {
            return;
        }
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
        cancelBudget(projection.getId());
        projections.remove(Long.valueOf(projection.getId()));
        // 投影已经不存在：它的运行记录随之失效（视图不会再列出它，查询也没有对象可归属）
        runRecords.remove(Long.valueOf(projection.getId()));
        forgetSupplies(projection.getId());
        // 已删档必须同时清 dirty，否则周期保存会把它写回来
        dirtyProjections.remove(Long.valueOf(projection.getId()));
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
        if (!abortInFlight(projection, () -> reedit(player, projection, sink))) {
            return;
        }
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
            PlacementScope scope = resolveScope(transformed.getDimensions());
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
            if (!abortInFlight(projection, () -> remove(player, projection, sink))) {
                return;
            }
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
                    public void settled(Status status, RunPhase phase, long changedBlocks, ResultDetail detail) {
                        onRemovalSettled(player, projectionId, status, changedBlocks, detail, identity);
                    }
                });
            jobs.put(Long.valueOf(projectionId), job);
            ProjectionState previous = projection.getState();
            projection.setState(ProjectionState.REMOVING);
            if (!persist(projection, "accepting a removal")) {
                // 回退必须整份：只退 jobs 会把"移除中"留在磁盘上，重启后装载逻辑无从判断它是否还在跑
                jobs.remove(Long.valueOf(projectionId));
                job.releaseResources();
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
            PlacementScope sourceScope = resolveScope(sourceTransformed.getDimensions());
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
            final LayerOrder targetLayer = projection.getLayer();
            TransformedPlacementCursor targetTransformed = new TransformedPlacementCursor(
                blueprint, targetTransform, stateAdapter);
            PlacementScope targetScope = resolveScope(targetTransformed.getDimensions());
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
            if (!abortInFlight(projection, () -> move(player, projection, request, sink))) {
                return;
            }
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
                    public void settled(Status status, RunPhase phase, long movedBlocks, ResultDetail detail) {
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
                job.releaseResources();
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
        LayerOrder layer,
        PlacementBounds targetBounds,
        ProjectionState previousState,
        RunIdentity identity) {
        ProjectionJob job = jobs.remove(Long.valueOf(projectionId));
        if (job != null) {
            job.releaseResources();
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
            job.releaseResources();
        }
        Projection projection = projections.get(Long.valueOf(projectionId));
        if (projection == null || projection.getState() != ProjectionState.REMOVING) {
            return;
        }
        if (status == Status.SUCCESS && ProjectionStore.delete(worldDirectory, projectionId)) {
            cancelBudget(projectionId);
            projections.remove(Long.valueOf(projectionId));
            // 投影已经不存在了：它的运行记录随之失效（视图不会再列出它，查询也没有对象可归属）
            runRecords.remove(Long.valueOf(projectionId));
            forgetSupplies(projectionId);
            dirtyProjections.remove(Long.valueOf(projectionId));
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
    private boolean abortInFlight(Projection projection, Runnable afterSettlement) {
        forgetSupplies(projection.getId());
        Long id = Long.valueOf(projection.getId());
        ProjectionJob running = jobs.get(id);
        if (running == null) {
            return true;
        }
        if (running instanceof BuildJob) {
            BuildJob build = (BuildJob) running;
            build.abortWithoutRollback();
            if (build.stage != BuildJob.Stage.DONE) {
                pendingTakeovers.put(id, afterSettlement);
                return false;
            }
        }
        jobs.remove(id);
        QzArchitect.LOG.warn("Projection " + projection.getId() + " had an in-flight job ("
            + running.getClass().getSimpleName() + ", scope " + running.scopeDescription()
            + ", request " + running.requestId() + ") aborted by a new operation");
        // 接管也要给出这次运行的**终态相位**（§6.1 / M9）：BUILD 保留现场，因此判据是"本 run 是否已开工"
        //（Q20：首个世界 API 调用点之前置真的单调事实）——未开工 = CANCELLED，已开工 = INTERRUPTED。
        // 相位写进 RunRecord，随广播视图下发，玩家因此能答出"上一次是怎么结束的"；**不额外发明终态回执**
        //（"接管不发终态回执"是既有裁定，保留）。
        RunPhase takeoverPhase = null;
        if (running instanceof BuildJob) {
            takeoverPhase = ((BuildJob) running).abortPhase();
        }
        RollbackNotice notice = running.abortForTakeover();
        running.releaseResources();
        if (takeoverPhase != null) {
            RunRecord record = runRecords.get(Long.valueOf(projection.getId()));
            if (record != null) {
                Status takeoverStatus = record.outcome == null ? Status.SUCCESS : record.outcome.getStatus();
                ResultDetail takeoverDetail = record.outcome == null
                    ? ResultDetail.none() : record.outcome.getDetail();
                RunCounters takeoverCounters = ((BuildJob) running).counters();
                record.outcome = new RunOutcome(
                    record.identity, takeoverPhase, takeoverStatus, takeoverDetail, takeoverCounters);
            }
        }
        if (notice != null && !RollbackNoticeStore.append(worldDirectory, notice)) {
            // 留痕写不进去 = 玩家收不到告知（属静默数据变更），与停机留痕同一条口径
            // 无法保留跨会话提示：告知存储本身失败时也必须可见（§10.1），不能静默丢
            QzArchitect.LOG.error("Could not persist the abort job result notice under " + worldDirectory
                + "; cannot keep the cross-session notice for the affected player");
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
        return true;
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
        RunPhase phase,
        long placedBlocks,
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
            job.releaseResources();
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
        // 终态相位由执行器给出（COMPLETE_WITH_SKIPS / PARTIAL_ERROR / INTERRUPTED 都有真实产生点）。
        // 注册表只做一致性校验：相位必须是终态，且不得与状态自相矛盾（成功状态配失败相位）。
        if (!phase.isTerminal()) {
            QzArchitect.LOG.error("Blueprint build for projection " + projectionId
                + " reported a non-terminal phase " + phase + "; recording it as FAILED");
            phase = status == Status.SUCCESS ? RunPhase.DONE : RunPhase.FAILED;
        }
        boolean successStatus = status == Status.SUCCESS || status == Status.NOTHING_PLACEABLE;
        boolean successPhase = phase == RunPhase.DONE || phase == RunPhase.COMPLETE_WITH_SKIPS;
        if (successStatus != successPhase) {
            QzArchitect.LOG.error("Blueprint build for projection " + projectionId + " settled as " + status
                + " with contradicting phase " + phase + "; the phase follows the status");
            phase = successStatus ? RunPhase.DONE : RunPhase.FAILED;
        }
        RunWarnings warnings = finalSnapshot != null ? finalSnapshot.getWarnings() : RunWarnings.none();
        String storageFailure = storageFailures.get(Long.valueOf(projectionId));
        if (storageFailure != null) {
            warnings = warnings.withStorageFailure(storageFailure);
            // Q16 / Q17：终态保存不可靠必须在终态回执**和跨会话告知**里都明确标出，不得只写日志。
            // 处置结论恒为 Kind.NONE（无世界处置事件），只携持久化健康事实——绝不借用"已还原"或
            // "中断未回滚"任何一类。**它同时服务成功与失败两种终态**：BUILD 失败同样保留现场、
            // 不回滚，因此这里不能写"安装已完成"这类只对成功成立的话（文案按此订正，见
            // appendStorageFailureNotice 与 notice_no_disposition 词条）。
            appendStorageFailureNotice(player, projection, phase, placedBlocks, storageFailure);
        }
        RunOutcome outcome = new RunOutcome(
            identity,
            phase,
            status,
            detail,
            finalSnapshot != null ? finalSnapshot.getCounters() : RunCounters.unknown(),
            warnings);
        recordOutcome(projectionId, outcome);
        broadcastView();
        notifySettled(player, Operation.BUILD, projectionId, status, detail, outcome);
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
        String storageFailure = storageFailures.get(Long.valueOf(identity.getProjectionId()));
        return new RunOutcome(
            identity,
            status == Status.SUCCESS ? RunPhase.DONE : RunPhase.FAILED,
            status,
            detail,
            // 移除 / 移动没有材料件数账：报未知而不是编一个 0
            RunCounters.unknown(),
            storageFailure == null
                ? RunWarnings.none()
                : RunWarnings.none().withStorageFailure(storageFailure));
    }

    private void notifySettled(EntityPlayerMP player, Operation operation, long projectionId,
        Status status, ResultDetail detail, RunOutcome outcome) {
        try {
            effectiveTerminalReceipt().send(player, outcome == null
                ? Receipt.settled(operation, status, projectionId, detail)
                // 终态同样是生命周期事件：带同源序号，客户端才能判断"这份清单是否比这次结束更新"
                : new Receipt(operation, outcome.getStatus(), projectionId,
                    operation == Operation.BUILD && projections.containsKey(Long.valueOf(projectionId))
                        ? projections.get(Long.valueOf(projectionId)).getLastBuildRequestId() : 0L,
                    outcome.getDetail(), outcome.getIdentity(), outcome, true, observations.tick()));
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
     * @return 该投影的世界范围；服务端算不出这份范围时为 null（<b>当前格式下 bounds 未知</b>：
     *         蓝图读不回来 / 受理时未算出，与旧档无关），客户端因此不画框，但读数照旧下发——
     *         投影是玩家资产，看不见框不等于可以把它从列表里抹掉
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

    private List<SupplySnapshot> supplySnapshots(long projectionId, long revision) {
        List<SupplySnapshot> result = new ArrayList<SupplySnapshot>();
        java.util.EnumMap<SupplyMode, SupplyRun> records = supplyRecords.get(Long.valueOf(projectionId));
        if (records == null) return result;
        for (SupplyRun run : records.values()) {
            RunSnapshot snapshot = run.outcome != null ? null : new RunSnapshot(run.identity,
                RunPhase.PREPARING, ProgressStage.PREFLIGHT, -1L, 0L, 0L, RunWait.NONE, 0L,
                new RunCounters(0L, 0L, 0L, 0L, 0L, run.supplied), ResultDetail.none(), revision);
            result.add(new SupplySnapshot(run.mode, run.requestId, run.identity, snapshot, run.outcome));
        }
        return result;
    }

    private ProjectionReadout readoutOf(Projection projection, long revision) {
        ProjectionJob active = jobs.get(Long.valueOf(projection.getId()));
        BuildJob preparation = demandPreparations.get(Long.valueOf(projection.getId()));
        PendingMaterialDemand pendingDemand = active instanceof BuildJob ? ((BuildJob) active).demand
            : preparation == null ? null : preparation.demand;
        DemandStatus demandStatus = pendingDemand == null ? DemandStatus.UNKNOWN
            : pendingDemand.isComplete() ? DemandStatus.VALID : DemandStatus.PREPARING;
        Map<MaterialKey, Long> demand = pendingDemand == null ? Collections.<MaterialKey, Long>emptyMap()
            : pendingDemand.amounts();
        MaterialManifest manifest = projection.getManifest();
        BudgetSnapshot budget = projection.getBudget();
        MaterialBuffer buffer = projection.getBuffer();
        List<ProjectionReadout.MaterialLine> lines =
            new ArrayList<ProjectionReadout.MaterialLine>(manifest.size() + buffer.size());
        boolean truncated = false;
        if (!manifest.isEmpty() || !buffer.isEmpty() || !demand.isEmpty() || !projection.getSuppliedTotals().isEmpty()) {
            Set<MaterialKey> keys = new LinkedHashSet<MaterialKey>(demand.keySet());
            keys.addAll(projection.getSuppliedTotals().keySet());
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
                    demand.getOrDefault(key, Long.valueOf(0L)).longValue(),
                    buffer.amountOf(key),
                    budget.getStatus() == BudgetStatus.UNKNOWN ? 0L : manifest.needOf(key),
                    budget.getStatus() == BudgetStatus.VALID ? manifest.needOf(key) : 0L,
                    projection.getSuppliedTotals().getOrDefault(key, Long.valueOf(0L)).longValue(),
                    SupplyMode.REPLENISH.missing(0L, 0L,
                        demand.getOrDefault(key, Long.valueOf(0L)).longValue(), buffer.amountOf(key)),
                    0L));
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
            projection.getDone(),
            projection.getTotal(),
            truncated,
            lines,
            run,
            outcome,
            identity,
            true,
            null,
            0L,
            budget.getStatus(),
            budget.getGeneration(),
            budget.getScannedPrefix(),
            budget.getExpectedVolume(), demandStatus, supplySnapshots(projection.getId(), revision), projection.getLayer());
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
            && (operation == Operation.BUILD || operation == Operation.REMOVE || operation == Operation.MOVE)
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
     * 全域尺寸只认服务端解码与变换结果；所有入口共用此边界，不再从层参数裁切。
     * 层序只决定未来执行顺序，不改变需要验证的完整世界范围。
     */
    private static PlacementScope resolveScope(TransformedDimensions dimensions) {
        return PlacementScope.full(dimensions.getSizeX(), dimensions.getSizeY(), dimensions.getSizeZ());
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
        mutate(() -> tickNow(event));
    }

    private void tickNow(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.START) {
            return;
        }
        // H6：周期保存按 {@link #DIRTY_FLUSH_PERIOD_TICKS} 的节拍调度（Q16 裁定 20 tick），
        // **不是每 tick、更不是每段一份完整 encode + 写盘**；到期 dirty 保存必须先于 jobs 早退——
        // 否则"作业已结束、jobs 已空但仍有 dirty 未落盘"这条路径永远走不到（旧实现 jobs.isEmpty()
        // 整方法早退的漏洞）。每次最多完整保存一份投影，把主线程被一次 flush 占用的时间钉在
        // "一份投影"上有界；失败的保留 dirty 并移到队尾，下个节拍再试。
        // 已登记降级：完整 encode + 磁盘写仍在主线程、不可中断，因此这里不声称"deadline 已有硬上界"。
        ticksSinceDirtyFlush++;
        if (ticksSinceDirtyFlush >= DIRTY_FLUSH_PERIOD_TICKS) {
            ticksSinceDirtyFlush = 0;
            flushDirty();
        }
        advanceSupplies();
        int workers = jobs.size() + budgets.size();
        if (workers == 0) {
            return;
        }
        long share = Math.max(MIN_STAGE_BUDGET_NANOS, STAGE_BUDGET_NANOS / workers);
        for (ProjectionJob job : new ArrayList<ProjectionJob>(jobs.values())) {
            job.setStageBudgetNanos(share);
            job.step();
            if (job instanceof BuildJob && ((BuildJob) job).stage == BuildJob.Stage.DONE) {
                Runnable continuation = pendingTakeovers.remove(Long.valueOf(job.requestId()));
                if (continuation != null) {
                    Projection projection = projections.get(Long.valueOf(job.requestId()));
                    if (projection != null && abortInFlight(projection, continuation)) {
                        continuation.run();
                    }
                }
            }
        }
        advanceBudgets(share);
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
     * 停机：让每份在途作业按自己的中止语义收尾，并把结果留痕到世界目录。
     *
     * <p>MOVE / REMOVE 中止时同步回滚；<b>BUILD 保留现场、不回滚</b>（H1），只释放未开工预留并丢弃
     * 段状态。中止本身只写日志，而发起作业的玩家此刻多半已经离线；留痕在玩家下次登录时按名字匹配告知
     * （见 {@link #onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent)}），否则玩家只会看到世界变了样
     * 却不知道原因。</p>
     */
    public void onServerStopping() {
        mutate(() -> stopNow());
    }

    private void stopNow() {
        for (ProjectionJob job : new ArrayList<ProjectionJob>(jobs.values())) {
            rollbackOnServerStop(job);
        }
        jobs.clear();
        pendingTakeovers.clear();
        clearBudgets();
        // BUILD 的同步结算已结束；预算部分表与前缀也在停机时共同 checkpoint。
        for (Long id : new ArrayList<Long>(dirtyProjections)) {
            Projection projection = projections.get(id);
            if (projection != null) {
                persist(projection, "checkpointing independent budget progress on stop");
            }
        }
        // 停机同样是世界会话的终点。**同步恢复必须先照旧跑完**，再清运行记录——
        // 为了清理而提前跳过恢复契约，会把"回滚过"这件事从世界上抹掉。
        runRecords.clear();
        clearSupplies();
        // 停机结算回调也可能重入；终态之后丢弃这些旧会话动作。
        materialChanges.clear();
    }

    /**
     * 停机时中止一份在途作业：MOVE / REMOVE 同步回滚，BUILD 保留现场（不回滚），并统一留痕。
     *
     * <p>中止本身只写日志，而发起作业的玩家此刻多半已经离线；留痕在玩家下次登录时按名字匹配告知
     * （见 {@link #onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent)}），否则玩家只会看到世界变了样
     * 却不知道原因。</p>
     *
     * <p><b>投影不随停机消亡</b>（不变量 P1）：状态退回"待填充"——MOVE / REMOVE 的世界已被同步回滚，
     * BUILD 的已写现场则原样保留；玩家下次登录看到的是同一份投影，可以重新填充，而不是一份"建造中"
     * 却永远不会再动的僵尸投影。</p>
     */
    private void rollbackOnServerStop(ProjectionJob job) {
        File directory = job.worldDirectory();
        RollbackNotice notice = null;
        try {
            notice = job.rollbackImmediatelyForServerStop();
        } catch (RuntimeException | LinkageError failure) {
            notice = incompleteStopNotice(job, failure);
        } finally {
            job.releaseResources();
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
            // 无法保留跨会话提示：告知存储本身失败时也必须可见（§10.1），不能静默丢
            QzArchitect.LOG.error("Could not persist the server-stop job result notice under " + directory
                + "; cannot keep the cross-session notice for the affected player");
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
                    QzArchitect.LOG.error("Could not keep the undelivered job result notice for the next"
                        + " login; cannot keep the cross-session notice for "
                        + player.getCommandSenderName());
                }
            }
        }
        // 登录即同步一次投影视图：投影跨会话持久（不变量 P1），客户端刚上线时本地没有任何投影读数，
        // 而它需要立刻知道"世界上还有哪些我（或别人）标记过的投影"
        BlueprintPlacementNetwork.sendView(player, buildView());
    }

    /**
     * 终态保存不可靠时的跨会话结果告知（Q17 泛化载体的第二个真实产生点）。
     *
     * <p>{@link RollbackNotice.Kind#NONE} 是"本次没有任何世界处置事件"的显式存在标记，告知只携持久化
     * 健康事实。这正是 Q16 要求的"终态保存失败必须在终态回执和跨会话告知明确标出持久化不可靠"里的
     * 跨会话一半。</p>
     *
     * <p><b>它对成功与失败两种终态都发</b>（调用点只看 {@code storageFailure} 是否存在）：BUILD 失败
     * 同样保留现场、不回滚，所以文案里不得出现"安装已完成"这类只对成功成立的断言——词条
     * {@code qz_architect.placement.rollback.notice_no_disposition} 因此用中性措辞（"作业已结束、
     * 未发生世界回滚"）。{@code phase} 原样落盘，供登录侧文案与排查使用。</p>
     */
    private void appendStorageFailureNotice(
        EntityPlayerMP player,
        Projection projection,
        RunPhase phase,
        long placedBlocks,
        String storageFailure) {
        PlacementBounds bounds = projection.getBounds();
        RollbackNotice notice = new RollbackNotice(
            player.getCommandSenderName(),
            projection.getDimension(),
            bounds == null ? projection.getOriginX() : bounds.minX(),
            bounds == null ? projection.getOriginY() : bounds.minY(),
            bounds == null ? projection.getOriginZ() : bounds.minZ(),
            bounds == null ? projection.getOriginX() : bounds.maxX(),
            bounds == null ? projection.getOriginY() : bounds.maxY(),
            bounds == null ? projection.getOriginZ() : bounds.maxZ(),
            placedBlocks,
            RollbackNotice.Kind.NONE,
            Operation.BUILD,
            phase,
            storageFailure,
            System.currentTimeMillis());
        if (!RollbackNoticeStore.append(worldDirectory, notice)) {
            QzArchitect.LOG.error("Could not persist the job result notice of projection "
                + projection.getId() + " after its terminal save failed; cannot keep the cross-session"
                + " notice about the unreliable persistence");
        }
    }

    /**
     * 单条作业结果告知的投递（文案里带维度与作用域 AABB，见 {@link #onPlayerLoggedIn}）。
     *
     * <p><b>每种世界处置各用各的文案</b>（Q17）：MOVE / REMOVE 的"已还原 / 回滚不完整"两键原义不变；
     * 中断未回滚单独一键，绝不借用"已还原"；没有世界处置事件（{@link RollbackNotice.Kind#NONE}）时
     * 走"作业已结束、未回滚"那一键（<b>中性措辞</b>：Kind.NONE 的产生点同时覆盖成功与失败两种终态，
     * 不能断言"安装已完成"），<b>绝不</b>落到"已回滚"文案（那会输出假话）。
     * {@code storageFailure} 非空时额外补一条"持久化不可靠"的独立提示——告知文字不掩盖存储故障。</p>
     */
    private static void deliverRollbackNotice(EntityPlayerMP player, RollbackNotice notice) {
        String key;
        switch (notice.getKind()) {
            case ROLLBACK_INCOMPLETE:
                key = "qz_architect.placement.rollback.notice_incomplete";
                break;
            case INTERRUPTED_NOT_ROLLED_BACK:
                key = "qz_architect.placement.rollback.notice_interrupted";
                break;
            case ROLLBACK_COMPLETE:
                key = "qz_architect.placement.rollback.notice";
                break;
            case NONE:
                // Kind.NONE = 没有任何世界处置事件（只携持久化健康事实）：绝不能走"已回滚"文案，
                // 那会输出"世界已回滚"的假话。与 deliverRollbackNotice 的 javadoc 同刀修正。
                key = "qz_architect.placement.rollback.notice_no_disposition";
                break;
            default:
                key = "qz_architect.placement.rollback.notice";
                break;
        }
        player.addChatComponentMessage(new ChatComponentTranslation(
            key,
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
        if (notice.getStorageFailure() != null) {
            // 终态保存不可靠必须明确告知，不能只写日志（§10.1 / Q16）
            player.addChatComponentMessage(new ChatComponentTranslation(
                "qz_architect.placement.rollback.notice_storage",
                notice.getStorageFailure()));
        }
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
     * <p>三个作业各自的内部相位（BUILD 的六个段级子相位 + {@code DONE} 哨兵、MOVE/REMOVE 自己的阶段）
     * 都投影到这张表上，客户端因此不必知道每种作业自己的相位名。{@link BlueprintJobStage#TRANSFERRING} 当前没有放置侧产生点，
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
                //（与 BuildJob.progressStageOf 同一条做法：段级子相位 → 跨端阶段同样显式列全）
                throw new IllegalStateException("Unmapped blueprint job stage: " + stage);
        }
    }

    /**
     * 结果码 → 终止语义。相位 {@code DONE} 只负责「结束了」，方式由这张映射定；
     * 取消与停机放弃在统一终态上同为 {@code CANCELLED}，但语义不同（见 {@link Settlement}）。
     */
    static Settlement settlementOf(Status status) {
        // Q1：NOTHING_PLACEABLE 是"这一轮没有要放的东西"（零变更），归 DONE 而不是 FAILED；
        // 不新增 Settlement 取值——"无变更成功"就是成功。
        return status == Status.SUCCESS || status == Status.NOTHING_PLACEABLE
            ? Settlement.SUCCESS
            : Settlement.FAILURE;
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

        /**
         * 释放本作业持有的资源（<b>中性名</b>，Q4）。
         *
         * <p>名字此前描述的是 BUILD 的旧事务语义（关闭回滚账本），而 MOVE/REMOVE 也实现它、且它们
         * 保留账本。改名只改名字与注释，<b>行为一字不动</b>：BUILD 释放活动窗口与运行期预留，
         * MOVE/REMOVE 仍释放各自的 {@code originals} 账本。</p>
         */
        void releaseResources();

        /** @return 作业的请求 id（停机日志用） */
        long requestId();

        /** @return 作用域的可读描述（停机日志用） */
        String scopeDescription();

        /**
         * 停机时的同步中止：MOVE / REMOVE 同步回滚，<b>BUILD 保留现场（不回滚）</b>。
         *
         * @return 需要留给玩家的结果告知；没有可告知的世界处置时为 null
         */
        RollbackNotice rollbackImmediatelyForServerStop();

        /** @return 停机中止 / 回滚不完整时的留痕；BUILD 恒为 null（它不回滚） */
        RollbackNotice incompleteRollbackNotice();

        /** @return 该作业所在世界的存档目录（停机留痕落在其下的 qz_architect/） */
        File worldDirectory();
    }

    /**
     * 一次运行的终态端口。
     *
     * <p><b>终态相位由执行器给出</b>（§6.1 / M9）：注册表只做一致性校验（相位必须是终态、相位与状态
     * 不矛盾），不再自行从 {@link Status} 反推——那会把 {@code COMPLETE_WITH_SKIPS} / {@code PARTIAL_ERROR}
     * / {@code INTERRUPTED} 这三族真实结论压成"成功或失败"。</p>
     */
    interface ProjectionSettled {

        /**
         * @param status       原始终态码（不覆盖首失败原载荷）
         * @param phase        终态相位（{@link RunPhase#isTerminal()} 必须为真）
         * @param placedBlocks 本 run 即时确认安装成功的格数（已放置的现场读数）
         * @param detail       首失败原载荷；无失败时为 {@link ResultDetail#none()}
         */
        void settled(Status status, RunPhase phase, long placedBlocks, ResultDetail detail);
    }

    /**
     * 材料托管端口：本段需求要等段内 PREFLIGHT 扫完才全知，差额因此在那时搬进容器。
     *
     * <p>端口由受理点（{@code fill}）提供而不是执行器自己做。H6 之后它只负责搬运 + 标 dirty，
     * <b>不再负责立即落盘</b>：已批准的持久化防线降级把落盘交给周期节拍与终态尝试保存，
     * 代价（断电可能三方分叉）与查询出口见 {@code escrowForSegment} 与 {@code flushDirty}。</p>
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
            EntityPlayerMP player, Map<MaterialKey, Long> missing);
    }

    /** 落盘入口：生产实现写世界存档目录；用例可注入恒定失败以覆盖撤销分支。 */
    interface PersistSink {

        boolean persist(Projection projection);
    }

    /**
     * 把本段差额材料搬进容器并标 dirty（H6 已批准的持久化防线降级）。
     *
     * <p><b>为什么不再"托管与落盘一起成败"</b>：本批撤销了"每次托管立即落盘、失败就撤销搬运"的保障，
     * 改成运行期守恒 + 周期合并 + 终态尝试保存 + 可查询故障。代价如实登记：普通保存失败或断电可能造成
     * 世界、背包、投影磁盘三方分叉，不承诺三方原子，也不引入 WAL/SaveFence。但<b>来源搬运本身不成立</b>
     * （来源不足 / 平台判 insufficient）时，来源侧仍必须保持调用前状态——那条 undo 保留。</p>
     *
     * <p>抽成静态方法是为了让这条分支可被仓内用例直接驱动：生产侧的 {@code fill} 在纯 JVM 里走不到托管
     * （逐格状态解析要方块注册表），而"差额搬运 + 标 dirty"本身与注册表无关。</p>
     *
     * @param projection 目标投影（容器与清单都在它身上）
     * @param required   本段需求（按身份聚合）
     * @param provider   材料来源（默认物品栏语义，或扩展点接管的来源）
     * @param player     发起填充的玩家
     * @return null 表示托管成立；否则是让本次填充失败的状态码
     */
    static Status escrowForSegment(Projection projection, MaterialRequirements required,
        MaterialProvider provider, EntityPlayerMP player, PersistSink persistence,
        java.util.function.BooleanSupplier current) {
        Map<MaterialKey, Long> missing = new LinkedHashMap<MaterialKey, Long>();
        for (MaterialRequirements.Entry entry : required.entries()) {
            MaterialKey key = MaterialIdentities.keyOf(entry.getRequirement());
            long gap = SupplyMode.REPLENISH.missing(0L, 0L, entry.getCount(), projection.getBuffer().amountOf(key));
            if (gap > 0L) missing.put(key, Long.valueOf(gap));
        }
        return commitSupply(projection, missing, provider, player, persistence, current);
    }

    /** 来源只扣来源；S/B 同笔提交，保存失败撤销两边，合法 partial 保留。 */
    private static Status commitSupply(Projection projection, Map<MaterialKey, Long> missing,
        MaterialProvider provider, EntityPlayerMP player, PersistSink persistence,
        java.util.function.BooleanSupplier current) {
        if (!current.getAsBoolean()) return Status.PROJECTION_NOT_FOUND;
        if (missing.isEmpty()) return null;
        PlacementModeAdapter.Escrow receipt = null;
        Projection.SupplyCredit credit = null;
        try {
            receipt = provider.provide(player, Collections.unmodifiableMap(missing));
            receipt.validateAgainst(missing);
            if (!current.getAsBoolean()) {
                receipt.undo();
                return Status.PROJECTION_NOT_FOUND;
            }
            credit = projection.creditSupply(receipt.getTransferred());
            if (!persistence.persist(projection)) {
                credit.rollback();
                receipt.undo();
                return Status.SERVER_STORAGE_UNAVAILABLE;
            }
            credit.commit();
            return receipt.getVerdict().isSufficient() ? null : Status.NOT_ENOUGH_ITEMS;
        } catch (RuntimeException | LinkageError failure) {
            if (credit != null) credit.rollback();
            if (receipt != null) receipt.undo();
            throw failure;
        }
    }

    // 可见性为包内：同包用例（而非 private）：同包用例要驱动真实的建造阶段机（注入状态解析端口），
    // 才能在没有方块注册表的纯 JVM 里跑完整条流水线。生产代码只有 fill 一个构造点；
    static final class BuildJob implements ProjectionJob {

        /**
         * 建造的<b>段级子相位</b>（Q18 裁定）。
         *
         * <p>六个相位只在<b>一个有界轴向工作片内</b>循环：PREFLIGHT（段内准备）→ APPLY（写方块）→ FINALIZE
         * （恢复精确 metadata / TE）→ VERIFY（瞬时只读核对，漂移只记 warning）→ NOTIFY（尽力刷新）
         * → RELEASE（汇总、释放未开工预留、归还列），然后回 PREFLIGHT 处理下一段。</p>
         *
         * <p><b>为什么删掉了旧的两个成员与整条回滚链</b>：SNAPSHOT 拍的是全域 before-image，流式语义下
         * 没有真源；四个 {@code ROLLBACK_*} 是"失败还原世界"的实现，而 2B 的 BUILD 一律保留现场。统一
         * 阶段（{@link BlueprintJobStage}）的投影也随之收敛：整轮恒停在 {@code ENCODING}，段级回 PREFLIGHT
         * 不再产生"统一阶段回边"。{@code DONE} 只是本作业的内部哨兵，不参与相位投影。</p>
         */
        enum Stage {
            PREFLIGHT,
            APPLY,
            FINALIZE,
            VERIFY,
            NOTIFY,
            RELEASE,
            SETTLING,
            DONE;

            /** @return 是否是终态相位（只有 {@link #DONE}） */
            boolean isTerminalPhase() {
                return this == DONE;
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
        /** 区块闸门：BUILD 走活动窗口模式，逐列释放（理由见 PlacementChunkGate 的窗口入口）。 */
        private final PlacementChunkGate chunks;
        private final ScopedPlacementCursor cursor;
        private final PlacementStateResolver stateAdapter;
        /** 账本的方块身份解析（计账要用稳定注册名，见 {@link BlockIdentityResolver}）。 */
        private final BlockIdentityResolver blockIdentity;
        private final MinecraftTileEntityDataAdapter tileEntityAdapter;
        private final PlacementModeAdapter modeAdapter;
        private final PlacementItemCostResolver itemCostResolver;
        /** 材料托管端口（每段一次差额托管，见 {@link MaterialEscrow}）。 */
        private final MaterialEscrow escrow;
        /** 终态端口；生产侧接注册表（更新投影状态），用例侧接记录器（见 {@link ProjectionSettled}）。 */
        private final ProjectionSettled settled;

        /** 世界对齐段网格（纯几何，不解析权威 §3.1 之外的语义）。 */
        private final LayerSliceGrid segments;
        /** 本 run 组闭包窗口：普通薄片至多五列，低配置单格至多两列；与全域尺寸无关。 */
        private final int windowColumns;

        private Stage stage = Stage.PREFLIGHT;
        /** 迁移的唯一控制面：受理时 CREATED → SCANNING → ENCODING，整轮不再离开 ENCODING。 */
        private final JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        private Status failureStatus;
        /** 首个失败相位：只用于日志、首失败载荷与用例诊断。 */
        private Stage failureStage;
        private ResultDetail firstFailure;
        private long currentIndex = -1L;
        private boolean aborted;
        private Status settlementStatus;
        private RunPhase settlementPhase;
        private Stage settlementSource;
        private Unit activeUnit;
        private long stageBudgetNanos = STAGE_BUDGET_NANOS;
        private final CellWorkBudget workBudget = new CellWorkBudget();
        private long actionableSlots;
        /** 蓝图非空且世界已达成目标的格数（用于把"无事可做"与"蓝图本来没内容"分开）。 */
        private long matchedContentSlots;
        private long skippedGroups;
        private long driftedSlots;
        private long placedBlocks;
        /** 次生观测通道的限量样本（Q8）：条目数由 {@link RunWarnings#MAX_SAMPLES} 封顶。 */
        private final List<String> warningSamples = new ArrayList<String>();

        // ── 段状态（只活在当前段；RELEASE 丢弃） ────────────────────────────────────────────
        private long segmentOrdinal = SegmentGrid.ABSENT_SEGMENT;
        private WorldSegment segment;
        private long cellIndex;
        /** 0 = 非液体趟，1 = 液体趟（段内固体先、液体后）。 */
        private int pass;
        /** 仅保留当前有界段/有限组的未决凭据；结果提交即释放，不积累历史。 */
        private final Map<Long, PendingUnit> pendingUnits = new LinkedHashMap<Long, PendingUnit>();
        /** 本段 APPLY 已写方块、等待 FINALIZE 即时确认的格（域内索引）。 */
        private final Set<Long> appliedCells = new LinkedHashSet<Long>();
        /**
         * 本段触碰过的区块列键（{@link ChunkSupply#keyOf}）：RELEASE 时排序归还<b>全部已收敛闭包列</b>。
         *
         * <p>不记的话，床朝北摆（伙伴落在上一列）这类路径上重新登记的列永远不会再被释放——
         * 供给层的 outstandingDemands 随已处理列数增长，窗口有界性被破坏（见 releaseSegment）。</p>
         */
        private final Set<Long> touchedColumns = new LinkedHashSet<Long>();
        /** 本段需求（运行期结构，不持久化、不进 MaterialManifest、不进 ProjectionCodec）。 */
        private final PendingMaterialDemand demand = new PendingMaterialDemand();
        private MaterialRequirements segmentRequired = new MaterialRequirements();
        /** 本段已预留量（RELEASE / 终态释放）。 */
        private MaterialRequirements segmentReserved = new MaterialRequirements();
        /** 已完成的域内格数（= 已 RELEASE 段的格数和；只增不回退）。 */
        private long releasedSlots;

        // ── 材料 / 观测 ────────────────────────────────────────────────────────────────
        // 材料观测直接来自 MaterialBuffer 的原子扣/退款账，不另存可能分叉的计数。
        private Stage lastProgressStage;
        private long lastProgressSegment = SegmentGrid.ABSENT_SEGMENT;
        private boolean lastProgressWaiting;
        private int progressTicks;
        private boolean stalled;
        private boolean waiting;
        private long waitingSinceNanos;
        /**
         * Q20 的「已开工」判据：本 run 是否已在<b>首个可能改世界的 API 调用点</b>置真的单调事实。
         *
         * <p>置真时机在<b>调用之前</b>（调用可能抛异常，不能等成功返回）；run 级单调，{@code RELEASE}
         * 时<b>不</b>与安装单元 token 一起清空。未调用过 → {@code FAILED} / {@code CANCELLED}；调用过
         * （无论成败）→ {@code PARTIAL_ERROR} / {@code INTERRUPTED}。</p>
         */
        private boolean worldWriteEntered;

        enum Purpose { BUILD, PREPARE_DEMAND }
        private final Purpose purpose;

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
            ProjectionSettled settled) {
            this(player, projection, world, cursor, bounds, identity, observations, blockIdentity,
                stateAdapter, tileEntityAdapter, modeAdapter, itemCostResolver, escrow, settled, Purpose.BUILD);
        }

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
            ProjectionSettled settled, Purpose purpose) {
            this.purpose = purpose;
            this.player = player;
            this.projection = projection;
            this.world = world;
            this.bounds = bounds;
            this.identity = identity;
            this.observations = observations;
            this.blockIdentity = blockIdentity;
            this.cursor = cursor;
            this.stateAdapter = stateAdapter;
            this.tileEntityAdapter = tileEntityAdapter;
            this.modeAdapter = modeAdapter;
            this.itemCostResolver = itemCostResolver;
            this.escrow = escrow;
            this.settled = settled;
            // 片形状在本次运行构造时冻结，防止中途改变 ordinal/组归属。配置每 tick 仍生效，
            // 但本 run 的闭包 floor 保留到释放：普通薄片本列+四邻列至多5，低配置单格至多2。
            // 下一 run 按最新配置选择片形状，不能声称在途调低后立即只持有新上限的列。
            boolean singleCell = ServerPlacementConfig.getMaxResidentChunks() < 5;
            this.segments = new LayerSliceGrid(bounds, projection.getLayer(), singleCell);
            // 有限组均为相邻一对：普通片闭包只达本列及四个水平邻列，单格只达一个伙伴列。
            long footprintColumns =
                ((long) bounds.maxChunkX() - bounds.minChunkX() + 1L)
                    * ((long) bounds.maxChunkZ() - bounds.minChunkZ() + 1L);
            this.windowColumns = (int) Math.max(1L, Math.min(footprintColumns, singleCell ? 2L : 5L));
            this.chunks = PlacementChunkGate.openWindow(world, bounds, windowColumns);
            // **受理即建首段**：段游标从"尚无当前段"进入第 0 段。段网格由 bounds 推出，因此下标 0
            // 必然存在；此后每次 RELEASE 进入下一段（segmentOrdinal + 1）。
            enterSegment(0L);
            // 运行期组件跨 run 重置：reserved 是"本 run 当前活动段/组锁定但尚未开工"的占用，不是
            // 第二份资产，也不持久化。新 run 开始时清掉残留预留与上一轮 consumed，amounts 一字不动。
            if (purpose == Purpose.BUILD) projection.getBuffer().beginRun();
            // 受理：CREATED 不能直接到 ENCODING；受理时同步 CREATED -> SCANNING -> ENCODING。
            // 此后从首段 PREFLIGHT 到末段 RELEASE 一直停在 ENCODING（段级子相位自行循环）。
            lifecycle.advanceTo(BlueprintJobStage.SCANNING);
            lifecycle.advanceTo(BlueprintJobStage.ENCODING);
        }

        /** 写入本 tick 的时间预算（注册表按在途投影数均分后调用）。 */
        public void setStageBudgetNanos(long budgetNanos) {
            this.stageBudgetNanos = Math.max(MIN_STAGE_BUDGET_NANOS, budgetNanos);
        }

        /**
         * 立即中止推进，<b>保留已写入的现场</b>（不回滚）。
         *
         * <p>只请求停止新安装，未决凭据经后续 tick 判定后才释放预留、发布终态。</p>
         */
        public void abortWithoutRollback() {
            if (stage == Stage.DONE) {
                return;
            }
            aborted = true;
            beginSettlement(Status.SUCCESS, abortPhase());
        }


        /** @return 本次接管的终态相位（{@link RunPhase#INTERRUPTED} / {@link RunPhase#CANCELLED}） */
        RunPhase abortPhase() {
            return worldWriteEntered ? RunPhase.INTERRUPTED : RunPhase.CANCELLED;
        }

        @Override
        public RollbackNotice abortForTakeover() {
            // BUILD 2B 的接管：保留现场、不回滚，因此没有"回滚留痕"要对玩家说。
            // 终态相位与广播由注册表统一写入（见 abortInFlight）。
            abortWithoutRollback();
            return null;
        }

        /** 释放本作业持有的资源（中性名；BUILD 没有账本，只有窗口列与运行期预留）。 */
        public void releaseResources() {
            if (!pendingUnits.isEmpty()) {
                return;
            }
            releaseAllReservations();
            try {
                chunks.releaseAll();
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.warn("Could not release the blueprint activity window", failure);
            }
        }

        public void step() {
            workBudget.start(stageBudgetNanos);
            try {
                if (stage == Stage.DONE || (purpose == Purpose.PREPARE_DEMAND && demand.isComplete())) {
                    return;
                }
                if (stage == Stage.SETTLING) {
                    chunks.advance(false);
                    advanceSettlement(false);
                    publishProgress();
                    return;
                }
                // 区块供给每 tick 恰好推进一次（限额按 tick 计）。BUILD 只有前向侧，没有恢复侧。
                chunks.advance(false);
                if (stage != Stage.DONE) {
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
                fail(Status.PLACEMENT_FAILED, failure);
            } catch (RuntimeException | LinkageError failure) {
                fail(rejectionStatus(failure), failure);
            }
        }

        private void advanceStage() throws IOException {
            if (stage == Stage.DONE) {
                return;
            }
            Stage entered = stage;
            do {
                stalled = false;
                advanceStageOnce();
            } while (stage == entered && !stalled && workBudget.hasTimeLeft());
        }

        private void advanceStageOnce() throws IOException {
            switch (stage) {
                case PREFLIGHT:
                    prepareSegment(PREFLIGHT_PER_TICK);
                    return;
                case APPLY:
                    applySegment(APPLY_PER_TICK);
                    return;
                case FINALIZE:
                    finalizeSegment(APPLY_PER_TICK);
                    return;
                case VERIFY:
                    checkSegment(VERIFY_PER_TICK);
                    return;
                case NOTIFY:
                    notifySegment(NOTIFY_PER_TICK);
                    return;
                case RELEASE:
                    releaseSegment();
                    return;
                case SETTLING:
                    advanceSettlement(false);
                    return;
                case DONE:
                    return;
                default:
                    throw new AssertionError(stage);
            }
        }

        // ── 段游标 ─────────────────────────────────────────────────────────────────────

        /** @return 段序号 {@code next} 是否存在（段网格由 bounds 推出，因此下标即有效段） */
        private boolean hasSegment(long next) {
            return next >= 0L && next < segments.sliceCount();
        }

        private void enterSegment(long ordinal) {
            segmentOrdinal = ordinal;
            segment = segments.slice(ordinal);
            cellIndex = 0L;
            pass = 0;
            if (!pendingUnits.isEmpty()) {
                throw new IllegalStateException("Cannot release unsettled unit charges");
            }
            appliedCells.clear();
            touchedColumns.clear();
            demand.clear();
            segmentRequired = new MaterialRequirements();
            segmentReserved = new MaterialRequirements();
        }

        /**
         * 段内两趟是否走完；走完第一趟时自动进入液体趟。
         *
         * @return true = 本段两趟都完成
         */
        private boolean segmentPassesFinished() {
            if (cellIndex < segment.cellCount()) {
                return false;
            }
            if (pass == 0) {
                pass = 1;
                cellIndex = 0L;
                return false;
            }
            return true;
        }

        /** @return 本格是否属于当前趟（不支持的格归非液体趟，交由 STRICT / 宽松分支处置） */
        private boolean passMatches(PlacementSlot slot) {
            if (!slot.isSupported()) {
                return pass == 0;
            }
            return pass == (isLiquid(slot) ? 1 : 0);
        }

        private boolean isLiquid(PlacementSlot slot) {
            return stateAdapter.isLiquid(desired(slot));
        }

        /** 世界坐标 → 域内线性索引（与 {@link ScopedPlacementCursor} 的域内映射同一份公式）。 */
        private long domainIndex(int x, int y, int z) {
            long domainX = (long) x - bounds.minX();
            long domainY = (long) y - bounds.minY();
            long domainZ = (long) z - bounds.minZ();
            return (domainY * bounds.sizeZ() + domainZ) * bounds.sizeX() + domainX;
        }

        // ── PREFLIGHT ─────────────────────────────────────────────────────────────────

        private void prepareSegment(int budget) throws IOException {
            long limit = segment.cellCount();
            long processed = 0L;
            while (cellIndex < limit && processed < budget && workBudget.tryStartCell()) {
                int x = segment.worldX(cellIndex);
                int y = segment.worldY(cellIndex);
                int z = segment.worldZ(cellIndex);
                long index = domainIndex(x, y, z);
                // 失败现场要能对上这一格：describeFailureStates 用 currentIndex 定位（必须在可能失败的
                // 操作之前写，否则一次诊断故障会把"根因在哪一格"丢掉）
                currentIndex = index;
                PlacementSlot slot = slot(index);
                if (!passMatches(slot)) {
                    cellIndex++;
                    processed++;
                    continue;
                }
                if (!slot.isSupported()) {
                    if (projection.getMode() == PlacementMode.STRICT) {
                        failAt(Status.UNSUPPORTED_TRANSFORM, null, x, y, z);
                        return;
                    }
                    cellIndex++;
                    processed++;
                    continue;
                }
                if (!chunkReady(x, z)) {
                    stalled = true;
                    return;
                }
                validateTileEntityData(slot);
                Unit unit = unitAt(index, slot, x, y, z);
                if (unit == null) {
                    // 非锚点组员：由锚点所在段拥有并写入
                    cellIndex++;
                    processed++;
                    continue;
                }
                if (unit.incomplete) {
                    if (projection.getMode() == PlacementMode.STRICT) {
                        failAt(Status.UNSUPPORTED_TRANSFORM, null, x, y, z);
                        return;
                    }
                    skippedGroups++;
                    addWarningSample("skipped an incomplete assembly group near "
                        + x + "," + y + "," + z);
                    cellIndex++;
                    processed++;
                    continue;
                }
                if (!prepareUnit(unit)) {
                    return;
                }
                cellIndex++;
                processed++;
            }
            if (cellIndex < limit) {
                return;
            }
            if (!segmentPassesFinished()) {
                return;
            }
            // 段需求全知：把差额托管进容器并预留本段额度（写前消费的前提）
            demand.complete();
            if (purpose == Purpose.PREPARE_DEMAND) {
                stage = Stage.APPLY;
                return;
            }
            Status escrowFailure = escrow.escrow(projection, segmentRequired);
            if (escrowFailure != null) {
                fail(escrowFailure, null);
                return;
            }
            for (MaterialRequirements.Entry entry : segmentRequired.entries()) {
                MaterialKey key = MaterialIdentities.keyOf(entry.getRequirement());
                if (!projection.getBuffer().reserve(key, entry.getCount())) {
                    fail(Status.NOT_ENOUGH_ITEMS, null);
                    return;
                }
                segmentReserved.add(entry.getRequirement(), entry.getCount());
            }
            enterPhase(Stage.APPLY);
        }

        /**
         * 段内准备一个安装单元：完整匹配、权限、non-force 冲突、成本归属。
         *
         * @return false 表示已按硬失败收口，调用方必须立即返回
         */
        private boolean prepareUnit(Unit unit) throws IOException {
            if (!unitReady(unit)) return false;
            PlacementSlot anchorSlot = slot(unit.anchorIndex);
            validateTileEntityData(anchorSlot);
            if (unit.partnerIndex >= 0L) validateTileEntityData(slot(unit.partnerIndex));
            int ax = worldX(unit.anchorIndex);
            int ay = worldY(unit.anchorIndex);
            int az = worldZ(unit.anchorIndex);
            boolean anchorNeeds = !matchesDesired(anchorSlot, ax, ay, az, true);
            boolean partnerNeeds = false;
            PlacementSlot partnerSlot = null;
            int px = 0;
            int py = 0;
            int pz = 0;
            if (unit.partnerIndex >= 0L) {
                partnerSlot = slot(unit.partnerIndex);
                px = worldX(unit.partnerIndex);
                py = worldY(unit.partnerIndex);
                pz = worldZ(unit.partnerIndex);
                partnerNeeds = !matchesDesired(partnerSlot, px, py, pz, true);
            }
            if (!anchorNeeds && !partnerNeeds) {
                if (!anchorSlot.getState().isEmpty()) {
                    matchedContentSlots++;
                }
                if (partnerSlot != null && !partnerSlot.getState().isEmpty()) {
                    matchedContentSlots++;
                }
                // 匹配格零写、零预留、零费用
                return true;
            }
            if (anchorNeeds && !checkEditable(anchorSlot, ax, ay, az)) {
                return false;
            }
            if (partnerNeeds && !checkEditable(partnerSlot, px, py, pz)) {
                return false;
            }
            // 组成本只在规范锚点上收一次（上半/头部零成本）
            actionableSlots++;
            addUnitCost(unit.anchorIndex, anchorSlot);
            return true;
        }

        private boolean checkEditable(PlacementSlot slot, int x, int y, int z) {
            if (!projection.isForce() && !world.isAirBlock(x, y, z)) {
                failAt(Status.CONFLICT, null, x, y, z);
                return false;
            }
            if (projection.isForce() || !slot.getState().isEmpty()) {
                if (!modeAdapter.canEditAt(player, world, x, y, z)) {
                    failAt(Status.ADVENTURE_DENIED, null, x, y, z);
                    return false;
                }
            }
            return true;
        }

        private void addUnitCost(long anchorIndex, PlacementSlot anchorSlot) throws IOException {
            RequiredItemStack required =
                itemCostResolver.resolve(desired(anchorSlot), anchorSlot.getTileEntityData());
            if (required != null) {
                segmentRequired.add(required);
                demand.add(anchorIndex, required);
            }
        }

        // ── APPLY ─────────────────────────────────────────────────────────────────────

        private void applySegment(int budget) throws IOException {
            long limit = segment.cellCount();
            long processed = 0L;
            while (cellIndex < limit && processed < budget && workBudget.tryStartCell()) {
                int x = segment.worldX(cellIndex);
                int y = segment.worldY(cellIndex);
                int z = segment.worldZ(cellIndex);
                long index = domainIndex(x, y, z);
                // 失败现场要能对上这一格：describeFailureStates 用 currentIndex 定位（必须在可能失败的
                // 操作之前写，否则一次诊断故障会把"根因在哪一格"丢掉）
                currentIndex = index;
                PlacementSlot slot = slot(index);
                if (!passMatches(slot) || !slot.isSupported()) {
                    cellIndex++;
                    processed++;
                    continue;
                }
                if (!chunkReady(x, z)) {
                    stalled = true;
                    return;
                }
                Unit unit = unitAt(index, slot, x, y, z);
                if (unit == null || unit.incomplete) {
                    cellIndex++;
                    processed++;
                    continue;
                }
                if (!writeUnit(unit, false)) {
                    return;
                }
                cellIndex++;
                processed++;
            }
            if (cellIndex < limit) {
                return;
            }
            if (!segmentPassesFinished()) {
                return;
            }
            enterPhase(Stage.FINALIZE);
        }

        // ── FINALIZE ──────────────────────────────────────────────────────────────────

        private void finalizeSegment(int budget) throws IOException {
            long limit = segment.cellCount();
            long processed = 0L;
            while (cellIndex < limit && processed < budget && workBudget.tryStartCell()) {
                int x = segment.worldX(cellIndex);
                int y = segment.worldY(cellIndex);
                int z = segment.worldZ(cellIndex);
                long index = domainIndex(x, y, z);
                // 失败现场要能对上这一格：describeFailureStates 用 currentIndex 定位（必须在可能失败的
                // 操作之前写，否则一次诊断故障会把"根因在哪一格"丢掉）
                currentIndex = index;
                PlacementSlot slot = slot(index);
                if (!passMatches(slot) || !slot.isSupported()) {
                    cellIndex++;
                    processed++;
                    continue;
                }
                if (!chunkReady(x, z)) {
                    stalled = true;
                    return;
                }
                Unit unit = unitAt(index, slot, x, y, z);
                if (unit == null || unit.incomplete) {
                    cellIndex++;
                    processed++;
                    continue;
                }
                if (!writeUnit(unit, true)) {
                    return;
                }
                cellIndex++;
                processed++;
            }
            if (cellIndex < limit) {
                return;
            }
            if (!segmentPassesFinished()) {
                return;
            }
            enterPhase(Stage.VERIFY);
        }

        /** 几何拥有者未必是规范锚点；任何整组读写之前先登记并等齐两列。 */
        private boolean unitReady(Unit unit) {
            boolean ready = chunkReady(worldX(unit.anchorIndex), worldZ(unit.anchorIndex));
            if (unit.partnerIndex >= 0L) ready &= chunkReady(worldX(unit.partnerIndex), worldZ(unit.partnerIndex));
            if (!ready) stalled = true;
            return ready;
        }

        /** 首副作用前收费；同一凭据跨 APPLY/FINALIZE，整组结果提交后才释放。 */
        private boolean writeUnit(Unit unit, boolean finalizePass) {
            activeUnit = unit;
            int ax = worldX(unit.anchorIndex);
            int ay = worldY(unit.anchorIndex);
            int az = worldZ(unit.anchorIndex);
            try {
                // 必须先确认整组列可读，不能为了判断伙伴目标而隐式加载世界。
                int px = unit.partnerIndex < 0L ? ax : worldX(unit.partnerIndex);
                int py = unit.partnerIndex < 0L ? ay : worldY(unit.partnerIndex);
                int pz = unit.partnerIndex < 0L ? az : worldZ(unit.partnerIndex);
                if (!unitReady(unit)) return false;
                PlacementSlot anchorSlot = slot(unit.anchorIndex);
                PlacementSlot partnerSlot = unit.partnerIndex < 0L ? null : slot(unit.partnerIndex);
                boolean anchorNeeds = !matchesDesired(anchorSlot, ax, ay, az, true);
                boolean partnerNeeds = partnerSlot != null && !matchesDesired(partnerSlot, px, py, pz, true);
                if (!anchorNeeds && !partnerNeeds) {
                    demand.resolve(unit.anchorIndex);
                    if (finalizePass) {
                        settleUnit(unit.anchorIndex, true);
                    }
                    return true;
                }
                if (anchorNeeds && !checkEditable(anchorSlot, ax, ay, az)) {
                    return false;
                }
                if (partnerNeeds && !checkEditable(partnerSlot, px, py, pz)) {
                    return false;
                }
                if (!pendingUnits.containsKey(Long.valueOf(unit.anchorIndex)) && !chargeUnit(unit, anchorSlot)) {
                    return false;
                }
                UnitChargeReceipt receipt = pendingUnits.get(Long.valueOf(unit.anchorIndex)).receipt;
                // 有限组不在成员间让出，规范锚点（成本所有者）始终先写。
                MemberResult result = anchorNeeds
                    ? writeMember(anchorSlot, ax, ay, az, finalizePass, receipt) : MemberResult.SUCCESS;
                if (result.success && partnerNeeds) {
                    result = writeMember(partnerSlot, px, py, pz, finalizePass, receipt);
                }
                if (!result.success) {
                    settleUnit(unit.anchorIndex, false);
                    failAt(result.status, result.failure, result.x, result.y, result.z);
                    return false;
                }
                if (finalizePass) {
                    // 伙伴回调可能改掉锚点：成员逐个匹配不等于整组在提交时仍有效。
                    if (!matchesDesired(anchorSlot, ax, ay, az, true)
                        || (partnerSlot != null && !matchesDesired(partnerSlot, px, py, pz, true))) {
                        settleUnit(unit.anchorIndex, false);
                        failAt(Status.PLACEMENT_FAILED, null, ax, ay, az);
                        return false;
                    }
                    settleUnit(unit.anchorIndex, true);
                }
                return true;
            } catch (RuntimeException | LinkageError | StackOverflowError failure) {
                settleUnit(unit.anchorIndex, false);
                failAt(rejectionStatus(failure), failure, ax, ay, az);
                return false;
            } finally {
                activeUnit = null;
            }
        }

        /** 成员只返回写结果；退款与终态均由单元层统一提交。 */
        private MemberResult writeMember(
            PlacementSlot slot, int x, int y, int z, boolean finalizePass, UnitChargeReceipt receipt) {
            try {
                ResolvedState target = desired(slot);
                Block beforeBlock = world.getBlock(x, y, z);
                int beforeMetadata = world.getBlockMetadata(x, y, z);
                if (!finalizePass) {
                    boolean accepted = true;
                    if (beforeBlock != target.getBlock() || beforeMetadata != target.getMetadata()) {
                        worldWriteEntered = true;
                        accepted = world.setBlock(x, y, z, target.getBlock(), target.getMetadata(), 0);
                    }
                    Block afterBlock = world.getBlock(x, y, z);
                    if (beforeBlock != afterBlock) {
                        receipt.observeWorldChanged();
                    }
                    if (!accepted || afterBlock != target.getBlock()) {
                        return MemberResult.failed(Status.PLACEMENT_FAILED, null, x, y, z);
                    }
                    appliedCells.add(Long.valueOf(domainIndex(x, y, z)));
                    return MemberResult.SUCCESS;
                }
                // 沿用既有边界：FINALIZE 首次开工只恢复 metadata/TE，不补已丢失的方块本体。
                if (beforeBlock != target.getBlock()) {
                    return MemberResult.failed(Status.PLACEMENT_FAILED, null, x, y, z);
                }
                if (beforeMetadata != target.getMetadata()) {
                    worldWriteEntered = true;
                    boolean accepted = world.setBlockMetadataWithNotify(x, y, z, target.getMetadata(), 0);
                    int afterMetadata = world.getBlockMetadata(x, y, z);
                    if (beforeMetadata != afterMetadata) {
                        receipt.observeWorldChanged();
                    }
                    if (!accepted) {
                        return MemberResult.failed(Status.PLACEMENT_FAILED, null, x, y, z);
                    }
                }
                TileEntityData data = slot.getTileEntityData();
                if (modeAdapter.restoreTileEntityData(target.getBlock(), target.getMetadata(), data)) {
                    worldWriteEntered = true;
                    if (!applyTileEntity(x, y, z, data) || !matches(world, x, y, z, target, data)) {
                        return MemberResult.failed(Status.PLACEMENT_FAILED, null, x, y, z);
                    }
                } else if (!matchesDesired(slot, x, y, z, true)) {
                    return MemberResult.failed(Status.PLACEMENT_FAILED, null, x, y, z);
                }
                // 调用方已有“有效目标不匹配”的读数，此处精确匹配成功证明状态曾改变。
                receipt.observeWorldChanged();
                appliedCells.add(Long.valueOf(domainIndex(x, y, z)));
                return MemberResult.SUCCESS;
            } catch (RuntimeException | LinkageError | StackOverflowError failure) {
                return MemberResult.failed(rejectionStatus(failure), failure, x, y, z);
            }
        }

        private static final class MemberResult {
            static final MemberResult SUCCESS = new MemberResult(true, null, null, 0, 0, 0);
            final boolean success;
            final Status status;
            final Throwable failure;
            final int x;
            final int y;
            final int z;

            private MemberResult(boolean success, Status status, Throwable failure, int x, int y, int z) {
                this.success = success;
                this.status = status;
                this.failure = failure;
                this.x = x;
                this.y = y;
                this.z = z;
            }

            static MemberResult failed(Status status, Throwable failure, int x, int y, int z) {
                return new MemberResult(false, status, failure, x, y, z);
            }
        }

        /** 对已经达成目标的格做 placed 确认（同格 APPLY/FINALIZE 不重复加；零写匹配格不算）。 */
        private void confirmPlaced(Unit unit) {
            if (appliedCells.remove(Long.valueOf(unit.anchorIndex))) {
                placedBlocks++;
            }
            if (unit.partnerIndex >= 0L && appliedCells.remove(Long.valueOf(unit.partnerIndex))) {
                placedBlocks++;
            }
        }

        // ── VERIFY（CHECK：只读核对，漂移只记 warning） ─────────────────────────────────────

        private void checkSegment(int budget) throws IOException {
            long limit = segment.cellCount();
            long processed = 0L;
            while (cellIndex < limit && processed < budget && workBudget.tryStartCell()) {
                int x = segment.worldX(cellIndex);
                int y = segment.worldY(cellIndex);
                int z = segment.worldZ(cellIndex);
                long index = domainIndex(x, y, z);
                // 失败现场要能对上这一格：describeFailureStates 用 currentIndex 定位（必须在可能失败的
                // 操作之前写，否则一次诊断故障会把"根因在哪一格"丢掉）
                currentIndex = index;
                PlacementSlot slot = slot(index);
                if (!passMatches(slot) || !slot.isSupported()) {
                    cellIndex++;
                    processed++;
                    continue;
                }
                if (!chunkReady(x, z)) {
                    stalled = true;
                    return;
                }
                Unit unit = unitAt(index, slot, x, y, z);
                if (unit != null && !unit.incomplete) {
                    if (!unitReady(unit)) return;
                    verifyMember(unit.anchorIndex);
                    if (unit.partnerIndex >= 0L) verifyMember(unit.partnerIndex);
                }
                cellIndex++;
                processed++;
            }
            if (cellIndex < limit) {
                return;
            }
            if (!segmentPassesFinished()) {
                return;
            }
            enterPhase(Stage.NOTIFY);
        }

        // ── NOTIFY（尽力而为） ──────────────────────────────────────────────────────────

        /** 重新按本片唯一拥有者推导闭包，不依赖已结算即销毁的收费凭据或全域 visited。 */
        private void verifyMember(long index) {
            int x = worldX(index), y = worldY(index), z = worldZ(index);
            if (!matchesDesired(slot(index), x, y, z, false)) {
                driftedSlots++;
                addWarningSample("drift after install at " + x + "," + y + "," + z);
            }
        }

        private void notifyMember(long index) {
            int x = worldX(index), z = worldZ(index);
            if (chunks.loaded(x, z)) world.markBlockForUpdate(x, worldY(index), z);
        }

        private void notifySegment(int budget) throws IOException {
            long limit = segment.cellCount();
            long processed = 0L;
            while (cellIndex < limit && processed < budget && workBudget.tryStartCell()) {
                int x = segment.worldX(cellIndex);
                int y = segment.worldY(cellIndex);
                int z = segment.worldZ(cellIndex);
                long index = domainIndex(x, y, z);
                PlacementSlot slot = slot(index);
                if (slot.isSupported() && passMatches(slot)) {
                    Unit unit = unitAt(index, slot, x, y, z);
                    if (unit != null && !unit.incomplete) {
                        notifyMember(unit.anchorIndex);
                        if (unit.partnerIndex >= 0L) notifyMember(unit.partnerIndex);
                    }
                }
                cellIndex++;
                processed++;
            }
            if (cellIndex < limit) {
                return;
            }
            if (!segmentPassesFinished()) {
                return;
            }
            enterPhase(Stage.RELEASE);
        }

        // ── RELEASE ───────────────────────────────────────────────────────────────────

        private void releaseSegment() {
            WorldSegment finished = segment;
            releaseSegmentReservations();
            if (!pendingUnits.isEmpty()) {
                throw new IllegalStateException("Cannot release unsettled unit charges");
            }
            appliedCells.clear();
            releasedSlots += finished.cellCount();

            long next = segmentOrdinal + 1L;
            boolean hasNext = hasSegment(next);
            // 本片全部组已结算；按供块记账列序归还整个闭包，未来层可重新登记。
            List<Long> orderedColumns = new ArrayList<Long>(touchedColumns);
            orderedColumns.sort((left, right) -> {
                int z = Integer.compare((int) left.longValue(), (int) right.longValue());
                return z != 0 ? z : Integer.compare((int) (left.longValue() >> 32),
                    (int) (right.longValue() >> 32));
            });
            for (Long column : orderedColumns) {
                chunks.releaseColumn((int) (column.longValue() >> 32) << 4, (int) column.longValue() << 4);
            }
            if (hasNext) {
                enterSegment(next);
                enterPhase(Stage.PREFLIGHT);
                return;
            }
            // 整轮收口：成功仅证明本轮处理结束，不证明此刻全域与蓝图一致。
            // §5：有整组跳过或 CHECK 漂移的轮次报 COMPLETE_WITH_SKIPS，不得误归"无内容 DONE"
            //（全部组都被裁域跳过时 actionableSlots 与 matchedContentSlots 都为 0）。
            if (actionableSlots == 0L && matchedContentSlots == 0L && skippedGroups == 0L
                && driftedSlots == 0L) {
                complete(Status.NOTHING_PLACEABLE, RunPhase.DONE);
                return;
            }
            if (skippedGroups > 0L || driftedSlots > 0L) {
                complete(Status.SUCCESS, RunPhase.COMPLETE_WITH_SKIPS);
                return;
            }
            complete(Status.SUCCESS, RunPhase.DONE);
        }

        /** 释放本段未开工的预留（不退款给玩家，材料留在投影容器里）。 */
        private void releaseSegmentReservations() {
            MaterialBuffer buffer = projection.getBuffer();
            for (MaterialRequirements.Entry entry : segmentReserved.entries()) {
                MaterialKey key = MaterialIdentities.keyOf(entry.getRequirement());
                long remaining = buffer.reservedOf(key);
                if (remaining > 0L) {
                    buffer.releaseReservation(key, remaining);
                }
            }
        }

        /** 终态出口的幂等释放：所有预留回到可用余额（取消 / 接管 / 停机 / 硬失败）。 */
        private void releaseAllReservations() {
            if (purpose == Purpose.PREPARE_DEMAND) return;
            demand.clear();
            MaterialBuffer buffer = projection.getBuffer();
            releaseSegmentReservations();
            // 预留是容器运行账的责任，不依赖预算表或段需求是否完整；结算已在此之前收敛。
            for (MaterialBuffer.Entry entry : buffer.entries()) {
                MaterialKey key = entry.getKey();
                long remaining = buffer.reservedOf(key);
                if (remaining > 0L) {
                    buffer.releaseReservation(key, remaining);
                }
            }
        }

        /**
         * 收费一个安装单元：先全量验证本单元额度，再在不让出、不回调世界的临界段完成扣减。
         *
         * @return false 表示预留不足（零写终结，不透支），调用方立即返回
         */
        private boolean chargeUnit(Unit unit, PlacementSlot anchorSlot) {
            RequiredItemStack required;
            try {
                required = itemCostResolver.resolve(desired(anchorSlot), anchorSlot.getTileEntityData());
            } catch (IOException failure) {
                throw new IllegalStateException("Could not resolve placement item cost", failure);
            }
            Map<MaterialKey, Long> amounts = required == null ? Collections.<MaterialKey, Long>emptyMap()
                : Collections.singletonMap(MaterialIdentities.keyOf(required), Long.valueOf(1L));
            UnitChargeReceipt receipt;
            try {
                receipt = projection.getBuffer().consumeReserved(unit.anchorIndex, amounts);
            } catch (IllegalArgumentException | ArithmeticException failure) {
                failAt(Status.NOT_ENOUGH_ITEMS, failure,
                    worldX(unit.anchorIndex), worldY(unit.anchorIndex), worldZ(unit.anchorIndex));
                return false;
            }
            if (receipt == null) {
                failAt(Status.NOT_ENOUGH_ITEMS, null,
                    worldX(unit.anchorIndex), worldY(unit.anchorIndex), worldZ(unit.anchorIndex));
                return false;
            }
            demand.resolve(unit.anchorIndex);
            pendingUnits.put(Long.valueOf(unit.anchorIndex), new PendingUnit(unit, receipt));
            return true;
        }


        /** 世界结果先确定，账内提交失败时仍保留该结果，重试不得重读世界翻案。 */
        private enum UnitResult {
            PENDING,
            SUCCEEDED,
            FAILED
        }

        private static final class PendingUnit {
            final Unit unit;
            final UnitChargeReceipt receipt;
            UnitResult result = UnitResult.PENDING;

            PendingUnit(Unit unit, UnitChargeReceipt receipt) {
                this.unit = unit;
                this.receipt = receipt;
            }
        }

        private void settleUnit(long anchorIndex, boolean successful) {
            PendingUnit pending = pendingUnits.get(Long.valueOf(anchorIndex));
            if (pending == null) {
                return;
            }
            if (pending.result == UnitResult.PENDING) {
                pending.result = successful ? UnitResult.SUCCEEDED : UnitResult.FAILED;
            }
            if (pending.result == UnitResult.SUCCEEDED) {
                pending.receipt.markSuccessful();
                confirmPlaced(pending.unit);
            } else {
                Map<MaterialKey, Long> remaining = new LinkedHashMap<MaterialKey, Long>();
                for (Map.Entry<MaterialKey, Long> entry : pending.receipt.getChargedAmounts().entrySet()) {
                    Long refunded = pending.receipt.getRefundedAmounts().get(entry.getKey());
                    long amount = entry.getValue().longValue() - (refunded == null ? 0L : refunded.longValue());
                    if (amount > 0L) {
                        remaining.put(entry.getKey(), Long.valueOf(amount));
                    }
                }
                if (!projection.getBuffer().refundConsumed(pending.receipt, remaining)
                    && !pending.receipt.isSettled()) {
                    throw new IllegalStateException("Unit charge refund was rejected");
                }
                appliedCells.remove(Long.valueOf(pending.unit.anchorIndex));
                appliedCells.remove(Long.valueOf(pending.unit.partnerIndex));
            }
            pendingUnits.remove(Long.valueOf(anchorIndex));
        }

        // ── 安装单元描述 ───────────────────────────────────────────────────────────────

        /** 一个安装单元：单格或有限组的一对（锚点 + 伙伴）。 */
        private static final class Unit {

            final long anchorIndex;
            final long partnerIndex;
            final boolean incomplete;

            Unit(long anchorIndex, long partnerIndex, boolean incomplete) {
                this.anchorIndex = anchorIndex;
                this.partnerIndex = partnerIndex;
                this.incomplete = incomplete;
            }
        }

        /**
         * @return 本格的安装单元；{@code null} 表示本格不是本次遍历最早组员（组由最早成员所在工作片拥有）
         */
        private Unit unitAt(long index, PlacementSlot slot, int x, int y, int z) throws IOException {
            AssemblyGroup group = cursor.groupOf(index);
            if (!group.isMember()) {
                return new Unit(index, -1L, false);
            }
            if (!cursor.isGroupComplete(index)) {
                // 裁域后残缺：宽松模式整组跳过并计数，STRICT 硬失败（绝不只写一半）
                return new Unit(index, -1L, true);
            }
            long partner = cursor.partnerDomainIndex(index);
            if (segments.compare(x, y, z, worldX(partner), worldY(partner), worldZ(partner)) > 0) return null;
            // 几何上最早的成员拥有安装权；成本与组内写入顺序始终归规范锚点。
            return group.isAnchor() ? new Unit(index, partner, false) : new Unit(partner, index, false);
        }

        // ── 观测 ─────────────────────────────────────────────────────────────────────

        private void publishProgress() {
            if (purpose == Purpose.PREPARE_DEMAND) return;
            if (stage == Stage.DONE) {
                return;
            }
            if (stage == lastProgressStage && segmentOrdinal == lastProgressSegment && stalled == lastProgressWaiting) {
                progressTicks++;
                if (progressTicks < PROGRESS_TICKS_PER_FRAME) {
                    return;
                }
            }
            progressTicks = 0;
            lastProgressStage = stage;
            lastProgressSegment = segmentOrdinal;
            lastProgressWaiting = stalled;
            try {
                RunSnapshot reading = progressReading(observations.tick());
                projection.setProgress(reading.getDone(), reading.getTotal());
                BlueprintPlacementNetwork.broadcastProgress(reading);
            } catch (RuntimeException | LinkageError | StackOverflowError observationFailure) {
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
         * @return 运行计数。
         *
         * <p>{@code charged} 是本 run 真实从容器扣掉的件数之和（写前消费 ⇒ 失败终态可以 &gt; 0）；
         * {@code placed} 是本 run 曾经即时确认安装成功的唯一格数（CHECK 事后漂移不从它扣回）；
         * {@code refunded} 与 {@code netConsumed} 分列；已退款失败份额不再记为耗损。</p>
         */
        RunCounters counters() {
            MaterialBuffer buffer = projection.getBuffer();
            return new RunCounters(buffer.grossChargedTotal(), placedBlocks, 0L,
                buffer.refundedTotal(), buffer.netConsumedTotal());
        }

        /**
         * @return 次生观测通道（Q8）：跳过聚合、warning 聚合与常量上界的限量样本。
         *
         * <p>存储故障事实不在执行器手上（保存发生在注册表），由注册表在收口时合并进 outcome。</p>
         */
        RunWarnings warnings() {
            return RunWarnings.of(skippedGroups, driftedSlots, warningSamples, null);
        }

        private void addWarningSample(String sample) {
            if (warningSamples.size() < RunWarnings.MAX_SAMPLES) {
                warningSamples.add(sample);
            }
        }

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

        RunSnapshot progressReading(long revision) {
            if (stage == Stage.DONE) {
                return new RunSnapshot(runIdentity(), runPhaseOf(lifecycle.stage()), null,
                    segmentOrdinal, releasedSlots, cursor.getVolume(), RunWait.NONE, 0L, counters(),
                    warnings(), firstFailure == null ? ResultDetail.none() : firstFailure, revision,
                    projection.getLayer(), segments.layerOrdinal(segmentOrdinal));
            }
            return new RunSnapshot(
                runIdentity(),
                runPhaseOf(lifecycle.stage()),
                progressStageOf(stage == Stage.SETTLING ? settlementSource : stage),
                segmentOrdinal,
                releasedSlots,
                cursor.getVolume(),
                stalled ? RunWait.CHUNKS : RunWait.NONE,
                waitedMillis(),
                counters(),
                warnings(),
                firstFailure == null ? ResultDetail.none() : firstFailure,
                revision, projection.getLayer(), segments.layerOrdinal(segmentOrdinal));
        }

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

        /** 区块可用性：BUILD 只有前向侧（不再有恢复侧）。同时记下本段触碰的列，供 RELEASE 归还。 */
        private boolean chunkReady(int x, int z) {
            touchedColumns.add(Long.valueOf(ChunkSupply.keyOf(x >> 4, z >> 4)));
            return chunks.ready(x, z);
        }

        // ── 失败与收口 ─────────────────────────────────────────────────────────────────

        private void fail(Status status, Throwable failure) {
            failWithDetail(status, failure, ResultDetail.none());
        }

        private void failAt(Status status, Throwable failure, int x, int y, int z) {
            failWithDetail(status, failure, ResultDetail.position(x, y, z));
        }

        /**
         * 硬失败收口：冻结首失败根因，按 Q20 的开工事实选终态。
         *
         * <p>未调用过世界 API ⇒ {@code FAILED}；调用过（无论成败）⇒ {@code PARTIAL_ERROR}。首失败一经冻结
         * 不再被后续失败覆盖。</p>
         */
        private void failWithDetail(Status status, Throwable failure, ResultDetail detail) {
            if (stage == Stage.DONE) {
                return;
            }
            if (stage == Stage.SETTLING) {
                // 供给或读取异常不能把未决凭据遗留到终态之后；未知世界按失败收敛。
                advanceSettlement(true);
                return;
            }
            if (activeUnit != null) {
                settleUnit(activeUnit.anchorIndex, false);
            }
            boolean first = failureStage == null;
            if (first) {
                // **先采现场、后置相位**：采集自己可能抛，反序会让真正的原始码被诊断故障顶掉
                ResultDetail captured = captureFirstFailure(status, detail);
                failureStage = stage;
                firstFailure = captured;
            }
            if (failure != null) {
                QzArchitect.LOG.error("Blueprint build job " + projection.getId() + " failed at phase "
                    + stage + " (" + status + ")" + describeDetail(detail), failure);
            } else if (first) {
                QzArchitect.LOG.warn("Blueprint build job " + projection.getId() + " failed at phase "
                    + stage + " (" + status + ")" + describeDetail(detail) + describeSummary(firstFailure));
            }
            failureStatus = status;
            beginSettlement(status, worldWriteEntered ? RunPhase.PARTIAL_ERROR : RunPhase.FAILED);
        }

        private void beginSettlement(Status status, RunPhase phase) {
            if (stage == Stage.DONE || stage == Stage.SETTLING) {
                return;
            }
            settlementSource = stage;
            settlementStatus = status;
            settlementPhase = phase;
            stage = Stage.SETTLING;
            if (pendingUnits.isEmpty()) {
                complete(status, phase);
            }
        }

        /** 停机只检查已驻留列；通常收尾复用活动窗口，可跨 tick 等待，不同步强加载。 */
        private void advanceSettlement(boolean stopping) {
            stalled = false;
            int processed = 0;
            while (!pendingUnits.isEmpty()
                && (stopping || (processed < APPLY_PER_TICK && workBudget.tryStartCell()))) {
                PendingUnit pending = pendingUnits.values().iterator().next();
                if (pending.result == UnitResult.PENDING) {
                    boolean successful = false;
                    try {
                        Unit unit = pending.unit;
                        int ax = worldX(unit.anchorIndex);
                        int az = worldZ(unit.anchorIndex);
                        int px = unit.partnerIndex < 0L ? ax : worldX(unit.partnerIndex);
                        int pz = unit.partnerIndex < 0L ? az : worldZ(unit.partnerIndex);
                        boolean ready = stopping ? chunks.loaded(ax, az) && chunks.loaded(px, pz)
                            : chunkReady(ax, az) && chunkReady(px, pz);
                        if (!ready && !stopping && chunks.failureStatus(false) == null) {
                            stalled = true;
                            return;
                        }
                        if (ready) {
                            successful = matchesDesired(slot(unit.anchorIndex), ax, worldY(unit.anchorIndex), az, true)
                                && (unit.partnerIndex < 0L || matchesDesired(slot(unit.partnerIndex),
                                    px, worldY(unit.partnerIndex), pz, true));
                        }
                    } catch (RuntimeException | LinkageError | StackOverflowError failure) {
                        // 读不出来不是“没有写过”的证明；只确定本凭据失败，保留已有变化证据与现场。
                        successful = false;
                    }
                    pending.result = successful ? UnitResult.SUCCEEDED : UnitResult.FAILED;
                }
                settleUnit(pending.unit.anchorIndex, pending.result == UnitResult.SUCCEEDED);
                processed++;
            }
            if (pendingUnits.isEmpty()) {
                complete(settlementStatus, settlementPhase);
            }
        }

        private void enterPhase(Stage next) {
            if (next.isTerminalPhase()) {
                throw new IllegalStateException("Terminal phase must be settled, not entered: " + next);
            }
            stage = next;
            // **每个段级相位都从段首重新遍历**（非液体趟 → 液体趟）：不重置的话，上一相位结束时
            // cellIndex 已停在段末，新相位的 while 条件当场为假、整段空转（世界一格都不写）。
            cellIndex = 0L;
            pass = 0;
            // 段级子相位不投影统一阶段：整轮恒停在 ENCODING（Q18；回边来源已删除）
        }

        private void settle(Settlement settlement) {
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

        private void complete(Status status, RunPhase phase) {
            if (!pendingUnits.isEmpty()) {
                throw new IllegalStateException("Cannot publish an unsettled build result");
            }
            stage = Stage.DONE;
            releaseAllReservations();
            try {
                // 成败按 **status** 判，相位只区分"放弃"：PARTIAL_ERROR / COMPLETE_WITH_SKIPS 不是
                // 新的成败维度。按相位判会让一次 PLACEMENT_FAILED 的硬失败落成 DONE
                //（PARTIAL_ERROR 落到 else -> SUCCESS -> finish(true)）。
                Settlement settlement = phase == RunPhase.CANCELLED || phase == RunPhase.INTERRUPTED
                    ? Settlement.ABANDONED
                    : status == Status.SUCCESS || status == Status.NOTHING_PLACEABLE
                        ? Settlement.SUCCESS
                        : Settlement.FAILURE;
                settle(settlement);
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("Blueprint placement job " + projection.getId()
                    + " could not project " + status + " onto the unified lifecycle", failure);
            }
            if (!aborted) {
                reportQuietly(status, phase);
            }
        }

        private void reportQuietly(Status status, RunPhase phase) {
            try {
                settled.settled(status, phase, placedBlocks, detailFor());
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("Could not report the terminal state of blueprint build job "
                    + projection.getId() + " (" + status + ")", failure);
            }
        }

        private ResultDetail detailFor() {
            return firstFailure == null ? ResultDetail.none() : firstFailure;
        }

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

        private ExpectedActual describeFailureStates(ResultDetail detail) throws IOException {
            if (!detail.isPositioned() || !chunks.loaded(detail.getX(), detail.getZ())) {
                return null;
            }
            long index = currentIndex;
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
                return null;
            }
            ResolvedState target = desired(slot);
            TileEntityData data = slot.getTileEntityData();
            return ExpectedActual.of(
                describeExpected(target, data),
                describeActual(detail.getX(), detail.getY(), detail.getZ()));
        }

        private String describeExpected(ResolvedState target, TileEntityData data) throws IOException {
            String te;
            if (data == null) {
                te = "none";
            } else if (!modeAdapter.restoreTileEntityData(target.getBlock(), target.getMetadata(), data)) {
                te = "ignored";
            } else {
                te = tileEntityAdapter.describe(data);
            }
            return blockName(target.getBlock()) + "/" + target.getMetadata() + " te=" + te;
        }

        private String describeActual(int x, int y, int z) {
            Block block = world.getBlock(x, y, z);
            if (block == null) {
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

        /** 段级子相位 → 观测阶段（显式表；{@code DONE} 不是可观测阶段）。 */
        private static ProgressStage progressStageOf(Stage phase) {
            switch (phase) {
                case PREFLIGHT:
                    return ProgressStage.PREFLIGHT;
                case APPLY:
                    return ProgressStage.APPLY;
                case FINALIZE:
                    return ProgressStage.FINALIZE;
                case VERIFY:
                    return ProgressStage.VERIFY;
                case NOTIFY:
                    return ProgressStage.NOTIFY;
                case RELEASE:
                    return ProgressStage.RELEASE;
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
         * 停机：<b>保留现场</b>（不回滚），释放未开工预留、丢弃段状态。
         *
         * @return 需要留给玩家的告知；{@code null} 表示没有可告知的处置（本 run 一格未写且无存储故障）
         */
        public RollbackNotice rollbackImmediatelyForServerStop() {
            boolean entered = worldWriteEntered;
            abortWithoutRollback();
            if (stage == Stage.SETTLING) {
                advanceSettlement(true);
            }
            if (!entered) {
                // 一格未写：对世界零处置，无需告知
                return null;
            }
            QzArchitect.LOG.warn("Server stopped with blueprint placement {} in flight;"
                + " the blocks already written are kept (BUILD never rolls back), {} block(s) confirmed",
                Long.valueOf(projection.getId()), Long.valueOf(placedBlocks));
            // Q17：这是"中断未回滚"，不是"回滚完成"。restoredBlocks 携带的是**已确认装入并保留**的格数，
            // 处置结论由 kind 表达——旧实现用 false（回滚完整）会让登录文案谎称世界已被还原。
            return new RollbackNotice(
                player.getCommandSenderName(),
                projection.getDimension(),
                bounds.minX(),
                bounds.minY(),
                bounds.minZ(),
                bounds.maxX(),
                bounds.maxY(),
                bounds.maxZ(),
                placedBlocks,
                RollbackNotice.Kind.INTERRUPTED_NOT_ROLLED_BACK,
                Operation.BUILD,
                RunPhase.INTERRUPTED,
                null,
                System.currentTimeMillis());
        }

        public long requestId() {
            return projection.getId();
        }

        public String scopeDescription() {
            return bounds.minX() + "," + bounds.minY() + "," + bounds.minZ()
                + " .. " + bounds.maxX() + "," + bounds.maxY() + "," + bounds.maxZ();
        }

        /** BUILD 不再产生"回滚留痕"（保留现场、不回滚），因此显式返回 null。 */
        public RollbackNotice incompleteRollbackNotice() {
            return null;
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
                PlacementTileEntityValidation.validate(tileEntityAdapter, desired(slot), data);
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
