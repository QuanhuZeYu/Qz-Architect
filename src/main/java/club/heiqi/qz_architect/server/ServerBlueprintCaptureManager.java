package club.heiqi.qz_architect.server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Collections;
import java.util.ArrayList;
import club.heiqi.qz_architect.integration.minecraft.CaptureRecoveryInspector;
import club.heiqi.qz_architect.blueprint.placement.PlacementDiagnostic;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWarnings;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.capture.LocalCaptureReadPort;
import club.heiqi.qz_architect.blueprint.capture.ObservationResult;
import club.heiqi.qz_architect.blueprint.execution.OwnerMailbox;
import club.heiqi.qz_architect.blueprint.execution.PendingRead;
import club.heiqi.qz_architect.blueprint.execution.ReadResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.capture.CaptureWorkPlan;
import club.heiqi.qz_architect.blueprint.execution.BlueprintWorkRunner;
import club.heiqi.qz_architect.blueprint.execution.ExecutionBudget;
import club.heiqi.qz_architect.blueprint.execution.WorkOperation;
import club.heiqi.qz_architect.blueprint.execution.WorkSlice;
import club.heiqi.qz_architect.blueprint.execution.WorkAdvance;
import club.heiqi.qz_architect.blueprint.execution.StageExecutor;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.blueprint.io.QzbpBinaryCodec;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.job.JobState;
import club.heiqi.qz_architect.blueprint.job.JobControl;
import club.heiqi.qz_architect.blueprint.job.BlueprintJob;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;
import club.heiqi.qz_architect.blueprint.library.BlueprintEntry;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.transfer.ShardPlan;
import club.heiqi.qz_architect.blueprint.transfer.ShardStore;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.MinecraftChunkSupplyPlatform;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.MinecraftWorldCaptureSource;
import club.heiqi.qz_architect.network.BlueprintCaptureNetwork;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyProgress;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyStage;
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
    private static final ServerBlueprintCaptureManager INSTANCE = new ServerBlueprintCaptureManager();

    /**
     * 供给进度的推送间隔（毫秒）。
     *
     * <p>1 秒一次：读数变化的最小可感粒度就是「秒」，更密只是让 realtime 通道做无谓的编码与网络写；
     * 更疏则短作业上「预计剩余」根本来不及出现。首次推送<b>不等</b>这个间隔——否则玩家在最需要读数的
     * 头一秒看到空白，而长作业的前几秒正是「它在动」的唯一证据。</p>
     */
    private static final long SUPPLY_PUSH_INTERVAL_MILLIS = 1000L;

    private boolean registered;
    private CaptureJob activeJob;
    /** 活动作业的所有者：供给进度只发给它（读数带选区规模，是本次捕获的过程信息）。 */
    private EntityPlayerMP activeJobOwner;
    /** 上次推送供给读数的时刻；0 = 本次作业还没推过（首次推送不受间隔限制）。 */
    private long lastSupplyPushMillis;
    /**
     * 最近一次成功捕获入库的蓝图条目（用户 2026-09-19 裁定 ①：蓝图是服务端持久实体）。
     *
     * <p><b>为什么只留条目、不留片存储</b>（批次 148）：入库已经把片搬进库，生成期临时件当场回收；
     * 下载按稳定 id 从库里取片，服务端不再有「最后一次捕获」的第二份真源。条目本身只用于捕获回执
     * （id / 片数 / 摘要 / header），同一时刻只有一个活动作业，因此不存在竞争。</p>
     */
    private BlueprintEntry storedEntry;
    private static final StageExecutor STAGES = new StageExecutor(1024);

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
        Cancellation cancellation,
        Completion completion) {
        if (activeJob != null) {
            notifyCompletion(completion, Result.failure(Status.CAPTURE_FAILED));
            return;
        }
        Status scopeFailure = scopeFailure(player, request);
        if (scopeFailure != null) {
            notifyCompletion(completion, Result.failure(scopeFailure));
            return;
        }
        if (!validBounds(request)) {
            notifyCompletion(completion, Result.failure(Status.INVALID_REQUEST));
            return;
        }
        final Environment environment = environmentFor(player, request);
        try {
            activeJob = new CaptureJob(
                request,
                ServerPlacementConfig.getCellsPerShard(),
                cancellation,
                result -> {
                    if (result.getRecoveryAffectedPositions() > 0) {
                        try {
                            player.addChatMessage(new net.minecraft.util.ChatComponentTranslation(
                                "qz_architect.capture.recovery_incomplete", result.getRecoveryAffectedPositions()));
                        } catch (RuntimeException | LinkageError observerFailure) {
                            QzArchitect.LOG.error("Could not notify capture recovery diagnostics", observerFailure);
                        }
                    }
                    completion.complete(result);
                },
                environment);
            activeJobOwner = player;
            lastSupplyPushMillis = 0L;
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not start server-authoritative capture " + request.getRequestId(), failure);
            notifyCompletion(completion, Result.failure(Status.CAPTURE_FAILED));
        }
    }

    /**
     * 平台侧端口实现：<b>世界读取 / 区块可用性 / 作用域校验 / 采集口径唯一的 MC 触点</b>。
     *
     * <p>作业本身不再直接摸 {@code WorldServer}（见 {@link Environment}），因此仓内纯 JVM 用例可以推着
     * <b>真实作业类</b>跑完扫描→编码→终态；这里保留的 MC 依赖只做「把世界包成端口」这一件事。</p>
     *
     * <p><b>可见性为包内</b>：唯一的包外调用者是 {@link #submit}；放宽是为了让同包用例能用 MC 空壳
     * （{@code CapturePlatformWiringTest}）直接验证这四个返回语义——独立审查实测过：把它们改坏
     * （区块恒可用 / 作用域恒通过）曾能在全仓用例下存活，而真实后果是「区块没加载也照样产出蓝图」。</p>
     */
    Environment environmentFor(final EntityPlayerMP player, final Request request) {
        final WorldServer world = (WorldServer) player.worldObj;
        // 供给层的平台端口接一次即可（它只持有世界引用，无自己的状态）
        final ChunkSupplyPlatform supplyPlatform = new MinecraftChunkSupplyPlatform(world);
        return new Environment() {

            @Override
            public MinecraftContentRules recoveryRules() {
                if (capturedRules == null) capturedRules = MinecraftContributions.current();
                return capturedRules;
            }
            private MinecraftContentRules capturedRules;

            @Override
            public void publish(ShardStore shards) throws IOException {
                storedEntry = ServerBlueprintLibrary.store(
                    shardDirectory(), request, player, System.currentTimeMillis(), shards);
            }

            @Override
            public String rulesStamp() {
                MinecraftContentRules rules = MinecraftContributions.current();
                return rules.snapshot().revision() + ":" + rules.policy().semanticSignature();
            }

            @Override
            public Status scopeFailure() {
                return ServerBlueprintCaptureManager.scopeFailure(player, request);
            }

            @Override
            public ChunkSupplyPlatform chunkSupplyPlatform() {
                return supplyPlatform;
            }

            @Override
            public Path shardDirectory() {
                return world.getSaveHandler().getWorldDirectory().toPath();
            }

            @Override
            public DenseBlueprintCellSource source(BlueprintHeader header) throws IOException {
                // 平台侧读取收拢到 MinecraftWorldCaptureSource（此前是与客户端逐字重复的匿名实现）；
                // 坐标语义仍由本处给：服务端只做 int 溢出检查，客户端那版还带区域范围检查
                MinecraftContentRules rules = recoveryRules();
                MinecraftWorldCaptureSource captureSource = new MinecraftWorldCaptureSource(
                    world,
                    rules,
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
                return new DenseBlueprintCellSource(header, captureSource, rules.policy());
            }
        };
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.START || activeJob == null) {
            return;
        }
        pushSupplyProgress(System.currentTimeMillis(), BlueprintCaptureNetwork::sendSupplyProgress);
    }

    CaptureJob scheduledJob() { return activeJob; }

    /** 唯一推进入口由全局公平队列调用，捕获事件订阅本身不再创建预算或推进世界。 */
    void advance(CaptureJob expected, CellWorkBudget work) {
        if (activeJob != expected) return;
        activeJob.step(work);
        if (activeJob.isDone()) {
            // 终态不再推读数：HUD 的收口由捕获回执承担（成功清行 / 失败出归因文案），
            // 多推一帧「已就绪 n/n」只会在回执到达前闪一下
            activeJob = null;
            activeJobOwner = null;
            return;
        }
        pushSupplyProgress(System.currentTimeMillis(), BlueprintCaptureNetwork::sendSupplyProgress);
    }

    /**
     * 按秒推送供给读数（观测域，可丢弃）。
     *
     * <p>推送点放在作业推进<b>之后</b>：先推后推差一 tick，但放在后面读到的才是「本 tick 做了什么」，
     * 而不是「上一 tick 的结果」——玩家看的是推进速度，差一 tick 会让读数永远落后于聊天栏。</p>
     *
     * <p><b>为什么时钟与接收端口是参数</b>：这段节流是「读数能不能出现在屏上」的唯一咽喉，而它的正确性
     * 完全由时间决定——真实服务端上要等一秒才看得出，仓内无法靠 sleep 稳定复现。第 79 路 M7 实测：
     * 把首次推送改成「等一个间隔」，全仓 661 例零反应，而真实后果是<b>短作业一帧都收不到</b>、HUD 的供给段
     * 整段不出现。参数化之后用例可以直接喂时刻、断言「首次必推、间隔内不重推、终态不推」。</p>
     *
     * @param nowMillis 当前时刻（毫秒）
     * @param sink      接收端口（生产 = realtime 通道）
     */
    void pushSupplyProgress(long nowMillis, SupplySink sink) {
        if (lastSupplyPushMillis != 0L && nowMillis - lastSupplyPushMillis < SUPPLY_PUSH_INTERVAL_MILLIS) {
            return;
        }
        lastSupplyPushMillis = nowMillis;
        sink.send(activeJobOwner, activeJob.supplyProgress());
    }

    public void onServerStopping() {
        if (activeJob != null) {
            activeJob.stop();
            if (!activeJob.isDone()) {
                // 停机回调不是清理成功的证明。保留原 owner 作业，后续同线程收敛不得丢引用。
                QzArchitect.LOG.error("Capture shutdown still has unsettled resources; job ownership retained");
                return;
            }
            activeJob = null;
        }
        activeJobOwner = null;
    }

    /** @return 最近一次成功捕获入库的条目；没有时为 null（捕获回执据它拼元数据） */
    public synchronized BlueprintEntry storedEntry() {
        return storedEntry;
    }

    /**
     * 捕获作业与平台之间的<b>最小端口</b>（用户取向：核心与 MC 无关；可注入才可被仓内用例驱动）。
     *
     * <p><b>为什么要有这个端口</b>：作业最贵的失败模式是「成功路径被接线错误打断」——S9-1 的回归
     * （{@code ENCODING -> DONE} 被迁移矩阵拒绝、异常被 {@code step()} 的 catch 吞成 CAPTURE_FAILED）
     * 就是这样：状态机单测全绿，真实业务一行字节都不产出，而仓内没有任何用例能驱动作业本身。把
     * 「作用域校验 / 区块供给 / 世界读取」收成方法后，纯 JVM 用例即可推动<b>真实作业类</b>走完
     * 扫描→逐格编码→收尾→终态，接线再被改坏会当场失败。</p>
     *
     * <p><b>为什么「区块可用性」不再直接挂在这里</b>（批次 157）：它已被<b>区块供给层</b>整体承接
     * （{@link ChunkSupply} + {@link ChunkSupplyPlatform}），创建侧与放置侧共用同一份语义
     * （用户 2026-09-19 裁定 ②）。旧的 {@code chunkProviderAvailable()} / {@code chunkExists(int,int)}
     * 两个方法因此删除——它们的能力成了平台端口的 {@code providerAvailable()} / {@code loaded(...)}，
     * 留在作业端口上只会是一对没人再看的旁路。</p>
     */
    interface Environment {

        /** @return null 表示作用域仍然有效；否则是应当终结作业的状态码 */
        Status scopeFailure();

        /** @return 区块供给层的平台端口（唯一的世界触点；供给层本身不 import 任何 MC 类型） */
        ChunkSupplyPlatform chunkSupplyPlatform();

        /** 按采集口径产出 cell 来源（创建扩展点；无人接管时抛 {@link IOException}） */
        DenseBlueprintCellSource source(BlueprintHeader header) throws IOException;
        /** owner 检查当前语义水位；worker 不接收宿主规则注册表。 */
        default String rulesStamp() { return ServerPlacementConfig.decodePolicy().semanticSignature(); }
        /** 与观察编码共享的冻结规则；检查存储数据不得重取另一份快照。 */
        MinecraftContentRules recoveryRules();

        /** @return 片存储临时件的落点目录（S7-2a：按片落盘，内存与档案体积解耦；必须存在且可写） */
        Path shardDirectory();

        /** 同步发布完整档案；只借用片存储，返回后关闭责任仍归作业，不能保存句柄。 */
        void publish(ShardStore shards) throws IOException;
    }

    static final class CaptureJob implements BlueprintJob {

        // 同一生命周期持有观察、异步编码/追加、存储完成与owner发布阶段。

        private final Request request;
        private final Cancellation cancellation;
        private final Completion completion;
        private final Environment environment;
        private final BlueprintHeader header;
        private final DenseBlueprintCellSource source;
        private final BlueprintWorkRunner runner;
        private DenseBlueprintCellSource.CellCapture cellCapture;
        /** 活观察边界（§6.5 观察阶段）：位置观察经 ReadTicket 责任边界回执，不在观察栈外裸读世界。 */
        private final LocalCaptureReadPort observations;
        private final OwnerMailbox observationMailbox;
        /** 观察只读授权作用域（＝本次捕获选区）；越界位置不发请求，由累积按空气推进。 */
        private final RegionBounds observationScope;
        private PendingRead pendingObservation;
        /** 到达的观察回执（恰一消费）：封闭不可变值与失败二选一。 */
        private ObservationResult observed;
        private Throwable observationFailure;
        private final StageExecutor.Session stages;
        private final StageExecutor.StoreLease storeLease;
        private final String rulesStamp;
        private final BlueprintDecodePolicy encodingPolicy;
        private final MinecraftContentRules recoveryRules;
        private CaptureRecoveryInspector recovery;
        private final long storageCost;
        private StageExecutor.Ticket<StageExecutor.EncodedCell> encodingTicket;
        private StageExecutor.Ticket<StageExecutor.Receipt> ioTicket;
        private StageExecutor.Completion<StageExecutor.EncodedCell> encoded;
        private boolean encodingSubmitted;
        private int cellByteLimit;
        private CellWorkBudget supplyBudget;
        private boolean continueThisTick;
        /** QZBP header 的字节（客户端组装整份档案时前置；片载荷只承载 cell 字节）。 */
        private final byte[] headerBytes;
        /** 片存储（S7-2a）：逐 cell 落盘，内存与档案体积解耦；片可重传、可乱序读。 */
        private final ShardStore shards;
        /** 区块按需供给：缺区块不再是失败，而是「本 tick 让出」（用户 2026-09-19 裁定 ①）。 */
        private final ChunkSupply supply;
        /** 当前 cell 覆盖的区块列 → 需求。引用计数严格配对：登记一次、释放一次。 */
        private final Map<Long, ChunkSupply.Demand> activeColumns =
            new LinkedHashMap<Long, ChunkSupply.Demand>();
        /** 当前 cell 覆盖的区块列（每换一格重算，用来与 {@link #activeColumns} 做差分）。 */
        private final Set<Long> cellColumns = new HashSet<Long>();

        private enum CapturePhase { OBSERVING, ENCODING, COMPLETING, INSPECTING, PUBLISHING }
        private final JobLifecycle<CapturePhase> lifecycle = new JobLifecycle<CapturePhase>(CapturePhase.OBSERVING);
        private Result pendingResult;
        /** 发布成功后不重复发布；关闭临时件失败只重试清理。 */
        private boolean published;
        private boolean cancellationOnly;
        /**
         * 本次作业是否已需要新生成地形（HUD 的「当前阶段」读数）。
         *
         * <p><b>为什么是「曾经需要过」而不是「此刻正在生成」</b>：供给层的生成发生在
         * {@link ChunkSupply#advance} 内部，本层看不到「这一刻正在生成哪一个」；而原版
         * {@code loadChunk} 是同步阻塞的，生成期间根本没有机会读状态。作业能拿到的事实只有
         * 「这一列在磁盘上还没有」——把它记成一次性的阶段迁移，读数就不会在每次让出 tick 时来回抖。</p>
         */
        private boolean sawGeneration;

        // 可见性为包内（而非 private）：同包的 CaptureJobTest 要驱动真实作业跑完整流程
        // ——这是「接线回归能否在仓内被发现」的前提，见 Environment 的注释
        CaptureJob(
            final Request request,
            int cellsPerShard,
            Cancellation cancellation,
            Completion completion,
            Environment environment) throws IOException {
            this.request = request;
            this.cancellation = cancellation;
            this.completion = completion;
            this.environment = environment;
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
            // 采集口径由端口给出（平台侧＝创建扩展点；第三方可接管、无人接管才回落内置实现）
            source = environment.source(header);
            observationMailbox = new OwnerMailbox();
            observations = source.observationPort(observationMailbox);
            // 作用域是**蓝图局部坐标**（零起点），不是世界坐标：本来源族（DenseBlueprintCellSource）
            // 的 CellCapture 产出局部位置给 LocalContentSource，平台平移只发生在上面 LocalToWorld 一处。
            // 用世界最小角建域会让任何不含局部原点的选区在首次读取即被判越界（表现为 CAPTURE_FAILED）。
            observationScope = RegionBounds.at(0, 0, 0,
                request.getMaxX() - request.getMinX() + 1L,
                request.getMaxY() - request.getMinY() + 1L,
                request.getMaxZ() - request.getMinZ() + 1L);
            rulesStamp = environment.rulesStamp();
            recoveryRules = environment.recoveryRules();
            encodingPolicy = recoveryRules.policy();
            runner = new BlueprintWorkRunner(new CaptureWorkPlan(header), new CaptureOperation());
            ByteArrayOutputStream headerBuffer = new ByteArrayOutputStream();
            QzbpBinaryCodec.writeLatestHeader(header, headerBuffer);
            headerBytes = headerBuffer.toByteArray();
            // 供给层的选区 = 本次捕获要触碰的区块列范围（含端点）；真正的准备是按需的，
            // 这里只把范围告诉它，好让 HUD 的「总数」在作业开始时就有值
            supply = new ChunkSupply(
                environment.chunkSupplyPlatform(),
                request.getMinX() >> 4,
                request.getMaxX() >> 4,
                request.getMinZ() >> 4,
                request.getMaxZ() >> 4,
                System::currentTimeMillis);
            ShardPlan plan = ShardPlan.of(header.getCellCount(), cellsPerShard);
            storageCost = ShardStore.retainedCost(plan, headerBytes.length);
            STAGES.configure(ServerPlacementConfig.getStageTasks(), ServerPlacementConfig.getStageRetainedBytes());
            stages = STAGES.open(lifecycle.state().id(), request.getBlueprintId(), 3);
            storeLease = stages.reserveStore(storageCost, ServerPlacementConfig.getStageRetainedBytes());
            if (storeLease == null) { stages.close(); throw new IOException("Capture storage stage is backpressured"); }
            try {
                shards = ShardStore.create(environment.shardDirectory(), plan, headerBytes);
                storeLease.bind(shards);
            } catch (IOException | RuntimeException failure) {
                stages.close();
                throw failure;
            }
            lifecycle.retainResponsibility("capture-columns");
            lifecycle.retainResponsibility("capture-shards");
            lifecycle.retainResponsibility("capture-stages");
        }

        /** 可信装配契约（{@link BlueprintJob}）：推进事实如实上报，业务终态仍由 DRAINING 发布。 */
        @Override
        public JobLifecycle<?> lifecycle() {
            return lifecycle;
        }

        /**
         * 可信装配推进入口：装配必须传本仓宿主预算（{@link CellWorkBudget}）——格/区块配额是
         * 公平调度的细粒度预算，核心契约只声明零平台的 {@link ExecutionBudget}。
         */
        @Override
        public WorkAdvance advance(ExecutionBudget budget) {
            return step((CellWorkBudget) budget);
        }

        /**
         * 推进一步并如实报告推进事实：预算不足与暂停按等待上报，业务失败的收口仍是
         * 「完成了一次推进动作」（失败结论经生命周期发布），推进异常才报 {@code FAILED}。
         */
        WorkAdvance step(CellWorkBudget work) {
            continueThisTick = false;
            if (!work.hasTimeLeft()) return WorkAdvance.waiting(WorkAdvance.Wait.BUDGET);
            if (lifecycle.isTerminal()) {
                return WorkAdvance.planComplete();
            }
            if (cancellation.isCancelled()) lifecycle.requestControl(JobControl.CANCEL);
            lifecycle.acceptControls(true);
            if (lifecycle.state().lifecycle() == JobState.Lifecycle.DRAINING) {
                cancellationOnly = lifecycle.state().terminalIntent() == JobState.TerminalIntent.CANCELLED;
                drain();
                return lifecycle.isTerminal() ? WorkAdvance.planComplete() : WorkAdvance.advanced();
            }
            if (lifecycle.isPaused()) return WorkAdvance.waiting(WorkAdvance.Wait.BUSINESS);
            if (lifecycle.state().lifecycle() == JobState.Lifecycle.CREATED) lifecycle.start();
            try {
                STAGES.configure(ServerPlacementConfig.getStageTasks(), ServerPlacementConfig.getStageRetainedBytes());
                if (!rulesStamp.equals(environment.rulesStamp())
                    || (encodingTicket != null && cellByteLimit > ServerPlacementConfig.getStageCellBytes())) {
                    finish(Result.failure(Status.CAPTURE_FAILED));
                    return WorkAdvance.advanced();
                }
                Status scopeFailure = environment.scopeFailure();
                if (scopeFailure != null) {
                    finish(Result.failure(scopeFailure));
                    return WorkAdvance.advanced();
                }
                // 每 tick 恰好推进一次：限额（chunksPerTick）是按 tick 计的，重复调用会把限额放大
                if (supplyBudget != work) {
                    supplyBudget = work;
                    supply.advance(ChunkSupplyLimits.fromConfig(), work);
                }
                // 各阶段只消费所属的完成事实；发布及最终清理由 DRAINING 独占。
                switch (lifecycle.state().phase()) {
                    case OBSERVING:
                        // 供给层按需登记，没有「预扫全选区」这一步——旧实现的 checkChunks() 要求所有区块
                        // 先全部加载完才准进编码，正是实机 501×93×501 当场失败的原因（裁定 ①）
                        lifecycle.phase(CapturePhase.ENCODING);
                        continueThisTick = true;
                        return WorkAdvance.advanced();
                    case ENCODING:
                        return advanceWork(work);
                    case COMPLETING:
                        return completeStore();
                    case INSPECTING:
                        return inspectRecovery(work);
                    default:
                        // PUBLISHING 由 DRAINING 处理，普通推进不得回到发布阶段。
                        throw new IllegalStateException("Unhandled capture stage: " + lifecycle.state().phase());
                }
            } catch (IOException | RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("Server-authoritative blueprint capture failed for request "
                    + request.getRequestId(), failure);
                finish(Result.failure(Status.CAPTURE_FAILED));
                return WorkAdvance.failed(failure);
            }
        }

        private WorkAdvance advanceWork(CellWorkBudget work) throws IOException {
            WorkAdvance result = runner.advance(work);
            if (result.kind() == WorkAdvance.Kind.FAILED) {
                QzArchitect.LOG.error("Could not advance capture work", result.failure());
                finish(Result.failure(Status.CAPTURE_FAILED));
            } else if (result.kind() == WorkAdvance.Kind.PLAN_COMPLETE) {
                lifecycle.phase(CapturePhase.COMPLETING);
                continueThisTick = true;
            } else {
                continueThisTick = result.kind() == WorkAdvance.Kind.SLICE_COMPLETE
                    || result.kind() == WorkAdvance.Kind.YIELDED;
            }
            return result;
        }

        private WorkAdvance completeStore() throws IOException {
            if (ioTicket == null) {
                if (storageCost > ServerPlacementConfig.getStageRetainedBytes()) throw new IOException("Storage exceeds stage budget");
                ioTicket = stages.complete(header.getCellCount(), rulesStamp, shards, ServerPlacementConfig.getStageRetainedBytes());
                lifecycle.waiting(ioTicket == null ? JobState.Waiting.BACKPRESSURE : JobState.Waiting.IO);
                return WorkAdvance.waiting(ioTicket == null
                    ? WorkAdvance.Wait.BACKPRESSURE : WorkAdvance.Wait.IO);
            }
            StageExecutor.Completion<StageExecutor.Receipt> receipt = stages.receive(ioTicket, header.getCellCount(), rulesStamp);
            if (receipt == null) { lifecycle.waiting(JobState.Waiting.IO); return WorkAdvance.waiting(WorkAdvance.Wait.IO); }
            ioTicket.close(); ioTicket = null;
            if (!receipt.succeeded()) throw new IOException("Could not complete capture shards", receipt.failure());
            recovery = CaptureRecoveryInspector.open(shards.file(), headerBytes, recoveryRules, RunWarnings.MAX_SAMPLES);
            lifecycle.phase(CapturePhase.INSPECTING);
            continueThisTick = true;
            return WorkAdvance.advanced();
        }

        private WorkAdvance inspectRecovery(CellWorkBudget work) throws IOException {
            recovery.advance(work);
            if (recovery.isComplete()) {
                if (recovery.affectedPositions() > 0) {
                    QzArchitect.LOG.warn("Captured blueprint " + request.getBlueprintId() + " has "
                        + recovery.affectedPositions() + " positions with incomplete recovery capability");
                    for (PlacementDiagnostic diagnostic : recovery.diagnostics()) QzArchitect.LOG.warn(diagnostic.toString());
                }
                Result result = Result.success(headerBytes, recovery.affectedPositions(), recovery.diagnostics());
                recovery.close(); recovery = null;
                finish(result);
            } else continueThisTick = true;
            return WorkAdvance.advanced();
        }

        /** 下一位置的观察请求（域内）：回执经 owner 邮箱恰一次交付给 {@link #consumeObservation}。 */
        private void requestNextObservation() {
            final long x = cellCapture.nextX(), y = cellCapture.nextY(), z = cellCapture.nextZ();
            pendingObservation = observations.request(x, y, z, observationScope, result -> {
                if (result.kind() == ReadResult.Kind.SUCCEEDED) {
                    observed = result.value();
                } else if (result.kind() == ReadResult.Kind.FAILED) {
                    observationFailure = result.failure();
                } else {
                    observationFailure = new IOException("Capture observation was cancelled");
                }
            });
        }

        /** 排空观察回执并恰一消费进累积；观察失败响亮上抛（不吞成空气、不当空 cell）。 */
        private boolean consumeObservation() throws IOException {
            observationMailbox.drain(16);
            if (observationFailure != null) {
                Throwable failure = observationFailure;
                observationFailure = null;
                throw failure instanceof IOException ? (IOException) failure
                    : new IOException("Could not observe capture position", failure);
            }
            if (observed == null) {
                return false;
            }
            BlueprintContent content = observed.content();
            try {
                observed.close();
            } catch (Exception leaseFailure) {
                throw new IOException("Could not release the observation lease", leaseFailure);
            }
            observed = null;
            pendingObservation = null;
            cellCapture.accept(content);
            return true;
        }

        private final class CaptureOperation implements WorkOperation {
            @Override public void enter(WorkSlice slice) {
                // 取得任务/字节/完成槽后再建立累积；背压时 enter 不读取世界。
                cellCapture = null;
            }

            @Override public WorkAdvance prepare(WorkSlice slice) throws IOException {
                if (encodingTicket == null && ioTicket == null) {
                    cellByteLimit = ServerPlacementConfig.getStageCellBytes();
                    long byteLimit = ServerPlacementConfig.getStageRetainedBytes();
                    if (Math.addExact(storageCost, Math.multiplyExact(8L, cellByteLimit)) > byteLimit) {
                        throw new IOException("Single cell and storage cannot fit the stage working set");
                    }
                    encodingTicket = stages.reserveEncoding(slice.ordinal(), rulesStamp, cellByteLimit,
                        cellByteLimit, encodingPolicy, byteLimit);
                    if (encodingTicket == null) {
                        lifecycle.waiting(JobState.Waiting.BACKPRESSURE);
                        return WorkAdvance.waiting(WorkAdvance.Wait.BACKPRESSURE);
                    }
                    activateCellColumns(slice);
                    cellCapture = source.beginCell(slice.ordinal(), cellByteLimit);
                }
                // 完整输入冻结后不再持有世界列；在途阶段只等待邮箱，不复读世界。
                if (encodingSubmitted || ioTicket != null) return WorkAdvance.advanced();
                noteGeneration();
                for (ChunkSupply.Demand demand : activeColumns.values()) {
                    if (supply.availability(demand) == ChunkSupply.Conclusion.FAILED) {
                        finish(Result.failure(chunkFailureStatus(demand.failure()), chunkPosition(demand, slice.ordinal())));
                        return WorkAdvance.waiting(WorkAdvance.Wait.BUSINESS);
                    }
                }
                for (ChunkSupply.Demand demand : activeColumns.values()) {
                    if (supply.availability(demand) != ChunkSupply.Conclusion.READY) {
                        return WorkAdvance.waiting(WorkAdvance.Wait.RESOURCE);
                    }
                }
                return WorkAdvance.advanced();
            }

            @Override public WorkAdvance advance(WorkSlice slice, ExecutionBudget budget) throws IOException {
                if (!encodingSubmitted && !cellCapture.isComplete()) {
                    // 观察经 CaptureReadPort 责任边界（§6.5）：请求-回执恰一次、失败响亮；
                    // 累积仍同步在 owner，一次最多推进一个位置（与旧同步节拍等价）。
                    if (consumeObservation()) return WorkAdvance.advanced();
                    if (!cellCapture.nextNeedsObservation()) {
                        cellCapture.accept(null);
                        return WorkAdvance.advanced();
                    }
                    if (pendingObservation == null) requestNextObservation();
                    observations.advance(budget);
                    if (consumeObservation()) return WorkAdvance.advanced();
                    return WorkAdvance.waiting(WorkAdvance.Wait.IO);
                }
                if (!encodingSubmitted) {
                    stages.encode(encodingTicket, header, cellCapture.result());
                    encodingSubmitted = true;
                    cellCapture = null;
                    releaseActiveColumns();
                    lifecycle.waiting(JobState.Waiting.IO);
                    return WorkAdvance.waiting(WorkAdvance.Wait.BACKPRESSURE);
                }
                if (ioTicket != null) {
                    StageExecutor.Completion<StageExecutor.Receipt> receipt = stages.receive(ioTicket, slice.ordinal(), rulesStamp);
                    if (receipt == null) { lifecycle.waiting(JobState.Waiting.IO); return WorkAdvance.waiting(WorkAdvance.Wait.IO); }
                    ioTicket.close(); ioTicket = null;
                    if (!receipt.succeeded()) throw new IOException("Could not append captured cell", receipt.failure());
                    lifecycle.waiting(JobState.Waiting.NONE);
                    return WorkAdvance.sliceComplete();
                }
                if (encoded == null) {
                    encoded = stages.receive(encodingTicket, slice.ordinal(), rulesStamp);
                    if (encoded == null) { lifecycle.waiting(JobState.Waiting.IO); return WorkAdvance.waiting(WorkAdvance.Wait.IO); }
                    if (!encoded.succeeded()) throw new IOException("Could not encode captured cell", encoded.failure());
                    stages.retainOnlyResult(encodingTicket);
                }
                long byteLimit = ServerPlacementConfig.getStageRetainedBytes();
                if (Math.addExact(storageCost, 2L * encoded.value().size()) > byteLimit) {
                    throw new IOException("Encoded cell cannot fit the IO stage working set");
                }
                ioTicket = stages.append(slice.ordinal(), rulesStamp, shards, encoded.value(), byteLimit);
                if (ioTicket == null) { lifecycle.waiting(JobState.Waiting.BACKPRESSURE); return WorkAdvance.waiting(WorkAdvance.Wait.BACKPRESSURE); }
                encodingTicket.close(); encodingTicket = null;
                // IO 已接管独立字节引用并计费，释放纯结果的邮箱所有权。
                encoded = null;
                lifecycle.waiting(JobState.Waiting.IO);
                return WorkAdvance.waiting(WorkAdvance.Wait.BACKPRESSURE);
            }

            @Override public void release(WorkSlice slice) {
                cellCapture = null;
                encodingSubmitted = false;
                // 完整输入交给worker前已释放世界列；下一片重新复检和登记。
            }
        }

        boolean canContinueThisTick() { return continueThisTick && !lifecycle.isTerminal(); }

        /**
         * 把「这一格要读的区块列」登记成需求，并把上一格不再需要的列释放掉。
         *
         * <p><b>为什么做差分而不是每格全量重登记</b>：{@link ChunkSupply} 的 demand/release 是引用计数
         * 语义，而相邻 cell 通常共用 1~4 个区块列；全量重登记会把共用列反复释放又登记，凭空多出
         * 「标记卸载 → 撤销卸载」的往返。差分只动真正变化的列。</p>
         *
         * <p>共用执行器每片只调用一次 enter；等待与逐位置续跑不重新登记需求。
         * 差分本身仍然幂等，避免释放失败重入时增加引用计数。</p>
         */
        private void activateCellColumns(WorkSlice slice) {
            cellColumns.clear();
            int worldMinX = coordinate(request.getMinX(), slice.minX());
            int worldMinZ = coordinate(request.getMinZ(), slice.minZ());
            int worldMaxX = coordinate(request.getMinX(), slice.maxX());
            int worldMaxZ = coordinate(request.getMinZ(), slice.maxZ());
            for (int x = worldMinX >> 4; x <= worldMaxX >> 4; x++) {
                for (int z = worldMinZ >> 4; z <= worldMaxZ >> 4; z++) {
                    cellColumns.add(Long.valueOf(columnKey(x, z)));
                }
            }
            for (Iterator<Map.Entry<Long, ChunkSupply.Demand>> iterator = activeColumns.entrySet().iterator();
                iterator.hasNext();) {
                Map.Entry<Long, ChunkSupply.Demand> entry = iterator.next();
                if (!cellColumns.contains(entry.getKey())) {
                    supply.release(columnX(entry.getKey().longValue()), columnZ(entry.getKey().longValue()));
                    iterator.remove();
                }
            }
            for (Long key : cellColumns) {
                if (!activeColumns.containsKey(key)) {
                    activeColumns.put(key, supply.demand(columnX(key.longValue()), columnZ(key.longValue())));
                }
            }
        }

        /**
         * 把「这一列磁盘上还没有」记成阶段读数（一次性，不参与任何判定）。
         *
         * <p>判据取自<b>已结算</b>的生成计数：{@link ChunkSupply#generatedChunks()} 只在真正发起过生成后
         * 才增长，所以「增长过」等价于「本次作业生成过地形」。不直接读平台的 {@code generated}——那要按
         * 列探测磁盘，而这里只是显示层，不该为读数付第二次探测成本。</p>
         */
        private void noteGeneration() {
            if (!sawGeneration && supply.generatedChunks() > 0L) {
                sawGeneration = true;
            }
        }

        /** 作业结束时释放还持有的区块列（成功与失败都要做：释放即标记卸载，不污染世界）。 */
        private void releaseActiveColumns() {
            for (Iterator<Map.Entry<Long, ChunkSupply.Demand>> iterator = activeColumns.entrySet().iterator(); iterator.hasNext();) {
                Map.Entry<Long, ChunkSupply.Demand> entry = iterator.next();
                supply.release(columnX(entry.getKey().longValue()), columnZ(entry.getKey().longValue()));
                iterator.remove();
            }
            cellColumns.clear();
        }

        /**
         * 把供给层的失败原因翻成协议状态码。
         *
         * <p>细分码是裁定 ③「需要报告失败和原因，追踪它」的落点：旧的 {@code CHUNK_UNLOADED} 一个粗码
         * 同时兼任「没加载」「没生成」「加载失败」三种语义，玩家只能翻日志才知道是哪一种。</p>
         */
        static Status chunkFailureStatus(ChunkSupply.Failure failure) {
            switch (failure) {
                case PROVIDER_UNAVAILABLE:
                    return Status.CHUNK_UNLOADED;
                case READ_FAILED:
                    return Status.CHUNK_READ_FAILED;
                case TIMEOUT:
                    return Status.CHUNK_LOAD_TIMEOUT;
                case BUDGET_EXCEEDED:
                    return Status.CHUNK_BUDGET_EXCEEDED;
                default:
                    throw new IllegalStateException("Unhandled chunk supply failure: " + failure);
            }
        }

        /**
         * 失败位置：区块中心的世界 X/Z + 触发这次读取的 cell 底面的世界 Y。
         *
         * <p>Y 取 cell 底面而不是区块中心高度：区块列是整列，玩家要对照的是「我读这一格时卡在哪」，
         * 不是空中某个点。</p>
         */
        private ResultDetail chunkPosition(ChunkSupply.Demand demand, long index) {
            return ResultDetail.position(
                demand.chunkX() * CubicCell.EDGE + CubicCell.EDGE / 2,
                coordinate(request.getMinY(), header.getCellY(index) * CubicCell.EDGE),
                demand.chunkZ() * CubicCell.EDGE + CubicCell.EDGE / 2);
        }

        private static long columnKey(int chunkX, int chunkZ) {
            return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
        }

        private static int columnX(long key) {
            return (int) (key >> 32);
        }

        private static int columnZ(long key) {
            return (int) key;
        }

        private void stop() {
            if (lifecycle.isTerminal()) return;
            if (lifecycle.state().lifecycle() == JobState.Lifecycle.DRAINING) {
                // 已发布、已取消或已失败的作业只续清理，不把既定结果改成停机失败。
                drain();
            } else {
                finish(Result.failure(Status.CAPTURE_FAILED));
            }
        }

        private void finish(Result result) {
            if (lifecycle.isTerminal()) return;
            if (pendingResult == null || (pendingResult.getStatus() == Status.SUCCESS && result.getStatus() != Status.SUCCESS)) {
                pendingResult = result;
            }
            lifecycle.beginDrain(result.getStatus() == Status.SUCCESS
                ? JobState.TerminalIntent.SUCCEEDED : JobState.TerminalIntent.FAILED,
                result.getStatus() == Status.SUCCESS ? null : result.getStatus().name());
            drain();
        }

        /** 只有各项清理成功才撤销对应责任；失败后下一 tick 继续，不能先宣布取消或失败。 */
        private void drain() {
            try {
                boolean success = lifecycle.state().terminalIntent() == JobState.TerminalIntent.SUCCEEDED;
                // 取消/失败先封派发；即使世界列释放暂时失败，串行存储清理也有独立预留责任继续执行。
                // 先关闭检查句柄，再允许异步存储删除临时档案；关闭失败保留责任供下一轮重试。
                if (recovery != null) { recovery.close(); recovery = null; }
                if (!success) stages.close();
                releaseActiveColumns();
                lifecycle.releaseResponsibility("capture-columns");
                if (success) {
                    lifecycle.phase(CapturePhase.PUBLISHING);
                    lifecycle.lockTermination();
                    if (!published) {
                        try {
                            environment.publish(shards);
                            published = true;
                        } catch (IOException | RuntimeException | LinkageError failure) {
                            pendingResult = Result.failure(Status.CAPTURE_FAILED);
                            lifecycle.beginDrain(JobState.TerminalIntent.FAILED, failure.toString());
                            QzArchitect.LOG.error("Could not publish captured blueprint", failure);
                        }
                    }
                }
                stages.close();
                cellCapture = null; encoded = null; encodingTicket = null; ioTicket = null;
                // 在途观察按请求语义取消：迟到回执由 ReadTicket 责任收敛，不再喂给已弃置的累积。
                if (pendingObservation != null) {
                    pendingObservation.cancel();
                    pendingObservation = null;
                }
                observed = null;
                observationFailure = null;
                if (!storeLease.isClosed() || stages.hasOutstanding()) {
                    if (storeLease.closeFailure() != null) lifecycle.cleanupFailed(storeLease.closeFailure().toString());
                    return;
                }
                lifecycle.releaseResponsibility("capture-shards");
                lifecycle.releaseResponsibility("capture-stages");
                lifecycle.completeDrain();
            } catch (IOException | RuntimeException | LinkageError failure) {
                lifecycle.cleanupFailed(failure.toString());
                QzArchitect.LOG.warn("Capture remains draining until owned resources are released", failure);
                return;
            }
            if (!cancellationOnly && pendingResult != null) {
                notifyCompletion(completion, pendingResult);
            }
        }

        private boolean isDone() {
            return lifecycle.isTerminal();
        }

        /**
         * 当前供给读数（HUD 的「已加载 / 未加载 / 正在加载 / 总数 + 已生成 + 已读格数 + 阶段」）。
         *
         * <p><b>包内可见</b>：唯一的生产调用者是同包的管理器 tick 推送；同包用例靠它断言真实作业
         * 在推进过程中的读数，不必经过网络层。</p>
         *
         * @return 供给进度载荷
         */
        SupplyProgress supplyProgress() {
            ChunkSupply.Snapshot snapshot = supply.snapshot();
            return new SupplyProgress(
                request.getRequestId(),
                sawGeneration ? SupplyStage.GENERATING : SupplyStage.READING_EXISTING,
                snapshot.total(),
                snapshot.ready(),
                snapshot.loading(),
                snapshot.waiting(),
                supply.generatedChunks(),
                runner.completedSlices(),
                header.getCellCount());
        }

        /**
         * @return 当前阶段（观测用；仓内用例也靠它断言真实作业的终态）
         *
         * <p>本类与 {@link Environment} 的包内可见性只服务于同包用例；生产代码请走
         * {@link ServerBlueprintCaptureManager#submit}，不要直接构造作业。同包还有若干生产类（放置管理器、限额登记等）
         * 在可见性上够得着它，因此<b>同包新增调用点必须走评审</b>——绕过 {@code submit} 就绕过了作用域与边界校验。</p>
         */
        JobState.Lifecycle stage() {
            return lifecycle.state().lifecycle();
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

    /**
     * 供给读数的接收端口（生产 = realtime 通道）。
     *
     * <p>抽成端口是为了让「推送节流」这条时间相关的接线能在纯 JVM 里被驱动——见
     * {@link #pushSupplyProgress(long, SupplySink)}。</p>
     */
    interface SupplySink {

        /**
         * @param owner    作业所有者（接收方）
         * @param progress 供给读数
         */
        void send(EntityPlayerMP owner, SupplyProgress progress);
    }

    public interface Cancellation {

        boolean isCancelled();
    }

    private static void notifyCompletion(Completion completion, Result result) {
        try {
            completion.complete(result);
        } catch (RuntimeException | LinkageError observerFailure) {
            QzArchitect.LOG.error("Capture observer failed without changing the settled result", observerFailure);
        }
    }

    /** 终态观察者，只接收不可变元数据；不承担发布或临时存储关闭责任。 */
    public interface Completion {

        void complete(Result result);
    }

    public static final class Result {

        private final Status status;
        private final byte[] headerBytes;
        private final long recoveryAffectedPositions;
        private final List<PlacementDiagnostic> recoveryDiagnostics;
        /** 失败定位载荷（哪一块、哪一层出的问题）；成功或无定位时为 {@link ResultDetail#none()}。 */
        private final ResultDetail detail;

        private Result(Status status, byte[] headerBytes, ResultDetail detail) {
            this(status, headerBytes, detail, 0L, Collections.<PlacementDiagnostic>emptyList());
        }

        private Result(Status status, byte[] headerBytes, ResultDetail detail, long affected, List<PlacementDiagnostic> diagnostics) {
            recoveryAffectedPositions = affected;
            recoveryDiagnostics = Collections.unmodifiableList(new ArrayList<PlacementDiagnostic>(diagnostics));
            this.status = status;
            this.headerBytes = headerBytes == null ? null : headerBytes.clone();
            this.detail = detail == null ? ResultDetail.none() : detail;
        }

        public static Result success(byte[] headerBytes) {
            return new Result(Status.SUCCESS, headerBytes, ResultDetail.none());
        }

        private static Result success(byte[] headerBytes, long affected, List<PlacementDiagnostic> diagnostics) {
            return new Result(Status.SUCCESS, headerBytes, ResultDetail.none(), affected, diagnostics);
        }

        public long getRecoveryAffectedPositions() { return recoveryAffectedPositions; }
        public List<PlacementDiagnostic> getRecoveryDiagnostics() { return recoveryDiagnostics; }

        public static Result failure(Status status) {
            return failure(status, ResultDetail.none());
        }

        /**
         * @param status 失败状态码
         * @param detail 定位载荷（区块供给失败时带区块坐标）
         * @return 带定位的失败结果
         */
        public static Result failure(Status status, ResultDetail detail) {
            if (status == Status.SUCCESS) {
                throw new IllegalArgumentException("Failure result cannot use SUCCESS");
            }
            return new Result(status, null, detail);
        }

        public Status getStatus() {
            return status;
        }

        /** @return 失败定位载荷；无定位时为 {@link ResultDetail#none()}（不是 null，调用方不必判空） */
        public ResultDetail getDetail() {
            return detail;
        }

        /**
         * @return QZBP header 字节（客户端组装整份档案时前置）；失败结果为 null
         *
         * <p>S7-3 起整份字节不再一次送达——客户端拿到元数据（片数 / 摘要 / header）后逐片拉取。</p>
         */
        public byte[] takeHeaderBytes() {
            return headerBytes == null ? null : headerBytes.clone();
        }
    }

}
