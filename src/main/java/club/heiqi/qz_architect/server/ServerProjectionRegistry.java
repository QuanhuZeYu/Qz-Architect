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
import java.util.UUID;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException;
import club.heiqi.qz_architect.blueprint.io.MalformedBlueprintException;
import club.heiqi.qz_architect.blueprint.job.JobState;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ComponentChange;
import club.heiqi.qz_architect.blueprint.placement.AssemblyGroup;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.integration.minecraft.MinecraftWorldDomain;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.ScopedPlacementCursor;
import club.heiqi.qz_architect.blueprint.placement.SegmentGrid;
import club.heiqi.qz_architect.blueprint.placement.WorldSegment;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.BlockIdentityResolver;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.integration.minecraft.MinecraftBlockIdentity;
import club.heiqi.qz_architect.integration.minecraft.MinecraftPlacementWorldBridge;
import club.heiqi.qz_architect.blueprint.placement.PlacementObservationPort;
import club.heiqi.qz_architect.blueprint.placement.PlacementPreparationPort;
import club.heiqi.qz_architect.blueprint.placement.PreparationResult;
import club.heiqi.qz_architect.blueprint.placement.StateInstallPort;
import club.heiqi.qz_architect.blueprint.placement.PropertyRestorePort;
import club.heiqi.qz_architect.blueprint.placement.ComponentApplyPort;
import club.heiqi.qz_architect.blueprint.placement.TargetProbePort;
import club.heiqi.qz_architect.blueprint.placement.EffectOutcome;
import club.heiqi.qz_architect.blueprint.placement.PlacementWorkPlan;
import club.heiqi.qz_architect.blueprint.execution.BlueprintWorkRunner;
import club.heiqi.qz_architect.blueprint.execution.ExecutionBudget;
import club.heiqi.qz_architect.blueprint.job.BlueprintJob;
import club.heiqi.qz_architect.blueprint.execution.WorkOperation;
import club.heiqi.qz_architect.blueprint.execution.WorkSlice;
import club.heiqi.qz_architect.blueprint.execution.WorkAdvance;
import club.heiqi.qz_architect.blueprint.placement.WorkUnit;
import club.heiqi.qz_architect.blueprint.placement.WorkUnitPlan;
import club.heiqi.qz_architect.blueprint.execution.StageExecutor;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementStateResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapterFactory;
import club.heiqi.qz_architect.integration.minecraft.material.MaterialSources;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;
import club.heiqi.qz_architect.integration.minecraft.RollbackNoticeStore;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.blueprint.placement.PlacementActionPlan;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.LayerSliceGrid;
import club.heiqi.qz_architect.blueprint.projection.InventoryRecovery;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.UnitChargeReceipt;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerTransaction;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.placement.InventoryEffect;
import club.heiqi.qz_architect.blueprint.placement.ObservedWorldCell;
import club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedger;
import club.heiqi.qz_architect.blueprint.projection.TransferKey;
import club.heiqi.qz_architect.integration.minecraft.MinecraftFluidPlacementAdapter;
import club.heiqi.qz_architect.integration.minecraft.WorldWriteContext;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import club.heiqi.qz_architect.blueprint.projection.MaterialAllocation;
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
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.BuildActionCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.SegmentPlanState;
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
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.event.world.ChunkEvent;
import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.placement.PlacementDiagnostic;
import club.heiqi.qz_architect.network.ConnectionEpoch;
import club.heiqi.qz_architect.network.ObservationDelta;
import club.heiqi.qz_architect.network.ProjectionSubscription;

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

    // 每 tick 的共享时间预算由 ServerPlacementConfig 动态提供；不另设格数节流。
    /** 每个投影的普通供料（NORMAL 模式）最大并发受理数。 */
    private static final int MAX_NORMAL_PENDING_PER_PROJECTION = 16;
    /** 每个投影的动态补料（REPLENISH 模式）最大并发受理数；高于普通供料，确保建造时的动态补料不被普通供料挤占队列。 */
    private static final int MAX_REPLENISH_PENDING_PER_PROJECTION = 32;

    /**
     * 停机 / 清理路径对<b>单项资源收敛</b>的有界同步重试次数（含首次尝试）。
     *
     * <p>总原则「责任收敛成功才撤销登记」要求释放失败的登记保留并可重试；而停机语义要求
     * {@link #stopNow()} 最终可收敛——重试必须有界，不允许未收敛责任无限滞留把服务器停机拖死。
     * 因此每个撤销点对单项至多尝试 {@value #RELEASE_RETRY_ATTEMPTS} 次，仍失败就保留登记与失败原因、
     * 放行停机（终止条件与兜底写在 {@link #stopNow()}）。运行期另有 tick 收尾重试通道
     * （{@code step} / {@code advanceSettlement} 内的幂等释放），两者复用同一收敛入口，不新造平行机制。</p>
     */
    static final int RELEASE_RETRY_ATTEMPTS = 3;

    /** 保存未获服务的队首；成员身份来自现有任务对象，不另造作业生命周期。 */
    private final java.util.ArrayDeque<Object> scheduledWork = new java.util.ArrayDeque<Object>();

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
    private RefundObservationSink refundObservations;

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
    /** 每 tick 观察推进的格预算：规划与观察共用，防止一次 tick 全量扫描（见 ProjectionObservationService）。 */
    private static final int OBSERVATION_CELLS_PER_TICK = 96;
    /** 持久投影观察：只汇总匹配事实，不接管 BUILD、付款或终结。 */
    private final ProjectionObservationService projectionObservations = new ProjectionObservationService();
    /** 每 tick 观察准备（打开 + 索引屏障推进）的共享单位预算；与观察格预算分开，总量固定。 */
    private static final int OBSERVATION_PREPARATION_UNITS_PER_TICK = 64;
    /** 观察面持有的定义租约；与 BUILD 的定义租约分开释放，不共享生命周期。 */
    private final Map<Long, IndexedBlueprint> observationDefinitions = new LinkedHashMap<Long, IndexedBlueprint>();
    /** 跨 tick 准备中的定义租约：ready 前不构造游标、不安装；失败 / 卸载 / 停机必须关闭。 */
    private final Map<Long, ObservationPreparation> observationPreparations =
        new LinkedHashMap<Long, ObservationPreparation>();
    /** 装配失败后的重试 tick 水位（按投影）；退避期内不重开定义、不每 tick 刷 WARN。 */
    private final Map<Long, Long> observationRetryAfter = new LinkedHashMap<Long, Long>();
    /** 连续装配失败次数，驱动有界指数退避。 */
    private final Map<Long, Integer> observationFailures = new LinkedHashMap<Long, Integer>();
    /** 观察专用 tick 计数，不受预算视图节流影响。 */
    private long observationTick;
    /**
     * 登录时冻结的观察订阅代，按<b>玩家 UUID</b>存放：同一 UUID 顶号时新实例的登录会覆盖旧实例条目。
     *
     * <p><b>为什么登出必须再验一次会话</b>：只按 UUID 存放时，旧实例的登出事件可能晚于新实例登录，
     * 直接 {@code remove(UUID)} 会取到新会话的代并误停新连接。{@link #onPlayerLoggedOut} 因此先用
     * {@link ServerSessionRegistry#epochOf} 确认事件实例仍是当前会话，再只移除与本会话同代的条目。
     * 所有读写都在服务端主线程，无需同步。</p>
     */
    private final Map<UUID, ConnectionEpoch> observationEpochs =
        new LinkedHashMap<UUID, ConnectionEpoch>();
    /** 每条连接代独立的 View round-robin 游标；不让列表头部投影长期占用分页预算。 */
    private final Map<Long, Integer> observationViewCursors =
        new LinkedHashMap<Long, Integer>();
    /** 已无授权但仍需先发送 SUBSCRIPTION_STOPPED 的观察面；发送后才释放事实队列和定义租约。 */
    private final Set<Long> observationResetsAfterInvalidation = new LinkedHashSet<Long>();
    /** 每投影的单调观察代水位：卸载 / 重装 / MOVE 后新代必须严格前滚（见 ObservationGenerationSeeds）。 */
    private final ObservationGenerationSeeds observationSeeds = new ObservationGenerationSeeds();
    /** 本框架是否已在本进程的 MinecraftForge 事件总线上注册。 */
    private boolean forgeObservationRegistered;

    /** 一份投影的最新运行：身份在受理时冻结，终态在收口时补上。 */
    private static final class RunRecord {

        private final RunIdentity identity;
        private RunOutcome outcome;
        private Map<MaterialRequirement, Long> remainingDemand = Collections.emptyMap();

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
     * 上一个世界会话遗留、仍欠资源收敛的作业登记（<b>按对象身份</b>，不是第二套生命周期）。
     *
     * <p><b>为什么需要它</b>：{@link #stopNow()} 对收敛失败的作业保留登记（见该方法 javadoc），
     * 而 {@link #loadProjections()} 是「换了一个世界会话」的唯一边界。作业对象在构造时就绑定了
     * owner 线程与旧 {@code world} / {@code player}：新世界会话若把它当作可推进活动项，owner 守卫会
     * 抛出，旧世界引用还会长期参与新会话调度。</p>
     *
     * <p>因此装载时把「装载前已存在的登记」整体标成<b>只欠收敛</b>：活动集 = {@code jobs} 减去本集合，
     * 待收敛集 = 本集合；两者共用同一个 {@link #converge(ProjectionJob)} 有界重试入口（与
     * {@code budgets} / {@code demandPreparations} 的「收敛成功才撤销登记」同构，不新造状态机）。
     * 本会话新登记的作业永远不在此集合里，会话内的推进 / 读取 / 接管语义因此不受影响。</p>
     */
    private final Set<ProjectionJob> carriedOverJobs =
        Collections.newSetFromMap(new java.util.IdentityHashMap<ProjectionJob, Boolean>());
    /**
     * 索引读取的串行 IO 执行域（设计 §6.5「文件读写／索引」）：预算的磁盘读取在这里推进，
     * owner（服务端主线程）只消费按序就绪的 cell（§6.7「主线程只消费就绪结果」）。
     *
     * <p><b>为什么是常驻实例</b>：与 {@code ServerBlueprintCaptureManager.STAGES} 同口径——执行域跨世界
     * 会话复用，daemon 工作线程在首个泵任务到达时才创建；停机不关闭它，因为停机后仍要收敛未完成的
     * 读取责任。它只承载「按次数上界推进一个读取端口」这一种内置动作（{@code ReadPump}），
     * 外部无法借它提交任意任务。</p>
     */
    private final StageExecutor budgetReads = new StageExecutor(64);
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
    /** 每投影最多一个接管续操作；正常推进与停机都必须先收敛 BUILD 的未决凭据。 */
    private final Map<Long, PendingTakeover> pendingTakeovers = new LinkedHashMap<Long, PendingTakeover>();

    private static final class PendingTakeover {
        final Runnable afterSettlement;
        final Runnable onServerStop;

        PendingTakeover(Runnable afterSettlement, Runnable onServerStop) {
            this.afterSettlement = afterSettlement;
            this.onServerStop = onServerStop;
        }
    }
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
        if (refundObservations != null) refundObservations.close();
        refundObservations = null;
        recoverTemporaryFiles(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir")));
        if (worldDirectory != null) recoverTemporaryFiles(worldDirectory.toPath());
        loadProjections();
        if (worldDirectory != null) {
            try { refundObservations = new RefundObservationSink(worldDirectory.toPath()); }
            catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.warn("Refund observations unavailable for this world session", failure);
            }
        }
    }

    /** 仅恢复本框架持久登记的临时文件；不能扫描旧前缀或删除已发布蓝图库。 */
    private static void recoverTemporaryFiles(java.nio.file.Path directory) {
        try {
            club.heiqi.qz_architect.blueprint.io.TemporaryFileLease.recover(directory, 64);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Temporary cleanup remains recorded for a later recovery: " + directory, failure);
        }
    }

    /** 装载时仅 BUILDING/SUPPLYING 归一 MARKED；CLOSING 保持持久责任，不自动交付。 */
    private void loadProjections() {
        // 队列闭包携带旧玩家与请求，绝不能跨世界会话按复用 id 执行。
        materialChanges.clear();
        // 观察面与定义租约同样属于旧世界会话：换世界即释放，不跨会话复用。
        releaseObservationState();
        clearBudgets();
        projections.clear();
        // 装载 = 换了一个世界会话：旧世界的运行身份与终态绝不能配给新世界里复用的投影 id
        runRecords.clear();
        clearSupplies();
        // 装载 = 换了一个世界会话：停机未收敛而保留的作业登记只欠收敛，绝不进入本会话的活动调度
        // （owner 线程与旧 world / player 引用见 carriedOverJobs 的说明）；本会话新登记的作业不受影响。
        carriedOverJobs.addAll(jobs.values());
        if (!carriedOverJobs.isEmpty()) {
            QzArchitect.LOG.warn("Carrying over " + carriedOverJobs.size() + " blueprint placement job"
                + " registration(s) left unsettled by the previous world session; they stay excluded from"
                + " this session's scheduling and are only retried through the bounded convergence entry");
        }
        long highest = 0L;
        int interrupted = 0;
        for (Projection projection : ProjectionStore.loadAll(worldDirectory)) {
            highest = Math.max(highest, projection.getId());
            if (!acceptsProjectionCount(projections.size() + 1)) {
                QzArchitect.LOG.error("Skipped projection {} on load: projection count exceeds VIEW_MAX_PROJECTIONS",
                    Long.valueOf(projection.getId()));
                continue;
            }
            // 装载只恢复存档，不解码蓝图、校验预算或补框；未知范围在首次主动 FILL 时补齐。
            // 先重放库存责任再决定可执行阶段：上个会话的生产者已不存在。
            boolean replayed = replayInventory(projection);
            if (isInFlight(projection.getState())) {
                projection.setState(ProjectionState.MARKED);
                projection.setProgress(0L, 0L);
                interrupted++;
                persist(projection, "resetting an interrupted job on load");
            } else if (replayed) {
                persist(projection, "replaying inventory responsibility on load");
            }
            projections.put(Long.valueOf(projection.getId()), projection);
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
    private void activateBudget(Projection projection, CellSource decoded) {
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
            boolean same = projection.hasSemanticBudget() && saved.getIdentity().equals(identity)
                && (previous == null || previous == environment);
            if (same && saved.getStatus() == BudgetStatus.VALID) {
                return;
            }
            BudgetComputation running = budgets.get(id);
            if (same && running != null && !running.isDone() && !running.environmentChanged()) {
                return;
            }
            if (running != null) {
                // 责任收敛成功才撤销登记：旧定义租约 close 失败时保留登记与原因，本次放弃重建
                //（沿用既有让步「下 tick 再启动解码与重建」），等 tick / 下一次激活先把旧责任收敛掉。
                if (!convergeBudget(running)) {
                    QzArchitect.LOG.error("The old budget definition lease of projection {} could not be"
                        + " released ({}); keeping its registration and postponing the rebuild",
                        Long.valueOf(projection.getId()), running.releaseFailure());
                    return;
                }
                budgets.remove(id, running);
            }
            CellSource blueprint = decoded == null ? decodeForActiveProjection(projection) : decoded;
            if (projections.get(id) != projection) {
                return;
            }
            long volume = new club.heiqi.qz_architect.blueprint.placement.BlueprintStateCursor(blueprint).getVolume();
            if (!same || saved.getStatus() != BudgetStatus.PARTIAL || saved.getExpectedVolume() != volume) {
                projection.beginBudget(identity, volume);
                markDirty(projection.getId());
            }
            budgets.put(id, new BudgetComputation(projection, blueprint, environment.rules, budgetEnvironment,
                environment, budgetReads::pumpReads));
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            if (projections.get(id) != projection) {
                return;
            }
            BudgetComputation running = budgets.get(id);
            // 同样「收敛成功才撤销登记」：激活失败不豁免旧租约的释放责任，close 失败保留登记待重试。
            if (running == null || convergeBudget(running)) {
                budgets.remove(id);
            } else {
                QzArchitect.LOG.error("The failed budget definition lease of projection {} could not be"
                    + " released ({}); keeping its registration so the responsibility stays traceable"
                    + " and retryable", Long.valueOf(projection.getId()), running.releaseFailure());
            }
            projection.failBudget(identity);
            markDirty(projection.getId());
            persist(projection, "failing budget activation");
            QzArchitect.LOG.warn("Could not activate blueprint budget for projection " + projection.getId(), failure);
        }
    }

    private void cancelBudget(long projectionId) {
        Long id = Long.valueOf(projectionId);
        BudgetComputation computation = budgets.get(id);
        // 责任收敛成功才撤销登记：定义租约 close 失败时登记与环境快照同进同出地保留，
        // 由 tick（advanceBudget 的幂等释放）与下一次清理入口重试，绝不「先摘登记再看成败」。
        if (computation == null || convergeBudget(computation)) {
            budgets.remove(id);
            budgetChecks.remove(id);
            return;
        }
        QzArchitect.LOG.error("The budget definition lease of projection {} could not be released ({});"
            + " keeping its registration so the responsibility stays traceable and retryable",
            id, computation.releaseFailure());
    }

    /**
     * 撤销全部预算登记：<b>定义租约责任收敛成功才撤销</b>。
     *
     * <p>此前无条件 {@code budgets.clear()} 会移除仍有重试责任的预算计算（其定义租约 close 失败、
     * 责任还挂在对象上），与 {@code stopNow} 的作业登记是同一类责任丢失。现在逐项有界同步重试
     * （{@link #convergeBudget}），成功才摘登记与对应环境快照；失败原样保留、记录失败原因，等待
     * 下一次清理入口或 tick 重试。环境重置（{@code budgetEnvironment} / 节拍）与登记撤销无关，照常执行。</p>
     */
    private void clearBudgets() {
        for (java.util.Iterator<Map.Entry<Long, BudgetComputation>> iterator = budgets.entrySet().iterator();
            iterator.hasNext();) {
            Map.Entry<Long, BudgetComputation> entry = iterator.next();
            if (convergeBudget(entry.getValue())) {
                iterator.remove();
                budgetChecks.remove(entry.getKey());
            } else {
                QzArchitect.LOG.error("A budget definition lease could not be released ({}); keeping its"
                    + " registration so the responsibility stays traceable and retryable",
                    entry.getValue().releaseFailure());
            }
        }
        budgetEnvironment = new BudgetEnvironment();
        ticksSinceBudgetView = 0;
    }

    /** 预算使用独立有界片；P2 未决结算期间不发布会抢先保存材料中间账的预算提交。 */
    private boolean advanceBudget(BudgetComputation computation, CellWorkBudget work) {
        boolean changed = false;
        boolean completed = false;
        Projection projection = computation.projection();
        Long id = Long.valueOf(projection.getId());
        if (projections.get(id) != projection || budgets.get(id) != computation) {
            // 登记已不属于本计算（换世界会话 / 被替换）：同样收敛成功才撤销自己的条目；
            // 「被替换」只发生在旧租约已收敛之后（activateBudget / clearBudgets 的守卫），
            // 因此这里要么无条目可摘、要么自己的条目还在表里等收敛。
            if (convergeBudget(computation)) {
                budgets.remove(id, computation);
            }
            return false;
        }
        ProjectionJob job = currentSessionJob(id.longValue());
        if (job instanceof BuildJob && ((BuildJob) job).stage() == BuildJob.Stage.SETTLING) {
            return false;
        }
        if (computation.environmentChanged()) {
            // 环境签名由扩展回调提供；失效检查耗尽预算时，下 tick 再启动解码与重建。
            if (work.hasTimeLeft()) activateBudget(projection, null);
            return false;
        }
        boolean committed = computation.step(work);
        if (projections.get(id) != projection || budgets.get(id) != computation) {
            return false;
        }
        if (committed) {
            markDirty(projection.getId());
            changed = true;
        }
        if (computation.isDone()) {
            // isDone 只说明「不再推进」：定义租约 close 失败时计算仍欠释放责任，收敛成功才撤销登记，
            // 保留在表里由下一 tick 的 step（isDone 内的幂等释放）重试。
            if (computation.isConverged()) {
                budgets.remove(id, computation);
            }
            if (committed) {
                // VALID 和 FAILED 都立即保存；partial 贡献与前缀由同一份 Projection checkpoint 保存。
                persist(projection, "completing the independent blueprint budget");
                completed = true;
            }
        }
        if (changed && (completed || ticksSinceBudgetView >= PROGRESS_TICKS_PER_FRAME)) {
            ticksSinceBudgetView = 0;
            broadcastView();
        }
        return committed && !computation.isDone();
    }

    /** @return 该状态是否表示"有执行器正在动这份投影"（这类状态都不跨重启） */
    private static boolean isInFlight(ProjectionState state) {
        return state == ProjectionState.BUILDING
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
        ProjectionJob running = currentSessionJob(id.longValue());
        if (running instanceof BuildJob && ((BuildJob) running).stage() == BuildJob.Stage.SETTLING) {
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
        // 区块装卸与方块事件只在 MinecraftForge 事件总线上发布；单独注册并单独注销（见 onServerStopping）。
        MinecraftForge.EVENT_BUS.register(this);
        forgeObservationRegistered = true;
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

        if (!acceptsProjectionCount(projections.size() + 1)) {
            QzArchitect.LOG.warn("Rejected projection create {}: projection count exceeds VIEW_MAX_PROJECTIONS",
                Long.valueOf(request.getRequestId()));
            receiptQuietly(sink, Receipt.created(Status.STATE_NOT_ALLOWED, 0L, request.getRequestId()));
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
                blueprint, request.getTransform(), MinecraftContributions.current());
            // 创建始终覆盖全域；方向在薄层执行启用前不接受客户端配置。
            // 仍对完整变换后 AABB 检查坐标溢出与世界边界。
            PlacementScope scope = resolveScope(transformed.getDimensions());
            RegionBounds bounds = MinecraftWorldDomain.at(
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
            // 完整蓝图超出世界边界时，MinecraftWorldDomain.at 的 IllegalArgumentException 映射为 OUT_OF_BOUNDS。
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
     * <p>FILL 只供料，BUILD 独立受理建造；CANCEL 统一终结，REEDIT 归一标记，MOVE 只移动锚点。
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
                cancelProjection(player, projection, request, sink);
                return;
            case REMOVE:
                removeProjection(player, projection, request, sink);
                return;
            case REEDIT:
                reedit(player, projection, sink);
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

    private boolean advanceSupply(SupplyRun run, CellWorkBudget work, Set<BuildJob> prepared) {
        SupplyMode mode = run.mode;
        Projection projection = run.projection;
        Long id = Long.valueOf(projection.getId());
        if (projections.get(id) != projection) {
            finishSupply(run, Status.PROJECTION_NOT_FOUND);
            return false;
        }
        ProjectionJob activeJob = currentSessionJob(projection.getId());
        // 未决材料先收敛；接管后的可靠供料收尾由 forgetSupplies 统一完成，不抢先保存中间账。
        if (pendingTakeovers.containsKey(id)
            || (activeJob instanceof BuildJob && ((BuildJob) activeJob).stage() == BuildJob.Stage.SETTLING)) return false;
        try {
            if (scopeFailure(run.player, projection.getDimension()) != null) {
                finishSupply(run, Status.WORLD_CHANGED);
                return false;
            }
            PendingMaterialDemand demand = null;
            BuildJob demandOwner = null;
            if (mode == SupplyMode.NORMAL) {
                if (!projection.hasSemanticBudget() || budgetChecks.get(id) != budgetEnvironment.current()) {
                    activateBudget(projection, null);
                    return false;
                }
                if (projection.getBudget().getStatus() == BudgetStatus.FAILED) {
                    finishSupply(run, Status.BLUEPRINT_INVALID);
                    return false;
                }
                if (projection.getBudget().getStatus() != BudgetStatus.VALID) return false;
            } else {
                ProjectionJob job = currentSessionJob(projection.getId());
                if (job instanceof BuildJob) {
                    demandOwner = (BuildJob) job;
                    demand = demandOwner.demand;
                    if (!demand.isComplete()) return false;
                } else {
                    BuildJob preparation = demandPreparations.get(id);
                    if (preparation == null) {
                        preparation = prepareDemand(run);
                        demandPreparations.put(id, preparation);
                    }
                    if (prepared.add(preparation)) preparation.step(work);
                    if (preparation.canContinueThisTick()) prepared.remove(preparation);
                    if (preparation.stage() == BuildJob.Stage.DONE) {
                        finishSupply(run, preparation.failureStatus == null
                            ? Status.PLACEMENT_FAILED : preparation.failureStatus);
                        return false;
                    }
                    demandOwner = preparation;
                    demand = preparation.demand;
                    if (!demand.isComplete()) return preparation.canContinueThisTick();
                }
            }
            if (!work.hasTimeLeft()) return false;
            final PendingMaterialDemand capturedDemand = demand;
            final long revision = demand == null ? 0L : demand.revision();
            final BudgetEnvironment.Snapshot sourceEnvironment = mode == SupplyMode.NORMAL ? budgetChecks.get(id) : null;
            final long sourceGeneration = projection.getBudget().getGeneration();
            Map<MaterialRequirement, Long> obligations = demandOwner == null
                ? Collections.<MaterialRequirement, Long>emptyMap() : demandOwner.supplyDemand();
            Map<MaterialIdentity, Long> beforeSupply = projection.getSuppliedTotals();
            Status result = transferSupply(projection, run.player, mode, obligations,
                () -> projections.get(id) == projection && pendingSupplies.contains(run)
                    && (capturedDemand == null || capturedDemand.revision() == revision)
                    && (sourceEnvironment == null || sourceEnvironment == budgetEnvironment.current()
                        && sourceGeneration == projection.getBudget().getGeneration()));
            for (Map.Entry<MaterialIdentity, Long> entry : projection.getSuppliedTotals().entrySet()) {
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
        return false;
    }

    /** 复用段准备器，只打开首个有界窗口；不会启动 BUILD、清运行账或进入世界写阶段。 */
    private BuildJob prepareDemand(SupplyRun run) throws IOException {
        Projection projection = run.projection;
        Blueprint blueprint = decodeForActiveProjection(projection);
        MinecraftContentRules rules = MinecraftContributions.current();
        TransformedPlacementCursor transformed = new TransformedPlacementCursor(blueprint,
            projection.getTransform(), rules);
        PlacementScope scope = resolveScope(transformed.getDimensions());
        ScopedPlacementCursor cursor = new ScopedPlacementCursor(transformed, scope, transformed);
        RegionBounds bounds = MinecraftWorldDomain.at(projection.getOriginX(), projection.getOriginY(),
            projection.getOriginZ(), cursor.getDimensions().getSizeX(), cursor.getDimensions().getSizeY(),
            cursor.getDimensions().getSizeZ());
        return new BuildJob(run.player, projection, (WorldServer) run.player.worldObj, cursor, bounds,
            run.identity, observations, MinecraftBlockIdentity.INSTANCE, rules, rules.components(),
            PlacementModeAdapterFactory.forPlayer(run.player), new PlacementItemCostResolver(rules),
            (target, required) -> null, (status, phase, placed, detail) -> {}, BuildJob.Purpose.PREPARE_DEMAND);
    }

    /**
     * 撤销供料侧登记：<b>动态需求准备器的资源责任收敛成功才撤销</b>。
     *
     * <p>{@code demandPreparations} 里的 {@code BuildJob} 持有定义租约 / 窗口列 / 未开工预留，释放失败时
     * 必须保留登记与失败诊断等待重试（无条件 clear 会把仍在重试责任中的准备器一起丢掉）；逐项走
     * {@link #converge(ProjectionJob)} 做有界同步重试，成功才摘登记。</p>
     *
     * <p>{@code pendingSupplies} 与 {@code supplyRecords} 只是<b>运行记录</b>：供料搬运在
     * {@code transferSupply} 内同步原子完成（成功即已入账、失败即已回退），它们不持有需要重试的
     * 资源责任，按「停机零发物」的既有语义随会话清空。</p>
     */
    private void clearSupplies() {
        for (java.util.Iterator<Map.Entry<Long, BuildJob>> iterator = demandPreparations.entrySet().iterator();
            iterator.hasNext();) {
            Map.Entry<Long, BuildJob> entry = iterator.next();
            if (converge(entry.getValue())) {
                iterator.remove();
            } else {
                QzArchitect.LOG.error("The dynamic demand preparation of projection {} still owns unsettled"
                    + " resources ({}) after {} bounded attempt(s); the registration is retained so the"
                    + " responsibility stays traceable and retryable",
                    new Object[] { entry.getKey(), entry.getValue().convergenceFailure(),
                        Integer.valueOf(RELEASE_RETRY_ATTEMPTS) });
            }
        }
        pendingSupplies.clear();
        supplyRecords.clear();
    }

    /**
     * 撤销一个动态需求准备器：<b>资源责任收敛成功才撤销登记</b>。
     *
     * <p>释放失败时保留登记与失败原因（{@code JobState.cleanupDiagnostic}）。重试通道有两条：运行期
     * {@code advanceSupply} 会对残留准备器继续 {@code step} 收尾（内部幂等释放），清理路径
     * （{@code clearSupplies} / {@link #stopNow()}）做有界同步重试——都不依赖「再 tick 才收敛」才不丢
     * 责任：清理路径自己就带重试。</p>
     */
    private void retirePreparation(Long id) {
        BuildJob preparation = demandPreparations.get(id);
        if (preparation == null) {
            return;
        }
        if (converge(preparation)) {
            demandPreparations.remove(id, preparation);
        } else {
            QzArchitect.LOG.warn("The dynamic demand preparation of projection {} could not release its"
                + " resources ({}); keeping its registration so the responsibility stays traceable and"
                + " retryable", id, preparation.convergenceFailure());
        }
    }

    private void forgetSupplies(long projectionId) {
        Long id = Long.valueOf(projectionId);
        for (SupplyRun run : new ArrayList<SupplyRun>(pendingSupplies)) {
            if (run.projection.getId() == projectionId) finishSupply(run,
                projections.containsKey(id) ? Status.STATE_NOT_ALLOWED : Status.PROJECTION_NOT_FOUND);
        }
        supplyRecords.remove(id);
        retirePreparation(id);
    }

    private void finishSupply(SupplyRun run, Status status) {
        pendingSupplies.remove(run);
        Projection projection = run.projection;
        Long id = Long.valueOf(projection.getId());
        // NORMAL 的完成不拥有动态准备器，不能把跨 tick 的 D 准备反复清零。
        if (run.mode == SupplyMode.REPLENISH) {
            retirePreparation(id);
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
        Map<MaterialRequirement, Long> demand, java.util.function.BooleanSupplier current) {
        if (scopeFailure(player, projection.getDimension()) != null) return Status.WORLD_CHANGED;
        if (!current.getAsBoolean()) return Status.PROJECTION_NOT_FOUND;
        Map<MaterialRequirement, Long> wanted = new LinkedHashMap<MaterialRequirement, Long>(demand);
        if (mode == SupplyMode.NORMAL) {
            wanted.clear();
            for (MaterialManifest.Entry entry : projection.getManifest().entries()) wanted.put(entry.getKey(),entry.getNeed());
            if (!projection.getManifest().fluidRequirements().isEmpty()) {
                // NORMAL 按来源预算/S 供料；已消费的 B 不能让同一来源义务再次搬运。
                MaterialBuffer supplied = new MaterialBuffer();
                for (Map.Entry<MaterialIdentity, Long> entry : projection.getSuppliedTotals().entrySet()) {
                    supplied.deposit(entry.getKey(), entry.getValue());
                }
                BudgetEnvironment.Snapshot environment = budgetChecks.get(Long.valueOf(projection.getId()));
                if (environment == null) return Status.BLUEPRINT_INVALID;
                wanted = environment.rules.planFluidSupply(wanted, projection.getManifest().fluidRequirements(), supplied);
            }
        }
        Map<MaterialRequirement, Long> missing = mode == SupplyMode.NORMAL
            ? MaterialAllocation.plan(wanted,projection.getSuppliedTotals()).missing()
            : projection.getBuffer().missing(wanted);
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
        retirePreparation(Long.valueOf(projection.getId()));
        final long projectionId = projection.getId();
        IndexedBlueprint definition = null;
        try {
            definition = PlacementBlueprints.openBuild(projection.getQzbp(), ServerPlacementConfig.decodePolicy());
            IndexedBlueprint blueprint = definition;
            activateBudget(projection, blueprint);
            if (projections.get(Long.valueOf(projectionId)) != projection) {
                receiptQuietly(sink, operationReceipt(Operation.BUILD, Status.PROJECTION_NOT_FOUND, projectionId));
                return;
            }
            MinecraftContentRules rules = MinecraftContributions.current();
            TransformedPlacementCursor transformed = new TransformedPlacementCursor(
                blueprint, projection.getTransform(), rules);
            PlacementScope scope = resolveScope(transformed.getDimensions());
            // 第三参必须给 transformed：它是唯一同时掌握源配对信息与目标坐标的一方
            //（{@code PlacementGroupSource}）。只传前两参会让 groupSource 恒 null ⇒
            // {@code groupOf()} 恒 none、{@code isGroupComplete()} 恒 true，有限组的整组语义
            //（整组单 token、一次收费、锚点先写、裁域残缺整组跳过）全部走不到。
            // 移除 / 移动路径不需要组语义，保持两参构造。
            ScopedPlacementCursor cursor = new ScopedPlacementCursor(transformed, scope, transformed);
            RegionBounds bounds = MinecraftWorldDomain.at(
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
                rules,
                rules.components(),
                modeAdapter,
                new PlacementItemCostResolver(rules),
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
                }, BuildJob.Purpose.BUILD, definition);
            // 定义索引由作业分步准备；它只定位蓝图，不是世界回滚账本。
            // 完整性失败按原解码分类，索引 I/O 与受理保存故障保留存储失败语义。
            jobs.put(Long.valueOf(projectionId), job);
            definition = null; // 资源责任转交 BuildJob；失败受理也由它统一释放。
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
            Status status = BuildJob.rejectionStatus(failure);
            receiptQuietly(sink, operationReceipt(Operation.BUILD,
                status == Status.PLACEMENT_FAILED ? Status.SERVER_STORAGE_UNAVAILABLE : status, projectionId));
        } finally {
            if (definition != null) {
                try {
                    definition.close();
                } catch (IOException cleanup) {
                    QzArchitect.LOG.warn("Could not release unaccepted BUILD definition", cleanup);
                }
            }
        }
    }

    /**
     * 唯一玩家交付入口：先停 BUILD 并收敛 R1-D，再冻结终结责任。
     * 未决收费凭据不能被 beginRun 或预留释放抢先清掉；CLOSING 不恢复成可建造状态。
     */
    private void cancelProjection(EntityPlayerMP player, Projection projection, OperationRequest request,
        ReceiptSink sink) {
        long id = projection.getId();
        String recipient = ownerIdOf(player);
        if (!projection.getOwnerId().equals(recipient)
            || (!projection.getClosingRecipient().isEmpty()
                && !projection.getClosingRecipient().equals(recipient))) {
            receiptQuietly(sink, operationReceipt(Operation.CANCEL, Status.OWNER_ONLY, id));
            return;
        }
        if (scopeFailure(player, projection.getDimension()) != null) {
            receiptQuietly(sink, operationReceipt(Operation.CANCEL, Status.WORLD_CHANGED, id));
            return;
        }
        PendingTakeover takeover = new PendingTakeover(
            () -> finishClosing(player, projection, request, sink),
            () -> {
                if (lockClosing(projection, recipient, request.getRequestId())) {
                    persist(projection, "停机保存已受理的终结责任");
                } else {
                    QzArchitect.LOG.error("Projection " + id + " could not freeze its accepted cancellation during"
                        + " server stop because its inventory responsibility could not be replayed");
                }
            });
        if (!abortInFlight(projection, takeover)) return;
        finishClosing(player, projection, request, sink);
    }

    /**
     * REMOVE 的异步入口：先冻结并持久化 CLOSING 责任，再由 BuildJob 分段清扫；重复请求在 CLOSING 边界拒绝。
     */
    private void removeProjection(EntityPlayerMP player, Projection projection, OperationRequest request, ReceiptSink sink) {
        long id = projection.getId();
        if (!projection.getOwnerId().equals(ownerIdOf(player))) {
            receiptQuietly(sink, operationReceipt(Operation.REMOVE, Status.OWNER_ONLY, id));
            return;
        }
        if (request.getRequestId() <= projection.getLastRemoveRequestId()) {
            receiptQuietly(sink, operationReceipt(Operation.REMOVE, Status.STALE_BATCH, id));
            return;
        }
        if (projection.getState() == ProjectionState.CLOSING) {
            receiptQuietly(sink, operationReceipt(Operation.REMOVE, Status.STATE_NOT_ALLOWED, id));
            return;
        }
        if (currentSessionJob(id) != null || pendingTakeovers.containsKey(Long.valueOf(id))) {
            receiptQuietly(sink, operationReceipt(Operation.REMOVE, Status.STATE_NOT_ALLOWED, id));
            return;
        }
        if (player.worldObj == null || player.dimension != projection.getDimension()
            || !(player.worldObj instanceof WorldServer)) {
            receiptQuietly(sink, operationReceipt(Operation.REMOVE, Status.WORLD_CHANGED, id));
            return;
        }
        if (scopeFailure(player, projection.getDimension()) != null) {
            receiptQuietly(sink, operationReceipt(Operation.REMOVE, Status.WORLD_CHANGED, id));
            return;
        }
        IndexedBlueprint definition = null;
        try {
            definition = PlacementBlueprints.openBuild(projection.getQzbp(), ServerPlacementConfig.decodePolicy());
            MinecraftContentRules rules = MinecraftContributions.current();
            TransformedPlacementCursor transformed = new TransformedPlacementCursor(
                definition, projection.getTransform(), rules);
            PlacementScope placementScope = PlacementScope.full(transformed.getDimensions().getSizeX(),
                transformed.getDimensions().getSizeY(), transformed.getDimensions().getSizeZ());
            ScopedPlacementCursor cursor = new ScopedPlacementCursor(transformed, placementScope, transformed);
            RegionBounds bounds = MinecraftWorldDomain.at(projection.getOriginX(), projection.getOriginY(),
                projection.getOriginZ(), cursor.getDimensions().getSizeX(), cursor.getDimensions().getSizeY(),
                cursor.getDimensions().getSizeZ());
            final long requestId = request.getRequestId();
            final RunIdentity identity = new RunIdentity(EPOCH, id, Operation.REMOVE.getCode(), allocateAttempt());
            if (!lockClosing(projection, ownerIdOf(player), requestId)) {
                receiptQuietly(sink, operationReceipt(Operation.REMOVE, Status.SERVER_STORAGE_UNAVAILABLE, id));
                return;
            }
            projection.setLastRemoveRequestId(requestId);
            if (!persist(projection, "受理 REMOVE 并冻结 CLOSING 责任")) {
                receiptQuietly(sink, operationReceipt(Operation.REMOVE, Status.SERVER_STORAGE_UNAVAILABLE, id));
                return;
            }
            ProjectionJob job = new BuildJob(player, projection, (WorldServer) player.worldObj, cursor, bounds, identity,
                observations, MinecraftBlockIdentity.INSTANCE, rules, rules.components(),
                PlacementModeAdapterFactory.forPlayer(player), new PlacementItemCostResolver(rules),
                new MaterialEscrow() {
                    @Override public Status escrow(Projection target, MaterialRequirements required) { return null; }
                }, new ProjectionSettled() {
                    @Override public void settled(Status status, RunPhase phase, long removed, ResultDetail detail) {
                        onRemoveSettled(player, projection, request, sink, identity, status, phase, removed, detail);
                    }
                }, BuildJob.Purpose.REMOVE, definition);
            jobs.put(Long.valueOf(id), job);
            definition = null;
            runRecords.put(Long.valueOf(id), new RunRecord(identity));
            receiptQuietly(sink, Receipt.accepted(Operation.REMOVE, Status.SUCCESS, id, identity, observations.tick()));
            broadcastView();
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            QzArchitect.LOG.warn("无法受理 REMOVE " + id, failure);
            receiptQuietly(sink, operationReceipt(Operation.REMOVE, BuildJob.rejectionStatus(failure), id));
        } finally {
            if (definition != null) {
                try { definition.close(); } catch (IOException cleanup) { QzArchitect.LOG.warn("无法释放 REMOVE 定义", cleanup); }
            }
        }
    }

    /** 清理结束后先保存容器；交付或删档失败继续保留 CLOSING，不重复执行清理。 */
    private void onRemoveSettled(EntityPlayerMP player, Projection projection, OperationRequest request,
        ReceiptSink sink, RunIdentity identity, Status status, RunPhase phase, long removed, ResultDetail detail) {
        long id = projection.getId();
        if (projections.get(Long.valueOf(id)) != projection) return;
        if (!persist(projection, "保存 REMOVE 清理结果与容器余额")) {
            status = Status.SERVER_STORAGE_UNAVAILABLE;
        } else if (status == Status.SUCCESS && phase == RunPhase.DONE) {
            Status scope = scopeFailure(player, projection.getDimension());
            status = scope != null ? scope : BalanceSettlement.deliver(player, projection,
                target -> persist(target, "保存 REMOVE 交付结果"));
            if (status == Status.SUCCESS && retainsUnresolvedTransfers(projection)) {
                status = Status.STATE_NOT_ALLOWED;
            }
            if (status == Status.SUCCESS) {
                cancelBudget(id);
                forgetSupplies(id);
                if (ProjectionStore.delete(worldDirectory, id)) {
                    projections.remove(Long.valueOf(id));
                    resetObservation(id);
                    ProjectionJob finishedJob = jobs.remove(Long.valueOf(id));
                    if (finishedJob != null) finishedJob.releaseResources();
                    dirtyProjections.remove(Long.valueOf(id));
                    storageFailures.remove(Long.valueOf(id));
                } else {
                    status = Status.SERVER_STORAGE_UNAVAILABLE;
                }
            }
        }
        if (status != Status.SUCCESS && phase == RunPhase.DONE) {
            phase = removed > 0L ? RunPhase.PARTIAL_ERROR : RunPhase.FAILED;
        }
        RunOutcome outcome = new RunOutcome(identity, phase, status, detail, RunCounters.unknown());
        recordOutcome(id, outcome);
        broadcastView();
        receiptQuietly(sink, Receipt.settled(Operation.REMOVE, id, outcome, observations.tick()));
    }

    /** 已受理的取消在跨 tick 收敛后必须形成责任，玩家离开不能把它退回可建造状态。 */
    private void finishClosing(EntityPlayerMP player, Projection projection, OperationRequest request, ReceiptSink sink) {
        long id = projection.getId();
        String recipient = ownerIdOf(player);
        cancelBudget(id);
        // 已交完并成功保存的责任只剩删档；删档故障不重走交付，也不再改写余额。
        boolean deletionOnly = projection.getState() == ProjectionState.CLOSING
            && projection.getBuffer().isEmpty() && !dirtyProjections.contains(Long.valueOf(id))
            && !storageFailures.containsKey(Long.valueOf(id));
        boolean locked = lockClosing(projection, recipient, request.getRequestId());
        // 每次主动重试先保存当前剩余责任；交付后保存失败不能回补已扣 B。
        Status status;
        if (!locked) {
            status = Status.SERVER_STORAGE_UNAVAILABLE;
        } else if (deletionOnly) {
            status = Status.SUCCESS;
        } else if (scopeFailure(player, projection.getDimension()) != null) {
            status = persist(projection, "保存等待取消者返回的终结责任")
                ? Status.WORLD_CHANGED : Status.SERVER_STORAGE_UNAVAILABLE;
        } else {
            status = BalanceSettlement.deliver(player, projection,
                target -> persist(target, "保存终结责任与交付结果"));
        }
        if (status == Status.SUCCESS && retainsUnresolvedTransfers(projection)) {
            status = Status.STATE_NOT_ALLOWED;
        }
        if (status == Status.SUCCESS) {
            if (ProjectionStore.delete(worldDirectory, id)) {
                projections.remove(Long.valueOf(id));
                resetObservation(id);
                runRecords.remove(Long.valueOf(id));
                forgetSupplies(id);
                dirtyProjections.remove(Long.valueOf(id));
                storageFailures.remove(Long.valueOf(id));
            } else {
                status = Status.SERVER_STORAGE_UNAVAILABLE;
            }
        }
        RunIdentity identity = new RunIdentity(EPOCH, id, Operation.CANCEL.getCode(), allocateAttempt());
        RunOutcome outcome = terminalOutcome(Operation.CANCEL, status, ResultDetail.none(), identity);
        if (projections.containsKey(Long.valueOf(id))) recordOutcome(id, outcome);
        broadcastView();
        receiptQuietly(sink, Receipt.settled(Operation.CANCEL, id, outcome, observations.tick()));
    }

    /**
     * 只在 R1-D 收敛后冻结最终责任；正常终结与停机共用，不在这里向玩家发物。
     *
     * @return false 表示库存责任重放失败而没有冻结：带着未入账返还的 CLOSING 永远写不进存档，
     *         调用方必须按存储不可用回报，不能继续交付或删档
     */
    private static boolean lockClosing(Projection projection, String recipient, long requestId) {
        if (projection.getState() == ProjectionState.CLOSING) return true;
        // 期初余额冻结的是重放后的 B：未尝试的扣款撤回、返还入账之后再冻结，未知责任保持 SETTLING。
        try {
            InventoryRecovery.replay(projection,
                projection.getInventoryLedger().pendingSettlements(projection.getId()));
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Could not replay the inventory responsibility of projection "
                + projection.getId() + " before closing it; the closing is not frozen", failure);
            return false;
        }
        Map<MaterialIdentity, Long> opening = new LinkedHashMap<MaterialIdentity, Long>();
        for (MaterialBuffer.Entry entry : projection.getBuffer().entries()) {
            opening.put(entry.getKey(), Long.valueOf(entry.getAmount()));
        }
        projection.setClosing(recipient, requestId, opening);
        projection.setState(ProjectionState.CLOSING);
        projection.setProgress(0L, 0L);
        return true;
    }

    /**
     * 终结删档前的守卫：仍有已扣款、效果未证明的责任（SETTLING）时保留存档与 CLOSING。
     *
     * <p>删档会让这份持久责任连同存档一起消失，之后再无处解决或追溯；因此交付完成也只回报
     * {@link Status#STATE_NOT_ALLOWED}，等责任被证明后由下一次终结请求删档。</p>
     */
    private static boolean retainsUnresolvedTransfers(Projection projection) {
        if (!projection.getInventoryLedger().hasUnresolvedTransfers()) return false;
        QzArchitect.LOG.warn("Projection " + projection.getId() + " keeps its archive while closing: an inventory"
            + " transfer is still unresolved");
        return true;
    }

    /**
     * 重放库存责任（{@link InventoryRecovery}）；调用时不得有生产者持有这些责任。
     *
     * <p>重放失败（如入账溢出）只记录，不阻断装载或接管。失败前已收敛的条目（RESERVED 撤回、ATTEMPTING
     * 转未知）留在内存里，它们仍是合法状态，之后任何一次落盘都会带上；只有返还尚未入账，下次重放幂等地再来。
     * 终结走 {@link #lockClosing} 自己的重放，失败即不冻结。</p>
     *
     * @return 是否改动了责任账或容器
     */
    private static boolean replayInventory(Projection projection) {
        try {
            return InventoryRecovery.replay(projection,
                projection.getInventoryLedger().pendingSettlements(projection.getId()));
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Could not replay the inventory responsibility of projection "
                + projection.getId(), failure);
            return false;
        }
    }

    /** 纯标记平移：只提交锚点与边界，零世界写，S/B 与预算身份不变。 */
    private void move(EntityPlayerMP player, Projection projection, OperationRequest request, ReceiptSink sink) {
        long id = projection.getId();
        if (!projection.getOwnerId().equals(ownerIdOf(player))) {
            receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.OWNER_ONLY, id));
            return;
        }
        if (projection.getState() == ProjectionState.CLOSING) {
            receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.STATE_NOT_ALLOWED, id));
            return;
        }
        // 受理 BUILD 后即冻结，零写失败也不能移动。
        if (hasBeenBuilt(projection)) {
            receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.ALREADY_BUILT, id));
            return;
        }
        if (scopeFailure(player, projection.getDimension()) != null) {
            receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.WORLD_CHANGED, id));
            return;
        }
        try {
            Blueprint blueprint = PlacementBlueprints.decode(projection.getQzbp(), ServerPlacementConfig.decodePolicy());
            TransformedPlacementCursor cursor = new TransformedPlacementCursor(
                blueprint, projection.getTransform(), MinecraftContributions.current());
            RegionBounds target = MinecraftWorldDomain.at(request.getOriginX(), request.getOriginY(), request.getOriginZ(),
                cursor.getDimensions().getSizeX(), cursor.getDimensions().getSizeY(), cursor.getDimensions().getSizeZ());
            int oldX = projection.getOriginX();
            int oldY = projection.getOriginY();
            int oldZ = projection.getOriginZ();
            RegionBounds oldBounds = projection.getBounds();
            projection.moveTo(request.getOriginX(), request.getOriginY(), request.getOriginZ(), target);
            if (!persist(projection, "提交投影锚点")) {
                projection.moveTo(oldX, oldY, oldZ, oldBounds);
                receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.SERVER_STORAGE_UNAVAILABLE, id));
                return;
            }
            // 动态需求准备绑定旧位置；未提交来源动作可撤销后在新锚点重算，不动材料与预算。
            // 撤销同样「收敛成功才摘登记」：释放失败的准备器保留登记待重试。
            retirePreparation(Long.valueOf(id));
            // MOVE 生成新代观察：旧位置读数立即失效，观察面在下一个 tick 按新锚点重建。
            resetObservation(id);
            receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.SUCCESS, id));
            broadcastView();
        } catch (IllegalArgumentException failure) {
            receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.OUT_OF_BOUNDS, id));
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            QzArchitect.LOG.warn("无法计算投影移动边界 " + id, failure);
            receiptQuietly(sink, operationReceipt(Operation.MOVE, Status.MALFORMED_BLUEPRINT, id));
        }
    }

    /** REEDIT 仅把未受理 BUILD 的可编辑状态归一 MARKED，不重开同一 id 的定义编辑。 */
    private void reedit(EntityPlayerMP player, Projection projection, ReceiptSink sink) {
        if (!projection.getOwnerId().equals(ownerIdOf(player))) {
            QzArchitect.LOG.warn("Rejected a projection re-edit for " + projection.getId() + " from "
                + player.getCommandSenderName() + " (not the owner)");
            receiptQuietly(sink, operationReceipt(Operation.REEDIT, Status.OWNER_ONLY, projection.getId()));
            return;
        }
        // 参数冻结：已经开始过建造的投影不允许再编辑（用户 2026-09-20 裁定）。理由与判据见
        // Status.ALREADY_BUILT；已建成的块留在世界里，追着它们改参数只会让定义与事实分叉。
        if (projection.getState() == ProjectionState.CLOSING) {
            receiptQuietly(sink, operationReceipt(Operation.REEDIT, Status.STATE_NOT_ALLOWED, projection.getId()));
            return;
        }
        if (hasBeenBuilt(projection)) {
            QzArchitect.LOG.info("Rejected a projection re-edit for " + projection.getId()
                + ": it has already been built");
            receiptQuietly(sink, operationReceipt(Operation.REEDIT, Status.ALREADY_BUILT, projection.getId()));
            return;
        }
        if (!abortInFlight(projection, new PendingTakeover(() -> reedit(player, projection, sink), null))) {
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

    /** 停 BUILD 并按 R1-D 收敛未决后释放预留；未收敛时续操作排队，不清凭据。 */
    private boolean abortInFlight(Projection projection, PendingTakeover takeover) {
        Long id = Long.valueOf(projection.getId());
        ProjectionJob running = currentSessionJob(projection.getId());
        if (running == null) {
            forgetSupplies(projection.getId());
            return true;
        }
        if (running instanceof BuildJob) {
            BuildJob build = (BuildJob) running;
            build.abortWithoutRollback();
            if (build.stage() != BuildJob.Stage.DONE) {
                pendingTakeovers.put(id, takeover);
                return false;
            }
        }
        // 已按 R1-D 收敛，才允许供料收尾保存或释放准备器。
        forgetSupplies(projection.getId());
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
        // BUILD 已停止并完成内部结算；CLOSING 从不经此归一。被中止作业持有的库存责任随之重放；
        // CLOSING 的责任在冻结前已重放，此后再入账会越过冻结的期初余额，因此不在这里重放。
        boolean replayed = projection.getState() != ProjectionState.CLOSING && replayInventory(projection);
        if (isInFlight(projection.getState())) {
            projection.setState(ProjectionState.MARKED);
            projection.setProgress(0L, 0L);
            if (!persist(projection, "a takeover that aborted an in-flight job")) {
                QzArchitect.LOG.error("Projection " + projection.getId() + " was normalized to awaiting fill"
                    + " in memory after a takeover, but the world save could not be updated; a restart"
                    + " resolves it the same way (in-flight states are reset to awaiting fill)");
            }
            broadcastView();
        } else if (replayed && !persist(projection, "replaying inventory responsibility after a takeover")) {
            QzArchitect.LOG.error("Projection " + projection.getId() + " replayed its inventory responsibility"
                + " after a takeover, but the world save could not be updated; a restart replays it again");
        }
        if (running instanceof BuildJob) ((BuildJob) running).publishRefundObservations();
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
            // 终态保留本片尚未满足的真实义务；不持有整个执行器或重读世界。
            RunRecord completed = runRecords.get(Long.valueOf(projectionId));
            if (completed != null && job instanceof BuildJob) {
                completed.remainingDemand = ((BuildJob) job).supplyDemand();
            }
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
            // 失败终态必须留痕，不再要求「有位置」才打：终态码本身与首失败定位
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
        // BUILD 写点已在写入时逐格 onBuildCellWritten -> invalidateCell 失效：本轮结束不得再做整面
        // 失效，整面 reset 会清空无关事实、把小范围刷新放大成全投影重扫，违背局部刷新口径；
        // 只有目标定义变化（MOVE / 删除 / 重新定义）才走 invalidateAll。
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
            // 公开广播只同步投影元数据；观察摘要与逐格事实必须走 buildView(player) 的连接代授权路径。
            readouts.add(readoutOf(projection, revision, ProjectionReadout.ObservationSummary.empty()));
        }
        return new View(readouts, revision);
    }

    /**
     * 某个玩家连接的授权视图：观察摘要由服务端按该玩家的连接代与授权视距判定后携带。
     *
     * <p><b>为什么不改 {@link #buildView()} / {@code broadcastView}</b>：公开投影框、材料行与既有广播
     * 语义不得收窄。登录是既有的 per-player 发送路径，只有这里按连接代裁剪观察摘要；未授权的玩家
     * 不携带任何观察摘要（也不泄露位置与明细）。观察摘要取自 {@code readout}，不是全局 {@code snapshot}。</p>
     */
    View buildView(EntityPlayerMP player) {
        long revision = observations.tick();
        ConnectionEpoch epoch = player == null || player.getUniqueID() == null ? null
            : ServerSessionRegistry.getInstance().epochOf(player.getUniqueID(), player);
        Map<Long, RegionBounds> authorizedViews = new LinkedHashMap<Long, RegionBounds>();
        List<Projection> ordered = new ArrayList<Projection>(projections.values());
        for (Projection projection : ordered) {
            if (epoch == null) continue;
            RegionBounds view = projectionObservations.authorizedView(projection.getId(), epoch);
            if (view != null && projection.getDimension() == player.dimension) {
                authorizedViews.put(Long.valueOf(projection.getId()), view);
            }
        }
        Map<Long, ObservationDelta> deltas = new LinkedHashMap<Long, ObservationDelta>();
        if (epoch != null && !ordered.isEmpty() && !authorizedViews.isEmpty()) {
            long cursorKey = epoch.value();
            int start = observationViewCursors.containsKey(Long.valueOf(cursorKey))
                ? observationViewCursors.get(Long.valueOf(cursorKey)).intValue() : 0;
            int eligibleRemaining = authorizedViews.size();
            int remaining = ObservationDelta.MAX_STATES;
            int nextCursor = start;
            for (int offset = 0; offset < ordered.size() && remaining > 0; offset++) {
                int index = (start + offset) % ordered.size();
                Projection projection = ordered.get(index);
                RegionBounds view = authorizedViews.get(Long.valueOf(projection.getId()));
                if (view == null) continue;
                int allocation = Math.max(1, remaining / Math.max(1, eligibleRemaining));
                ObservationDelta delta = projectionObservations.delta(projection.getId(), view, epoch, allocation);
                if (delta != null) {
                    deltas.put(Long.valueOf(projection.getId()), delta);
                    remaining -= Math.max(1, delta.getStates().size());
                } else {
                    remaining -= 1;
                }
                eligibleRemaining--;
                nextCursor = (index + 1) % ordered.size();
            }
            observationViewCursors.put(Long.valueOf(cursorKey), Integer.valueOf(nextCursor));
        }
        List<ProjectionReadout> readouts = new ArrayList<ProjectionReadout>(projections.size());
        for (Projection projection : ordered) {
            RegionBounds view = epoch == null ? null : authorizedViews.get(Long.valueOf(projection.getId()));
            ProjectionReadout.ObservationSummary observation = view == null || epoch == null
                ? ProjectionReadout.ObservationSummary.empty()
                : observationSummaryFor(projectionObservations, projection.getId(), view, epoch);
            ProjectionReadout readout = readoutOf(projection, revision, observation);
            ObservationDelta delta = deltas.get(Long.valueOf(projection.getId()));
            if (delta != null) readout.withObservationDelta(delta);
            readouts.add(readout);
        }
        return new View(readouts, revision, true);
    }

    /**
     * @param projection 投影
     * @return 该投影的世界范围；服务端算不出这份范围时为 null（<b>当前格式下 bounds 未知</b>：
     *         蓝图读不回来 / 受理时未算出，与旧档无关），客户端因此不画框，但读数照旧下发——
     *         投影是玩家资产，看不见框不等于可以把它从列表里抹掉
     */
    private static ProjectionBox boxOf(Projection projection) {
        RegionBounds bounds = projection.getBounds();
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
        ProjectionJob job = currentSessionJob(projectionId);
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
        return readoutOf(projection, revision, observationSummary(projection.getId()));
    }

    /**
     * 带调用方给定观察摘要的读数：登录一对一下发时传按该玩家连接代判定出的摘要，广播时传服务端全局摘要。
     *
     * <p><b>公开语义不变</b>：投影框、材料行、在途快照、状态与进度都照旧；观察摘要只是可选附加段。</p>
     */
    private ProjectionReadout readoutOf(Projection projection, long revision,
        ProjectionReadout.ObservationSummary observation) {
        ProjectionJob active = currentSessionJob(projection.getId());
        BuildJob preparation = demandPreparations.get(Long.valueOf(projection.getId()));
        BuildJob demandOwner = active instanceof BuildJob ? (BuildJob) active : preparation;
        PendingMaterialDemand pendingDemand = demandOwner == null ? null : demandOwner.demand;
        RunRecord completed = runRecords.get(Long.valueOf(projection.getId()));
        DemandStatus demandStatus = pendingDemand == null
            ? completed == null || completed.remainingDemand.isEmpty() ? DemandStatus.UNKNOWN : DemandStatus.VALID
            : pendingDemand.isComplete() ? DemandStatus.VALID : DemandStatus.PREPARING;
        Map<MaterialRequirement, Long> demand = demandOwner != null ? demandOwner.supplyDemand()
            : completed == null ? Collections.<MaterialRequirement, Long>emptyMap() : completed.remainingDemand;
        MaterialManifest manifest = projection.getManifest();
        BudgetSnapshot budget = projection.getBudget();
        MaterialBuffer buffer = projection.getBuffer();
        List<ProjectionReadout.MaterialLine> lines =
            new ArrayList<ProjectionReadout.MaterialLine>(manifest.size() + buffer.size());
        boolean truncated = false;
        if (!manifest.isEmpty() || !buffer.isEmpty() || !demand.isEmpty() || !projection.getSuppliedTotals().isEmpty()) {
            Set<MaterialRequirement> keys = new LinkedHashSet<MaterialRequirement>(demand.keySet());
            for (MaterialManifest.Entry entry : manifest.entries()) keys.add(entry.getKey());
            Map<MaterialIdentity, Long> balances = new LinkedHashMap<MaterialIdentity, Long>();
            for (MaterialBuffer.Entry entry : buffer.entries()) balances.put(entry.getKey(),entry.getAmount());
            Set<MaterialIdentity> assets = new LinkedHashSet<MaterialIdentity>(balances.keySet());
            assets.addAll(projection.getSuppliedTotals().keySet());
            for (MaterialIdentity identity : assets) {
                boolean described = false;
                for (MaterialRequirement key : keys) if (key.matches(identity)) { described = true; break; }
                if (!described) keys.add(MaterialRequirement.exact(identity));
            }
            Map<MaterialRequirement, Long> capacities = new LinkedHashMap<MaterialRequirement, Long>();
            for (MaterialRequirement key : keys) capacities.put(key,Long.MAX_VALUE);
            MaterialAllocation visibleBalance = MaterialAllocation.plan(capacities,balances);
            MaterialAllocation visibleSupply = MaterialAllocation.plan(capacities,projection.getSuppliedTotals());
            Map<MaterialRequirement, Long> missing = buffer.missing(demand);
            for (MaterialRequirement key : keys) {
                if (lines.size() >= BlueprintPlacementProtocol.VIEW_MAX_MATERIAL_ENTRIES) { truncated = true; break; }
                long balance = 0L, supplied = 0L;
                for (long amount : visibleBalance.forRequirement(key).values()) balance = Math.addExact(balance,amount);
                for (long amount : visibleSupply.forRequirement(key).values()) supplied = Math.addExact(supplied,amount);
                MaterialIdentity sample = key.sample();
                lines.add(new ProjectionReadout.MaterialLine(
                    MaterialIdentities.name(sample), MaterialIdentities.damage(sample),
                    key.isExact() ? MaterialIdentities.hasTag(sample) : key.requiredComponents().length != 0,
                    demand.getOrDefault(key,0L), balance,
                    budget.getStatus() == BudgetStatus.UNKNOWN ? 0L : manifest.needOf(key),
                    budget.getStatus() == BudgetStatus.VALID ? manifest.needOf(key) : 0L,
                    supplied, missing.getOrDefault(key,0L), 0L));
            }
        }
        // 在途读执行器的快照；读不出来时仍然交出已冻结的身份（读数可以缺失，身份不可以）。
        // 终态之后作业早已从在途表摘掉，身份与终态由运行记录给出——查询因此不会在收口那一刻失明。
        RunSnapshot run = snapshotOf(projection.getId(), revision);
        RunRecord record = runRecords.get(Long.valueOf(projection.getId()));
        RunIdentity identity = run != null ? run.getIdentity()
            : record == null ? null : record.identity;
        RunOutcome outcome = run == null && record != null ? record.outcome : null;
        ProjectionReadout readout = new ProjectionReadout(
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
        // 观察摘要随既有读数下发：公开投影框与既有广播语义不变，只增加服务端已确认的目标分桶。
        return observation != null && observation.isPresent()
            ? readout.withObservation(observation).withBlueprintDigest(projection.getQzbpDigest()) : readout;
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
     * 通用操作回执：BUILD 成功接下时发送受理帧，MOVE/REEDIT 完成或请求拒绝发送终态。
     *
     * <p>FILL 使用独立供料回执；CANCEL 等未决结算收敛并尝试交付后发送终态。
     * 不能把异步作业的成功受理标成已完成。</p>
     */
    private static Receipt operationReceipt(Operation operation, Status status, long projectionId) {
        // 只有"已接下并开始执行"才是受理帧；拒绝同样是终态（这次操作到此结束，不会再发第二帧）
        return status == Status.SUCCESS
            && (operation == Operation.BUILD)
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
     * @return 该投影在<b>当前世界会话</b>里的在途执行器；上一会话遗留、只欠收敛的登记返回 null。
     *
     * <p>注册表里所有「当前在途执行器是谁」的读取（推进、读数、落盘节拍、预算 / 供料闸门、接管中止）
     * 都必须走这里：判据只有一条（见 {@link #carriedOverJobs}），否则漏掉一个入口就会把旧会话的作业
     * （owner 线程与旧 world / player 引用在构造时已固定）当成今天的活动项。</p>
     */
    private ProjectionJob currentSessionJob(long projectionId) {
        ProjectionJob job = jobs.get(Long.valueOf(projectionId));
        return job != null && carriedOverJobs.contains(job) ? null : job;
    }

    // ── 持久投影观察（任务 13） ────────────────────────────────────────────────────────

    /**
     * 服务端 tick 的观察推进：懒装配观察面（同维度有玩家且投影有范围），再按统一格预算推进。
     *
     * <p>观察不接管 BUILD、付款或终结；装配失败只影响读数质量，不改变业务结论。规则代变化由内容
     * 注册表修订号驱动，旧解释立即失效并重新收敛。未加载区块只记待确认，不强制加载。</p>
     */
    private void advanceObservation() {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null) { return; }
        // 清单生命周期独立于事实计算；空表也必须撤回所有观察授权。
        observationTick++;
        refreshOnlineObservationAuthorizations(server);
        if (!projections.isEmpty() && MinecraftContributions.isFrozen()) {
            long ruleRevision = Math.max(1L, MinecraftContributions.current().snapshot().revision());
            int preparationUnits = OBSERVATION_PREPARATION_UNITS_PER_TICK;
            for (Projection projection : projections.values()) {
                long projectionId = projection.getId();
                if (onlineObservationEpoch(projection, server) == null) {
                    dropObservationPreparation(projectionId);
                    if (projectionObservations.isInstalled(projectionId)) {
                        observationResetsAfterInvalidation.add(Long.valueOf(projectionId));
                    }
                    continue;
                }
                observationResetsAfterInvalidation.remove(Long.valueOf(projectionId));
                ObservationGeneration installed = projectionObservations.generation(projectionId);
                if (installed != null && installed.ruleGeneration() != ruleRevision) {
                    // 新代必须换掉冻结解释闭包，先投递旧事实失效，再按同一准备预算重装。
                    projectionObservations.onRuleGeneration(projectionId, ruleRevision);
                    sendObservationInvalidationsBeforeReset(server, projectionId);
                    resetObservation(projectionId);
                }
                preparationUnits -= ensureObservation(projection, server, ruleRevision, preparationUnits);
                if (!projectionObservations.isInstalled(projectionId)) {
                    continue;
                }

            }
            projectionObservations.tick(
                new ProjectionObservationService.ObservationBudget(OBSERVATION_CELLS_PER_TICK));
        }
        // 即便没有运行中的 BUILD 也持续轮转事实页；公开广播不具备观察授权语义。
        if (observationTick % PROGRESS_TICKS_PER_FRAME == 0L) {
            Object manager = server.getConfigurationManager();
            if (manager instanceof net.minecraft.server.management.ServerConfigurationManager) {
                for (Object candidate : ((net.minecraft.server.management.ServerConfigurationManager) manager).playerEntityList) {
                    if (candidate instanceof EntityPlayerMP) {
                        EntityPlayerMP player = (EntityPlayerMP) candidate;
                        BlueprintPlacementNetwork.sendView(player, buildView(player));
                        sendPendingObservationInvalidations(player, 64);
                    }
                }
            }
            for (Long projectionId : new ArrayList<Long>(observationResetsAfterInvalidation)) {
                if (!projectionObservations.hasActiveAuthorization(projectionId.longValue())) {
                    resetObservation(projectionId.longValue());
                }
                observationResetsAfterInvalidation.remove(projectionId);
            }
        }
    }

    /**
     * 懒装配一份投影的观察面：先跨 tick 推进索引屏障（{@link ObservationPreparation}），ready 之后才
     * 构造游标并安装。`IndexedBlueprint#getCell` 在 ready 之前抛异常，提前构造游标会把整格误判为不支持。
     *
     * <p>打开 / 推进失败按有界退避重试，退避期内不重开定义、不每 tick 刷 WARN；失败与卸载都在这里
     * 关闭租约。观察预算与装配预算分开：准备消耗 {@code OBSERVATION_PREPARATION_UNITS_PER_TICK}，
     * 观察消耗 {@code OBSERVATION_CELLS_PER_TICK}，总量都不随投影数增长。</p>
     *
     * @return 本次消耗的索引推进单位数
     */
    private int ensureObservation(Projection projection, MinecraftServer server, long ruleRevision, int budget) {
        long id = projection.getId();
        if (projectionObservations.isInstalled(id) || projection.getBounds() == null) {
            return 0;
        }
        ObservationPreparation preparation = observationPreparations.get(Long.valueOf(id));
        if (preparation == null) {
            Long retryAfter = observationRetryAfter.get(Long.valueOf(id));
            if (retryAfter != null && observationTick < retryAfter.longValue()) {
                return 0;
            }
            try {
                preparation = ObservationPreparation.open(
                    projection.getQzbp(), PlacementBlueprints.decodePolicy());
                observationPreparations.put(Long.valueOf(id), preparation);
            } catch (IOException | RuntimeException | LinkageError failure) {
                recordObservationPreparationFailure(id, failure);
                return 0;
            }
        }
        int used = 0;
        try {
            used = preparation.advance(Math.max(0, budget));
        } catch (IOException | RuntimeException | LinkageError failure) {
            recordObservationPreparationFailure(id, failure);
            dropObservationPreparation(id);
            return 0;
        }
        if (preparation.isReady()) {
            installPreparedObservation(projection, server, ruleRevision, preparation, id);
        }
        return used;
    }

    /** 准备就绪后构造游标并安装；失败关闭已取出的租约并退避，条件不足则保留准备等下个 tick。 */
    private void installPreparedObservation(Projection projection, MinecraftServer server, long ruleRevision,
        ObservationPreparation preparation, long id) {
        RegionBounds bounds = projection.getBounds();
        ConnectionEpoch epoch = onlineObservationEpoch(projection, server);
        WorldServer world = server.worldServerForDimension(projection.getDimension());
        if (bounds == null || epoch == null || world == null) {
            return;
        }
        MinecraftContentRules rules = MinecraftContributions.current();
        IndexedBlueprint definition = null;
        try {
            definition = preparation.detach();
            TransformedPlacementCursor transformed =
                new TransformedPlacementCursor(definition, projection.getTransform(), rules);
            ScopedPlacementCursor cursor = new ScopedPlacementCursor(
                transformed, resolveScope(transformed.getDimensions()), transformed);
            MinecraftPlacementWorldBridge bridge = new MinecraftPlacementWorldBridge(
                world, rules, new MinecraftTileEntityDataAdapter(), MinecraftBlockIdentity.INSTANCE);
            ObservationGeneration generation = observationSeeds.next(id, ruleRevision, epoch);
            projectionObservations.install(id, projection.getDimension(), bounds,
                new ObservationPlane(projection, cursor, rules, bounds),
                new WorldObservation(world, bridge), generation);
            observationDefinitions.put(Long.valueOf(id), definition);
            // 所有权已移交观察面：finally 不得再关它。
            definition = null;
            observationSeeds.record(id, generation);
            observationFailures.remove(Long.valueOf(id));
            observationRetryAfter.remove(Long.valueOf(id));
            // 懒装配补授权：首玩家登录可能早于本次安装，那时 subscribe 已被静默丢弃。
            subscribeOnlinePlayers(projection, server, bounds);
        } catch (RuntimeException | LinkageError failure) {
            recordObservationPreparationFailure(id, failure);
        } finally {
            if (definition != null) {
                try {
                    definition.close();
                } catch (IOException failure) {
                    QzArchitect.LOG.warn("Could not release an uninstalled observation definition lease", failure);
                }
            }
            dropObservationPreparation(id);
        }
    }

    /** 记录一次装配失败并按有界指数退避安排重试；退避期内不重开定义。 */
    private void recordObservationPreparationFailure(long projectionId, Throwable failure) {
        Long key = Long.valueOf(projectionId);
        int failures = observationFailures.containsKey(key)
            ? observationFailures.get(key).intValue() + 1 : 1;
        observationFailures.put(key, Integer.valueOf(failures));
        long delay = ObservationPreparation.retryDelayTicks(failures);
        observationRetryAfter.put(key, Long.valueOf(observationTick + delay));
        QzArchitect.LOG.warn("Could not prepare the persistent observation plane for projection "
            + projectionId + "; retrying in " + delay + " ticks", failure);
    }

    /** 关闭并移除一份准备中的租约；未准备好或已失败都必须真正关闭，已移交时为无操作。 */
    private void dropObservationPreparation(long projectionId) {
        ObservationPreparation preparation = observationPreparations.remove(Long.valueOf(projectionId));
        if (preparation == null) {
            return;
        }
        try {
            preparation.close();
        } catch (IOException failure) {
            QzArchitect.LOG.warn("Could not release an observation preparation lease for projection "
                + projectionId, failure);
        }
    }

    private void refreshOnlineObservationAuthorizations(MinecraftServer server) {
        Object manager = server.getConfigurationManager();
        if (!(manager instanceof net.minecraft.server.management.ServerConfigurationManager)) return;
        for (Object candidate : ((net.minecraft.server.management.ServerConfigurationManager) manager).playerEntityList) {
            if (candidate instanceof EntityPlayerMP) {
                authorizeObservation((EntityPlayerMP) candidate);
            }
        }
    }

    private void sendObservationInvalidationsBeforeReset(MinecraftServer server, long projectionId) {
        for (Object candidate : server.getConfigurationManager().playerEntityList) {
            if (!(candidate instanceof EntityPlayerMP)) continue;
            EntityPlayerMP player = (EntityPlayerMP) candidate;
            if (player.getUniqueID() == null) continue;
            ConnectionEpoch epoch = ServerSessionRegistry.getInstance().epochOf(player.getUniqueID(), player);
            if (epoch == null) continue;
            for (ObservationInvalidation invalidation : projectionObservations.pollInvalidations(projectionId, epoch, 256)) {
                BlueprintPlacementNetwork.sendInvalidation(player, invalidation);
            }
        }
    }

    private void sendPendingObservationInvalidations(EntityPlayerMP player, int limit) {
        if (player == null || limit <= 0 || player.getUniqueID() == null) return;
        ConnectionEpoch epoch = ServerSessionRegistry.getInstance().epochOf(player.getUniqueID(), player);
        if (epoch == null) return;
        int remaining = limit;
        for (Projection projection : projections.values()) {
            if (remaining <= 0) break;
            List<ObservationInvalidation> pending = projectionObservations.pollInvalidations(
                projection.getId(), epoch, remaining);
            for (ObservationInvalidation invalidation : pending) {
                BlueprintPlacementNetwork.sendInvalidation(player, invalidation);
            }
            remaining -= pending.size();
        }
    }

    /** 安装意愿仅来自实例绑定且处于视距内的连接；不代替装配后的逐连接授权。 */
    private static ConnectionEpoch onlineObservationEpoch(Projection projection, MinecraftServer server) {
        for (Object candidate : server.getConfigurationManager().playerEntityList) {
            if (!(candidate instanceof EntityPlayerMP)) continue;
            EntityPlayerMP player = (EntityPlayerMP) candidate;
            if (player.getUniqueID() == null) continue;
            ConnectionEpoch epoch = ServerSessionRegistry.getInstance().epochOf(player.getUniqueID(), player);
            if (epoch != null && authorizedObservationBounds(player, projection, serverViewDistance(player)) != null) return epoch;
        }
        return null;
    }

    /**
     * 安装成功后为同维度在线玩家补一次观察授权。
     *
     * <p><b>为什么需要</b>：观察面是懒装配的——玩家登录那一刻 session 可能还不存在，
     * {@link ProjectionObservationService#subscribe} 会把那次订阅静默丢弃；在线新建投影同样要等下一个 tick
     * 才装配。装配成功后按每个玩家当前会话的连接代补订阅，否则读数会永久停在"没有有效订阅"。</p>
     *
     * <p>逐一代补，不互相覆盖：{@link ProjectionObservationService#ensureSubscribed} 只对"该连接代自己
     * 已有有效授权"返回 false，其他连接代一律新增，先登录者已拿到的授权不因后来者失效。这里只读在线玩家
     * 列表，不读世界、不加载区块。</p>
     */
    private void subscribeOnlinePlayers(Projection projection, MinecraftServer server, RegionBounds view) {
        Object manager = server.getConfigurationManager();
        if (!(manager instanceof net.minecraft.server.management.ServerConfigurationManager)) {
            return;
        }
        for (Object candidate : ((net.minecraft.server.management.ServerConfigurationManager) manager).playerEntityList) {
            if (!(candidate instanceof EntityPlayerMP)) {
                continue;
            }
            EntityPlayerMP player = (EntityPlayerMP) candidate;
            if (player.getUniqueID() == null) {
                continue;
            }
            refreshObservationAuthorization(player, projection);
        }
    }

    /** BUILD 写后局部失效：只把该格标脏，由观察预算重新收敛。 */
    void onBuildCellWritten(Projection projection, int x, int y, int z) {
        projectionObservations.invalidateCell(projection.getId(), projection.getDimension(), x, y, z,
            ObservationInvalidation.InvalidationReason.BUILD_WRITE);
    }

    static boolean acceptsProjectionCount(int count) {
        return count >= 0 && count <= BlueprintPlacementProtocol.VIEW_MAX_PROJECTIONS;
    }

    /** 将投影范围裁剪到服务端 view distance；客户端 renderDistance 不能扩大该授权。 */
    static RegionBounds clipToServerView(RegionBounds projection, int playerX, int playerZ, int viewDistanceChunks) {
        if (projection == null) return null;
        long radius = Math.max(1L, (long) viewDistanceChunks) * 16L;
        long minX = Math.max((long) projection.minX(), (long) playerX - radius);
        long maxX = Math.min((long) projection.maxX(), (long) playerX + radius);
        long minZ = Math.max((long) projection.minZ(), (long) playerZ - radius);
        long maxZ = Math.min((long) projection.maxZ(), (long) playerZ + radius);
        if (minX > maxX || minZ > maxZ) return null;
        return RegionBounds.at((int) minX, projection.minY(), (int) minZ,
            maxX - minX + 1L, projection.sizeY(), maxZ - minZ + 1L);
    }

    private static int serverViewDistance(EntityPlayerMP player) {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || server.getConfigurationManager() == null) return 2;
        return Math.max(1, server.getConfigurationManager().getViewDistance());
    }

    private static RegionBounds authorizedObservationBounds(EntityPlayerMP player, Projection projection,
        int viewDistanceChunks) {
        if (player == null || projection == null || player.dimension != projection.getDimension()) return null;
        return clipToServerView(projection.getBounds(), (int) Math.floor(player.posX),
            (int) Math.floor(player.posZ), viewDistanceChunks);
    }

    /** 授权该玩家在现有视距内的投影观察；订阅绑定本次连接的连接代。 */
    private void authorizeObservation(EntityPlayerMP player) {
        if (player.getUniqueID() == null) {
            return;
        }
        ConnectionEpoch epoch = ServerSessionRegistry.getInstance().epochOf(player.getUniqueID(), player);
        if (epoch == null) {
            return;
        }
        ConnectionEpoch replaced = replacedObservationEpoch(observationEpochs.put(player.getUniqueID(), epoch), epoch);
        if (replaced != null) {
            // 新实例先登录、旧实例后登出时，旧实例的 logout 不再拥有当前会话；在这里回收旧代，
            // 既不误停新代，也不让 dead epoch 永久占住观察授权。
            for (Projection projection : projections.values()) {
                projectionObservations.subscriptionStopped(projection.getId(), replaced,
                    ProjectionSubscription.InvalidationReason.RECONNECT);
            }
        }
        for (Projection projection : projections.values()) {
            refreshObservationAuthorization(player, projection);
        }
    }

    private void refreshObservationAuthorization(EntityPlayerMP player, Projection projection) {
        if (player == null || projection == null || player.getUniqueID() == null) return;
        ConnectionEpoch epoch = ServerSessionRegistry.getInstance().epochOf(player.getUniqueID(), player);
        if (epoch == null) return;
        RegionBounds view = authorizedObservationBounds(player, projection, serverViewDistance(player));
        if (view == null) {
            projectionObservations.subscriptionStopped(projection.getId(), epoch,
                ProjectionSubscription.InvalidationReason.DIMENSION);
            return;
        }
        if (!projectionObservations.updateSubscriptionView(projection.getId(), epoch, view)) {
            projectionObservations.ensureSubscribed(projection.getId(), projection.getDimension(), epoch, view);
        }
    }

    /** 新连接代替换旧连接代时返回旧代；首次登录或同代重复事件不产生清理动作。 */
    static ConnectionEpoch replacedObservationEpoch(ConnectionEpoch previous, ConnectionEpoch current) {
        if (previous == null || current == null || previous.equals(current)) {
            return null;
        }
        return previous;
    }

    /** 释放全部观察面与定义租约（换世界会话 / 停机）；不影响任何材料或终结责任。 */
    private void releaseObservationState() {
        projectionObservations.uninstallAll();
        for (IndexedBlueprint definition : observationDefinitions.values()) {
            try {
                definition.close();
            } catch (IOException failure) {
                QzArchitect.LOG.warn("Could not release a persistent observation definition lease", failure);
            }
        }
        observationDefinitions.clear();
        // 跨 tick 准备中的租约也要关闭：否则换世界 / 停机后文件句柄与索引临时文件泄漏，且静态注册表在
        // 新世界会话里复用同一投影 id 时会消费上一会话的定义。先复制键集，避免边遍历边移除。
        for (Long preparationId : new ArrayList<Long>(observationPreparations.keySet())) {
            dropObservationPreparation(preparationId.longValue());
        }
        observationPreparations.clear();
        // 退避负缓存同样属于当前世界会话：新会话里旧 id 的失败不该压住新投影的重试。
        observationRetryAfter.clear();
        observationFailures.clear();
        observationEpochs.clear();
        observationViewCursors.clear();
        observationResetsAfterInvalidation.clear();
        // 水位属于当前世界会话：换世界 / 停机必须清空，否则新世界里复用的投影 id 会继承旧世界的代。
        observationSeeds.clear();
    }

    /** 释放单个投影的观察面；MOVE 或删除后旧位置读数不得残留。 */
    private void resetObservation(long projectionId) {
        observationResetsAfterInvalidation.remove(Long.valueOf(projectionId));
        // 卸载前先记下当前水位：单格 / 区块 / 规则 / 连接换代不经过安装路径，不记下来重装就会回退。
        observationSeeds.record(projectionId, projectionObservations.generation(projectionId));
        projectionObservations.uninstall(projectionId);
        IndexedBlueprint definition = observationDefinitions.remove(Long.valueOf(projectionId));
        if (definition != null) {
            try {
                definition.close();
            } catch (IOException failure) {
                QzArchitect.LOG.warn("Could not release the observation definition lease of projection "
                    + projectionId, failure);
            }
        }
        // 尚未 ready 的准备租约同样归本次卸载所有；留着会泄漏句柄，MOVE 后也会带着旧卸载目标继续推进。
        dropObservationPreparation(projectionId);
        observationRetryAfter.remove(Long.valueOf(projectionId));
        observationFailures.remove(Long.valueOf(projectionId));
    }

    /** 投影读数中的观察摘要；未安装观察面时为空摘要（协议侧据此不写该段）。 */
    private ProjectionReadout.ObservationSummary observationSummary(long projectionId) {
        if (!projectionObservations.isInstalled(projectionId)) {
            return ProjectionReadout.ObservationSummary.empty();
        }
        return summaryOf(projectionObservations.snapshot(projectionId));
    }

    /**
     * 授权观察摘要：走 {@code readout}，只有该连接代持有效订阅且请求范围落在授权视距内才返回事实。
     *
     * <p>未授权返回空摘要（{@code isPresent() == false}），协议侧因此不写观察段，不泄露位置与明细。
     * 这是 {@code readout} 的真实消费点（登录一对一发送），不是摆设接口。</p>
     */
    static ProjectionReadout.ObservationSummary observationSummaryFor(ProjectionObservationService service,
        long projectionId, RegionBounds view, ConnectionEpoch epoch) {
        if (service == null || epoch == null) {
            return ProjectionReadout.ObservationSummary.empty();
        }
        ProjectionObservationService.Readout readout = service.readout(projectionId, view, epoch);
        return readout.isAuthorized() && readout.state() != null
            ? summaryOf(readout.state(), epoch.value())
            : ProjectionReadout.ObservationSummary.empty();
    }

    private static ProjectionReadout.ObservationSummary summaryOf(ObservedTargetState state) {
        return summaryOf(state, state.generation().connectionEpoch().value());
    }

    private static ProjectionReadout.ObservationSummary summaryOf(ObservedTargetState state, long recipientEpoch) {
        ObservationGeneration generation = state.generation();
        return new ProjectionReadout.ObservationSummary(
            generation.targetGeneration(), generation.ruleGeneration(), generation.observationGeneration(),
            recipientEpoch, generation.chunkEpoch(), generation.batch(),
            state.getSatisfiedCount(), state.getMissingCount(), state.getContentPendingCount(),
            state.getUnobservedCount(), state.getUnsupportedCount(), state.excludedCount(),
            state.isComplete(), observationDiagnostic(state));
    }

    /** 只汇总授权读数内的事实；规划完整也不能吞掉不支持或待确认的具体原因。 */
    private static String observationDiagnostic(ObservedTargetState state) {
        StringBuilder evidence = new StringBuilder(512);
        appendDiagnostic(evidence, state.diagnostic());
        for (ObservedTargetState.CellState fact : state.cells()) {
            if (fact.status() == ObservedTargetState.Status.SATISFIED
                || fact.status() == ObservedTargetState.Status.MISSING) continue;
            if (evidence.length() > 0) evidence.append("\n");
            appendDiagnostic(evidence, fact.status() + " @ " + fact.cell());
            appendDiagnostic(evidence, " [");
            appendDiagnostic(evidence, fact.source());
            appendDiagnostic(evidence, "] ");
            appendDiagnostic(evidence, fact.cause());
            // 构造先限字符数，再复用既有512字节码点安全裁剪，不能复制Mod的任意长异常。
            if (evidence.length() >= 512) break;
        }
        if (evidence.length() == 0) return "";
        return ExpectedActual.of("诊断摘要（超限部分省略）\n" + evidence, null).getExpected();
    }

    private static void appendDiagnostic(StringBuilder evidence, String text) {
        if (text != null && evidence.length() < 512) {
            evidence.append(text, 0, Math.min(text.length(), 512 - evidence.length()));
        }
    }

    /** 区块生命周期事件：只影响本维度已安装的观察面，不强制加载、不重扫无关区域。 */
    @SubscribeEvent
    public void onObservationChunkLoad(ChunkEvent.Load event) {
        if (!(event.world instanceof WorldServer)) {
            return;
        }
        projectionObservations.invalidateChunkAll(event.world.provider.dimensionId,
            event.getChunk().xPosition, event.getChunk().zPosition,
            ObservationInvalidation.InvalidationReason.CHUNK_LOAD);
    }

    @SubscribeEvent
    public void onObservationChunkUnload(ChunkEvent.Unload event) {
        if (!(event.world instanceof WorldServer)) {
            return;
        }
        projectionObservations.invalidateChunkAll(event.world.provider.dimensionId,
            event.getChunk().xPosition, event.getChunk().zPosition,
            ObservationInvalidation.InvalidationReason.CHUNK_UNLOAD);
    }

    /**
     * 方块破坏事件：第三方改动也会让该格旧读数失效。
     *
     * <p>放置走同一条路由（见 {@link #onObservationBlockPlace}）：破坏与放置都是该格的第三方世界变更，
     * 必须立即失效该格旧事实，不能只靠周期复查补漏——否则放置成功后旧事实会继续停在 SATISFIED。</p>
     */
    @SubscribeEvent
    public void onObservationBlockBreak(BlockEvent.BreakEvent event) {
        routeBlockChange(event);
    }

    /**
     * 方块放置事件：与破坏一致，第三方放置成功后立即失效该格旧事实。
     *
     * <p>限定 {@link WorldServer}，只把受影响格标脏；不强制加载区块、不全量重扫。</p>
     */
    @SubscribeEvent
    public void onObservationBlockPlace(BlockEvent.PlaceEvent event) {
        routeBlockChange(event);
    }

    /** 破坏 / 放置共用的路由：非服务端世界一律不处理，只把该格标脏。 */
    private void routeBlockChange(BlockEvent event) {
        if (event == null || !(event.world instanceof WorldServer)) {
            return;
        }
        projectionObservations.invalidateCellAt(event.world.provider.dimensionId, event.x, event.y, event.z,
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE);
    }

    /** 完整目标面：由真实变换游标 + 内容规则装配，不接触 World，也不假定运行期放置模式。 */
    private static final class ObservationPlane implements ProjectionObservationService.TargetPlane {

        private final Projection projection;
        private final ScopedPlacementCursor cursor;
        private final MinecraftContentRules rules;
        private final RegionBounds bounds;

        private ObservationPlane(Projection projection, ScopedPlacementCursor cursor,
            MinecraftContentRules rules, RegionBounds bounds) {
            this.projection = projection;
            this.cursor = cursor;
            this.rules = rules;
            this.bounds = bounds;
        }

        @Override public long volume() { return cursor.getVolume(); }

        @Override public int worldX(long index) { return (int) ((long) bounds.minX() + cursor.domainX(index)); }

        @Override public int worldY(long index) { return (int) ((long) bounds.minY() + cursor.domainY(index)); }

        @Override public int worldZ(long index) { return (int) ((long) bounds.minZ() + cursor.domainZ(index)); }

        @Override public long indexOf(int x, int y, int z) {
            long dx = (long) x - bounds.minX();
            long dy = (long) y - bounds.minY();
            long dz = (long) z - bounds.minZ();
            long sizeX = bounds.sizeX();
            long sizeY = bounds.sizeY();
            long sizeZ = bounds.sizeZ();
            if (dx < 0L || dy < 0L || dz < 0L || dx >= sizeX || dy >= sizeY || dz >= sizeZ) {
                return -1L;
            }
            return (dy * sizeZ + dz) * sizeX + dx;
        }

        @Override public ProjectionObservationService.PlannedCell plan(long index) throws IOException {
            PlacementSlot slot = cursor.get(index);
            if (!slot.isSupported()) {
                PlacementDiagnostic diagnostic = slot.getDiagnostic();
                String stage = diagnostic == null ? "unsupported" : diagnostic.getStage();
                String reason = diagnostic == null ? "目标位置没有可用内容" : diagnostic.getReason();
                if ("ignored".equals(stage)) {
                    return ProjectionObservationService.PlannedCell.excluded("capture", reason);
                }
                if ("unobserved".equals(stage)) {
                    return ProjectionObservationService.PlannedCell.pending("capture", reason);
                }
                return ProjectionObservationService.PlannedCell.unsupported("target", reason);
            }
            BlueprintState state = slot.getState();
            if (state.isEmpty() && !projection.isForce()) {
                // 非强制模式下空格不是清理目标：模式外位置不进入分母。
                return ProjectionObservationService.PlannedCell.excluded("mode", "非强制模式下空格不构成目标");
            }
            ResolvedBlockState resolved = rules.resolve(slot.getContent());
            if (resolved == null) {
                return ProjectionObservationService.PlannedCell.unsupported("target", "无法解析目标内容");
            }
            if (rules.isLiquid(resolved)) {
                FluidSourceObservation fluid = rules.observeFluid(state.getType(), resolved);
                if (fluid == null || !fluid.isReliableSource()) {
                    // 非源流体（流动 / 下落 / 无法判定）不参与目标进度，也不伪装成缺失。
                    return ProjectionObservationService.PlannedCell.excluded("fluid",
                        fluid == null ? "无法可靠判定流体源" : fluid.getCause());
                }
            }
            if (slot.getContent().getComponent(ComponentData.BLOCK_ENTITY) == null
                && rules.components().hasTileEntity(resolved)) {
                return ProjectionObservationService.PlannedCell.unsupported("target", "蓝图遗漏必需的 TileEntity NBT");
            }
            // 观察无法重建 BUILD / VERIFY 的运行期模式：持久 Projection 不保存 GameType——模式在受理当刻由
            // PlacementModeAdapterFactory.forPlayer 从玩家实例取，而观察是懒装配的，安装时既拿不到那个玩家
            // 也拿不到当时代。凭空取 survival 会把 Creative 的"恢复完整 TE / 精确组件"说成 host-presence，
            // 凭空取 creative 又会把 survival 刻意省略 TE 说成必须精确匹配——两者都会把观察事实说反。
            // 因此这里不虚构模式，直接采用游标对该槽位给出的比较口径（TransformedPlacementCursor 对可执行
            // 槽位一律给 EXACT_COMPONENT）：组件不匹配只计入 CONTENT_PENDING，绝不虚报满足。
            // 已知限制：survival 下省略 TE 的容器会长期停在 CONTENT_PENDING；要消除它必须让 Projection
            // 持久保存 BUILD 模式，属独立改动，不在本批用猜测改 BUILD 语义。
            EffectivePlacementTarget observed = new EffectivePlacementTarget(
                slot.getContent(), new ContentId[0], slot.getComparison());
            return ProjectionObservationService.PlannedCell.target(observed, "target");
        }
    }

    /** 真实世界观察：复用放置世界桥的匹配语义，区块未加载时调用方不会读世界。 */
    private static final class WorldObservation implements ProjectionObservationService.ObservationWorld {

        private final WorldServer world;
        private final MinecraftPlacementWorldBridge bridge;

        private WorldObservation(WorldServer world, MinecraftPlacementWorldBridge bridge) {
            this.world = world;
            this.bridge = bridge;
        }

        @Override public boolean chunkLoaded(int x, int z) {
            return world.getChunkProvider() != null && world.getChunkProvider().chunkExists(x >> 4, z >> 4);
        }

        // 真实世界桥总能给出"读到了什么"这一事实：未加载区块已在调用方拦截，到这里区块必定已驻留，
        // 状态/组件匹配结果就是可信的观察事实，不存在"未知"分支。
        @Override public boolean observationAvailable(ObservedWorldCell cell, EffectivePlacementTarget target) {
            return true;
        }

        @Override public boolean stateMatches(ObservedWorldCell cell, EffectivePlacementTarget target) {
            return bridge.matchesStateBeforeWrite(cell, target);
        }

        @Override public boolean contentMatches(ObservedWorldCell cell, EffectivePlacementTarget target) {
            return bridge.matches(cell, target);
        }
    }

    /**
     * 服务端 tick：同一 tick 只设一次协作预算，队首保留在上次尚未服务的位置；慢回调返回后不再启动新任务。
     *
     * <p><b>注解必须落在这个 public 方法上</b>：本方法经 {@code FMLCommonHandler.instance().bus()}
     * 触达（见 {@link #register()}）。注解一旦游离到别的成员上，{@code tickNow} / BUILD 推进 / dirty
     * 落盘 / 观察收敛整条流水线就永远不会被触发。</p>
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
        // 观察推进在作业推进之前：它只读已加载区块、按独立格预算收敛，不占用 BUILD 预算也不改变材料账。
        advanceObservation();
        CellWorkBudget work = new CellWorkBudget();
        work.start(ServerPlacementConfig.getPlacementBudgetNanos());
        ticksSinceBudgetView++;
        ticksSinceDirtyFlush++;
        if (ticksSinceDirtyFlush >= DIRTY_FLUSH_PERIOD_TICKS) {
            ticksSinceDirtyFlush = 0;
            flushDirty();
        }
        // 有进展者在阶段/工作片边界回到队尾；缺列或无进展者本 tick 让出，防止空转。
        // 上一世界会话遗留、仍欠收敛的登记不在此列：它们只走停机的有界收敛入口（见 carriedOverJobs）。
        List<Object> active = new ArrayList<Object>();
        for (ProjectionJob job : jobs.values()) {
            if (!carriedOverJobs.contains(job)) active.add(job);
        }
        active.addAll(budgets.values());
        ServerBlueprintCaptureManager captures = ServerBlueprintCaptureManager.getInstance();
        ServerBlueprintCaptureManager.CaptureJob capture = captures.scheduledJob();
        if (capture != null) active.add(capture);
        for (SupplyMode mode : new SupplyMode[] { SupplyMode.REPLENISH, SupplyMode.NORMAL }) {
            for (SupplyRun run : pendingSupplies) if (run.mode == mode) active.add(run);
        }
        Set<Object> live = new LinkedHashSet<Object>(active);
        scheduledWork.retainAll(live);
        Set<Object> queued = new LinkedHashSet<Object>(scheduledWork);
        for (Object worker : active) if (queued.add(worker)) scheduledWork.addLast(worker);
        Set<BuildJob> prepared = new LinkedHashSet<BuildJob>();
        Set<Object> yielded = new LinkedHashSet<Object>();
        while (yielded.size() < scheduledWork.size() && work.hasTimeLeft()) {
            Object worker = scheduledWork.removeFirst();
            scheduledWork.addLast(worker);
            if (!yielded.add(worker)) continue;
            if (worker instanceof ServerBlueprintCaptureManager.CaptureJob) {
                ServerBlueprintCaptureManager.CaptureJob job = (ServerBlueprintCaptureManager.CaptureJob) worker;
                captures.advance(job, work);
                if (job.canContinueThisTick()) yielded.remove(worker);
            } else if (worker instanceof BudgetComputation) {
                if (advanceBudget((BudgetComputation) worker, work)) yielded.remove(worker);
            } else if (worker instanceof SupplyRun) {
                SupplyRun run = (SupplyRun) worker;
                if (pendingSupplies.contains(run) && advanceSupply(run, work, prepared)) yielded.remove(worker);
            } else {
                ProjectionJob job = (ProjectionJob) worker;
                if (currentSessionJob(job.requestId()) != job) continue;
                if (job instanceof BuildJob) {
                    ((BuildJob) job).runWorkUnit(work);
                } else {
                    job.step(work);
                }
                if (job instanceof BuildJob && ((BuildJob) job).canContinueThisTick()) yielded.remove(worker);
                if (job instanceof BuildJob && ((BuildJob) job).stage() == BuildJob.Stage.DONE) {
                    PendingTakeover continuation = pendingTakeovers.remove(Long.valueOf(job.requestId()));
                    if (continuation != null) {
                        Projection projection = projections.get(Long.valueOf(job.requestId()));
                        if (projection != null && abortInFlight(projection, continuation)) {
                            continuation.afterSettlement.run();
                        }
                    }
                }
            }
            // 列配额用尽时保留下一位在队首，不能扫空整队后让同一作业下 tick 再独占供给。
            if (!work.hasChunkCapacity()) break;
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
     * 停机：让每份在途作业按自己的中止语义收尾，并把结果留痕到世界目录。
     *
     * <p><b>BUILD 保留现场、不回滚</b>（H1），只释放未开工预留并丢弃
     * 段状态。中止本身只写日志，而发起作业的玩家此刻多半已经离线；留痕在玩家下次登录时按名字匹配告知
     * （见 {@link #onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent)}），否则玩家只会看到世界变了样
     * 却不知道原因。</p>
     */
    public void onServerStopping() {
        mutate(() -> {
            stopNow();
            // 观察面与定义租约随世界会话结束释放；Forge 注册同步注销，避免重复注册与停机后回调。
            releaseObservationState();
            if (forgeObservationRegistered) {
                MinecraftForge.EVENT_BUS.unregister(this);
                forgeObservationRegistered = false;
            }
        });
    }

    /**
     * 收敛一项作业资源责任：<b>有界同步重试，成功才允许撤销登记</b>。
     *
     * <p>重试走 {@link ProjectionJob#releaseResources()} 这个既有幂等收敛入口（失败时作业保持
     * {@code DRAINING} 与失败诊断，见 {@code BuildJob.drainResources} / {@code BuildJob.releaseDefinition}），
     * 不新造第二套重试机制；tick 推进（{@code step} 的收尾分支）只是运行期的另一条重试通道，
     * <b>停机路径不依赖它</b>（停机后不会再有 tick）。</p>
     *
     * <p>收敛动作自身抛出也不允许穿出停机 / 清理路径（抛出会让停服本身失败）：只记原因、保留登记。</p>
     */
    private static boolean converge(ProjectionJob job) {
        // 顺序即契约：**先完成收敛动作，成功后才判收敛**（撤销登记的判据），绝不「先看判据说成功」。
        for (int attempt = 0; attempt < RELEASE_RETRY_ATTEMPTS; attempt++) {
            if (job.converged()) {
                return true;
            }
            try {
                job.releaseResources();
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.warn("Could not converge a blueprint job's resources; the registration stays"
                    + " retained for a later retry", failure);
            }
        }
        return job.converged();
    }

    /**
     * 收敛一项预算定义租约：与 {@link #converge(ProjectionJob)} 同构——有界同步重试，成功才撤销登记。
     *
     * <p>重试入口是 {@code cancel} 内的幂等 {@code releaseDefinition}（close 失败保留租约，见
     * {@code BudgetComputation.releaseDefinition}）；运行期 {@code advanceBudget} 里的 {@code step}
     * （{@code isDone} 内的释放尝试）是另一条重试通道。</p>
     */
    private static boolean convergeBudget(BudgetComputation computation) {
        // 顺序即契约：cancel 是**必须执行**的收敛动作（置撤销位 + 尝试释放定义租约）——
        // isConverged 只回答「租约责任」，本无租约的预算计算也必须经过 cancel 才算收敛过；
        // 若先查判据再动作，无租约的计算会被「空收敛」跳过撤销位，迟到 step 仍能提交预算。
        for (int attempt = 0; attempt < RELEASE_RETRY_ATTEMPTS; attempt++) {
            try {
                computation.cancel();
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.warn("Could not converge a budget definition lease; the registration stays"
                    + " retained for a later retry", failure);
            }
            if (computation.isConverged()) {
                return true;
            }
        }
        return computation.isConverged();
    }

    /**
     * 未收敛登记的停机留痕：沿用既有口径（投影 id / 作用域 / 有界尝试次数 / 失败诊断）。
     *
     * <p>收敛失败既可能来自本会话的作业，也可能来自上一会话遗留、只欠收敛的登记；两者都在
     * {@link #stopNow()} 里保留登记并走这里记 ERROR，便于运维按 requestId 定位是哪一次放置。</p>
     */
    private static void reportUnconvergedJob(ProjectionJob job) {
        QzArchitect.LOG.error("Blueprint placement job for projection {} (scope {}, request {}) still"
            + " owns unsettled resources after {} bounded server-stop attempt(s) ({}) ; the"
            + " registration is retained so the responsibility stays traceable and retryable",
            new Object[] { Long.valueOf(job.requestId()), job.scopeDescription(), Long.valueOf(job.requestId()),
                Integer.valueOf(RELEASE_RETRY_ATTEMPTS), job.convergenceFailure() });
    }

    /**
     * 停机：<b>责任收敛成功才撤销登记</b>，失败保留登记、记录原因并可重试。
     *
     * <p>此前的 {@code jobs.clear()} 会把「仍在 DRAINING」或「释放失败」的作业责任（定义租约、区块列、
     * 未开工预留）连同可追踪性一起丢弃——作业自己还欠收敛，登记却没了，重试也就无从谈起。现在逐项
     * 走 {@link #converge(ProjectionJob)}：<b>有界同步重试</b>（不等 tick——停机后不会再有 tick），
     * 收敛成功才摘登记；失败保留登记与失败诊断（{@code JobState.cleanupDiagnostic}，经
     * {@code convergenceFailure()} 进日志），供重复停机回调继续重试。</p>
     *
     * <p><b>跨世界会话</b>：{@link #loadProjections()} 把装载前已存在的登记整体标进
     * {@link #carriedOverJobs}——它们只欠资源收敛，既不参与新会话的活动调度，也不在本会话重复消费
     * 只属于旧会话的停机中止（见方法体）；这里的逐项收敛对两者一视同仁：成功才摘登记，失败继续保留。</p>
     *
     * <p><b>终止条件（停机必须最终可收敛）</b>：单项至多 {@link #RELEASE_RETRY_ATTEMPTS} 次同步尝试即
     * 放行停机，重试不会把停机无限拖住；重复触发的 {@code onServerStopping()} 会再次逐项重试（收敛入口
     * 幂等）；永久失败（例如平台句柄确实无法释放）时登记保留到进程退出为止，作为责任可追踪的凭据，
     * <b>不</b>再无限阻塞——其遗留的自有临时件由下次启动 {@code onServerStarted} 的
     * {@code TemporaryFileLease.recover} 兜底回收（世界目录与 {@code java.io.tmpdir} 两处），这就是
     * 永久失败的最终终止条件。</p>
     */
    private void stopNow() {
        for (ProjectionJob job : new ArrayList<ProjectionJob>(jobs.values())) {
            // 上一会话遗留的登记只欠资源收敛：它的停机中止（世界现场 / 留痕 / 投影归一）已在它自己的
            // 会话终止时消费过；在本会话重跑 rollbackOnServerStop，会拿旧作业去改写本会话的同名投影。
            if (!carriedOverJobs.contains(job)) {
                rollbackOnServerStop(job);
            }
        }
        // 收敛成功才撤销作业登记（见方法 javadoc）：失败的作业留在 jobs 里继续承担收敛责任。
        for (java.util.Iterator<Map.Entry<Long, ProjectionJob>> iterator = jobs.entrySet().iterator();
            iterator.hasNext();) {
            Map.Entry<Long, ProjectionJob> entry = iterator.next();
            ProjectionJob job = entry.getValue();
            if (converge(job)) {
                iterator.remove();
                carriedOverJobs.remove(job);
            } else {
                reportUnconvergedJob(job);
            }
        }
        // 上一会话遗留、但 id 槽位已被本会话新作业接管的登记已不在 jobs 里：责任同样不能丢，
        // 继续走同一个有界收敛入口（owner 线程若已不存在，只会记 WARN 并保留到进程退出）。
        for (ProjectionJob job : new ArrayList<ProjectionJob>(carriedOverJobs)) {
            if (jobs.containsValue(job)) continue;
            if (converge(job)) {
                carriedOverJobs.remove(job);
            } else {
                reportUnconvergedJob(job);
            }
        }
        scheduledWork.clear();
        // 各条目的 onServerStop 责任已在上面的 rollbackOnServerStop 中逐项消费（含「投影已删则责任无主」
        // 分支）；剩下的只有无作业主体的孤儿条目，清掉即可——不是「未收敛责任」。
        pendingTakeovers.clear();
        clearBudgets();
        // BUILD 的同步结算已结束；预算部分表与前缀也在停机时共同 checkpoint。
        for (Long id : new ArrayList<Long>(dirtyProjections)) {
            Projection projection = projections.get(id);
            if (projection != null) {
                persist(projection, "checkpointing independent budget progress on stop");
            }
        }
        // 停机是世界会话终点；先收敛材料与终结责任，再清运行记录。
        runRecords.clear();
        clearSupplies();
        // 停机结算回调也可能重入；终态之后丢弃这些旧会话动作。
        materialChanges.clear();
        if (refundObservations != null) refundObservations.close();
        refundObservations = null;
    }

    /** 停 BUILD 并按 R1-D 收敛未决后释放预留；未收敛时续操作排队，不清凭据。 */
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
        // 正常停机不能丢弃已受理 CANCEL：先收敛 R1-D，再保存 CLOSING，停机零发物。
        PendingTakeover takeover = pendingTakeovers.remove(Long.valueOf(job.requestId()));
        if (projection != null && takeover != null && takeover.onServerStop != null) {
            takeover.onServerStop.run();
        }
        // 普通 BUILD/SUPPLYING 归一 MARKED；终结责任不经此降级。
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
        if (job instanceof BuildJob) ((BuildJob) job).publishRefundObservations();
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
        // 登录即建立本次连接的观察订阅（授权 + 连接代），断开时只停自己的那一代。
        authorizeObservation(player);
        // 一对一下发按该玩家连接代裁剪观察摘要；无参 buildView() 仍保留给广播，公开投影框 / 材料行不变。
        BlueprintPlacementNetwork.sendView(player, buildView(player));
    }

    /**
     * 登出：立即失效该连接的观察读数并允许重新收敛；不影响 BUILD、材料与终结责任。
     *
     * <p><b>顶号时序</b>：新实例登录会写 {@code observationEpochs[UUID] = epoch2}，旧实例的登出事件
     * 可能在其后到达。此时会话注册表已把该 UUID 的会话换给新实例，{@code epochOf} 对旧实例返回
     * {@code null}——本次登出不得移除 epoch2 条目，更不得停新连接的订阅。</p>
     */
    @SubscribeEvent
    public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.player instanceof EntityPlayerMP)) {
            return;
        }
        EntityPlayerMP player = (EntityPlayerMP) event.player;
        UUID playerId = player.getUniqueID();
        if (playerId == null) {
            return;
        }
        // 只有事件实例仍是当前会话（旧实例被顶号后 epochOf 返回 null），且表中条目正是这一代，
        // 本次登出才拥有它——只 remove 匹配项，绝不按 UUID 无条件移除新会话的条目。
        ConnectionEpoch epoch = logoutEpoch(
            ServerSessionRegistry.getInstance().epochOf(playerId, player), observationEpochs.get(playerId));
        if (epoch == null) {
            return;
        }
        observationEpochs.remove(playerId);
        for (Projection projection : projections.values()) {
            // 精确移除该连接代的授权：不能拿 subscribedEpoch（任一授权）去停掉该投影的全部订阅。
            projectionObservations.subscriptionStopped(projection.getId(), epoch,
                ProjectionSubscription.InvalidationReason.RECONNECT);
        }
    }

    /**
     * 登出归属判定（纯函数，包内可见以便用例直接钉住顶号时序）。
     *
     * @param sessionEpoch 会话注册表给出的“该实例当前会话代”；旧实例被顶号后为 {@code null}
     * @param storedEpoch  观察表中按 UUID 记录的连接代；没有记录时为 {@code null}
     * @return 只有事件实例仍是当前会话、且表中记录的正是这一代时返回该代；否则返回 {@code null}
     */
    static ConnectionEpoch logoutEpoch(ConnectionEpoch sessionEpoch, ConnectionEpoch storedEpoch) {
        if (sessionEpoch == null || storedEpoch == null || !sessionEpoch.equals(storedEpoch)) {
            return null;
        }
        return storedEpoch;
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
        RegionBounds bounds = projection.getBounds();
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
     * <p><b>每种世界处置各用各的文案</b>（Q17）：旧世界恢复文案已删除；
     * 中断未回滚单独一键，绝不借用"已还原"；没有世界处置事件（{@link RollbackNotice.Kind#NONE}）时
     * 走"作业已结束、未回滚"那一键（<b>中性措辞</b>：Kind.NONE 的产生点同时覆盖成功与失败两种终态，
     * 不能断言"安装已完成"），<b>绝不</b>落到"已回滚"文案（那会输出假话）。
     * {@code storageFailure} 非空时额外补一条"持久化不可靠"的独立提示——告知文字不掩盖存储故障。</p>
     */
    private static void deliverRollbackNotice(EntityPlayerMP player, RollbackNotice notice) {
        String key;
        switch (notice.getKind()) {
            case INTERRUPTED_NOT_ROLLED_BACK:
                key = "qz_architect.placement.rollback.notice_interrupted";
                break;
            case NONE:
                // Kind.NONE = 没有任何世界处置事件（只携持久化健康事实）：绝不能走"已回滚"文案，
                // 那会输出"世界已回滚"的假话。与 deliverRollbackNotice 的 javadoc 同刀修正。
                key = "qz_architect.placement.rollback.notice_no_disposition";
                break;
            default:
                throw new AssertionError(notice.getKind());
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

    /** 唯一状态聚合到跨端读数的显式映射；不以 ordinal 作为协议稳定码。 */
    static RunPhase runPhaseOf(JobState<BuildJob.Stage> state) {
        switch (state.lifecycle()) {
            case CREATED: return RunPhase.ACCEPTED;
            case RUNNING:
                return state.phase() == BuildJob.Stage.DEFINITION ? RunPhase.PREPARING : RunPhase.INSTALLING;
            case PAUSED: return RunPhase.PAUSED;
            case DRAINING: return RunPhase.FINALIZING;
            case SUCCEEDED: return RunPhase.DONE;
            case FAILED: return RunPhase.FAILED;
            case CANCELLED: return RunPhase.CANCELLED;
            default: throw new IllegalStateException("Unmapped job lifecycle: " + state.lifecycle());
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
     * <p>这里仅形成终结意图；成功、失败、取消都必须通过 DRAINING 收敛未决单元和资源责任。
     * 停机保留已写现场；首个实质失败不能被后来的取消意图覆盖。</p>
     */
    static JobState.TerminalIntent terminalStage(Settlement settlement) {
        if (settlement == null) {
            throw new IllegalArgumentException("Settlement must not be null");
        }
        switch (settlement) {
            case SUCCESS:
                return JobState.TerminalIntent.SUCCEEDED;
            case FAILURE:
                return JobState.TerminalIntent.FAILED;
            case ABANDONED:
                return JobState.TerminalIntent.CANCELLED;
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
    /** 注册表调度的 BUILD 生命周期端口；世界恢复专属消费者已删除。 */
    interface ProjectionJob {

        /**
         * 推进一步（注册表每 tick 调用）并如实报告推进事实：预算不足与暂停按等待上报，
         * 业务失败的收口仍是「完成了一次推进动作」，推进异常才报 {@code FAILED}。
         */
        WorkAdvance step(CellWorkBudget work);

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

        /** 中止推进且<b>不回滚</b>已写入的世界（作业内部使用；接管中止走 {@link #abortForTakeover()}）。 */
        void abortWithoutRollback();

        /**
         * 被另一个投影级操作接管时中止：<b>已完成的部分要不要回滚由作业自己决定</b>。
         *
         * <p>建造保留已写的块（用户裁定「取消投影不动世界」）；移除与移动<b>必须回滚</b>——它们中止时
         * 世界停在"清扫 / 搬运了一半"的中间态，那不是任何人想要的终局，而投影随后还会被别的操作改写
         * 锚点；BUILD 的未决收费结算在接管之前完成。</p>
         *
         * @return 需要留给玩家的留痕；null 表示这次中止不必告知（例如世界从头到尾没被碰过）
         */
        RollbackNotice abortForTakeover();

        /**
         * 释放本作业持有的资源（<b>中性名</b>，Q4）。
         *
         * <p>BUILD 先完成收费凭据结算，再释放活动窗口与未开工预留；不恢复世界。</p>
         */
        void releaseResources();

        /** @return 作业的请求 id（停机日志用） */
        long requestId();

        /** @return 作用域的可读描述（停机日志用） */
        String scopeDescription();

        /**
         * 停机时的同步中止：<b>BUILD 保留现场（不回滚）</b>。
         *
         * @return 需要留给玩家的结果告知；没有可告知的世界处置时为 null
         */
        RollbackNotice rollbackImmediatelyForServerStop();

        /** @return 停机中止 / 回滚不完整时的留痕；BUILD 恒为 null（它不回滚） */
        RollbackNotice incompleteRollbackNotice();

        /**
         * @return 本作业的资源责任是否已<b>全部收敛</b>（登记可撤销）
         *
         * <p>判据是生命周期终态：{@code completeDrain} 只有在责任集合（{@code responsibilities}）全部
         * 释放后才允许发布终态，因此 {@code DRAINING} ＝ 仍有未收敛责任（释放失败时由 {@code cleanupFailed}
         * 留下诊断）。未收敛的作业<b>不得</b>从登记表撤销——否则停机 / 清理路径会把定义租约、区块列与
         * 未开工预留的责任连同可追踪性一起丢掉。</p>
         */
        boolean converged();

        /**
         * @return 最近一次收敛失败的原因（{@code JobState.cleanupDiagnostic}）；无失败或已收敛后为 null
         *
         * <p>失败原因必须可追踪：撤销点保留登记时把它写进日志，而不是只说「释放失败」。</p>
         */
        String convergenceFailure();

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
            EntityPlayerMP player, Map<MaterialRequirement, Long> missing);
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
        Map<MaterialRequirement, Long> wanted = new LinkedHashMap<MaterialRequirement, Long>();
        for (MaterialRequirements.Entry entry : required.entries()) {
            MaterialRequirement key = MaterialIdentities.requirementOf(entry.getRequirement());
            wanted.put(key,Math.addExact(wanted.getOrDefault(key,0L),(long) entry.getCount()));
        }
        return commitSupply(projection, projection.getBuffer().missing(wanted), provider, player, persistence, current);
    }

    /** 来源只扣来源；S/B 同笔提交，保存失败撤销两边，合法 partial 保留。 */
    private static Status commitSupply(Projection projection, Map<MaterialRequirement, Long> missing,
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
    static final class BuildJob implements ProjectionJob, BlueprintJob {

        /**
         * 建造的<b>段级子相位</b>（Q18 裁定）。
         *
         * <p>相位只在<b>一个有界轴向工作片内</b>循环：PREFLIGHT（段内准备）→ APPLY（写方块）→ FINALIZE
         * （恢复允许的 TE）→ VERIFY（瞬时只读核对）→ NOTIFY（尽力刷新）
         * → RELEASE（汇总、释放未开工预留、归还列），然后回 PREFLIGHT 处理下一段。
         * BUILD 先经过 DEFINITION 完整校验屏障，共用 tick deadline；观测仍映为准备阶段。</p>
         *
         * <p><b>为什么删掉了旧的两个成员与整条回滚链</b>：SNAPSHOT 拍的是全域 before-image，流式语义下
         * 没有真源；四个 {@code ROLLBACK_*} 是"失败还原世界"的实现，而 2B 的 BUILD 一律保留现场。统一
         * 工作阶段保存在同一 {@link JobState} 中；片循环不改变 RUNNING 生命周期。
         * {@code DONE} 只在结算与资源责任全部收敛后设置，不作为提前终结的控制面。</p>
         */
        enum Stage {
            DEFINITION,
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
        private final RegionBounds bounds;
        /** 这次运行的受理序号：实时读数与终态回执都靠它归属（见 {@link RunIdentity}）。 */
        private final RunIdentity identity;
        /** 观测序号来源：可靠视图与 realtime 共用同一水位（见 {@link ObservationClock}）。 */
        private final ObservationClock observations;
        /** 区块闸门：BUILD 走活动窗口模式，逐列释放（理由见 PlacementChunkGate 的窗口入口）。 */
        private final PlacementChunkGate chunks;
        private final ScopedPlacementCursor cursor;
        /** BUILD 自有定义租约；预算若复用会持有另一份，不互相借用生命周期。 */
        private IndexedBlueprint definition;
        private final PlacementStateResolver stateAdapter;
        /** 宿主动作与当前判断的观察事实；收费和终态仍由本作业负责。 */
        private final MinecraftPlacementWorldBridge worldBridge;
        private final PlacementObservationPort worldObservation;
        private final PlacementPreparationPort preparation;
        private final StateInstallPort stateInstall;
        private final PropertyRestorePort propertyRestore;
        private final ComponentApplyPort componentApply;
        private final TargetProbePort targetProbe;
        private final MinecraftTileEntityDataAdapter tileEntityAdapter;
        private final PlacementModeAdapter modeAdapter;
        private final club.heiqi.qz_architect.integration.minecraft.PlacementTargetResolver targetResolver;
        // 仅保留当前工作片及相邻成对闭包；未决组结算完成后随片释放。
        private final Map<Long, PlacementSlot> effectiveSlots = new LinkedHashMap<Long, PlacementSlot>();
        private final Map<PlacementSlot, MaterialPrice> effectivePrices = new LinkedHashMap<PlacementSlot, MaterialPrice>();
        private final PlacementItemCostResolver itemCostResolver;
        /** 材料托管端口（每段一次差额托管，见 {@link MaterialEscrow}）。 */
        private final MaterialEscrow escrow;
        /** 终态端口；生产侧接注册表（更新投影状态），用例侧接记录器（见 {@link ProjectionSettled}）。 */
        private final ProjectionSettled settled;

        /** 世界对齐段网格（纯几何，不解析权威 §3.1 之外的语义）。 */
        private final LayerSliceGrid segments;
        private final BlueprintWorkRunner runner;
        /** 本 run 组闭包窗口：普通薄片至多五列，低配置单格至多两列；与全域尺寸无关。 */
        private final int windowColumns;

        /** 业务阶段与未决责任在同一个状态聚合中发布。 */
        private final JobLifecycle<Stage> lifecycle = new JobLifecycle<Stage>(Stage.PREFLIGHT);
        private Stage stage() { return lifecycle.state().phase(); }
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
        private CellWorkBudget workBudget;
        private CellWorkBudget chunkAdvanceBudget;
        private boolean continueThisTick;
        private long actionableSlots;
        /** 蓝图非空且世界已达成目标的格数（用于把"无事可做"与"蓝图本来没内容"分开）。 */
        private long matchedContentSlots;
        private long skippedGroups;
        private long placedBlocks;
        /** REMOVE 已实际破坏并收取掉落的方块数；不进入 BUILD 材料账。 */
        private long removedBlocks;
        private long skippedAirActions;
        private long skippedMatchedActions;
        private long skippedOccupiedActions;
        private long placedActions;
        private long removedThenPlacedActions;
        private long failedActions;
        /** 次生观测通道的限量样本（Q8）：条目数由 {@link RunWarnings#MAX_SAMPLES} 封顶。 */
        private final List<String> warningSamples = new ArrayList<String>();

        // ── 段状态（只活在当前段；RELEASE 丢弃） ────────────────────────────────────────────
        private long segmentOrdinal;
        private WorldSegment segment;
        private long cellIndex;
        /** 0 = 非液体趟，1 = 液体趟（段内固体先、液体后）。 */
        private int pass;
        /** 仅保留当前有界段/有限组的未决凭据；结果提交即释放，不积累历史。 */
        private final Map<Long, PendingUnit> pendingUnits = new LinkedHashMap<Long, PendingUnit>();
        // 每 run 至多 128 个单身份事实；不攒全域历史、不复制材料 NBT，终态发布后立即释放。
        private final List<RefundObservation> refundFacts = new ArrayList<RefundObservation>();
        private final RefundObservationSink refundSink = INSTANCE.refundObservations;
        private long refundSequence;
        private String refundVerdict = "unknown";
        /** 本段 APPLY 已写方块、等待 FINALIZE 即时确认的格（域内索引）。 */
        private final Set<Long> appliedCells = new LinkedHashSet<Long>();
        /** PREFLIGHT 冻结候选写成员；VERIFY 只观察实际写入集合，不用跳过成员伪造绑定。 */
        private final Map<Long, EffectivePlacementTarget> verificationTargets = new LinkedHashMap<>();
        private long verificationWarnings;
        private final List<Long> verificationMembers = new ArrayList<>();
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
        /** 当前片的容器条款在 PREFLIGHT 冻结；扣款只发生于 APPLY 的首副作用前。 */
        private final Map<Long, FluidRequirement> fluidRequirements = new LinkedHashMap<>();
        private final Map<Long, FluidContainerTransaction> fluidTransactions = new LinkedHashMap<>();
        private final MinecraftContentRules fluidRules;
        private boolean fluidPersistencePending;
        /** 本段已预留量（RELEASE / 终态释放）。 */
        private MaterialRequirements segmentReserved = new MaterialRequirements();
        /** 当前段冻结动作；只在段级预规划模式存在，RELEASE 后丢弃。 */
        private PlacementActionPlan.Builder segmentActionBuilder;
        private PlacementActionPlan segmentActionPlan;
        /** 动态模式下当前段已判定为占用跳过的原子单元；段释放时丢弃。 */
        private final Set<Long> dynamicSkippedOccupied = new LinkedHashSet<Long>();
        /** REMOVE 当前片已处理的原子单元；段释放时丢弃，避免组合方块重复清理。 */
        private final Set<Long> removalProcessed = new LinkedHashSet<Long>();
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

        enum Purpose { BUILD, PREPARE_DEMAND, REMOVE }
        private final Purpose purpose;

        BuildJob(
            EntityPlayerMP player,
            Projection projection,
            WorldServer world,
            ScopedPlacementCursor cursor,
            RegionBounds bounds,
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
            RegionBounds bounds,
            RunIdentity identity,
            ObservationClock observations,
            BlockIdentityResolver blockIdentity,
            PlacementStateResolver stateAdapter,
            MinecraftTileEntityDataAdapter tileEntityAdapter,
            PlacementModeAdapter modeAdapter,
            PlacementItemCostResolver itemCostResolver,
            MaterialEscrow escrow,
            ProjectionSettled settled, Purpose purpose) {
            this(player, projection, world, cursor, bounds, identity, observations, blockIdentity,
                stateAdapter, tileEntityAdapter, modeAdapter, itemCostResolver, escrow, settled, purpose, null);
        }

        BuildJob(EntityPlayerMP player, Projection projection, WorldServer world, ScopedPlacementCursor cursor,
            RegionBounds bounds, RunIdentity identity, ObservationClock observations,
            BlockIdentityResolver blockIdentity, PlacementStateResolver stateAdapter,
            MinecraftTileEntityDataAdapter tileEntityAdapter, PlacementModeAdapter modeAdapter,
            PlacementItemCostResolver itemCostResolver, MaterialEscrow escrow, ProjectionSettled settled,
            Purpose purpose, IndexedBlueprint definition) {
            this.definition = definition;
            this.purpose = purpose;
            this.player = player;
            this.projection = projection;
            this.world = world;
            this.bounds = bounds;
            this.identity = identity;
            this.observations = observations;
            this.worldBridge = new MinecraftPlacementWorldBridge(world, stateAdapter, tileEntityAdapter, blockIdentity);
            this.worldObservation = worldBridge;
            this.preparation = worldBridge;
            this.stateInstall = worldBridge;
            this.propertyRestore = worldBridge;
            this.componentApply = worldBridge;
            this.targetProbe = worldBridge;
            this.cursor = cursor;
            this.stateAdapter = stateAdapter;
            this.fluidRules = stateAdapter instanceof MinecraftContentRules ? (MinecraftContentRules) stateAdapter
                : MinecraftContributions.isFrozen() ? MinecraftContributions.current() : null;
            this.tileEntityAdapter = tileEntityAdapter;
            this.modeAdapter = modeAdapter;
            this.targetResolver = new club.heiqi.qz_architect.integration.minecraft.PlacementTargetResolver(stateAdapter, tileEntityAdapter);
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
                ((long) MinecraftWorldDomain.maxChunkX(bounds) - MinecraftWorldDomain.minChunkX(bounds) + 1L)
                    * ((long) MinecraftWorldDomain.maxChunkZ(bounds) - MinecraftWorldDomain.minChunkZ(bounds) + 1L);
            this.windowColumns = (int) Math.max(1L, Math.min(footprintColumns, singleCell ? 2L : 5L));
            this.chunks = PlacementChunkGate.openWindow(world, bounds, windowColumns);
            // 定义屏障之后才取得首片；片序、资源等待与换片统一交给共用执行器。
            this.runner = new BlueprintWorkRunner(new PlacementWorkPlan(segments), new BuildOperation());
            // 运行期组件跨 run 重置：reserved 是"本 run 当前活动段/组锁定但尚未开工"的占用，不是
            // 第二份资产，也不持久化。新 run 开始时清掉残留预留与上一轮 consumed，amounts 一字不动。
            if (purpose == Purpose.BUILD) projection.getBuffer().beginRun();
            // 受理：CREATED 不能直接到 ENCODING；受理时同步 CREATED -> SCANNING -> ENCODING。
            // 此后从首段 PREFLIGHT 到末段 RELEASE 一直停在 ENCODING（段级子相位自行循环）。
            lifecycle.retainResponsibility("build-window");
            lifecycle.retainResponsibility("build-reservations");
            if (definition != null) lifecycle.retainResponsibility("build-definition");
            if (definition != null) lifecycle.phase(Stage.DEFINITION);
        }

        /**
         * 立即中止推进，<b>保留已写入的现场</b>（不回滚）。
         *
         * <p>只请求停止新安装，未决凭据经后续 tick 判定后才释放预留、发布终态。</p>
         */
        public void abortWithoutRollback() {
            if (stage() == Stage.DONE) {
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

        /** 资源责任收敛判据：生命周期到达终态（责任集合清空才可能 {@code completeDrain}）。 */
        public boolean converged() {
            return lifecycle.isTerminal();
        }

        /** @return 最近一次收敛失败的诊断（{@code cleanupFailed} 记录的那次）；无失败或已收敛后为 null */
        public String convergenceFailure() {
            return converged() ? null : lifecycle.state().cleanupDiagnostic();
        }

        /** 释放本作业的定义租约、窗口列与运行期预留；未决材料先收敛，不保存世界账本。 */
        public void releaseResources() {
            if (!pendingUnits.isEmpty() || lifecycle.isTerminal()) return;
            if (lifecycle.state().lifecycle() != JobState.Lifecycle.DRAINING) {
                lifecycle.beginDrain(purpose == Purpose.PREPARE_DEMAND && demand.isComplete()
                    ? JobState.TerminalIntent.SUCCEEDED : JobState.TerminalIntent.CANCELLED, null);
                lifecycle.phase(Stage.SETTLING);
            }
            if (drainResources()) {
                lifecycle.phase(Stage.DONE);
                lifecycle.completeDrain();
            }
        }

        /** 上次 step 已跨过阶段边界且未阻塞；只允许外层公平轮转继续，不赠送新预算。 */
        boolean canContinueThisTick() {
            return continueThisTick && stage() != Stage.DONE
                && !(purpose == Purpose.PREPARE_DEMAND && demand.isComplete());
        }

        /** 可信装配契约（{@link BlueprintJob}）：装配必须传本仓宿主预算（{@link CellWorkBudget}）。 */
        @Override
        public JobLifecycle<?> lifecycle() {
            return lifecycle;
        }

        /** 调度器只读窥视当前段；不读取世界、不扣材料、不改变游标。 */
        WorkUnit peekNextWorkUnit() {
            if (stage() == Stage.DONE || segment == null) return null;
            List<PlacementActionPlan.Action> actions = segmentActionPlan == null
                ? Collections.<PlacementActionPlan.Action>emptyList() : segmentActionPlan.actions();
            WorkUnitPlan plan = WorkUnitPlan.of(segment, actions, 1L, false);
            return new WorkUnit(plan);
        }

        @Override
        public WorkAdvance advance(ExecutionBudget budget) {
            return runWorkUnit((CellWorkBudget) budget);
        }

        /**
         * 生产调度入口：同一 owner tick 内连续收口一个 WorkUnit 的阶段。
         * 每轮复用同一个预算，预算耗尽只会阻止下一个单元，不会打断已经进入的阶段。
         */
        WorkAdvance runWorkUnit(CellWorkBudget work) {
            WorkAdvance result = WorkAdvance.waiting(WorkAdvance.Wait.BUDGET);
            int rounds = 0;
            do {
                result = step(work);
                rounds++;
            } while (continueThisTick && work.hasTimeLeft() && rounds < 64);
            return result;
        }

        /** 单阶段 owner 原语；保留给阶段级诊断与测试夹具精确构造中间状态。 */
        @Override
        public WorkAdvance step(CellWorkBudget work) {
            continueThisTick = false;
            Stage entered = stage();
            workBudget = work;
            if (!work.hasTimeLeft()) {
                return WorkAdvance.waiting(
                    WorkAdvance.Wait.BUDGET);
            }
            if (lifecycle.state().lifecycle() == JobState.Lifecycle.CREATED) lifecycle.start();
            try {
                if (stage() == Stage.DONE || (purpose == Purpose.PREPARE_DEMAND && demand.isComplete())) {
                    return WorkAdvance.planComplete();
                }
                if (stage() == Stage.SETTLING) {
                    advanceSettlement(false);
                    publishProgress();
                    return WorkAdvance.advanced();
                }
                if (stage() == Stage.DEFINITION) {
                    while (stage() == Stage.DEFINITION && work.hasTimeLeft()) {
                        if (!definition.isReady()) definition.advance();
                        if (definition.isReady()) lifecycle.phase(Stage.PREFLIGHT);
                    }
                    publishProgress();
                    return WorkAdvance.advanced();
                }
                // 同一共享预算代表同一 tick；阶段重入不能刷新区块加载配额。
                if (chunkAdvanceBudget != work) {
                    chunkAdvanceBudget = work;
                    chunks.advance(work);
                }
                if (stage() != Stage.DONE) {
                    Status chunkFailure = chunks.failureStatus();
                    if (chunkFailure != null) {
                        failAt(chunkFailure, null, chunks.failureX(), bounds.minY(), chunks.failureZ());
                        // 业务失败的收口仍是「完成了一次推进动作」，结论经生命周期发布
                        return WorkAdvance.advanced();
                    }
                    Status scopeFailure = ServerProjectionRegistry.scopeFailure(player, projection.getDimension());
                    if (scopeFailure != null) {
                        fail(scopeFailure, null);
                        return WorkAdvance.advanced();
                    }
                    if (player.worldObj != world) {
                        fail(Status.WORLD_CHANGED, null);
                        return WorkAdvance.advanced();
                    }
                }
                WorkAdvance advancedResult = advanceWork();
                publishProgress();
                return advancedResult;
            } catch (StackOverflowError failure) {
                fail(Status.MALFORMED_BLUEPRINT, failure);
                return WorkAdvance.failed(failure);
            } catch (IOException failure) {
                fail(rejectionStatus(failure), failure);
                return WorkAdvance.failed(failure);
            } catch (RuntimeException | LinkageError failure) {
                fail(rejectionStatus(failure), failure);
                return WorkAdvance.failed(failure);
            } finally {
                continueThisTick = stage() != entered && stage() != Stage.DONE && stage() != Stage.SETTLING
                    && !stalled && failureStatus == null;
            }
        }

        private WorkAdvance advanceWork() {
            WorkAdvance result = runner.advance(workBudget);
            if (result.kind() == WorkAdvance.Kind.FAILED) {
                Throwable failure = result.failure();
                fail(failure instanceof StackOverflowError ? Status.MALFORMED_BLUEPRINT : rejectionStatus(failure), failure);
            } else if (result.kind() == WorkAdvance.Kind.PLAN_COMPLETE) {
                completePlan();
            } else if (result.kind() == WorkAdvance.Kind.SLICE_COMPLETE) {
                enterPhase(Stage.PREFLIGHT);
            }
            return result;
        }

        /** 只保留片内业务操作；共用执行器负责重复推进、让出和片序消费。 */
        private final class BuildOperation implements WorkOperation {
            @Override public void enter(WorkSlice slice) { enterSegment(slice); }

            @Override public WorkAdvance prepare(WorkSlice slice) {
                // 安装单元的闭包由 unitReady 按实际内容发现，不能按几何域预加载整片。
                Status failure = chunks.failureStatus();
                if (failure != null) {
                    failAt(failure, null, chunks.failureX(), bounds.minY(), chunks.failureZ());
                    return WorkAdvance.waiting(WorkAdvance.Wait.BUSINESS);
                }
                return WorkAdvance.advanced();
            }

            @Override public WorkAdvance advance(WorkSlice slice, ExecutionBudget budget) throws IOException {
                Stage entered = stage();
                stalled = false;
                long beforeIndex = cellIndex;
                int beforePass = pass;
                if (purpose == Purpose.REMOVE) return advanceRemoval(slice, budget);
                switch (entered) {
                    case PREFLIGHT: prepareSegment(); break;
                    case APPLY: applySegment(); break;
                    case FINALIZE: finalizeSegment(); break;
                    case VERIFY: verifySegment(); break;
                    case NOTIFY: notifySegment(); break;
                    case RELEASE: return WorkAdvance.sliceComplete();
                    default: throw new IllegalStateException("Cannot advance build work in " + entered);
                }
                if (stage() != entered) return WorkAdvance.yielded();
                if (stalled) return WorkAdvance.waiting(WorkAdvance.Wait.RESOURCE);
                if (cellIndex != beforeIndex || pass != beforePass) return WorkAdvance.advanced();
                return WorkAdvance.waiting(budget.hasTimeLeft() ? WorkAdvance.Wait.BUSINESS : WorkAdvance.Wait.BUDGET);
            }

            @Override public void release(WorkSlice slice) { releaseSegment(); }
        }

        // ── 段游标 ─────────────────────────────────────────────────────────────────────

        private void enterSegment(WorkSlice slice) {
            segmentOrdinal = slice.ordinal();
            int x = Math.toIntExact(slice.minX()), y = Math.toIntExact(slice.minY()), z = Math.toIntExact(slice.minZ());
            segment = WorldSegment.clipped(x >> 4, y >> 4, z >> 4,
                RegionBounds.at(x, y, z, slice.maxX() - slice.minX() + 1L,
                    slice.maxY() - slice.minY() + 1L, slice.maxZ() - slice.minZ() + 1L));
            cellIndex = 0L;
            pass = 0;
            if (!pendingUnits.isEmpty()) {
                throw new IllegalStateException("Cannot release unsettled unit charges");
            }
            appliedCells.clear();
            verificationTargets.clear();
            verificationMembers.clear();
            effectiveSlots.clear();
            effectivePrices.clear();
            touchedColumns.clear();
            demand.clear();
            segmentRequired = new MaterialRequirements();
            fluidRequirements.clear();
            fluidTransactions.clear();
            segmentReserved = new MaterialRequirements();
            segmentActionPlan = null;
            dynamicSkippedOccupied.clear();
            removalProcessed.clear();
            segmentActionBuilder = ServerPlacementConfig.isSegmentActionPlanningEnabled()
                ? PlacementActionPlan.builder(cursor.getVolume()) : null;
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
        private boolean isSkipAction(PlacementActionPlan.ActionKind kind) {
            return kind == PlacementActionPlan.ActionKind.SKIP_AIR
                || kind == PlacementActionPlan.ActionKind.SKIP_MATCHED
                || kind == PlacementActionPlan.ActionKind.SKIP_OCCUPIED;
        }

        private void recordAction(Unit unit, PlacementActionPlan.ActionKind kind) {
            if (segmentActionBuilder == null || segmentActionBuilder.isRegistered(unit.anchorIndex)) return;
            if (unit.partnerIndex >= 0L) {
                if (segmentActionBuilder.isRegistered(unit.partnerIndex)) return;
                segmentActionBuilder.putAtomic(unit.anchorIndex, unit.partnerIndex, kind);
            } else {
                segmentActionBuilder.put(unit.anchorIndex, kind);
            }
        }

        private boolean passMatches(PlacementSlot slot) {
            if (!slot.isSupported()) {
                return pass == 0;
            }
            return pass == (isLiquid(slot) ? 1 : 0);
        }

        private boolean isLiquid(PlacementSlot slot) {
            return prepared(slot).isLiquid();
        }

        /** 世界坐标 → 域内线性索引（与 {@link ScopedPlacementCursor} 的域内映射同一份公式）。 */
        private long domainIndex(int x, int y, int z) {
            long domainX = (long) x - bounds.minX();
            long domainY = (long) y - bounds.minY();
            long domainZ = (long) z - bounds.minZ();
            return (domainY * bounds.sizeZ() + domainZ) * bounds.sizeX() + domainX;
        }

        // ── REMOVE：分段清理（不产生 BUILD 材料需求） ─────────────────────────────────────

        private WorkAdvance advanceRemoval(WorkSlice slice, ExecutionBudget budget) throws IOException {
            long limit = segment.cellCount();
            if (cellIndex < limit && workBudget.tryStartCell()) {
                int x = segment.worldX(cellIndex);
                int y = segment.worldY(cellIndex);
                int z = segment.worldZ(cellIndex);
                long index = domainIndex(x, y, z);
                currentIndex = index;
                try {
                    PlacementSlot slot = slot(index);
                    if (!slot.isSupported() || slot.getState().isEmpty()) {
                        cellIndex++;
                        return WorkAdvance.advanced();
                    }
                    if (!chunkReady(x, z)) {
                        stalled = true;
                        return WorkAdvance.waiting(WorkAdvance.Wait.RESOURCE);
                    }
                    Unit unit = unitAt(index, slot, x, y, z);
                    if (unit == null || unit.incomplete || unit.anchorIndex != index
                        || removalProcessed.contains(Long.valueOf(index))) {
                        cellIndex++;
                        return WorkAdvance.advanced();
                    }
                    int px = unit.partnerIndex < 0L ? x : worldX(unit.partnerIndex);
                    int py = unit.partnerIndex < 0L ? y : worldY(unit.partnerIndex);
                    int pz = unit.partnerIndex < 0L ? z : worldZ(unit.partnerIndex);
                    if (unit.partnerIndex >= 0L && !chunkReady(px, pz)) {
                        stalled = true;
                        return WorkAdvance.waiting(WorkAdvance.Wait.RESOURCE);
                    }
                    boolean anchorMatch = targetProbe.probeTarget(x, y, z, slot.getContent(),
                        TargetProbePort.Comparison.EXACT_COMPONENT);
                    PlacementSlot partner = unit.partnerIndex < 0L ? null : slot(unit.partnerIndex);
                    boolean partnerMatch = partner == null || targetProbe.probeTarget(px, py, pz, partner.getContent(),
                        TargetProbePort.Comparison.EXACT_COMPONENT);
                    if (!anchorMatch || !partnerMatch) {
                        removalProcessed.add(Long.valueOf(index));
                        if (unit.partnerIndex >= 0L) removalProcessed.add(Long.valueOf(unit.partnerIndex));
                        cellIndex++;
                        return WorkAdvance.advanced();
                    }
                    if (!modeAdapter.canEditAt(player, world, x, y, z)
                        || (partner != null && !modeAdapter.canEditAt(player, world, px, py, pz))) {
                        failAt(Status.ADVENTURE_DENIED, null, x, y, z);
                        return WorkAdvance.advanced();
                    }
                    MinecraftPlacementWorldBridge.RemovalResult removal = worldBridge.removeAndCollect(x, y, z);
                    if (removal.acceptance() == MinecraftPlacementWorldBridge.RemovalResult.Acceptance.FAILED
                        || removal.acceptance() == MinecraftPlacementWorldBridge.RemovalResult.Acceptance.REJECTED) {
                        failAt(removal.acceptance() == MinecraftPlacementWorldBridge.RemovalResult.Acceptance.FAILED
                            ? rejectionStatus(removal.cause()) : Status.PLACEMENT_FAILED, removal.cause(), x, y, z);
                        return WorkAdvance.advanced();
                    }
                    if (removal.acceptance() == MinecraftPlacementWorldBridge.RemovalResult.Acceptance.REMOVED) {
                        creditRemoval(removal.materialIdentities());
                        removedBlocks++;
                        worldWriteEntered = true;
                    }
                    if (partner != null) {
                        removal = worldBridge.removeAndCollect(px, py, pz);
                        if (removal.acceptance() == MinecraftPlacementWorldBridge.RemovalResult.Acceptance.FAILED
                            || removal.acceptance() == MinecraftPlacementWorldBridge.RemovalResult.Acceptance.REJECTED) {
                            failAt(removal.acceptance() == MinecraftPlacementWorldBridge.RemovalResult.Acceptance.FAILED
                                ? rejectionStatus(removal.cause()) : Status.PLACEMENT_FAILED, removal.cause(), px, py, pz);
                            return WorkAdvance.advanced();
                        }
                        if (removal.acceptance() == MinecraftPlacementWorldBridge.RemovalResult.Acceptance.REMOVED) {
                            creditRemoval(removal.materialIdentities());
                            removedBlocks++;
                            worldWriteEntered = true;
                        }
                    }
                    removalProcessed.add(Long.valueOf(index));
                    if (unit.partnerIndex >= 0L) removalProcessed.add(Long.valueOf(unit.partnerIndex));
                    cellIndex++;
                    return WorkAdvance.advanced();
                } catch (RuntimeException | LinkageError failure) {
                    failAt(rejectionStatus(failure), failure, x, y, z);
                    return WorkAdvance.advanced();
                }
            }
            if (cellIndex < limit) return stalled ? WorkAdvance.waiting(WorkAdvance.Wait.RESOURCE)
                : WorkAdvance.waiting(budget.hasTimeLeft() ? WorkAdvance.Wait.BUSINESS : WorkAdvance.Wait.BUDGET);
            return WorkAdvance.sliceComplete();
        }

        private void creditRemoval(Map<MaterialIdentity, Long> materials) {
            if (!materials.isEmpty()) projection.getBuffer().credit(materials).commit();
        }

        private static void mergeMaterials(Map<MaterialIdentity, Long> target, Map<MaterialIdentity, Long> additions) {
            for (Map.Entry<MaterialIdentity, Long> entry : additions.entrySet()) {
                Long before = target.get(entry.getKey());
                long current = before == null ? 0L : before.longValue();
                target.put(entry.getKey(), Long.valueOf(Math.addExact(current, entry.getValue().longValue())));
            }
        }

        // ── PREFLIGHT ─────────────────────────────────────────────────────────────────

        private void prepareSegment() throws IOException {
            long limit = segment.cellCount();
            if (cellIndex < limit && workBudget.tryStartCell()) {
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
                    return;
                }
                if (!slot.isSupported()) {
                    if (ownsAssembly(index)) recordRecoverySkip(index, slot, "Unsupported placement target");
                    cellIndex++;
                    return;
                }
                if (!chunkReady(x, z)) {
                    stalled = true;
                    return;
                }
                if (segmentActionBuilder != null && !projection.isForce() && cursor.isEmpty(index)
                    && worldObservation.isAir(x, y, z)) {
                    if (!segmentActionBuilder.isRegistered(index)) {
                        segmentActionBuilder.put(index, PlacementActionPlan.ActionKind.SKIP_AIR);
                        skippedAirActions++;
                    }
                    cellIndex++;
                    return;
                }
                Unit unit = unitAt(index, slot, x, y, z);
                if (unit == null) {
                    // 非锚点组员：由锚点所在段拥有并写入
                    cellIndex++;
                    return;
                }
                if (unit.incomplete) {
                    recordRecoverySkip(index, slot, "UNSUPPORTED: incomplete or incompatible effective assembly");
                    cellIndex++;
                    return;
                }
                if (!prepareUnit(unit)) {
                    return;
                }
                cellIndex++;
            }
            if (cellIndex < limit) {
                return;
            }
            if (!segmentPassesFinished()) {
                return;
            }
            // 段需求全知：把差额托管进容器并预留本段额度（写前消费的前提）
            demand.complete();
            if (segmentActionBuilder != null) {
                segmentActionPlan = segmentActionBuilder.freeze();
                segmentActionBuilder = null;
            }
            if (purpose == Purpose.PREPARE_DEMAND) {
                lifecycle.phase(Stage.APPLY);
                return;
            }
            // 末格回调可以耗尽时间；来源事务是下一项工作，不能借末格的原子边界越界启动。
            if (!workBudget.hasTimeLeft()) return;
            MaterialRequirements supply = segmentRequired;
            if (!demand.fluidAmounts().isEmpty()) {
                if (fluidRules == null) { fail(Status.NOT_ENOUGH_ITEMS, null); return; }
                supply = new MaterialRequirements();
                for (MaterialRequirements.Entry entry : segmentRequired.entries()) {
                    supply.add(entry.getRequirement(), entry.getCount());
                }
                Map<MaterialRequirement, Long> planned = fluidRules.planFluidSupply(demand.amounts(),
                    demand.fluidAmounts(), projection.getBuffer());
                for (Map.Entry<MaterialRequirement, Long> entry : planned.entrySet()) {
                    long additional = entry.getValue() - demand.amounts().getOrDefault(entry.getKey(), 0L);
                    if (additional > 0L) {
                        net.minecraft.item.ItemStack sample = MaterialIdentities.toStack(entry.getKey().sample(), 1L);
                        supply.add(RequiredItemStack.ofItemTag(sample.getItem(), sample.getItemDamage(), 1,
                            sample.getTagCompound()), Math.toIntExact(additional));
                    }
                }
            }
            Status escrowFailure = escrow.escrow(projection, supply);
            if (escrowFailure != null) {
                fail(escrowFailure, null);
                return;
            }
            for (MaterialRequirements.Entry entry : segmentRequired.entries()) {
                MaterialRequirement key = MaterialIdentities.requirementOf(entry.getRequirement());
                if (!projection.getBuffer().reserve(key, entry.getCount())) {
                    fail(Status.NOT_ENOUGH_ITEMS, null);
                    return;
                }
                segmentReserved.add(entry.getRequirement(), entry.getCount());
            }
            if (!prepareFluidPayments()) return;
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
            // 同代价格是资源类别的权威；匹配只免除当前需求，不能免除漂移后的付款。
            unitPrice(anchorSlot);
            // 动态轮次中的当前匹配可能在 APPLY 前改变，所有候选成员都保留冻结目标。
            verificationTargets.put(unit.anchorIndex, verificationTarget(anchorSlot));
            if (partnerSlot != null) verificationTargets.put(unit.partnerIndex, verificationTarget(partnerSlot));
            if (!anchorNeeds && !partnerNeeds) {
                skippedMatchedActions++;
                recordAction(unit, PlacementActionPlan.ActionKind.SKIP_MATCHED);
                if (!anchorSlot.getState().isEmpty()) {
                    matchedContentSlots++;
                }
                if (partnerSlot != null && !partnerSlot.getState().isEmpty()) {
                    matchedContentSlots++;
                }
                // 匹配格零写、零预留、零费用
                return true;
            }
            // 先校验权限和区块写入边界；权限失败必须保留首失败诊断，不能被占用跳过吞掉。
            if (anchorNeeds && !checkWritePermission(anchorSlot, ax, ay, az)) {
                return false;
            }
            if (partnerNeeds && !checkWritePermission(partnerSlot, px, py, pz)) {
                return false;
            }
            if (!projection.isForce()
                && ((anchorNeeds && !worldObservation.isAir(ax, ay, az))
                    || (partnerNeeds && !worldObservation.isAir(px, py, pz)))) {
                skippedOccupiedActions++;
                recordAction(unit, PlacementActionPlan.ActionKind.SKIP_OCCUPIED);
                if (segmentActionBuilder == null) {
                    dynamicSkippedOccupied.add(Long.valueOf(unit.anchorIndex));
                }
                return true;
            }
            // 组成本只在规范锚点上收一次（上半/头部零成本）
            actionableSlots++;
            PlacementActionPlan.ActionKind kind = PlacementActionPlan.ActionKind.PLACE;
            if (projection.isForce() && (!worldObservation.isAir(ax, ay, az)
                || (unit.partnerIndex >= 0L && !worldObservation.isAir(px, py, pz)))) {
                kind = PlacementActionPlan.ActionKind.REMOVE_THEN_PLACE;
            }
            if (kind == PlacementActionPlan.ActionKind.REMOVE_THEN_PLACE) {
                removedThenPlacedActions++;
            } else {
                placedActions++;
            }
            recordAction(unit, kind);
            if (unit.partnerIndex >= 0L && !unitPrice(anchorSlot).fluidRequirements().isEmpty()) {
                throw new IOException("Unsupported grouped fluid unit");
            }
            addUnitCost(unit.anchorIndex, anchorSlot);
            return true;
        }

        private boolean checkEditable(PlacementSlot slot, int x, int y, int z) {
            if (!projection.isForce() && !worldObservation.isAir(x, y, z)) {
                failAt(Status.CONFLICT, null, x, y, z);
                return false;
            }
            return checkWritePermission(slot, x, y, z);
        }

        /** FINALIZE 对本轮已写成员仍检查写权限，但不把它们重新当作空气冲突。 */
        private boolean checkWritePermission(PlacementSlot slot, int x, int y, int z) {
            if (projection.isForce() || !slot.getState().isEmpty()) {
                if (!modeAdapter.canEditAt(player, world, x, y, z)) {
                    failAt(Status.ADVENTURE_DENIED, null, x, y, z);
                    return false;
                }
            }
            return true;
        }

        /** 将冻结的流体义务翻译为实际容器需求，供 BUILD、补料和材料读数共用。 */
        private Map<MaterialRequirement, Long> supplyDemand() {
            if (demand.fluidAmounts().isEmpty() || fluidRules == null) return demand.amounts();
            return fluidRules.planFluidSupply(demand.amounts(), demand.fluidAmounts(), projection.getBuffer());
        }

        private void addUnitCost(long anchorIndex, PlacementSlot anchorSlot) throws IOException {
            MaterialPrice price = unitPrice(anchorSlot);
            if (!price.fluidRequirements().isEmpty()) {
                // 现有容器事务恰好对应一个源单元；不把复合价格降格为空物品价格。
                if (price.fluidRequirements().size() != 1 || !price.items().isEmpty()) {
                    throw new IOException("Unsupported composite fluid unit price");
                }
                fluidRequirements.put(Long.valueOf(anchorIndex), price.fluidRequirements().get(0));
            }
            for (RequiredItemStack item : price.items()) segmentRequired.add(item);
            demand.add(anchorIndex, price);
        }

        // ── APPLY ─────────────────────────────────────────────────────────────────────

        private void applySegment() throws IOException {
            long limit = segment.cellCount();
            if (cellIndex < limit && workBudget.tryStartCell()) {
                int x = segment.worldX(cellIndex);
                int y = segment.worldY(cellIndex);
                int z = segment.worldZ(cellIndex);
                long index = domainIndex(x, y, z);
                // 失败现场要能对上这一格：describeFailureStates 用 currentIndex 定位（必须在可能失败的
                // 操作之前写，否则一次诊断故障会把"根因在哪一格"丢掉）
                currentIndex = index;
                PlacementActionPlan.Action planned = segmentActionPlan == null ? null : segmentActionPlan.actionAt(index);
                if (planned != null && isSkipAction(planned.kind())) {
                    cellIndex++;
                    return;
                }
                PlacementSlot slot = slot(index);
                if (!passMatches(slot) || !slot.isSupported()) {
                    cellIndex++;
                    return;
                }
                if (!chunkReady(x, z)) {
                    stalled = true;
                    return;
                }
                Unit unit = unitAt(index, slot, x, y, z);
                if (unit == null || unit.incomplete) {
                    cellIndex++;
                    return;
                }
                if (!writeUnit(unit, false)) {
                    return;
                }
                cellIndex++;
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

        private void finalizeSegment() throws IOException {
            long limit = segment.cellCount();
            if (cellIndex < limit && workBudget.tryStartCell()) {
                int x = segment.worldX(cellIndex);
                int y = segment.worldY(cellIndex);
                int z = segment.worldZ(cellIndex);
                long index = domainIndex(x, y, z);
                // 失败现场要能对上这一格：describeFailureStates 用 currentIndex 定位（必须在可能失败的
                // 操作之前写，否则一次诊断故障会把"根因在哪一格"丢掉）
                currentIndex = index;
                PlacementActionPlan.Action planned = segmentActionPlan == null ? null : segmentActionPlan.actionAt(index);
                if (planned != null && isSkipAction(planned.kind())) {
                    cellIndex++;
                    return;
                }
                PlacementSlot slot = slot(index);
                if (!passMatches(slot) || !slot.isSupported()) {
                    cellIndex++;
                    return;
                }
                if (!chunkReady(x, z)) {
                    stalled = true;
                    return;
                }
                Unit unit = unitAt(index, slot, x, y, z);
                if (unit == null || unit.incomplete) {
                    cellIndex++;
                    return;
                }
                if (!writeUnit(unit, true)) {
                    return;
                }
                cellIndex++;
            }
            if (cellIndex < limit) {
                return;
            }
            if (!segmentPassesFinished()) {
                return;
            }
            verificationMembers.addAll(appliedCells);
            enterPhase(Stage.VERIFY);
        }

        private EffectivePlacementTarget verificationTarget(PlacementSlot slot) {
            return new EffectivePlacementTarget(slot.getContent(), new ContentId[0], slot.getComparison());
        }

        /** 瞬时只读核对只产生 warning；漂移、流走或不可读均不能撤销已确认交付。 */
        private void verifySegment() {
            if (cellIndex < verificationMembers.size() && workBudget.tryStartCell()) {
                long index = verificationMembers.get(Math.toIntExact(cellIndex));
                int x = worldX(index), y = worldY(index), z = worldZ(index);
                if (!chunkReady(x, z)) { stalled = true; return; }
                EffectivePlacementTarget target = verificationTargets.get(index);
                if (target == null) throw new IllegalStateException("Written member has no verification binding: " + index);
                boolean matched = club.heiqi.qz_architect.blueprint.placement.PlacementVerification.verifyMember(
                    worldObservation, PlacementActionPlan.ActionKind.PLACE, new ObservedWorldCell(x, y, z), target);
                if (!matched) {
                    verificationWarnings++;
                    addWarningSample("VERIFY: target changed or unobservable @ " + x + "," + y + "," + z);
                }
                cellIndex++;
            }
            if (cellIndex >= verificationMembers.size()) enterPhase(Stage.NOTIFY);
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
            worldBridge.clearObservation();
            refundVerdict = "installation-failed";
            int ax = worldX(unit.anchorIndex);
            int ay = worldY(unit.anchorIndex);
            int az = worldZ(unit.anchorIndex);
            try {
                // 必须先确认整组列可读，不能为了判断伙伴目标而隐式加载世界。
                int px = unit.partnerIndex < 0L ? ax : worldX(unit.partnerIndex);
                int py = unit.partnerIndex < 0L ? ay : worldY(unit.partnerIndex);
                int pz = unit.partnerIndex < 0L ? az : worldZ(unit.partnerIndex);
                if (dynamicSkippedOccupied.contains(Long.valueOf(unit.anchorIndex))) return true;
                if (!unitReady(unit)) return false;
                PlacementSlot anchorSlot = slot(unit.anchorIndex);
                PlacementSlot partnerSlot = unit.partnerIndex < 0L ? null : slot(unit.partnerIndex);
                // FINALIZE 只继续本轮写回执，不把世界后续变化重新解释成成功或失败。
                if (finalizePass && !pendingUnits.containsKey(Long.valueOf(unit.anchorIndex))) return true;
                PlacementActionPlan.Action planned = segmentActionPlan == null ? null : segmentActionPlan.actionAt(unit.anchorIndex);
                boolean frozenWrite = !finalizePass && planned != null
                    && (planned.kind() == PlacementActionPlan.ActionKind.PLACE
                        || planned.kind() == PlacementActionPlan.ActionKind.REMOVE_THEN_PLACE);
                boolean anchorNeeds = finalizePass ? appliedCells.contains(Long.valueOf(unit.anchorIndex))
                    : frozenWrite || !matchesDesired(anchorSlot, ax, ay, az, true);
                boolean partnerNeeds = partnerSlot != null && (finalizePass
                    ? appliedCells.contains(Long.valueOf(unit.partnerIndex))
                    : frozenWrite || !matchesDesired(partnerSlot, px, py, pz, true));
                if (!anchorNeeds && !partnerNeeds) {
                    demand.resolve(unit.anchorIndex);
                    return true;
                }
                if (!finalizePass && !frozenWrite && !projection.isForce()
                    && ((anchorNeeds && !worldObservation.isAir(ax, ay, az))
                        || (partnerNeeds && !worldObservation.isAir(px, py, pz)))) {
                    // 动态模式下预检与 APPLY 之间若出现占用，仍按新增策略跳过当前原子单元。
                    skippedOccupiedActions++;
                    return true;
                }
                if (anchorNeeds && !(finalizePass || frozenWrite ? checkWritePermission(anchorSlot, ax, ay, az)
                    : checkEditable(anchorSlot, ax, ay, az))) {
                    return false;
                }
                if (partnerNeeds && !(finalizePass || frozenWrite ? checkWritePermission(partnerSlot, px, py, pz)
                    : checkEditable(partnerSlot, px, py, pz))) {
                    return false;
                }
                if (!unitPrice(anchorSlot).fluidRequirements().isEmpty()) {
                    if (unit.partnerIndex >= 0L) {
                        failAt(Status.PLACEMENT_FAILED, new IllegalStateException("Unsupported grouped fluid unit"), ax, ay, az);
                        return false;
                    }
                    if (finalizePass) return true;
                    if (!fluidTransactions.containsKey(Long.valueOf(unit.anchorIndex))) {
                        // DYNAMIC 预检匹配后发生漂移：重新登记需求并冻结付款，缺料必须零写退出。
                        addUnitCost(unit.anchorIndex, anchorSlot);
                        if (!prepareFluidPayments()) return false;
                    }
                    return writeFluidUnit(unit, anchorSlot, ax, ay, az);
                }
                if (!pendingUnits.containsKey(Long.valueOf(unit.anchorIndex)) && !chargeUnit(unit, anchorSlot)) {
                    return false;
                }
                UnitChargeReceipt receipt = pendingUnits.get(Long.valueOf(unit.anchorIndex)).receipt;
                Map<MaterialIdentity, Long> removedMaterials = new LinkedHashMap<MaterialIdentity, Long>();
                // 有限组不在成员间让出，规范锚点（成本所有者）始终先写。
                MemberResult result = anchorNeeds
                    ? writeMember(anchorSlot, ax, ay, az, finalizePass, frozenWrite, receipt, removedMaterials) : MemberResult.SUCCESS;
                if (result.success && partnerNeeds) {
                    result = writeMember(partnerSlot, px, py, pz, finalizePass, frozenWrite, receipt, removedMaterials);
                }
                if (!result.success) {
                    failedActions++;
                    settleUnit(unit.anchorIndex, false);
                    failAt(result.status, result.failure, result.x, result.y, result.z);
                    return false;
                }
                if (!removedMaterials.isEmpty()) {
                    creditRemoval(removedMaterials);
                }
                if (finalizePass) {
                    // 全部必要写调用已成功，不回读整组，也不撤销回调之后的世界演化。
                    settleUnit(unit.anchorIndex, true);
                }
                return true;
            } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
                worldBridge.clearObservation();
                refundVerdict = "decision-exception;actual=unknown";
                settleUnit(unit.anchorIndex, false);
                failAt(rejectionStatus(failure), failure, ax, ay, az);
                return false;
            } finally {
                activeUnit = null;
            }
        }

        /** 只读冻结整片的容器分配；同一 B 单位不能承诺给两个安装单元。 */
        private boolean prepareFluidPayments() {
            if (fluidRequirements.isEmpty()) return true;
            Map<MaterialIdentity, Long> selected = new LinkedHashMap<>();
            for (Map.Entry<Long, FluidContainerTransaction> existing : fluidTransactions.entrySet()) {
                if (demand.contains(existing.getKey())) {
                    MaterialIdentity identity = existing.getValue().supply();
                    selected.put(identity, Math.addExact(selected.getOrDefault(identity, 0L), 1L));
                }
            }
            for (Map.Entry<Long, FluidRequirement> requirement : fluidRequirements.entrySet()) {
                if (fluidTransactions.containsKey(requirement.getKey())) continue;
                TransferKey key = TransferKey.of("build:" + projection.getId() + ":" + java.util.UUID.randomUUID());
                FluidContainerTransaction transaction = null;
                for (MaterialBuffer.Entry entry : projection.getBuffer().entries()) {
                    MaterialIdentity identity = entry.getKey();
                    if (projection.getBuffer().availableOf(identity) <= selected.getOrDefault(identity, 0L)) continue;
                    if (fluidRules == null) {
                        fail(Status.PLACEMENT_FAILED, new IllegalStateException("Missing fluid container rules"));
                        return false;
                    }
                    club.heiqi.qz_architect.blueprint.adapter.ConversionResult<FluidContainerTransaction> candidate =
                        fluidRules.freezeFluidContainer(identity, requirement.getValue(), key);
                    if (candidate.kind() == club.heiqi.qz_architect.blueprint.adapter.ConversionResult.Kind.SUPPORTED) {
                        transaction = candidate.value();
                        selected.put(identity, Math.addExact(selected.getOrDefault(identity, 0L), 1L));
                        break;
                    }
                    if (candidate.kind() == club.heiqi.qz_architect.blueprint.adapter.ConversionResult.Kind.FAILED) {
                        fail(Status.PLACEMENT_FAILED, candidate.cause());
                        return false;
                    }
                }
                if (transaction == null) {
                    fail(Status.NOT_ENOUGH_ITEMS, null);
                    return false;
                }
                fluidTransactions.put(requirement.getKey(), transaction);
            }
            return true;
        }

        /** 复用流体事务的唯一世界写点；普通 UnitChargeReceipt 不参与流体付款。 */
        private boolean writeFluidUnit(Unit unit, PlacementSlot slot, int x, int y, int z) {
            FluidContainerTransaction transaction = fluidTransactions.get(Long.valueOf(unit.anchorIndex));
            if (!lifecycle.state().responsibilities().contains("build-fluid-settlement")) {
                lifecycle.retainResponsibility("build-fluid-settlement");
            }
            fluidPersistencePending = true;
            InventoryEffect effect = new MinecraftFluidPlacementAdapter().applyFluid(transaction.requirement(), transaction,
                new WorldWriteContext(worldBridge, new ObservedWorldCell(x, y, z),
                    new EffectivePlacementTarget(slot.getContent(), new ContentId[0], slot.getComparison()),
                    projection.getInventoryLedger(), () -> {
                        if (!persistFluidState("fluid attempting")) return false;
                        return true;
                    }));
            if (effect.disposition() == InventoryEffect.Disposition.CHARGED) {
                demand.resolve(unit.anchorIndex);
            }
            worldWriteEntered |= effect.unknown() || !effect.confirmed().isEmpty();
            if (!effect.confirmed().isEmpty()) {
                placedBlocks++;
                appliedCells.add(Long.valueOf(unit.anchorIndex));
            }
            boolean saved = persistFluidState("fluid outcome");
            if (effect.unknown() || !saved) {
                failAt(Status.PLACEMENT_FAILED, null, x, y, z);
                return false;
            }
            if (!effect.confirmed().isEmpty()) return true;
            if (effect.disposition() == InventoryEffect.Disposition.ALREADY_SATISFIED) {
                demand.resolve(unit.anchorIndex);
                return true;
            }
            failAt(effect.disposition() == InventoryEffect.Disposition.AWAITING_MATERIAL
                ? Status.NOT_ENOUGH_ITEMS : Status.PLACEMENT_FAILED, null, x, y, z);
            return false;
        }

        private boolean persistFluidState(String reason) {
            fluidPersistencePending = true;
            if (!ServerProjectionRegistry.getInstance().persist(projection, reason)) return false;
            fluidPersistencePending = false;
            return true;
        }

        /** 未知只接受账本中的明确证明；不读取世界，也不把停机或取消当作无效果。 */
        private boolean drainFluidResponsibility() {
            PersistentInventoryLedger ledger = projection.getInventoryLedger();
            boolean credited = ledger.creditReturns();
            if (credited || fluidPersistencePending || !ledger.hasUnresolvedTransfers()) {
                if (lifecycle.state().responsibilities().contains("build-fluid-settlement")
                    && !persistFluidState("fluid settlement")) return false;
            }
            if (ledger.hasUnresolvedTransfers()) return false;
            lifecycle.releaseResponsibility("build-fluid-settlement");
            return true;
        }

        /** 成员只返回写结果；退款与终态均由单元层统一提交。 */
        private MemberResult writeMember(
            PlacementSlot slot, int x, int y, int z, boolean finalizePass, boolean frozenWrite,
            UnitChargeReceipt receipt, Map<MaterialIdentity, Long> removedMaterials) {
            try {
                ResolvedBlockState target = desired(slot);
                refundVerdict = "write-call@" + x + "," + y + "," + z;
                if (!finalizePass && frozenWrite && projection.isForce()
                    && !worldObservation.isAir(x, y, z)) {
                    MinecraftPlacementWorldBridge.RemovalResult removal = worldBridge.removeAndCollect(x, y, z);
                    if (removal.acceptance() == MinecraftPlacementWorldBridge.RemovalResult.Acceptance.FAILED) {
                        return MemberResult.failed(rejectionStatus(removal.cause()), removal.cause(), x, y, z);
                    }
                    if (removal.acceptance() == MinecraftPlacementWorldBridge.RemovalResult.Acceptance.REJECTED) {
                        return MemberResult.failed(Status.PLACEMENT_FAILED, null, x, y, z);
                    }
                    if (removal.acceptance() == MinecraftPlacementWorldBridge.RemovalResult.Acceptance.REMOVED) {
                        mergeMaterials(removedMaterials, removal.materialIdentities());
                    }
                    if (slot.getState().isEmpty()) {
                        appliedCells.add(Long.valueOf(domainIndex(x, y, z)));
                        return MemberResult.SUCCESS;
                    }
                }
                if (!finalizePass) {
                    if (frozenWrite || !targetProbe.probeTarget(x, y, z, slot.getContent(), TargetProbePort.Comparison.STATE_BEFORE_WRITE)) {
                        worldBridge.clearObservation();
                        EffectOutcome outcome = stateInstall.installState(x, y, z, slot.getContent());
                        MemberResult result = acceptEffect(outcome, receipt, x, y, z);
                        if (!result.success) return result;
                    }
                    appliedCells.add(Long.valueOf(domainIndex(x, y, z)));
                    return MemberResult.SUCCESS;
                }
                worldBridge.clearObservation();
                MemberResult restored = acceptEffect(
                    propertyRestore.restoreProperties(x, y, z, slot.getContent()), receipt, x, y, z);
                if (!restored.success) return restored;
                ComponentData data = slot.getContent().getComponent(ComponentData.BLOCK_ENTITY);
                if (data != null) {
                    MemberResult applied = acceptEffect(
                        componentApply.applyComponent(x, y, z, ComponentChange.replace(data)), receipt, x, y, z);
                    if (!applied.success) return applied;
                }
                return MemberResult.SUCCESS;
            } catch (RuntimeException | LinkageError | StackOverflowError failure) {
                worldBridge.clearObservation();
                refundVerdict = "write-exception;actual=unknown";
                return MemberResult.failed(rejectionStatus(failure), failure, x, y, z);
            }
        }

        /** 回执只报告调用事实；单元层仍唯一负责成功裁定、退款与终态。 */
        private MemberResult acceptEffect(EffectOutcome outcome, UnitChargeReceipt receipt, int x, int y, int z) {
            worldWriteEntered |= outcome.sideEffect() == EffectOutcome.SideEffect.MAY_HAVE_CHANGED;
            if (outcome.acceptance() == EffectOutcome.Acceptance.REJECTED) {
                Throwable failure = outcome.cause();
                if (failure != null) {
                    worldBridge.clearObservation();
                    refundVerdict = "write-exception;actual=unknown";
                }
                return MemberResult.failed(failure == null ? Status.PLACEMENT_FAILED : rejectionStatus(failure),
                    failure, x, y, z);
            }
            if (outcome.acceptance() == EffectOutcome.Acceptance.ACCEPTED) receipt.observeWorldChanged();
            return MemberResult.SUCCESS;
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

        /** 对写调用已成功的格做 placed 确认（同格 APPLY/FINALIZE 不重复加；零写匹配格不算）。 */
        private void confirmPlaced(Unit unit) {
            if (appliedCells.remove(Long.valueOf(unit.anchorIndex))) {
                verificationMembers.add(unit.anchorIndex);
                placedBlocks++;
            }
            if (unit.partnerIndex >= 0L && appliedCells.remove(Long.valueOf(unit.partnerIndex))) {
                verificationMembers.add(unit.partnerIndex);
                placedBlocks++;
            }
        }

        // ── NOTIFY（尽力而为） ──────────────────────────────────────────────────────────

        private void notifyMember(long index) {
            int x = worldX(index), z = worldZ(index);
            if (chunks.loaded(x, z)) {
                int y = worldY(index);
                worldBridge.notifyClient(x, y, z);
                // BUILD 写后局部失效：该格重新观察，不重扫无关区域。
                ServerProjectionRegistry.getInstance().onBuildCellWritten(projection, x, y, z);
            }
        }

        private void notifySegment() throws IOException {
            long limit = segment.cellCount();
            if (cellIndex < limit && workBudget.tryStartCell()) {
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
            verificationTargets.clear();
            verificationMembers.clear();
            effectiveSlots.clear();
            effectivePrices.clear();
            releasedSlots += finished.cellCount();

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
        }

        private void completePlan() {
            if (purpose == Purpose.REMOVE) {
                complete(Status.SUCCESS, RunPhase.DONE);
                return;
            }
            // 整轮收口：成功仅证明本轮处理结束，不证明此刻全域与蓝图一致。
            // 有整组跳过的轮次报 COMPLETE_WITH_SKIPS，不得误归"无内容 DONE"
            //（全部组都被裁域跳过时 actionableSlots 与 matchedContentSlots 都为 0）。
            if (actionableSlots == 0L && matchedContentSlots == 0L && skippedGroups == 0L) {
                complete(Status.NOTHING_PLACEABLE, RunPhase.DONE);
                return;
            }
            if (skippedGroups > 0L) {
                complete(Status.SUCCESS, RunPhase.COMPLETE_WITH_SKIPS);
                return;
            }
            complete(Status.SUCCESS, RunPhase.DONE);
        }

        /** 释放本段未开工的预留（不退款给玩家，材料留在投影容器里）。 */
        private void releaseSegmentReservations() {
            MaterialBuffer buffer = projection.getBuffer();
            for (MaterialRequirements.Entry entry : segmentReserved.entries()) {
                MaterialRequirement key = MaterialIdentities.requirementOf(entry.getRequirement());
                long remaining = buffer.reservedOf(key);
                if (remaining > 0L) {
                    buffer.releaseReservation(key, remaining);
                }
            }
        }

        /** 终态出口的幂等释放：所有预留回到可用余额（取消 / 接管 / 停机 / 硬失败）。 */
        private void releaseAllReservations() {
            if (purpose == Purpose.PREPARE_DEMAND) return;
            // 释放的是预留；未消费义务仍供失败后的读数与补料使用。
            MaterialBuffer buffer = projection.getBuffer();
            releaseSegmentReservations();
            // 剩余预留由容器的需求归属账释放，不把精确库存条目当作需求。
            buffer.releaseAllReservations();
        }

        /** 预留与首写收费共用同一安装单元价格，拒绝结果不能折成免费。 */
        private MaterialPrice unitPrice(PlacementSlot slot) throws IOException {
            if (!modeAdapter.requiresMaterials()) return MaterialPrice.free();
            MaterialPrice cached = effectivePrices.get(slot);
            if (cached != null) return cached;
            club.heiqi.qz_architect.blueprint.adapter.ConversionResult<MaterialPrice> result =
                itemCostResolver.resolve(slot.getContent(), desired(slot));
            if (result.kind() != club.heiqi.qz_architect.blueprint.adapter.ConversionResult.Kind.SUPPORTED) {
                throw new IOException("Could not price placement unit: " + result.diagnostic(), result.cause());
            }
            effectivePrices.put(slot, result.value());
            return result.value();
        }

        /**
         * 收费一个安装单元：先全量验证本单元额度，再在不让出、不回调世界的临界段完成扣减。
         *
         * @return false 表示预留不足（零写终结，不透支），调用方立即返回
         */
        private boolean chargeUnit(Unit unit, PlacementSlot anchorSlot) {
            MaterialPrice price;
            try {
                price = unitPrice(anchorSlot);
            } catch (IOException failure) {
                throw new IllegalStateException("Could not resolve placement item cost", failure);
            }
            Map<MaterialRequirement, Long> amounts = price.requirements();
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
            lifecycle.retainResponsibility("unit:" + unit.anchorIndex);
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
            Block block;
            int metadata;
            boolean metadataKnown;
            String verdict = "unknown";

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
                captureRefundDecision(pending);
                pending.result = successful ? UnitResult.SUCCEEDED : UnitResult.FAILED;
            }
            if (pending.result == UnitResult.SUCCEEDED) {
                pending.receipt.markSuccessful();
                confirmPlaced(pending.unit);
            } else {
                Map<MaterialIdentity, Long> remaining = new LinkedHashMap<MaterialIdentity, Long>();
                for (Map.Entry<MaterialIdentity, Long> entry : pending.receipt.getChargedAmounts().entrySet()) {
                    Long refunded = pending.receipt.getRefundedAmounts().get(entry.getKey());
                    long amount = entry.getValue().longValue() - (refunded == null ? 0L : refunded.longValue());
                    if (amount > 0L) {
                        remaining.put(entry.getKey(), Long.valueOf(amount));
                    }
                }
                boolean refundedNow = projection.getBuffer().refundConsumed(pending.receipt, remaining);
                if (!refundedNow && !pending.receipt.isSettled()) {
                    throw new IllegalStateException("Unit charge refund was rejected");
                }
                // 账本已经提交。此处分支只保存有界事实；编码/排队必须等可靠结果发布之后。
                if (refundedNow && !remaining.isEmpty()
                    && pending.receipt.getWorldChangeEvidence() == UnitChargeReceipt.WorldChangeEvidence.CHANGED) {
                    rememberRefund(pending, remaining);
                }
                appliedCells.remove(Long.valueOf(pending.unit.anchorIndex));
                appliedCells.remove(Long.valueOf(pending.unit.partnerIndex));
            }
            pendingUnits.remove(Long.valueOf(anchorIndex));
            lifecycle.releaseResponsibility("unit:" + anchorIndex);
        }

        private void captureRefundDecision(PendingUnit pending) {
            pending.block = worldBridge.observedBlock();
            pending.metadata = worldBridge.observedMetadata();
            pending.metadataKnown = worldBridge.observedMetadataKnown();
            pending.verdict = refundVerdict;
        }

        private void rememberRefund(PendingUnit pending, Map<MaterialIdentity, Long> amounts) {
            if (refundSink == null) return;
            try {
                long sequence = ++refundSequence;
                long time = System.currentTimeMillis();
                String eventId = java.util.UUID.randomUUID().toString();
                Unit unit = pending.unit;
                int[] coordinates = unit.partnerIndex < 0L
                    ? new int[] {worldX(unit.anchorIndex), worldY(unit.anchorIndex), worldZ(unit.anchorIndex)}
                    : new int[] {worldX(unit.anchorIndex), worldY(unit.anchorIndex), worldZ(unit.anchorIndex),
                        worldX(unit.partnerIndex), worldY(unit.partnerIndex), worldZ(unit.partnerIndex)};
                String block = pending.block == null ? null : Block.blockRegistry.getNameForObject(pending.block);
                for (Map.Entry<MaterialIdentity, Long> entry : amounts.entrySet()) {
                    if (refundFacts.size() >= RefundObservationSink.HARD_QUEUE_RECORDS) {
                        refundSink.drop();
                        break;
                    }
                    if (entry.getValue().longValue() > 0L) {
                        refundFacts.add(new RefundObservation(eventId, projection.getId(), identity.getEpoch(),
                            identity.getAttempt(), pending.receipt.getUnitId(), projection.getDimension(), coordinates,
                            entry.getKey(), entry.getValue().longValue(), pending.verdict, time, sequence,
                            block, pending.metadataKnown ? Integer.valueOf(pending.metadata) : null));
                    }
                }
            } catch (RuntimeException | LinkageError | StackOverflowError failure) {
                refundSink.drop();
            }
        }

        /** 正常终态、接管和停机各自在既有可靠出口之后调用；幂等且绝不触碰世界。 */
        private void publishRefundObservations() {
            if (refundSink != null) {
                for (RefundObservation fact : refundFacts) refundSink.publish(fact);
            }
            refundFacts.clear();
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
            if (!ownsAssembly(index)) return null;
            if (!cursor.isGroupComplete(index)) {
                // 能力不足与占位冲突分开：所有模式都跳过不可恢复组。
                return new Unit(index, -1L, true);
            }
            long partner = cursor.partnerDomainIndex(index);
            PlacementSlot other = slot(partner);
            if (!other.isSupported() || !stateAdapter.isCompatibleAssembly(slot.getContent(), other.getContent())) {
                return new Unit(index, -1L, true);
            }
            if (segments.compare(x, y, z, worldX(partner), worldY(partner), worldZ(partner)) > 0) return null;
            // 几何上最早的成员拥有安装权；成本与组内写入顺序始终归规范锚点。
            return group.isAnchor() ? new Unit(index, partner, false) : new Unit(partner, index, false);
        }

        /** 遍历最早的组员记一次跳过；跨段同样使用本轮冻结的遍历顺序。 */
        private boolean ownsAssembly(long index) throws IOException {
            long partner = cursor.partnerDomainIndex(index);
            return partner < 0L || segments.compare(worldX(index), worldY(index), worldZ(index),
                worldX(partner), worldY(partner), worldZ(partner)) <= 0;
        }

        private void recordRecoverySkip(long index, PlacementSlot slot, String reason) throws IOException {
            skippedGroups++;
            if (warningSamples.size() >= RunWarnings.MAX_SAMPLES) return;
            club.heiqi.qz_architect.blueprint.placement.PlacementDiagnostic diagnostic = slot.getDiagnostic();
            if (diagnostic == null && slot.isSupported() && !slot.getState().isEmpty()) {
                diagnostic = new club.heiqi.qz_architect.blueprint.placement.PlacementDiagnostic(
                    slot.getState().getType(), cursor.originalIndex(index), cursor.targetIndex(index),
                    "effective-assembly", "partner=" + cursor.partnerDomainIndex(index), reason);
            }
            String sample = diagnostic == null ? reason + " target=" + cursor.targetIndex(index) : diagnostic.toString();
            addWarningSample(sample);
            QzArchitect.LOG.warn("Blueprint recovery skipped: " + sample);
        }

        // ── 观测 ─────────────────────────────────────────────────────────────────────

        private void publishProgress() {
            if (purpose == Purpose.PREPARE_DEMAND) return;
            if (stage() == Stage.DONE) {
                return;
            }
            if (stage() == lastProgressStage && segmentOrdinal == lastProgressSegment && stalled == lastProgressWaiting) {
                progressTicks++;
                if (progressTicks < PROGRESS_TICKS_PER_FRAME) {
                    return;
                }
            }
            progressTicks = 0;
            lastProgressStage = stage();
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
         * {@code placed} 是本 run 必要写调用已成功的唯一格数（不回读验证世界结果）；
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
        BuildActionCounters actionCounters() {
            return new BuildActionCounters(skippedAirActions, skippedMatchedActions, skippedOccupiedActions,
                placedActions, removedThenPlacedActions, failedActions);
        }

        private SegmentPlanState segmentPlanState() {
            if (segmentActionBuilder != null) return SegmentPlanState.PREPARING;
            if (segmentActionPlan != null) return stage() == Stage.APPLY || stage() == Stage.FINALIZE
                ? SegmentPlanState.EXECUTING : SegmentPlanState.FROZEN;
            return SegmentPlanState.NONE;
        }

        RunWarnings warnings() {
            return RunWarnings.of(skippedGroups, verificationWarnings, warningSamples, null);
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
            if (stage() == Stage.DONE) {
                return new RunSnapshot(runIdentity(), runPhaseOf(lifecycle.state()), null,
                    segmentOrdinal, releasedSlots, cursor.getVolume(), RunWait.NONE, 0L, counters(),
                    warnings(), firstFailure == null ? ResultDetail.none() : firstFailure, revision,
                    projection.getLayer(), segments.layerOrdinal(segmentOrdinal), actionCounters(), segmentPlanState(),
                    segmentActionPlan == null ? -1L : segmentActionPlan.actions().size(), ServerPlacementConfig.isSegmentActionPlanningEnabled());
            }
            return new RunSnapshot(
                runIdentity(),
                runPhaseOf(lifecycle.state()),
                progressStageOf(stage() == Stage.SETTLING ? settlementSource : stage()),
                segmentOrdinal,
                releasedSlots,
                cursor.getVolume(),
                stalled ? RunWait.CHUNKS : RunWait.NONE,
                waitedMillis(),
                counters(),
                warnings(),
                firstFailure == null ? ResultDetail.none() : firstFailure,
                revision, projection.getLayer(), segments.layerOrdinal(segmentOrdinal), actionCounters(), segmentPlanState(),
                segmentActionPlan == null ? -1L : segmentActionPlan.actions().size(), ServerPlacementConfig.isSegmentActionPlanningEnabled());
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
            if (stage() == Stage.DONE) {
                return;
            }
            if (stage() == Stage.SETTLING) {
                // 供给异常后只检查已驻留列，仍按共享预算逐凭据收敛；同步全量仅属于真正停机。
                advanceSettlement(false);
                return;
            }
            if (activeUnit != null) {
                settleUnit(activeUnit.anchorIndex, false);
            }
            boolean first = failureStage == null;
            if (first) {
                // **先采现场、后置相位**：采集自己可能抛，反序会让真正的原始码被诊断故障顶掉
                ResultDetail captured = captureFirstFailure(status, detail);
                failureStage = stage();
                firstFailure = captured;
            }
            if (failure != null) {
                QzArchitect.LOG.error("Blueprint build job " + projection.getId() + " failed at phase "
                    + stage() + " (" + status + ")" + describeDetail(detail), failure);
            } else if (first) {
                QzArchitect.LOG.warn("Blueprint build job " + projection.getId() + " failed at phase "
                    + stage() + " (" + status + ")" + describeDetail(detail) + describeSummary(firstFailure));
            }
            failureStatus = status;
            beginSettlement(status, worldWriteEntered ? RunPhase.PARTIAL_ERROR : RunPhase.FAILED);
        }

        private void beginSettlement(Status status, RunPhase phase) {
            if (stage() == Stage.DONE || stage() == Stage.SETTLING) {
                return;
            }
            settlementSource = stage();
            settlementStatus = status;
            settlementPhase = phase;
            lifecycle.beginDrain(terminalStage(settlementFor(status, phase)),
                status == Status.SUCCESS || status == Status.NOTHING_PLACEABLE ? null : status.name());
            lifecycle.phase(Stage.SETTLING);
            if (pendingUnits.isEmpty()) {
                complete(status, phase);
            }
        }

        /** 中止只对未决单元观察整组当前有效目标；已裁定的写入或 FINALIZE 硬失败不得翻案。 */
        private void advanceSettlement(boolean stopping) {
            stalled = false;
            while (!pendingUnits.isEmpty()
                && (stopping || workBudget.tryStartCell())) {
                PendingUnit pending = pendingUnits.values().iterator().next();
                boolean successful = pending.result == UnitResult.SUCCEEDED
                    || (pending.result == UnitResult.PENDING && pendingTargetMatches(pending.unit));
                settleUnit(pending.unit.anchorIndex, successful);
            }
            if (pendingUnits.isEmpty()) {
                complete(settlementStatus, settlementPhase);
            }
        }

        /**
         * 只读本片已冻结的有效目标，不重解释蓝图、不运行安装，也不为结算加载区块。
         * 缺列或读取失败无法证明整组成功，按未完成单元退款并保留现场；停机不等待未来 tick。
         */
        private boolean pendingTargetMatches(Unit unit) {
            PlacementSlot anchor = effectiveSlots.get(Long.valueOf(unit.anchorIndex));
            PlacementSlot partner = unit.partnerIndex < 0L ? null
                : effectiveSlots.get(Long.valueOf(unit.partnerIndex));
            if (anchor == null || !anchor.isSupported()
                || (unit.partnerIndex >= 0L && (partner == null || !partner.isSupported()))) {
                throw new IllegalStateException("Pending unit has no frozen effective target: " + unit.anchorIndex);
            }
            int ax = worldX(unit.anchorIndex), ay = worldY(unit.anchorIndex), az = worldZ(unit.anchorIndex);
            int px = unit.partnerIndex < 0L ? ax : worldX(unit.partnerIndex);
            int py = unit.partnerIndex < 0L ? ay : worldY(unit.partnerIndex);
            int pz = unit.partnerIndex < 0L ? az : worldZ(unit.partnerIndex);
            worldBridge.clearObservation();
            try {
                if (!chunks.loaded(ax, az) || (unit.partnerIndex >= 0L && !chunks.loaded(px, pz))) {
                    refundVerdict = "effective-target-unloaded;actual=unknown";
                    QzArchitect.LOG.warn("BUILD projection " + projection.getId() + " run " + identity.getEpoch()
                        + "/" + identity.getAttempt() + " unit " + unit.anchorIndex
                        + " cannot be observed during settlement: a group member chunk is unloaded");
                    return false;
                }
                boolean matched = matchesDesired(anchor, ax, ay, az, true)
                    && (partner == null || matchesDesired(partner, px, py, pz, true));
                refundVerdict = (matched ? "effective-target-match;" : "effective-target-mismatch;") + refundVerdict;
                return matched;
            } catch (RuntimeException | LinkageError | StackOverflowError failure) {
                worldBridge.clearObservation();
                refundVerdict = "effective-target-readback-failed;actual=unknown";
                QzArchitect.LOG.warn("Could not observe the effective target of BUILD projection " + projection.getId()
                    + " run " + identity.getEpoch() + "/" + identity.getAttempt() + " unit " + unit.anchorIndex
                    + "; the incomplete unit is refunded and its world changes are kept", failure);
                return false;
            }
        }

        private void enterPhase(Stage next) {
            if (next.isTerminalPhase()) {
                throw new IllegalStateException("Terminal phase must be settled, not entered: " + next);
            }
            lifecycle.phase(next);
            // **每个段级相位都从段首重新遍历**（非液体趟 → 液体趟）：不重置的话，上一相位结束时
            // cellIndex 已停在段末，新相位的 while 条件当场为假、整段空转（世界一格都不写）。
            cellIndex = 0L;
            pass = 0;
            // 工作片内阶段保留在同一聚合中；层片循环不产生生命周期回退。
        }

        private static Settlement settlementFor(Status status, RunPhase phase) {
            if (status != Status.SUCCESS && status != Status.NOTHING_PLACEABLE) return Settlement.FAILURE;
            return phase == RunPhase.CANCELLED || phase == RunPhase.INTERRUPTED ? Settlement.ABANDONED : Settlement.SUCCESS;
        }

        private void complete(Status status, RunPhase phase) {
            if (lifecycle.isTerminal()) return;
            if (!pendingUnits.isEmpty()) throw new IllegalStateException("Cannot publish an unsettled build result");
            if (lifecycle.state().lifecycle() != JobState.Lifecycle.DRAINING) {
                settlementSource = stage();
                settlementStatus = status;
                settlementPhase = phase;
                lifecycle.beginDrain(terminalStage(settlementFor(status, phase)),
                    status == Status.SUCCESS || status == Status.NOTHING_PLACEABLE ? null : status.name());
                lifecycle.phase(Stage.SETTLING);
            }
            if (!drainResources()) return;
            lifecycle.phase(Stage.DONE);
            lifecycle.completeDrain();
            if (lifecycle.state().terminalIntent() == JobState.TerminalIntent.FAILED) {
                if (status == Status.SUCCESS || status == Status.NOTHING_PLACEABLE) {
                    status = failureStatus == null ? Status.PLACEMENT_FAILED : failureStatus;
                }
                if (phase == RunPhase.CANCELLED || phase == RunPhase.INTERRUPTED) {
                    phase = worldWriteEntered ? RunPhase.PARTIAL_ERROR : RunPhase.FAILED;
                }
            }
            if (!aborted) {
                reportQuietly(status, phase);
                publishRefundObservations();
            }
        }

        /** 释放成功才撤销责任；异常保留 DRAINING，后续 tick 继续收敛。 */
        private boolean drainResources() {
            try {
                if (!drainFluidResponsibility()) return false;
                releaseAllReservations();
                lifecycle.releaseResponsibility("build-reservations");
                if (!releaseDefinition()) return false;
                chunks.releaseAll();
                effectiveSlots.clear();
                effectivePrices.clear();
                lifecycle.releaseResponsibility("build-window");
                return lifecycle.state().responsibilities().isEmpty();
            } catch (RuntimeException | LinkageError failure) {
                lifecycle.cleanupFailed(failure.toString());
                QzArchitect.LOG.warn("BUILD remains draining until owned resources are released", failure);
                return false;
            }
        }

        private boolean releaseDefinition() {
            if (definition == null) return true;
            try {
                definition.close();
                definition = null;
                lifecycle.releaseResponsibility("build-definition");
                return true;
            } catch (IOException failure) {
                lifecycle.cleanupFailed(failure.toString());
                QzArchitect.LOG.warn("Could not release BUILD definition index; ownership retained", failure);
                return false;
            }
        }

        private void reportQuietly(Status status, RunPhase phase) {
            try {
                settled.settled(status, phase, purpose == Purpose.REMOVE ? removedBlocks : placedBlocks, detailFor());
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("Could not report the terminal state of blueprint build job "
                    + projection.getId() + " (" + status + ")", failure);
            }
        }

        private ResultDetail detailFor() {
            return firstFailure == null ? ResultDetail.none() : firstFailure;
        }

        private ResultDetail captureFirstFailure(Status status, ResultDetail detail) {
            ProgressStage progress = progressStageOf(stage());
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
            ResolvedBlockState target = desired(slot);
            ComponentData data = slot.getContent().getComponent(ComponentData.BLOCK_ENTITY);
            return ExpectedActual.of(
                describeExpected(slot, target, data),
                worldBridge.describeActual(detail.getX(), detail.getY(), detail.getZ()));
        }

        private String describeExpected(PlacementSlot slot, ResolvedBlockState target, ComponentData data) throws IOException {
            return worldBridge.describeExpected(target, data, data != null);
        }

        /** 段级子相位 → 观测阶段（显式表；{@code DONE} 不是可观测阶段）。 */
        private static ProgressStage progressStageOf(Stage phase) {
            switch (phase) {
                case DEFINITION:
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

        private ResolvedBlockState desired(PlacementSlot slot) {
            try {
                return stateAdapter.resolve(slot.getContent());
            } catch (IOException failure) {
                throw new IllegalStateException("Transformed placement state cannot be resolved", failure);
            }
        }

        private PreparationResult prepared(PlacementSlot slot) {
            PreparationResult result = preparation.prepare(slot.getContent());
            if (!result.isSupported()) throw new IllegalStateException("Transformed placement state cannot be resolved");
            return result;
        }

        private boolean matchesDesired(PlacementSlot slot, int x, int y, int z, boolean exactTileEntity) {
            worldBridge.clearObservation();
            refundVerdict = "effective-target-readback@" + x + "," + y + "," + z;
            club.heiqi.qz_architect.blueprint.model.BlueprintState targetState = slot.getState();
            if (!projection.isForce() && targetState.isEmpty()) {
                return worldObservation.isEmpty(x, y, z);
            }
            TargetProbePort.Comparison comparison = slot.getComparison();
            if (!exactTileEntity && comparison == TargetProbePort.Comparison.EXACT_COMPONENT) {
                comparison = TargetProbePort.Comparison.COMPONENT_PRESENCE;
            }
            return targetProbe.probeTarget(x, y, z, slot.getContent(), comparison);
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
            if (stage() == Stage.SETTLING) {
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

        private PlacementSlot slot(long index) {
            PlacementSlot cached = effectiveSlots.get(index);
            if (cached != null) return cached;
            try {
                PlacementSlot source = cursor.get(index);
                PlacementSlot result = source;
                if (source.isSupported() && purpose != Purpose.REMOVE) {
                    club.heiqi.qz_architect.blueprint.adapter.ConversionResult<club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget> prepared =
                        targetResolver.prepare(source.getContent(), modeAdapter);
                    if (prepared.kind() == club.heiqi.qz_architect.blueprint.adapter.ConversionResult.Kind.FAILED) {
                        throw new IOException("Could not prepare placement target: " + prepared.diagnostic(), prepared.cause());
                    }
                    result = prepared.kind() == club.heiqi.qz_architect.blueprint.adapter.ConversionResult.Kind.SUPPORTED
                        ? PlacementSlot.effective(prepared.value())
                        : PlacementSlot.unsupported(new club.heiqi.qz_architect.blueprint.placement.PlacementDiagnostic(
                            source.getState().getType(), cursor.originalIndex(index), cursor.targetIndex(index),
                            "effective-target", "partner=" + cursor.partnerDomainIndex(index),
                            prepared.kind() + ": " + prepared.diagnostic()));
                }
                effectiveSlots.put(index, result);
                return result;
            } catch (IOException failure) {
                throw new IllegalStateException("Could not prepare blueprint placement target", failure);
            }
        }
    }
}
