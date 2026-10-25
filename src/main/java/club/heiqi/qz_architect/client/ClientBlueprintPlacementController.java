package club.heiqi.qz_architect.client;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.integration.minecraft.MinecraftWorldDomain;
import club.heiqi.qz_architect.blueprint.projection.SupplyMode;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.SupplySnapshot;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.client.ClientBlueprintLimitSync;
import club.heiqi.qz_architect.client.capture.AtomicBlueprintStore;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.placement.BlueprintFileLoader;
import club.heiqi.qz_architect.client.placement.ClientDecodePolicies;
import club.heiqi.qz_architect.client.placement.PendingBlueprintOpen;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession.CameraAngles;
import club.heiqi.qz_architect.client.placement.PendingBlueprintUpload;
import club.heiqi.qz_architect.client.placement.PlacementGhostStats;
import club.heiqi.qz_architect.client.placement.ProjectionObservationClient;
import club.heiqi.qz_architect.network.ObservationDelta;
import club.heiqi.qz_architect.server.ObservationInvalidation;
import club.heiqi.qz_architect.client.placement.PlacementOpenFailure;
import club.heiqi.qz_architect.client.placement.PlacementStatusKeys;
import club.heiqi.qz_architect.client.placement.PlayerMovementSuppressor;
import club.heiqi.qz_architect.client.placement.WorldModeController;
import club.heiqi.qz_architect.client.placement.WorldModeInputMap;
import club.heiqi.qz_architect.client.placement.WorldModeReadout;
import club.heiqi.qz_architect.client.placement.WorldModeWheelGesture;
import club.heiqi.qz_architect.client.placement.WorldModeWheelPolicy;
import club.heiqi.qz_architect.client.screen.BlueprintBrowserScreen;
import club.heiqi.qz_architect.client.screen.BlueprintGroupScreen;
import club.heiqi.qz_architect.client.screen.BlueprintNameScreen;
import club.heiqi.qz_architect.client.screen.BlueprintPlacementScreen;
import club.heiqi.qz_architect.client.screen.ProjectionConsoleScreen;
import club.heiqi.qz_architect.client.screen.ProjectionSurface;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.transfer.BlueprintDigest;
import club.heiqi.qz_architect.blueprint.transfer.UploadShards;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateIntent;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.OperationRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWarnings;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWait;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ShardFrame;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.UploadStatus;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraftforge.client.event.MouseEvent;
import net.minecraftforge.common.MinecraftForge;

/** 持有本地文件选择、放置预览状态、相机锁定以及请求/结果接线。 */
public final class ClientBlueprintPlacementController {

    private final Minecraft minecraft;
    private final BlueprintFileLoader fileLoader;
    private final AtomicBlueprintStore blueprintStore;

    private WorldClient sessionWorld;
    private ClientPlacementSession session;
    private BlueprintPlacementScreen placementScreen;
    private BlueprintBrowserScreen browserScreen;
    private PlacementGhostStats ghostStats = PlacementGhostStats.EMPTY;
    /** 服务端权威的投影视图（观测域；只读，不驱动状态迁移）。 */
    private final ProjectionProgressState progressState = new ProjectionProgressState();
    /** 持久投影观察镜像；不随临时蓝图编辑 session 清除。 */
    private final ProjectionObservationClient observationClient = new ProjectionObservationClient();
    private final club.heiqi.qz_architect.client.interaction.ClientProjectionEntities projectionEntities =
        new club.heiqi.qz_architect.client.interaction.ClientProjectionEntities();
    private final club.heiqi.qz_architect.client.placement.ProjectionBlueprintSources projectionBlueprintSources =
        new club.heiqi.qz_architect.client.placement.ProjectionBlueprintSources();
    private final club.heiqi.qz_architect.client.ui.ClientState<String> buildProgressLine =
        club.heiqi.qz_architect.client.ui.ClientState.create("");
    private final club.heiqi.qz_architect.client.ui.ClientState<String> buildProgressStage =
        club.heiqi.qz_architect.client.ui.ClientState.create("");
    private final club.heiqi.qz_architect.client.ui.ClientState<String> buildActionSummary =
        club.heiqi.qz_architect.client.ui.ClientState.create("");
    /** 统一任务 HUD 的关注状态；进度帧不直接写入。 */
    private final HudFocusController hudFocusController = new HudFocusController();
    private final club.heiqi.qz_architect.client.ui.ClientState<Long> hudContentRevision =
        club.heiqi.qz_architect.client.ui.ClientState.create(Long.valueOf(0L));
    private long hudRevision;
    private OperationFocus buildOperationFocus;
    private long buildOperationRequestId;
    private OperationFocus worldModeOperationFocus;
    private boolean progressWasStale;
    private String progressLanguage = "";
    private net.minecraft.world.World progressWorld;
    // 当前放置草稿/CREATE 尝试的诊断；投影操作回执按自身 id 直接送控制台，不能污染新草稿。
    private ResultDetail lastFailureDetail = ResultDetail.none();
    /**
     * 当前投影 id：面板上的「填充建造 / 取消投影」作用于它。
     *
     * <p>取值来源是"最近创建或最近操作过的那一份"；批 A2 的投影控制台面板会把它换成列表选择。
     * 视图刷新时若这份投影已不在服务端列表里（被别人取消 / 移除），这里会随之为 0——
     * 面板因此不会对着一个已经不存在的投影发指令。</p>
     */
    private long currentProjectionId;
    /** 请求号跨意图生成，归属由 operation / mode 明确表达，不能从数值反推。 */
    private long lastOperationRequestId;
    /**
     * 提交请求 id。
     *
     * <p>初值取启动时刻而不是 1：服务端的"同一次提交只交付一次"记忆按请求 id 判重，且要活到一次上传
     * 超时那么久。若每次启动都从 1 重数，重启后重新提交同一份蓝图会被当成"上一条的重发"——服务端回
     * "别再发了"却不再交付，客户端只能等到超时，投影永远建不出来。</p>
     */
    private long nextRequestId = System.currentTimeMillis();
    private PendingBlueprintUpload pendingUpload;
    private PendingBlueprintOpen pendingOpen;
    private BlueprintFileLoader.Entry openEntry;
    private WorldClient openWorld;
    private GuiScreen openScreen;

    /**
     * 世界内放置模式（裁定④）：WASD 屏幕平面、滚轮视线进深，**唯一入口是建筑师工具物品**。
     *
     * <p>该模式只是"把输入借给蓝图"，会话本身仍由既有打开/关闭流程管理；因此退出模式要回到
     * 原来的界面，而不是留下一个既没面板也不接受输入的空档。</p>
     */
    private final WorldModeController worldMode = new WorldModeController(1);

    /**
     * 世界内模式的常驻读数行（HUD 消费）：空串即"不在世界内模式"，HUD 随之隐藏。
     *
     * <p>世界内模式不打开面板，面板上那些读数（锚点 / 尺寸 / 层）必须另找出口，否则玩家
     * 会处在"能把蓝图移来移去、却不知道移到了哪"的状态。</p>
     */
    private final club.heiqi.qz_architect.client.ui.ClientState<String> worldModeLine =
        club.heiqi.qz_architect.client.ui.ClientState.create("");

    /**
     * 本 tick 的滚轮手势累积（事件推送 → 每 tick 一步）。
     *
     * <p>事件是<b>推送</b>的（{@code Minecraft.runTick} 的 {@code Mouse.next()} 循环里每事件一次），
     * 而决策流水线每 tick 采一次输入快照；累积与清零的语义都在 {@link WorldModeWheelGesture} 里，
     * 本类只负责接线（加、取、复位三处）。</p>
     */
    private final WorldModeWheelGesture wheelGesture = new WorldModeWheelGesture();

    /** 提交后收不到任何帧即判超时的阈值（I7 的本地兜底）。 */
    private static final long SUBMIT_TIMEOUT_MILLIS = 30_000L;

    /**
     * 每 tick 最多发几条分片消息。
     *
     * <p>它摊薄的是<b>拷贝与排队</b>，不是网络速率：分片进的是 UILib 的无界 FIFO，几十 MB 仍会在不到
     * 一秒内全部入队，真实传输速度由底层连接决定。别把它读成节流阀。</p>
     */
    private static final int SHARDS_PER_TICK = 4;
    /**
     * 上传心跳间隔：不管片发没发完，隔这么久就重发一次 begin，让服务端用位图回答"它到底收到了什么"。
     *
     * <p>心跳在<b>全片发出之后仍然要发</b>：客户端"发出去了"不等于服务端"收到了"，链路慢时前者会先
     * 于后者完成，而唯一能把这两件事对上的就是那张位图。</p>
     */
    private static final long UPLOAD_PING_MILLIS = 15_000L;
    /**
     * 一次上传的总时限。
     *
     * <p>取代了早先的"重试 3 次"：心跳不是重试而是持续同步进度，因此不该有次数上限；真正的收口是
     * 总时限。超时后按提交失败收场，玩家可以立刻重来。</p>
     */
    private static final long UPLOAD_TOTAL_TIMEOUT_MILLIS = 120_000L;
    /**
     * 等待服务端对 begin 首次答复的上限。
     *
     * <p>窗口内的分片一律不发：服务端可能已经命中缓存，首批片会白跑一趟
     * （见 {@link PendingBlueprintUpload}）。超时即降级为盲发——多传几片，好过答复丢失时卡死。</p>
     */
    private static final long UPLOAD_NEGOTIATION_TIMEOUT_MILLIS = 1_000L;

    public ClientBlueprintPlacementController(Minecraft minecraft) {
        this.minecraft = Objects.requireNonNull(minecraft, "minecraft");
        // 单人时本地读取用运行态解码策略（与捕获侧同源）：否则「按文档调大 maxDimension 后
        // 能捕获、能落盘，却在档案里打不开」这条裂缝会一直存在（见 ClientDecodePolicies）
        fileLoader = new BlueprintFileLoader(minecraft.mcDataDir.toPath(), minecraft.isSingleplayer());
        blueprintStore = new AtomicBlueprintStore(minecraft.mcDataDir);
    }

    public void register() {
        FMLCommonHandler.instance().bus().register(this);
        // 滚轮走 Forge 总线：{@code MouseEvent} 由 {@code ForgeHooksClient.postMouseEvent()} 发布，
        // 同仓先例是 BlueprintPreviewRenderer（同样两条总线都注册）。
        MinecraftForge.EVENT_BUS.register(this);
    }

    public void unregister() {
        clearPendingOpen();
        clearMoveSession();
        clearSession();
        observationClient.reset();
        projectionEntities.clear();
        projectionBlueprintSources.clear();
        FMLCommonHandler.instance().bus().unregister(this);
        MinecraftForge.EVENT_BUS.unregister(this);
    }

    public club.heiqi.qz_architect.client.placement.ProjectionBlueprintSources getProjectionBlueprintSources() {
        return projectionBlueprintSources;
    }

    public BlueprintFileLoader getBlueprintFileLoader() { return fileLoader; }

    public void openBrowser() {
        if (!canStartPlacement()) {
            return;
        }
        ArchitectClientRuntime.post(() -> {
            BlueprintBrowserScreen screen = new BlueprintBrowserScreen(this);
            browserScreen = screen;
            minecraft.displayGuiScreen(screen);
        });
    }

    public void selectBlueprint(BlueprintFileLoader.Entry entry) {
        if (entry == null || !canStartPlacement()) return;
        if (pendingOpen != null) {
            notifyFeedback(false, "qz_architect.placement.browser.loading");
            return;
        }
        try {
            pendingOpen = new PendingBlueprintOpen(fileLoader, entry,
                ClientDecodePolicies.localRead(minecraft.isSingleplayer()), MinecraftContributions.current());
            openEntry = entry;
            openWorld = minecraft.theWorld;
            openScreen = minecraft.currentScreen;
            notifyFeedback(false, "qz_architect.placement.browser.loading");
        } catch (RuntimeException | LinkageError failure) {
            reportOpenFailure(entry, failure);
        }
    }

    /** 关屏立即撤销归属，避免旧任务在重开同一界面或切换世界后提交会话。 */
    public void cancelBlueprintOpen(GuiScreen screen) {
        if (pendingOpen != null && openScreen == screen) clearPendingOpen();
    }

    private void clearPendingOpen() {
        if (pendingOpen != null) pendingOpen.cancel();
        pendingOpen = null;
        openEntry = null;
        openWorld = null;
        openScreen = null;
    }

    private void driveBlueprintOpen() {
        if (pendingOpen == null) return;
        if (minecraft.theWorld != openWorld || minecraft.thePlayer == null
            || minecraft.currentScreen != openScreen) {
            clearPendingOpen();
            return;
        }
        BlueprintFileLoader.Entry entry = openEntry;
        try {
            // 注册表扩展点只在客户端线程调用；单次解析是不可抢占的最小工作单位。
            pendingOpen.advance(System.nanoTime() + 2_000_000L);
            if (pendingOpen.state() != PendingBlueprintOpen.State.READY) return;
            final PendingBlueprintOpen ready = pendingOpen;
            final GuiScreen source = openScreen;
            final WorldClient sourceWorld = openWorld;
            // 保留归属到 UI 队列实际交付，队列等待期间的 ESC / 世界切换仍能取消。
            ArchitectClientRuntime.post(() -> {
                if (pendingOpen != ready) return;
                if (minecraft.currentScreen != source || minecraft.theWorld != sourceWorld
                    || !canStartPlacement()) {
                    clearPendingOpen();
                    return;
                }
                try {
                    BlueprintFileLoader.LoadedBlueprint loaded = ready.loaded();
                    RegionBounds bounds = MinecraftWorldDomain.inFrontOf(
                        minecraft.thePlayer.posX, minecraft.thePlayer.posY, minecraft.thePlayer.posZ,
                        minecraft.thePlayer.rotationYaw, loaded.getBlueprint().getHeader());
                    sessionWorld = sourceWorld;
                    session = new ClientPlacementSession(loaded, sourceWorld.provider.dimensionId, bounds, ready.rules());
                    placementScreen = new BlueprintPlacementScreen(this);
                    clearPendingOpen();
                    minecraft.displayGuiScreen(placementScreen);
                } catch (IllegalArgumentException failure) {
                    clearPendingOpen();
                    QzArchitect.LOG.warn("Could not create initial placement bounds for " + entry.getPath(), failure);
                    notifyFeedback(true, "qz_architect.placement.result.out_of_bounds");
                } catch (RuntimeException | LinkageError failure) {
                    clearPendingOpen();
                    reportOpenFailure(entry, failure);
                }
            });
        } catch (IOException | RuntimeException | LinkageError failure) {
            clearPendingOpen();
            reportOpenFailure(entry, failure);
        }
    }

    private void reportOpenFailure(BlueprintFileLoader.Entry entry, Throwable failure) {
        PlacementOpenFailure openFailure = PlacementOpenFailure.of(failure);
        if (openFailure.isBudgetExceeded()) {
            QzArchitect.LOG.warn("Blueprint exceeds the local placement budget: " + entry.getPath(), failure);
        } else {
            QzArchitect.LOG.error("Could not open blueprint for placement: " + entry.getPath(), failure);
        }
        notifyFeedback(true, openFailure.translationKey(), entry.getFileName());
    }

    public void renameBlueprint(BlueprintFileLoader.Entry entry, GuiScreen returnScreen) {
        if (entry == null || returnScreen == null || minecraft.currentScreen != returnScreen) {
            return;
        }
        String currentName = entry.getDisplayName() != null ? entry.getDisplayName() : "";
        final String skipLabel = ClientFeedback.describe("qz_architect.placement.cancel");
        ArchitectClientRuntime.post(new Runnable() {

            @Override
            public void run() {
                minecraft.displayGuiScreen(new BlueprintNameScreen(
                    returnScreen,
                    currentName,
                    skipLabel,
                    new BlueprintNameScreen.NameCallback() {

                        @Override
                        public void onConfirm(String name) {
                            performRename(entry, name);
                        }

                        @Override
                        public void onSkip() {
                        }
                    }));
            }
        });
    }

    /**
     * 打开「移到分组」界面（作用于档案界面里已勾选的条目）。
     *
     * <p>与重命名同款：先 {@code displayGuiScreen(returnScreen)} 再回调，保证移动落地后的刷新与反馈
     * 挂在档案界面上而不是分组界面的作用域里。</p>
     *
     * @param entries      待移动条目；null 或空为无操作
     * @param returnScreen 返回界面（档案界面）
     */
    public void moveBlueprintsToGroup(final List<BlueprintFileLoader.Entry> entries, GuiScreen returnScreen) {
        if (entries == null || entries.isEmpty() || returnScreen == null || minecraft.currentScreen != returnScreen) {
            return;
        }
        final List<BlueprintFileLoader.Entry> targets =
            Collections.unmodifiableList(new ArrayList<BlueprintFileLoader.Entry>(entries));
        final List<String> groups = knownGroupNames();
        ArchitectClientRuntime.post(new Runnable() {

            @Override
            public void run() {
                minecraft.displayGuiScreen(new BlueprintGroupScreen(
                    returnScreen,
                    targets,
                    groups,
                    new BlueprintGroupScreen.GroupCallback() {

                        @Override
                        public void onConfirm(String group) {
                            performMove(targets, group);
                        }
                    }));
            }
        });
    }

    /**
     * @return 当前存在的分组名（含<b>空分组</b>，按名字升序）；扫不动时返回空列表
     *
     * <p>直接问目录，而不是从列举条目里聚合分组名：刚建好、还没放东西的分组在列举结果里一个条目都没有，
     * 只聚合条目会让分组界面说「还没有分组」而资源管理器里明明有——而那正是「新建分组」之后的常见状态。
     * 失败时退化成「没有已知分组」，不让提示本身变成新的失败点。</p>
     */
    private List<String> knownGroupNames() {
        try {
            return fileLoader.listGroupNames();
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.warn("Could not list blueprint groups for the move screen", failure);
            return Collections.emptyList();
        }
    }

    /**
     * 批量移动落地：结果如实回报（全部成功报份数，有失败报「已移动 N 份，M 份失败」并把首个失败原因
     * 写进日志），随后增量刷新档案列表。
     *
     * @param entries 待移动条目
     * @param group   目标分组名；{@code null} 表示移回根目录
     */
    private void performMove(List<BlueprintFileLoader.Entry> entries, String group) {
        List<Path> sources = new ArrayList<Path>(entries.size());
        for (BlueprintFileLoader.Entry entry : entries) {
            sources.add(entry.getPath());
        }
        AtomicBlueprintStore.MoveReport report = blueprintStore.moveAll(sources, group);
        if (report.getMovedCount() > 0 && browserScreen != null) {
            // 被移动的条目已不在原路径上：立刻清选中，不等刷新（刷新失败时选中会陈旧）。
            browserScreen.clearSelection();
        }
        if (report.isComplete()) {
            notifyFeedback(false, "qz_architect.placement.move.done", Integer.valueOf(report.getMovedCount()));
        } else {
            QzArchitect.LOG.error("Blueprint move left {} file(s) in place; first failure: {}",
                Integer.valueOf(report.getFailedCount()), report.getFirstFailure());
            notifyFeedback(true, "qz_architect.placement.move.partial",
                Integer.valueOf(report.getMovedCount()), Integer.valueOf(report.getFailedCount()));
        }
        refreshBrowser();
    }

    private void performRename(BlueprintFileLoader.Entry entry, String name) {
        try {
            blueprintStore.rename(entry.getPath(), name);
            notifyFeedback(false, "qz_architect.placement.rename.saved", entry.getLocationLabel());
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not rename blueprint " + entry.getPath(), failure);
            notifyFeedback(true, "qz_architect.placement.rename.failed", entry.getLocationLabel());
        }
        refreshBrowser();
    }

    /**
     * 删除蓝图文件（界面二次确认后的落点）。
     *
     * <p>与重命名同一条落地路径：文件层是 {@link AtomicBlueprintStore#delete(Path)}（单次
     * {@code Files.delete}，不会留下半个文件）；失败必须报给玩家——文件被占用、权限不足、IO 异常
     * 都走 {@code notifyFeedback}，不静默吞掉。成功与失败都刷新列表，让界面上的行与磁盘保持一致。</p>
     *
     * @param entry 已由界面确认删除的条目；null 为无操作
     */
    public void deleteBlueprint(BlueprintFileLoader.Entry entry) {
        if (entry == null) {
            return;
        }
        try {
            blueprintStore.delete(entry.getPath());
            notifyFeedback(false, "qz_architect.placement.delete.done", entry.getLocationLabel());
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not delete blueprint " + entry.getPath(), failure);
            notifyFeedback(true, "qz_architect.placement.delete.failed", entry.getLocationLabel());
        }
        refreshBrowser();
    }

    /**
     * 批量删除（界面已二次确认）。
     *
     * <p>结果如实回报：全部成功报「已删除 N 份」，有失败报「已删除 N 份，M 份失败」并把首个失败原因
     * 写进日志——不静默吞掉失败份，也不因为一份失败就把整批说成失败。</p>
     *
     * @param entries 已确认删除的条目；null 或空为无操作
     */
    public void deleteBlueprints(List<BlueprintFileLoader.Entry> entries) {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        List<Path> targets = new ArrayList<Path>(entries.size());
        for (BlueprintFileLoader.Entry entry : entries) {
            targets.add(entry.getPath());
        }
        AtomicBlueprintStore.DeletionReport report = blueprintStore.deleteAll(targets);
        if (report.isComplete()) {
            notifyFeedback(false, "qz_architect.placement.delete.done_batch",
                Integer.valueOf(report.getDeletedCount()));
        } else {
            QzArchitect.LOG.error("Blueprint batch delete left {} file(s) on disk; first failure: {}",
                Integer.valueOf(report.getFailedCount()), report.getFirstFailure());
            notifyFeedback(true, "qz_architect.placement.delete.partial_batch",
                Integer.valueOf(report.getDeletedCount()), Integer.valueOf(report.getFailedCount()));
        }
        refreshBrowser();
    }

    /**
     * 复制一份蓝图。
     *
     * <p>复制不破坏数据，因此不做二次确认；反馈里带上**新文件名**，让用户知道复制品叫什么
     * （显示名与来源相同，文件名才是区分点）。</p>
     *
     * @param entry 复制来源；null 为无操作
     */
    public void duplicateBlueprint(BlueprintFileLoader.Entry entry) {
        if (entry == null) {
            return;
        }
        try {
            Path target = blueprintStore.duplicate(entry.getPath());
            // 复制品落在来源所在分组，故位置标签用来源分组 + 新文件名拼。
            notifyFeedback(false, "qz_architect.placement.duplicate.done",
                BlueprintFileLoader.Entry.locationLabel(
                    entry.getGroup(), target.getFileName().toString()));
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not duplicate blueprint " + entry.getPath(), failure);
            notifyFeedback(true, "qz_architect.placement.duplicate.failed", entry.getLocationLabel());
        }
        refreshBrowser();
    }

    /**
     * 列表增量刷新。
     *
     * <p>只把新数据写进已开界面的列表信号，不重建 {@code GuiScreen}——旧实现每次重命名都换一个
     * 全新界面，分页位置与滚动状态随之丢失。行按**内容指纹**（路径 + 显示名 + 字节数 + 修改时间）做
     * keyed 复用：内容没变的行连节点都不动，变了的才重建。重命名与删除都走这条路径。</p>
     */
    /** 只在档案页真正在屏时重扫；后台完成事件不应为了看不见的列表去读磁盘。 */
    public void refreshBrowserIfVisible() {
        if (browserScreen != null && minecraft.currentScreen == browserScreen) {
            refreshBrowser();
        }
    }

    public void refreshBrowser() {
        try {
            final BlueprintFileLoader.Listing listing = fileLoader.list();
            ArchitectClientRuntime.post(new Runnable() {

                @Override
                public void run() {
                    BlueprintBrowserScreen screen = browserScreen;
                    if (screen != null && minecraft.currentScreen == screen) {
                        screen.updateEntries(listing);
                    }
                }
            });
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not refresh the local blueprint browser after a file change", failure);
            markBrowserStale();
            notifyFeedback(true, "qz_architect.placement.files_failed");
        }
    }

    /**
     * 标记档案列表已过期（刷新失败）。
     *
     * <p>只弹一次 toast 不够：toast 闪过去之后界面看上去仍是一份正常列表，玩家会据此做批量删除 /
     * 移动。让界面挂一条常驻提示（下一次成功刷新自动消失）并清空选中，把「这份列表可能不准」这件事
     * 摆在眼前。</p>
     */
    private void markBrowserStale() {
        ArchitectClientRuntime.post(new Runnable() {

            @Override
            public void run() {
                BlueprintBrowserScreen screen = browserScreen;
                if (screen != null && minecraft.currentScreen == screen) {
                    screen.markListingFailed();
                }
            }
        });
    }

    /**
     * 打开蓝图目录：交给操作系统文件管理器，目录不存在时先建出来。
     *
     * <p>档案空态的高热诉求是「文件到底在哪」，所以这条路径同时挂在空态与工具条上。</p>
     */
    public void openBlueprintDirectory() {
        Path directory = fileLoader.getDirectory();
        try {
            Files.createDirectories(directory);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not create the blueprint directory " + directory, failure);
            notifyFeedback(true, "qz_architect.placement.browser.folder_failed");
            return;
        }
        // 走 AWT Desktop 而不是原版 Util：1.7.10 的 Util.EnumOS 在本基线里不暴露打开文件的入口。
        // 无桌面环境（headless / 无 AWT）时明确失败，不静默什么都不做。
        if (!Desktop.isDesktopSupported()) {
            QzArchitect.LOG.warn("Desktop integration is unavailable; cannot open " + directory);
            notifyFeedback(true, "qz_architect.placement.browser.folder_failed");
            return;
        }
        try {
            Desktop.getDesktop().open(directory.toFile());
        } catch (IOException | RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Could not open the blueprint directory " + directory, failure);
            notifyFeedback(true, "qz_architect.placement.browser.folder_failed");
        }
    }

    /** 单轴有界步长移动；步长由界面给出，控制器不自行决定。 */
    public void movePlayerSpace(int right, int up, int forward, int step) {
        if (isMoving()) {
            // 移动模式下 d-pad 拨动的是**目标偏移**（见 beginMove）：世界此刻还没动，玩家可以反复
            // 调整再提交。换算取轴对齐而非按朝向——移动的目标坐标是绝对量，玩家看着读数调比"按朝向猜"
            // 更可控；朝向换算留给后续的拖动交互。
            moveOffsetX += right * step;
            moveOffsetY += up * step;
            moveOffsetZ += forward * step;
            refreshWorldModeLine();
            refreshScreen("qz_architect.placement.status.moving");
            return;
        }
        if (minecraft.thePlayer == null || !requireEditableSession()) {
            return;
        }
        try {
            session.movePlayerSpace(right, up, forward, step, minecraft.thePlayer.rotationYaw);
            refreshScreen("qz_architect.placement.status.ready");
        } catch (IllegalArgumentException | IllegalStateException failure) {
            refreshScreen("qz_architect.placement.status.out_of_bounds");
        }
    }

    /** 撤销最近一次变换；没有历史时面板按钮本就是禁用的，这里只做防御。 */
    public void undoTransform() {
        if (!requireEditableSession()) {
            return;
        }
        try {
            if (session.undoTransform()) {
                refreshScreen("qz_architect.placement.status.ready");
            }
        } catch (IOException | IllegalArgumentException | IllegalStateException failure) {
            QzArchitect.LOG.warn("Could not undo blueprint placement transform", failure);
            refreshScreen("qz_architect.placement.status.out_of_bounds");
        }
    }

    public void adjustYaw(float deltaDegrees) {
        if (!requireEditableSession()) {
            return;
        }
        session.adjustYaw(deltaDegrees);
        refreshScreen("qz_architect.placement.status.ready");
    }

    public void adjustPitch(float deltaDegrees) {
        if (!requireEditableSession()) {
            return;
        }
        session.adjustPitch(deltaDegrees);
        refreshScreen("qz_architect.placement.status.ready");
    }

    public void setForce(boolean force) {
        if (!requireEditableSession()) {
            return;
        }
        session.setForce(force);
        refreshScreen("qz_architect.placement.status.ready");
    }

    public void applyTransform(OrthogonalTransform operation) {
        if (!requireEditableSession()) {
            return;
        }
        try {
            session.applyTransform(operation);
            refreshScreen("qz_architect.placement.status.ready");
        } catch (IOException | IllegalArgumentException | IllegalStateException failure) {
            QzArchitect.LOG.warn("Could not update blueprint placement transform", failure);
            refreshScreen("qz_architect.placement.status.out_of_bounds");
        }
    }

    public void resetTransform() {
        if (!requireEditableSession()) {
            return;
        }
        try {
            session.resetTransform();
            refreshScreen("qz_architect.placement.status.ready");
        } catch (IOException | IllegalArgumentException | IllegalStateException failure) {
            QzArchitect.LOG.warn("Could not reset blueprint placement transform", failure);
            refreshScreen("qz_architect.placement.status.out_of_bounds");
        }
    }

    public void setSkipUnplaceable(boolean enabled) {
        if (!requireEditableSession()) {
            return;
        }
        session.setSkipUnplaceable(enabled);
        refreshScreen("qz_architect.placement.status.ready");
    }

    public void submitPlacement() {
        if (session == null || session.isSubmitting()) {
            return;
        }
        long requestId = nextRequestId++;
        if (requestId <= 0) {
            nextRequestId = 2L;
            requestId = 1L;
        }
        session.beginSubmit(requestId);
        // CREATE 只提交本地预览，不冒充已有投影的 BUILD。
        // 只清"这一次提交"的读数：投影视图与"当前投影"是服务端投影表的镜像，不属于本地会话
        // （清了会让刚创建的投影被忘掉，见 clearSession 的说明）
        progressState.select(currentProjectionId);
        refreshBuildProgressLine();
        lastFailureDetail = ResultDetail.none();
        refreshScreen("qz_architect.placement.status.submitting");
        RegionBounds bounds = session.getBounds();
        byte[] qzbp = session.getQzbp();
        // 客户端预检：服务端确认过的生效值优先，未确认时回落本地意愿；服务端仍独立做受理校验
        int effectiveLimit = ClientBlueprintLimitSync.preflightMaxBytes();
        if (qzbp.length > effectiveLimit) {
            session.endSubmit();
            finishBuildOperation();
            notifyFeedback(true, "qz_architect.placement.result.blueprint_too_large");
            refreshScreen("qz_architect.placement.result.blueprint_too_large");
            return;
        }
        try {
            // 提交的是"意图"：放置参数 + 内容标识 + 统一 cell 计划，不含 cell 字节本身。服务端据此
            // 判断这份字节它有没有，命中就一个字节都不用传（用户 2026-09-20 要求），否则回位图让
            // 客户端按缺片补发。计划字段（cellCount / cellsPerShard / headerBytes）来自可信 QZBP 解析。
            // cellsPerShard 客户端没有专属配置入口（QzArchitectClientConfig 只有重试策略），采用与服务端
            // 一致的默认口径；计划随意图声明、会话内不变，服务端按声明计划收片，两端无需同源配置。
            // 但声明值必须取**产片计划自己的**每片 cell 数：合片超通道容量时 UploadShards 会收缩计划，
            // 意图里若仍写原始上界，服务端就会按另一份计划校片界，所有片都会被判 cell 区间不符。
            int cellsPerShard = ServerPlacementConfig.DEFAULT_CELLS_PER_SHARD;
            UploadShards probe = UploadShards.of(
                qzbp, BlueprintDecodePolicy.defaultPolicy(), cellsPerShard,
                BlueprintPlacementProtocol.MAX_UPLOAD_SHARD_BYTES);
            CreateIntent intent = new CreateIntent(
                requestId,
                session.getDimension(),
                bounds.minX(),
                bounds.minY(),
                bounds.minZ(),
                session.isForce(),
                session.getPlacementMode(),
                session.getTransform(),
                BlueprintDigest.sha256(qzbp),
                qzbp.length,
                probe.plan().cellCount(),
                probe.plan().cellsPerShard(),
                probe.headerBytes(),
                session.getLayerOrder());
            pendingUpload = new PendingBlueprintUpload(intent, qzbp, System.currentTimeMillis());
            BlueprintPlacementNetwork.sendCreateIntent(intent);
        } catch (IOException | RuntimeException failure) {
            pendingUpload = null;
            session.endSubmit();
            finishBuildOperation();
            QzArchitect.LOG.error("Could not send the projection create intent", failure);
            refreshScreen("qz_architect.placement.status.send_failed");
        }
    }

    /**
     * 一条界面动作在运行时抛了异常：把会话从"提交中"放出来，并给玩家一句失败文案。
     *
     * <p>动作由渲染路径分发（见 {@code BlueprintPlacementScreen#handleAction}），异常本身在那里被收住，
     * 但收住只是不让客户端崩——没有这一步，会话会一直停在提交态：提交按钮看着还在转，玩家只能干等
     * 30 秒超时。</p>
     *
     * @param actionType 失败的动作码（只用于日志定位）
     */
    public void reportActionFailure(Object actionType) {
        QzArchitect.LOG.error("Resetting the placement session after a failed action: " + actionType);
        pendingUpload = null;
        if (session != null && session.isSubmitting()) {
            session.endSubmit();
        }
        finishBuildOperation();
        notifyFeedback(true, "qz_architect.placement.status.send_failed");
        refreshScreen("qz_architect.placement.status.send_failed");
    }

    /** 供料与建造独立请求，运行中正常供料和动态补料均可发起。 */
    public void supplyProjection(SupplyMode mode) {
        sendMaterialOperation(Operation.FILL, Objects.requireNonNull(mode, "mode"));
    }

    public void buildProjection() {
        sendMaterialOperation(Operation.BUILD, null);
    }

    private void sendMaterialOperation(Operation operation, SupplyMode mode) {
        if (currentProjectionId <= 0L) {
            notifyFeedback(true, "qz_architect.placement.projection.none");
            return;
        }
        long projectionId = currentProjectionId;
        long requestId = 0L;
        try {
            requestId = Math.max(System.currentTimeMillis(), Math.addExact(lastOperationRequestId, 1L));
            lastOperationRequestId = requestId;
            progressState.requested(projectionId, operation, mode, requestId);
            BlueprintPlacementNetwork.sendOperation(operation == Operation.FILL
                ? OperationRequest.supply(projectionId, requestId, mode)
                : OperationRequest.build(projectionId, requestId));
            lastOperationRequestId = requestId;
            if (operation == Operation.BUILD) {
                buildOperationRequestId = requestId;
                buildOperationFocus = OperationFocus.build(currentProjectionId);
                hudFocusController.beginOperation(buildOperationFocus);
            }
            progressWorld = minecraft.theWorld;
            refreshBuildProgressLine();
            if (operation == Operation.BUILD) {
                refreshScreen("qz_architect.placement.status.build_request_pending");
            }
        } catch (RuntimeException failure) {
            if (operation == Operation.BUILD) {
                progressState.requestFailed(projectionId, "qz_architect.placement.status.send_failed");
                finishBuildOperation();
                refreshBuildProgressLine();
            } else {
                progressState.supplyRequestFailed(projectionId, mode, requestId,
                    "qz_architect.placement.status.send_failed");
            }
            QzArchitect.LOG.error("Could not send the projection material operation", failure);
            notifyFeedback(true, "qz_architect.placement.status.send_failed");
        }
    }

    public SupplySnapshot getSupplySnapshot(SupplyMode mode) { return progressState.supply(mode); }
    public boolean isSupplyRequestPending(SupplyMode mode) { return progressState.isSupplyRequestPending(mode); }
    public Receipt getSupplyReceipt(SupplyMode mode) { return progressState.supplyReceipt(mode); }

    /**
     * 「取消投影」按钮：终结当前投影。
     *
     * <p>取消<b>不动世界</b>（不变量 P4）：已建成的块留在原地，只交付最终余额。归属者专属，非归属者会被
     * 服务端拒绝成 {@code OWNER_ONLY}。</p>
     */
    public void cancelProjection() {
        if (currentProjectionId <= 0L) {
            notifyFeedback(true, "qz_architect.placement.projection.none");
            return;
        }
        try {
            BlueprintPlacementNetwork.sendOperation(
                OperationRequest.cancel(currentProjectionId, Math.max(System.currentTimeMillis(), ++lastOperationRequestId)));
            finishBuildOperation();
            refreshScreen("qz_architect.placement.status.cancelling");
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Could not send the projection cancel request", failure);
            refreshScreen("qz_architect.placement.status.send_failed");
        }
    }

    /**
     * 把某份投影选为面板的当前操作目标（投影控制台列表点击）。
     *
     * <p>视图同步不会猜选目标；
     * 这里则是玩家的显式选择，必须无条件生效——包括选中别人的投影（权限默认开放，
     * 填充他人的投影是允许的）。</p>
     *
     * @param projectionId 投影 id；&lt;= 0 或与当前目标相同则不做任何事
     */
    public void selectProjection(long projectionId) {
        if (projectionId <= 0L) {
            return;
        }
        currentProjectionId = projectionId;
        hudFocusController.selectProjection(projectionId);
        // 进度是"当前投影"的读数：换了目标之后旧的进度不再适用，下一次 realtime 帧会补上新的
        progressState.select(currentProjectionId);
        observationClient.select(currentProjectionId);
        refreshBuildProgressLine();
    }

    // ------------------------------------------------------------------ 移动投影

    /** 正在移动的投影 id（0 ＝ 没有移动会话）。 */
    private long movingProjectionId;
    /** 发起移动时投影的锚点（视图下发）。 */
    private int moveBaseX;
    private int moveBaseY;
    private int moveBaseZ;
    /** 发起移动时投影的姿态：沿用现有 MOVE 请求，仅回传当前姿态。 */
    private OrthogonalTransform moveTransform;
    /** 玩家已经拨动的目标偏移。 */
    private int moveOffsetX;
    private int moveOffsetY;
    private int moveOffsetZ;

    /**
     * 「移动」按钮：只预览并提交投影锚点平移，既有世界方块和材料账不变。
     *
     * <p><b>为什么以视图里的锚点/姿态/层为基准</b>：移动只改位置——姿态与层规格原样回传，
     * 否则"移动"会顺带把投影转个方向。这三样都由视图下发（{@code ProjectionReadout}）。</p>
     *
     * <p><b>为什么复用 d-pad</b>：进入移动模式后方向键与移动按钮拨动的是<b>目标偏移</b>，
     * 世界在提交前不会变；玩家不必学第二套操作。提交走与其它投影级操作同一条请求通道。</p>
     */
    public void beginMove() {
        ProjectionReadout target = selectedReadout();
        if (target == null) {
            notifyFeedback(true, "qz_architect.placement.projection.none");
            return;
        }
        movingProjectionId = target.getId();
        hudFocusController.beginOperation(OperationFocus.move(movingProjectionId));
        moveBaseX = target.getOriginX();
        moveBaseY = target.getOriginY();
        moveBaseZ = target.getOriginZ();
        moveTransform = target.getTransform();
        moveOffsetX = 0;
        moveOffsetY = 0;
        moveOffsetZ = 0;
        refreshWorldModeLine();
        refreshScreen("qz_architect.placement.status.moving");
    }

    /** @return 当前操作目标的视图读数；没有目标、或视图里找不到它时返回 null。 */
    private ProjectionReadout selectedReadout() {
        View view = getProjectionView();
        if (view == null || currentProjectionId <= 0L) {
            return null;
        }
        for (ProjectionReadout readout : view.getProjections()) {
            if (readout.getId() == currentProjectionId) {
                return readout;
            }
        }
        return null;
    }

    /** @return 是否正在移动投影 */
    public boolean isMoving() {
        return movingProjectionId > 0L;
    }

    /** @return 移动目标锚点 X */
    public int getMoveTargetX() {
        return moveBaseX + moveOffsetX;
    }

    /** @return 移动目标锚点 Y */
    public int getMoveTargetY() {
        return moveBaseY + moveOffsetY;
    }

    /** @return 移动目标锚点 Z */
    public int getMoveTargetZ() {
        return moveBaseZ + moveOffsetZ;
    }

    /** 「确认移动」：把目标锚点发给服务端（只传坐标）。 */
    public void submitMove() {
        if (!isMoving()) {
            return;
        }
        long projectionId = movingProjectionId;
        try {
            BlueprintPlacementNetwork.sendOperation(OperationRequest.move(
                projectionId, getMoveTargetX(), getMoveTargetY(), getMoveTargetZ()));
            clearMoveSession();
            refreshScreen("qz_architect.placement.status.moving_sent");
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Could not send the projection move request", failure);
            refreshScreen("qz_architect.placement.status.send_failed");
        }
    }

    /** 「取消移动」：退出移动模式，不发任何请求、世界不动。 */
    public void cancelMove() {
        if (!isMoving()) {
            return;
        }
        clearMoveSession();
        refreshScreen("qz_architect.placement.status.ready");
    }

    private void clearMoveSession() {
        if (movingProjectionId > 0L) {
            hudFocusController.finishOperation(OperationFocus.move(movingProjectionId));
        }
        movingProjectionId = 0L;
        moveBaseX = 0;
        moveBaseY = 0;
        moveBaseZ = 0;
        moveTransform = null;
        moveOffsetX = 0;
        moveOffsetY = 0;
        moveOffsetZ = 0;
        refreshWorldModeLine();
    }

    /**
     * 「再编辑」按钮：仅将未受理 BUILD 的投影归一为 MARKED，不重开同一 id 的定义编辑会话。
     *
     * <p>不改世界也不动材料；CLOSING 不允许此操作。归属者专属，非归属者会被服务端拒绝成
     * {@code OWNER_ONLY}。</p>
     */
    public void reeditProjection() {
        if (currentProjectionId <= 0L) {
            notifyFeedback(true, "qz_architect.placement.projection.none");
            return;
        }
        try {
            BlueprintPlacementNetwork.sendOperation(
                OperationRequest.of(currentProjectionId, Operation.REEDIT));
            refreshScreen("qz_architect.placement.status.reediting");
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Could not send the projection re-edit request", failure);
            refreshScreen("qz_architect.placement.status.send_failed");
        }
    }

    /**
     * 「取消」按钮：用户显式丢弃会话。
     *
     * <p>这是唯一会丢弃会话的入口；ESC 不走这里（见 {@link #onPlacementScreenClosed}）。</p>
     */
    public void cancelPlacement() {
        if (session == null) {
            return;
        }
        if (session.isSubmitting()) {
            // 创建请求已发出、回执未到：此刻丢弃会话会让"服务端已经建好投影、客户端却以为自己没提交"
            // 两边不一致。等回执（本地超时是兜底，见 onClientTick）。
            refreshScreen("qz_architect.placement.status.submitting");
            return;
        }
        clearSession();
        minecraft.displayGuiScreen(null);
    }

    /**
     * 放置界面关闭（ESC / 界面切换）：<b>保留会话</b>，只摘掉界面引用。
     *
     * <p>ESC 一键丢弃整个会话会把「挪了 30 格、转好姿态」的成果直接清空，是最高频的误触损失；
     * 重新按放置键即可回到同一会话继续调整。会话失效交给既有的世界/维度校验
     * （{@link #onClientTick}），退出世界、切维度时照旧清空。</p>
     */
    public void onPlacementScreenClosed(BlueprintPlacementScreen screen) {
        if (placementScreen == screen) {
            placementScreen = null;
        }
    }

    /**
     * 放置入口键的统一落点：已有会话就回到同一会话，没有才开档案。
     *
     * <p>与「ESC 保留会话」配套——否则保留的会话没有任何回程入口。</p>
     */
    public void openPlacement() {
        if (session == null) {
            openBrowser();
            return;
        }
        if (minecraft.theWorld == null
            || minecraft.theWorld != sessionWorld
            || minecraft.theWorld.provider == null
            || minecraft.theWorld.provider.dimensionId != session.getDimension()) {
            clearSession();
            openBrowser();
            return;
        }
        final BlueprintPlacementScreen screen = new BlueprintPlacementScreen(this);
        placementScreen = screen;
        ArchitectClientRuntime.post(new Runnable() {

            @Override
            public void run() {
                minecraft.displayGuiScreen(screen);
            }
        });
    }

    /**
     * 独立交互查询未命中投影时的瞄准提示；空气本身不代表没有逻辑实体。
     *
     * <p>这里只给方向提示，不替代成"打开投影队列"——队列属于管理台，
     * 工具在世界里的交互对象只能是它真正指向的那一份投影。</p>
     */
    public void hintAimProjection() {
        notifyFeedback(true, "qz_architect.placement.entity.aim");
    }

    /**
     * 投影面板的入口：<b>不要求存在放置会话</b>。
     *
     * <p>它管的是"已经放下的那些蓝图"——列表、材料读数、填充建造、移动、再编辑、移除。这些操作全部
     * 作用于服务端投影表，与本地有没有选蓝图毫无关系。此前它们只能从放置面板看见，而那个面板构造时
     * {@code session == null} 直接抛，于是"看一眼已放下的投影材料够不够"变成了"先随便挑一份蓝图进来"。</p>
     */
    public void openProjectionConsole() {
        final ProjectionConsoleScreen screen = new ProjectionConsoleScreen(this);
        ArchitectClientRuntime.post(new Runnable() {

            @Override
            public void run() {
                minecraft.displayGuiScreen(screen);
            }
        });
    }

    /**
     * 切换世界内模式（裁定④：**唯一入口是建筑师工具物品**，不设指令与快捷键）。
     *
     * <p>进入前必须有可用会话：没有会话时先按既有流程打开档案界面，而不是进入一个"借了输入
     * 却没有蓝图"的空模式。退出时把面板放回屏幕——模式的语义是"把输入借给蓝图"，
     * 退出后玩家应当回到原来的精确输入通道。</p>
     */
    public void toggleWorldMode() {
        if (worldMode.isActive()) {
            worldMode.exit();
            refreshWorldModeLine();
            if (worldModeOperationFocus != null) {
                hudFocusController.finishOperation(worldModeOperationFocus);
                worldModeOperationFocus = null;
            }
            // 丢弃本 tick 未消费的滚动残值：模式已退出，残值不该影响下次进入后的第一次决策
            wheelGesture.reset();
            PlayerMovementSuppressor.uninstall(minecraft.thePlayer);
            notifyFeedback(false, "qz_architect.placement.world_mode.exit");
            if (session != null) {
                // **不能用 placementScreen != null 作前提**：进入世界内模式时面板已被关掉
                // （displayGuiScreen(null) → onPlacementScreenClosed 置 null），该条件永远不成立，
                // 于是「退出回面板」从不发生、层只能从面板设置 ⇒ Ctrl+滚轮只有一次设定机会
                // （第 51 路审查 IMP-3 实测：openPlacement 全仓仅此一个调用点）。
                openPlacement();
            }
            return;
        }
        if (session == null) {
            // 没有会话就退回既有入口（打开档案），不进入空模式
            openBrowser();
            return;
        }
        if (!requireEditableSession()) {
            // 提交中的蓝图已移交服务端：不进入编辑态（第 52 路 F-1 就是从这条入口进来的）
            return;
        }
        worldMode.enter();
        // 本地蓝图会话尚无持久投影身份；旧选择只用于结束后的关注恢复。
        worldModeOperationFocus = OperationFocus.move(0L);
        hudFocusController.beginOperation(worldModeOperationFocus);
        refreshWorldModeLine();
        PlayerMovementSuppressor.install(minecraft.thePlayer);
        // 进入即关屏：世界内模式的定义就是"不打开 Screen"
        minecraft.displayGuiScreen(null);
        notifyFeedback(false, "qz_architect.placement.world_mode.enter");
    }

    /** @return 是否处于世界内模式 */
    public boolean isWorldModeActive() {
        return worldMode.isActive();
    }

    /** @return 世界内模式的读数行信号（HUD 消费；空串表示不在模式态） */
    public club.heiqi.uilib.ui.reactive.ReadableSignal<String> getWorldModeLine() {
        return worldModeLine;
    }

    /**
     * 刷新世界内模式读数：坐标、完整尺寸与层序未启用提示。
     *
     * <p>只在模式态写；离开模式立即清空（HUD 据此隐藏）。文本先比值再写信号，避免每 tick 无谓的
     * 文本重排——与面板读数同一口径。</p>
     */
    /** 先比值再写信号：读数多数 tick 不变，无谓写入会让文本层每帧重排。 */
    private static void setIfChanged(club.heiqi.qz_architect.client.ui.ClientState<String> signal, String value) {
        if (!value.equals(signal.get())) {
            signal.set(value);
        }
    }

    private void refreshWorldModeLine() {
        if (isMoving()) {
            ProjectionReadout row = progressState.readout(movingProjectionId);
            club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox box = row == null ? null : row.getBox();
            if (box == null) {
                setIfChanged(worldModeLine, ClientFeedback.describe("qz_architect.hud.move_origin",
                    getMoveTargetX(), getMoveTargetY(), getMoveTargetZ()));
                return;
            }
            setIfChanged(worldModeLine, WorldModeReadout.build(getMoveTargetX(), getMoveTargetY(), getMoveTargetZ(),
                box == null ? 0L : (long) box.getMaxX() - box.getMinX() + 1L,
                box == null ? 0L : (long) box.getMaxY() - box.getMinY() + 1L,
                box == null ? 0L : (long) box.getMaxZ() - box.getMinZ() + 1L,
                row == null ? "" : describeLayerOrder(row.getLayerOrder())));
            return;
        }
        if (!worldMode.isActive() || session == null) {
            setIfChanged(worldModeLine, "");
            return;
        }
        RegionBounds bounds = session.getBounds();
        BlueprintHeader header = session.getBlueprint().getHeader();
        setIfChanged(worldModeLine, session.getFileName() + " · " + WorldModeReadout.build(
            bounds.minX(),
            bounds.minY(),
            bounds.minZ(),
            header.getSizeX(),
            header.getSizeY(),
            header.getSizeZ(),
            describeLayerOrder(session.getLayerOrder())));
    }

    /**
     * 服务端下发了新的生效上限：界面在屏时只刷新上限读数。
     *
     * <p>不覆盖状态行文本（状态由提交与结果流程独占），因此不走 {@code refreshScreen}。</p>
     */
    public void onBlueprintLimitChanged() {
        if (placementScreen != null) {
            placementScreen.refreshLimit();
        }
    }

    /**
     * 上传答复（S2C，传输控制域）。
     *
     * <p>它只驱动"还要不要再发片"：创建成功或失败仍然只由回执决定——上传答复不是业务结论，
     * 把两者混起来会让玩家在字节刚到服务端时就以为建好了。</p>
     *
     * @param status 上传答复
     */
    public void onBlueprintUploadStatus(UploadStatus status) {
        PendingBlueprintUpload upload = pendingUpload;
        if (upload == null || status == null || upload.intent().getRequestId() != status.getRequestId()) {
            // 迟到的答复：本次提交已经结束，或已被新的提交取代
            return;
        }
        upload.onStatus(status, System.currentTimeMillis());
    }

    /**
     * 推进一次进行中的上传。
     *
     * <p>片按 tick 限速发出：把几十 MB 一次性灌进 Netty 只会换来一个卡顿的客户端，除此之外没有收益。
     * 每 tick 都有进展，同时保留重发 begin 的余量。</p>
     *
     * @return 上传是否仍在进行（true 时本次提交的"等答复"计时让位给上传自己的节奏）
     */
    private boolean driveUpload() {
        PendingBlueprintUpload upload = pendingUpload;
        if (upload == null || session == null) {
            return false;
        }
        if (upload.isDone()) {
            // 字节已经在服务端了，接下来等创建回执；回执不来由本次提交的超时兜底
            return false;
        }
        long now = System.currentTimeMillis();
        if (upload.isExpired(now, UPLOAD_TOTAL_TIMEOUT_MILLIS)) {
            pendingUpload = null;
            session.endSubmit();
            finishBuildOperation();
            lastFailureDetail = ResultDetail.none();
            notifyFeedback(true, "qz_architect.placement.result.submit_timeout");
            refreshScreen("qz_architect.placement.result.submit_timeout");
            return false;
        }
        if (upload.isPingDue(now, UPLOAD_PING_MILLIS)) {
            upload.markPing(now);
            try {
                // 心跳：服务端用位图回答它收到了什么，客户端只补其中为 0 的片。
                // 这条路在"全片已发出"之后仍然有效——服务端会话过期或片丢了都能就此恢复，
                // 而不是让玩家干等到超时再手动重来。
                BlueprintPlacementNetwork.sendCreateIntent(upload.intent());
            } catch (RuntimeException failure) {
                QzArchitect.LOG.error("Could not resend the blueprint create intent", failure);
            }
            return true;
        }
        // 协商窗口内这里恒为空：答复及时到达时，命中缓存一个片都不发；窗口过后降级为盲发
        List<ShardFrame> shards = upload.shardsToSend(now, SHARDS_PER_TICK, UPLOAD_NEGOTIATION_TIMEOUT_MILLIS);
        try {
            for (ShardFrame shard : shards) {
                BlueprintPlacementNetwork.sendShard(shard);
                upload.markSent(shard.getShardIndex(), now);
            }
        } catch (RuntimeException failure) {
            // 单片送不出去不该终结整个上传：下一 tick 会再试（位图仍显示它缺）
            QzArchitect.LOG.error("Could not send a blueprint upload shard", failure);
        }
        return true;
    }

    /**
     * 投影回执（S2C 指令域）：创建与五个操作的统一答复。
     *
     * <p><b>创建成功 = 提交结束</b>：投影已经移交给服务端（用户 2026-09-18 语义「提交即移交」），
     * 玩家不再拥有编辑权，本地会话随之关闭；要改必须走「再编辑」（批 A2）。</p>
     *
     * @param receipt 回执
     */
    public void onProjectionReceipt(Receipt receipt) {
        if (receipt.getOperation() == Operation.CREATE) {
            if (session == null || session.getRequestId() != receipt.getRequestId()) {
                QzArchitect.LOG.warn(
                    "Ignoring stale projection create receipt for request " + receipt.getRequestId());
                return;
            }
            if (receipt.getStatus() == Status.SUCCESS) {
                pendingUpload = null;
                currentProjectionId = 0L;
                selectProjection(receipt.getProjectionId());
                lastFailureDetail = ResultDetail.none();
                // 编辑权已移交；原始内容转给独立可视责任，不能随 clearSession 一起丢弃。
                projectionBlueprintSources.remember(session.getSourceBlueprint(), session.getBlueprintDigest());
                session.endSubmit();
                notifyFeedback(
                    false,
                    "qz_architect.placement.result.projection_created",
                    Long.valueOf(receipt.getProjectionId()));
                clearSession();
                minecraft.displayGuiScreen(null);
                return;
            }
            pendingUpload = null;
            session.endSubmit();
            finishBuildOperation();
            lastFailureDetail = receipt.getDetail();
            String failureKey = PlacementStatusKeys.keyOf(receipt.getStatus());
            notifyFeedback(true, failureKey);
            refreshScreen(failureKey);
            return;
        }

        if ((receipt.getOperation() == Operation.BUILD || receipt.getOperation() == Operation.FILL)
            && receipt.getRun() == null && receipt.getRequestId() > 0L
            && !progressState.isCurrentRequest(receipt)) { return; }

        if (receipt.getOperation() == Operation.BUILD && buildOperationFocus != null
            && receipt.getProjectionId() == buildOperationFocus.getProjectionId()
            && receipt.getRequestId() == buildOperationRequestId
            && (receipt.isSettled() || receipt.getStatus() != Status.SUCCESS)) {
            finishBuildOperation();
        }
        // 服务端对**该 id 本身**给出"不存在"的权威回答：存在性屏障只能按序号说"这份清单没资格宣布它
        // 消失"，而这句回答比任何清单水位都直接。继续留在死目标上只会反复失败——Fill 只检查 id>0 就发包，
        // 服务端对不存在的 id 直接回 PROJECTION_NOT_FOUND 且不补清单，客户端也没有周期查询
        // （本轮 astra 阻断 C2 的后半）。
        if (receipt.getStatus() == Status.PROJECTION_NOT_FOUND) {
            progressState.forget(receipt.getProjectionId());
            hudFocusController.invalidateProjection(receipt.getProjectionId());
            if (receipt.getProjectionId() == currentProjectionId) {
                currentProjectionId = 0L;
                progressState.select(0L);
                refreshBuildProgressLine();
            }
        }
        // 回执可能拒绝的是另一次操作；运行中的投影只由可靠视图与"自己那次运行的终态"终结
        boolean runAdopted = progressState.receipt(receipt);
        refreshBuildProgressLine();
        if (receipt.getRun() != null && !runAdopted) {
            // 这是一条**运行级**回执，但它属于一次更旧、或已经结束的运行（迟到、重投、或玩家
            // 已经开始下一轮）。它的结论在它自己那一轮已经说过一次，再拿来更新当前运行的失败原因
            // 与提示，就是把旧运行的结论贴到新运行上——玩家会看到一次莫名其妙的失败提示。
            return;
        }
        // 供料反馈属于各自意图；不得覆盖建造首失败与建造状态行。
        if (receipt.getOperation() == Operation.FILL) {
            notifyFeedback(receipt.getStatus() != Status.SUCCESS, receipt.getStatus() == Status.SUCCESS
                ? (receipt.isSettled() ? PlacementStatusKeys.settledKey(Operation.FILL)
                    : PlacementStatusKeys.operationKey(Operation.FILL))
                : PlacementStatusKeys.keyOf(receipt.getStatus()));
            return;
        }
        // 操作回执：只做反馈，不改会话（会话在创建成功时就结束了）
        String key = PlacementStatusKeys.keyOf(receipt.getStatus());
        if (receipt.getStatus() == Status.SUCCESS) {
            // 受理帧与终态帧的成功不是同一件事：前者是"请求已接下"，后者是"这次填充建成了"。
            // 混为一谈会让玩家在按下按钮的瞬间就看到"完成"，而真正的失败结论随后被当成重复帧丢掉。
            notifyFeedback(false, receipt.isSettled()
                ? PlacementStatusKeys.settledKey(receipt.getOperation())
                : PlacementStatusKeys.operationKey(receipt.getOperation()));
        } else {
            notifyFeedback(true, key);
        }
        // 回执身份来自原请求；切换选择后不得把旧目标的失败重新贴到新目标或放置草稿。
        ProjectionSurface surface = projectionSurface();
        if (surface != null) {
            surface.refresh(key, receipt.getProjectionId(),
                receipt.getStatus() == Status.SUCCESS ? ResultDetail.none() : receipt.getDetail());
        }
    }

    /**
     * 投影视图同步（S2C 观测域）：只更新读数，不驱动状态迁移。
     *
     * <p>当前投影失效时清除关注，不猜选其他投影；旧清单没有失效已知目标的权限。</p>
     *
     * @param view 投影视图
     */
    public void onProjectionView(View view) {
        if (view == null) {
            long invalidatedProjection = currentProjectionId;
            progressState.clear();
            currentProjectionId = 0L;
            hudFocusController.invalidateProjection(invalidatedProjection);
            observationClient.reset();
            projectionEntities.clear();
            projectionBlueprintSources.clear();
            refreshBuildProgressLine();
            return;
        }
        if (progressWorld != null && progressWorld != minecraft.theWorld) {
            long invalidatedProjection = currentProjectionId;
            progressState.clear();
            BlueprintPlacementNetwork.advanceClientSession();
            currentProjectionId = 0L;
            hudFocusController.invalidateProjection(invalidatedProjection);
            observationClient.reset();
            projectionEntities.clear();
            projectionBlueprintSources.clear();
        }
        // **先采纳、再改任何 UI 缓存与操作目标**：状态类会拒绝迟到的旧清单，而当前目标与 select 目标
        // 都只能建立在"这份清单被采纳"之后。否则一份被拒的旧空清单会在被拒之前就把目标清零——
        // 按钮指向不存在的投影，而状态类内部其实是对的。
        // 列表 / 世界框 / 移动入口已经不在这里缓存原始清单：它们统一走状态类的有效清单（见 getProjectionView）。
        progressWorld = minecraft.theWorld;
        if (!progressState.updateView(view)) {
            return;
        }
        // 同代存在性屏障通过后才同步观察授权；必须消费被采纳的有效清单，不能用迟到原始清单
        // 把屏障保住的投影提前释放。
        observationClient.updateView(progressState.effectiveView(), view);
        // **目标是否还在，要问被采纳的事实、不是问刚收到的这份清单**：清单可能因为存在性屏障而"没看见"
        // 一份仍有运行事实的投影（它比该投影已知的事实旧）。只按清单清目标，会把正在跑的投影从操作目标里
        // 抹掉——状态类内部其实是知道的（本轮 astra 阻断 B3 的消费侧）。exists 已经同时含"清单列过它"
        // 与"屏障没让它消失"两重含义，因此这里只问它一次。
        if (currentProjectionId > 0L && !progressState.exists(currentProjectionId)) {
            long invalidatedProjection = currentProjectionId;
            currentProjectionId = 0L;
            hudFocusController.invalidateProjection(invalidatedProjection);
        }
        progressState.select(currentProjectionId);
        observationClient.select(currentProjectionId);
        refreshBuildProgressLine();
    }

    /**
     * 建造进度（S2C realtime 通道）：丢帧、跳号、乱序都不影响正确性。
     *
     * <p>只接受当前投影的进度：多投影并存时，别的投影的读数不该覆盖面板上那一行。</p>
     *
     * @param snapshot 当前运行观测
     */
    public void onProjectionProgress(RunSnapshot snapshot, int sequence) {
        if (minecraft.theWorld == null || minecraft.thePlayer == null) return;
        if (progressState.receive(snapshot, sequence, System.nanoTime())) refreshBuildProgressLine();
    }

    public club.heiqi.uilib.ui.reactive.ReadableSignal<String> getBuildProgressLine() {
        return buildProgressLine;
    }

    public club.heiqi.uilib.ui.reactive.ReadableSignal<String> getBuildProgressStage() {
        return buildProgressStage;
    }

    public club.heiqi.uilib.ui.reactive.ReadableSignal<String> getBuildActionSummary() {
        return buildActionSummary;
    }

    /** @return 统一任务卡片当前关注的投影；焦点由用户操作选择。 */
    public club.heiqi.uilib.ui.reactive.ReadableSignal<HudFocus> getHudFocus() {
        return hudFocusController.focus();
    }

    public HudFocusController getHudFocusController() {
        return hudFocusController;
    }

    /**
     * 构建统一任务卡片的事实快照：状态来自运行相位/终态，进度来自服务端目标读数。
     * 不使用 buildProgressLine 反推状态；该行只是本地化后的详情文本。
     */
    /** HUD 与控制台共用经失效水位屏障接受的摘要，不读取公共视图里的旧摘要。 */
    public ProjectionReadout.ObservationSummary getObservationSummary(long projectionId) {
        club.heiqi.qz_architect.client.placement.ProjectionTargetView target = observationClient.view(projectionId);
        return target == null ? ProjectionReadout.ObservationSummary.empty() : target.observationSummary();
    }

    public HudContentModel buildHudContentSnapshot() {
        long projectionId = hudFocusController.current().getProjectionId();
        // 请求还未被服务端受理时，历史终态保留在控制台但不覆盖新操作的任务状态。
        boolean requested = progressState.isRequestPending(projectionId);
        RunSnapshot reading = requested ? null : progressState.reading(projectionId);
        RunOutcome outcome = requested ? null : progressState.outcome(projectionId);
        ProjectionReadout readout = progressState.readout(projectionId);
        if (projectionId <= 0L || readout == null && reading == null && outcome == null
            && !progressState.isAwaiting() && !progressState.isRequestPending()) {
            return HudContentModel.empty();
        }
        // 投影存在不代表已经开工；只有运行读数或服务端执行态才能显示“执行中”。
        HudContentModel.State state = requested ? HudContentModel.State.REQUESTED
            : reading != null || readout != null
                && (readout.getState() == club.heiqi.qz_architect.blueprint.projection.ProjectionState.BUILDING
                    || readout.getState() == club.heiqi.qz_architect.blueprint.projection.ProjectionState.SUPPLYING)
                ? HudContentModel.State.RUNNING
                : readout != null && readout.getState() == club.heiqi.qz_architect.blueprint.projection.ProjectionState.COMPLETE
                    ? HudContentModel.State.COMPLETE : HudContentModel.State.READY;
        String blocker = "";
        if (reading != null && reading.getPhase() == RunPhase.FINALIZING
            || readout != null && readout.getState() == club.heiqi.qz_architect.blueprint.projection.ProjectionState.CLOSING) {
            state = HudContentModel.State.SETTLING;
            blocker = ClientFeedback.describe("qz_architect.hud.condition.settling");
        } else if (progressState.requestFailureKey(projectionId) != null) {
            state = HudContentModel.State.FAILED;
            blocker = ClientFeedback.describe(progressState.requestFailureKey(projectionId));
        } else if (outcome != null) {
            state = outcome.getPhase() == RunPhase.DONE || outcome.getPhase() == RunPhase.COMPLETE_WITH_SKIPS
                ? HudContentModel.State.COMPLETE : HudContentModel.State.FAILED;
            if (state == HudContentModel.State.FAILED) {
                blocker = ClientFeedback.describe(PlacementStatusKeys.keyOf(outcome.getStatus()));
            }
        } else if (reading != null && reading.getWait() != RunWait.NONE) {
            blocker = ClientFeedback.describe(PlacementStatusKeys.runWaitKey(reading.getWait()));
        }
        ProjectionReadout.ObservationSummary observation = getObservationSummary(projectionId);
        long done = -1L;
        long total = -1L;
        String progress = ClientFeedback.describe("qz_architect.hud.condition.unobserved");
        if (observation.isPresent()) {
            done = observation.getSatisfied();
            total = Math.addExact(Math.addExact(done, observation.getMissing()),
                Math.addExact(observation.getContentPending(), Math.addExact(observation.getUnobserved(), observation.getUnsupported())));
            progress = total == 0L
                ? ClientFeedback.describe(observation.isComplete() ? "qz_architect.hud.progress.no_target"
                    : "qz_architect.hud.condition.unobserved")
                : ClientFeedback.describe("qz_architect.hud.progress.target", Long.valueOf(done), Long.valueOf(total));
            if (blocker.isEmpty()) {
                if (observation.getUnobserved() > 0L) blocker = ClientFeedback.describe("qz_architect.hud.condition.unobserved");
                else if (observation.getUnsupported() > 0L) blocker = ClientFeedback.describe("qz_architect.hud.condition.unsupported");
                else if (observation.getContentPending() > 0L) blocker = ClientFeedback.describe("qz_architect.hud.condition.content_pending");
            }
        }
        if (!observation.isPresent() && blocker.isEmpty()) {
            blocker = ClientFeedback.describe("qz_architect.hud.condition.unobserved");
        }
        String detail = requested ? ClientFeedback.describe("qz_architect.placement.progress.requested", projectionId)
            : reading != null ? ClientFeedback.describe(PlacementStatusKeys.runPhaseKey(reading.getPhase()))
            : outcome != null ? ClientFeedback.describe(PlacementStatusKeys.runPhaseKey(outcome.getPhase()))
            : "";
        return HudContentModel.builder().kind(HudContentModel.Kind.BUILD).projection(projectionId)
            .state(state).title(ClientFeedback.describe("qz_architect.hud.task.projection", Long.valueOf(projectionId)))
            .detail(detail).blocker(blocker).progress(done, total).progressText(progress).build();
    }

    /** 由 UILib 场景资源/语言代际变化通知，不在无变化帧重算文案。 */
    public club.heiqi.uilib.ui.reactive.ReadableSignal<Long> getHudContentRevision() { return hudContentRevision; }

    private void invalidateHudContent() { hudContentRevision.set(Long.valueOf(++hudRevision)); }

    public void refreshHudText() {
        refreshWorldModeLine();
        refreshBuildProgressLine();
    }

    public void refreshBuildProgressLine() {
        invalidateHudContent();
        progressLanguage = minecraft.gameSettings.language;
        progressWasStale = progressState.isStale(System.nanoTime());
        RunSnapshot reading = progressState.reading();
        String text = "";
        String stageText = "";
        if (reading != null) {
            // 相位来自运行身份（跨作业种类统一），子相位是执行器自己的细粒度读数；两者都显示，
            // 因为它们回答的是不同问题："这次运行到哪一步了"与"这一步内部在做什么"
            String stage = reading.getStage() == null
                ? ""
                : " · " + ClientFeedback.describe(PlacementStatusKeys.stageKey(reading.getStage()));
            stageText = ClientFeedback.describe(PlacementStatusKeys.runPhaseKey(reading.getPhase())) + stage;
            String activity = ClientFeedback.describe(progressWasStale
                ? "qz_architect.placement.progress.stale"
                : "qz_architect.placement.progress.latest");
            // 计数**未知与 0 必须分开显示**：现执行器给不出真实成品数，显示成 0 会让玩家以为
            // "一个都没建成"；那是比不显示更糟的谎
            // BUILD 的退款只冲正容器账，不表示世界回滚或向玩家发物；旧搬运/清扫保持原观测口径。
            String counted = reading.getIdentity().getOperation() == Operation.BUILD.getCode()
                ? ClientFeedback.describe("qz_architect.placement.run.build_counters",
                    countText(reading.getCounters().getPlaced()),
                    countText(reading.getCounters().getCharged()),
                    countText(reading.getCounters().getRefunded()),
                    countText(reading.getCounters().getNetConsumed())) + actionText(reading)
                : ClientFeedback.describe("qz_architect.placement.run.counters",
                    countText(reading.getCounters().getPlaced()),
                    countText(reading.getCounters().getCharged()));
            String wait = reading.getWait() == RunWait.NONE
                ? ""
                : ClientFeedback.describe("qz_architect.placement.run.waiting",
                    ClientFeedback.describe(PlacementStatusKeys.runWaitKey(reading.getWait())),
                    Long.valueOf(reading.getWaitedMillis() / 1000L));
            text = ClientFeedback.describe("qz_architect.placement.progress.detail",
                Long.valueOf(reading.getIdentity().getProjectionId()),
                Long.valueOf(reading.getDone()),
                Long.valueOf(reading.getTotal()),
                activity,
                counted + wait + storageText(reading.getWarnings()));
        } else if (progressState.outcome() != null) {
            RunOutcome outcome = progressState.outcome();
            stageText = ClientFeedback.describe(PlacementStatusKeys.runPhaseKey(outcome.getPhase()));
            text = ClientFeedback.describe("qz_architect.placement.progress.terminal",
                Long.valueOf(outcome.getIdentity().getProjectionId()), stageText,
                ClientFeedback.describe(PlacementStatusKeys.keyOf(outcome.getStatus())));
        } else if (progressState.isAwaiting()) {
            text = ClientFeedback.describe("qz_architect.placement.progress.awaiting", Long.valueOf(currentProjectionId));
        } else if (progressState.isRequestPending()) {
            text = ClientFeedback.describe("qz_architect.placement.progress.requested", Long.valueOf(currentProjectionId));
        }
        if (reading != null && reading.getLayerOrder() != null) {
            text += " · " + describeLayerOrder(reading.getLayerOrder()) + " · "
                + ClientFeedback.describe("qz_architect.placement.layer_order.progress",
                    Long.valueOf(reading.getLayerIndex() + 1L));
        }
        setIfChanged(buildProgressStage, stageText);
        setIfChanged(buildProgressLine, text);
        setIfChanged(buildActionSummary, reading == null ? "" : actionText(reading));
    }

    /**
     * 持久化不可靠必须显示（Q8 / Q16）：realtime 读数与可靠读数共用同一份 {@code RunWarnings}，
     * 因此 HUD 与终态行都不会对存储故障静默。
     *
     * <p><b>覆盖登记</b>：本方法是客户端私有静态路径（依赖客户端会话与本地化装载），纯 JVM 没有判据
     * ——<b>仅实机覆盖</b>，本仓不为它硬凑测试。</p>
     */
    private static String actionText(RunSnapshot reading) {
        if (!reading.hasActionCounters()) {
            return ClientFeedback.describe("qz_architect.placement.run.actions_unavailable");
        }
        BlueprintPlacementProtocol.BuildActionCounters actions = reading.getActionCounters();
        return ClientFeedback.describe("qz_architect.placement.run.actions",
            countText(actions.getSkippedAir()), countText(actions.getSkippedMatched()),
            countText(actions.getSkippedOccupied()), countText(actions.getPlaced()),
            countText(actions.getRemovedThenPlaced()), countText(actions.getFailed()),
            reading.getSegmentPlanState().name(), countText(reading.getSegmentPlannedActions()));
    }

    private static String storageText(RunWarnings warnings) {
        return warnings != null && warnings.isPersistentlyUnreliable()
            ? ClientFeedback.describe("qz_architect.placement.run.storage_unreliable")
            : "";
    }

    /** @return 计数的显示文本；未知显示"未统计"，不冒充 0 */
    private static String countText(long value) {
        return value >= 0L ? Long.toString(value)
            : ClientFeedback.describe("qz_architect.placement.run.unknown");
    }

    /**
     * @return 当前<b>被采纳的有效清单</b>；还没有收到过任何清单时为 null
     *
     * <p><b>为什么不再是"最近一次收到的原始清单"</b>：原始清单里可能混着被存在性屏障挡下的旧行
     * （它比该投影已知的生命周期事实旧）。列表、世界框、移动入口与高亮都从这里取数，交给它们旧行就会出现
     * 旧终态与保住的当前运行并列、旧缺项让列表与框消失（本轮 astra 阻断 C1）。</p>
     *
     * <p>因此这里只回答"被采纳的事实"，而不回答"最近收到了什么"——后者由状态类自己用来判新旧。</p>
     */
    public View getProjectionView() {
        return progressState.effectiveView();
    }

    /** 空间只投影已采纳清单；查询和绘制均在取数前隔离已替换的世界。 */
    public club.heiqi.qz_architect.blueprint.interaction.ProjectionEntitySpace getProjectionEntities() {
        if (minecraft.theWorld == null || minecraft.thePlayer == null || progressWorld != minecraft.theWorld) {
            projectionEntities.clear();
        } else {
            projectionEntities.sync(minecraft.theWorld, progressState.effectiveView());
        }
        return projectionEntities.space();
    }

    public ProjectionObservationClient getProjectionObservationClient() {
        return observationClient;
    }

    /** 接收传输层解码后的逐格事实；没有这条入口就不会产生 SATISFIED。 */
    public boolean onObservationDelta(ProjectionReadout readout, ObservationDelta delta) {
        boolean accepted = observationClient.apply(readout, delta);
        if (accepted) invalidateHudContent();
        return accepted;
    }

    public boolean onObservationInvalidation(ObservationInvalidation invalidation) {
        boolean accepted = observationClient.enqueue(invalidation);
        if (accepted) invalidateHudContent();
        return accepted;
    }

    /** @return 面板操作的目标投影 id；0 表示当前没有可操作的投影 */
    public long getCurrentProjectionId() {
        return currentProjectionId;
    }

    /** @return 最近一次进度读数；无则 null */
    public RunSnapshot getPlacementProgress() {
        return progressState.reading();
    }

    /** @return 最近一次回执的定位载荷 */
    public ResultDetail getLastFailureDetail() {
        return lastFailureDetail;
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        driveBlueprintOpen();
        // 投影观测不属于编辑会话：提交/关屏后 session 为空，仍须检测断线与读数过期。
        if (minecraft.theWorld == null || minecraft.thePlayer == null
            || (progressWorld != null && minecraft.theWorld != progressWorld)) {
            progressState.clear();
            // 会话换代：上一会话排队进主线程的入站任务在执行前被丢弃，不会污染新会话的观察水位。
            BlueprintPlacementNetwork.advanceClientSession();
            long invalidatedProjection = currentProjectionId;
            currentProjectionId = 0L;
            finishBuildOperation();
            hudFocusController.invalidateProjection(invalidatedProjection);
            observationClient.reset();
            projectionEntities.clear();
            projectionBlueprintSources.clear();
            progressWorld = null;
            setIfChanged(buildProgressStage, "");
            setIfChanged(buildProgressLine, "");
            setIfChanged(buildActionSummary, "");
        } else if (progressWasStale != progressState.isStale(System.nanoTime())
            || !progressLanguage.equals(minecraft.gameSettings.language)) {
            refreshBuildProgressLine();
        }
        if (session == null) return;
        if (minecraft.theWorld != sessionWorld
            || minecraft.theWorld == null
            || minecraft.thePlayer == null
            || minecraft.theWorld.provider == null
            || minecraft.theWorld.provider.dimensionId != session.getDimension()) {
            notifyFeedback(true, "qz_architect.placement.result.world_changed");
            clearSession();
            if (minecraft.currentScreen instanceof BlueprintPlacementScreen) {
                minecraft.displayGuiScreen(null);
            }
            return;
        }
        // 上传还在推进时，"等答复"的计时让位给上传自己的节奏：否则一份大蓝图会在传完之前
        // 就被 30 秒的总超时判死，而那正是这次要修的场景。
        boolean uploading = driveUpload();
        if (!uploading && session.isSubmitExpired(System.currentTimeMillis(), SUBMIT_TIMEOUT_MILLIS)) {
            // I7：服务端可能因断线、异常被丢弃等原因永不回答；本地超时是唯一的闭环
            session.endSubmit();
            lastFailureDetail = ResultDetail.none();
            notifyFeedback(true, "qz_architect.placement.result.submit_timeout");
            refreshScreen("qz_architect.placement.result.submit_timeout");
            return;
        }
        // placementScreen 在 ESC 关屏时被置 null（刻意保留会话，见 onPlacementScreenClosed），
        // 此时 currentScreen 也是 null——若只比较两者相等，null == null 会让本分支在回到游戏后
        // 仍然每 tick 覆盖玩家视角，表现为「退出后视角被锁在蓝图中心」。故必须显式排除未在屏态。
        if (worldMode.isActive()) {
            // 世界内模式：玩家的视角由玩家自己控制（与面板模式相反，这里**不**锁视角），
            // WASD/滚轮借给蓝图，并把本 tick 的玩家移动意图清零——否则人会一边走一边推蓝图
            applyWorldModeInput();
            return;
        }
        if (placementScreen != null && minecraft.currentScreen == placementScreen
            && QzArchitectClientConfig.followPlacementCamera()) {
            CameraAngles angles = session.lookAt(
                minecraft.thePlayer.posX,
                minecraft.thePlayer.posY + minecraft.thePlayer.getEyeHeight(),
                minecraft.thePlayer.posZ);
            minecraft.thePlayer.rotationYaw = angles.getYaw();
            minecraft.thePlayer.prevRotationYaw = angles.getYaw();
            minecraft.thePlayer.rotationPitch = angles.getPitch();
            minecraft.thePlayer.prevRotationPitch = angles.getPitch();
        }
    }

    /**
     * 世界内模式<b>接管滚轮</b>：取消 Forge 鼠标事件，让原版不再把这次滚动当成快捷栏切换。
     *
     * <p><b>为什么取消就够</b>：1.7.10 的 {@code Minecraft.runTick} 在鼠标事件循环开头调用
     * {@code ForgeHooksClient.postMouseEvent()}，返回真（事件已取消）时直接 {@code continue}，
     * 原版紧随其后的 {@code Mouse.getEventDWheel()} → {@code inventory.changeCurrentItem(i)} 整段被跳过
     * （RFG 反编译源码 {@code build/rfg/srg_patched_minecraft-sources.jar} 实测该顺序）。</p>
     *
     * <p><b>为什么不再自读 {@code Mouse.getDWheel()}</b>：那是全局累积值的消费型读取（读到即清零），
     * 与事件队列无关；第 51 路审查 BLOCK-1 实测同一表达式读两次会让<b>任何方向</b>都判成 -1，
     * 且它与"滚轮切快捷栏"共用同一个全局量，无法按手势归属。事件通道下增量由 {@code event.dwheel}
     * 携带，本方法只累积，取走交给 {@link #readWheelStep()}。同族先例：Qz-Miner 的
     * {@code KeyListener#onMouseWheel} + {@code WheelChordPolicy}。</p>
     *
     * <p><b>已知风险（第 52 路 F-2，用户裁定"不刻意避让、注释标注即可"）</b>：同装的 Qz-Miner
     * 连锁手势（{@code KeyListener#onMouseWheel}）也在这条总线上用 {@code HIGHEST} 取消事件，而 Forge 的
     * {@code receiveCanceled} 默认 false ⇒ 在<b>"世界内模式 + 按住连锁键 + 滚轮"这个窄区间</b>里，
     * 两边谁赢取决于 mod 加载顺序（先注册者取消后，后者被整个跳过，且没有任何日志）。
     * 这里刻意不做避让：区间很窄（对方必须按住连锁键才触发，见其 {@code WheelChordPolicy} 的
     * {@code chainKeyPressed} 前提），而避让要么要求本仓知道别的 mod 的键位（跨 mod 耦合），
     * 要么依赖优先级语义做隐式仲裁。若实机在该区间观察到不符合预期的行为，再决定降优先级或跨 mod 仲裁。</p>
     *
     * <p>只在模式激活、会话可编辑时接管：其余情况直接返回、<b>不取消</b>，滚轮的原版语义保持不变。</p>
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onMouseWheel(MouseEvent event) {
        if (event == null) {
            return;
        }
        if (!WorldModeWheelPolicy.shouldConsume(
            event.dwheel,
            worldMode.isActive(),
            minecraft.currentScreen == null,
            minecraft.theWorld != null,
            minecraft.thePlayer != null,
            session != null,
            session != null && !session.isSubmitting())) {
            return;
        }
        event.setCanceled(true);
        wheelGesture.add(event.dwheel);
    }

    /**
     * 取走本 tick 累积的滚轮步进（-1 / 0 / +1）。
     *
     * <p>累积与清零语义都在 {@link WorldModeWheelGesture#takeStep()}：事件可能在一个 tick 内到达多次，
     * 而模式决策每 tick 只采一次输入快照，故"本 tick 有没有滚、往哪边滚"由它一次回答；
     * 同 tick 内多次滚动<b>不叠加格数</b>——20Hz 下逐格手感已经连续，叠加反而会在卡顿时跳格。</p>
     *
     * @return 归一后的滚轮步进：-1 / 0 / +1
     */
    private int readWheelStep() {
        return wheelGesture.takeStep();
    }

    /**
     * 读一次输入快照、判定并施加：位移交给会话，玩家移动按判定结果清零。
     *
     * <p><b>为什么"抑制"要做在 {@code movementInput} 上</b>：1.7.10 的玩家移动来自
     * {@code EntityPlayerSP.movementInput} 每 tick 的更新结果（{@code moveForward}/{@code moveStrafe}），
     * 把这两个分量清零即"这一 tick 不动"，松开即恢复——不必改键位、不必新增状态机，
     * 也不会残留"被禁用"的按键状态。</p>
     */
    private void applyWorldModeInput() {
        refreshWorldModeLine();
        // 玩家移动的抑制**不能**靠"tick 末尾清零字段"：EntityPlayerSP 每 tick 都会用
        // updatePlayerMoveState() 按当前按键重算，清零会被下一 tick 覆盖。改为安装装饰器，
        // 在"重算"那一步就按住移动分量（1.7.10 没有玩家输入更新事件，这是最小可行接法）。
        PlayerMovementSuppressor.install(minecraft.thePlayer);
        WorldModeController.Decision decision = worldMode.decide(new WorldModeController.Snapshot(
            minecraft.gameSettings.keyBindForward.getIsKeyPressed(),
            minecraft.gameSettings.keyBindBack.getIsKeyPressed(),
            minecraft.gameSettings.keyBindLeft.getIsKeyPressed(),
            minecraft.gameSettings.keyBindRight.getIsKeyPressed(),
            // 滚轮增量来自 Forge 鼠标事件的本 tick 累积，一次取走并归一（见 readWheelStep）
            readWheelStep(),
            minecraft.thePlayer.rotationYaw,
            minecraft.thePlayer.rotationPitch,
            minecraft.gameSettings.keyBindJump.getIsKeyPressed()));
        if (decision == null) {
            return;
        }
        // 滚轮已由 onMouseWheel 在事件层取消，原版那次 changeCurrentItem 被 postMouseEvent 的取消分支
        // 跳过——世界内滚动不再切快捷栏（第 51 路 O-4 的存量项由此关闭）；数字键仍照常切槽。
        WorldModeInputMap.Move move = decision.getMove();
        if (move != null) {
            // 三个分量恰好一个为 ±1（单轴契约），步长取模式自带值
            movePlayerSpace(move.getRight(), move.getUp(), move.getForward(), worldMode.getMoveStep());
        }
        // decision.isSuppressMovement() 为 true 时抑制已由上面安装的装饰器生效；
        // 这里不再重复写字段（那样看着像生效，实际会被下一 tick 的重算覆盖）
    }

    public boolean hasPreviewFor(WorldClient world) {
        return session != null
            && world != null
            && world == sessionWorld
            && world.provider != null
            && world.provider.dimensionId == session.getDimension();
    }

    /**
     * 幽灵预览的只读统计读数。
     *
     * <p>由 {@code BlueprintPreviewRenderer} 在扫描后投递；界面每帧读取并订阅，不反向依赖渲染器。</p>
     */
    public PlacementGhostStats getGhostStats() {
        return ghostStats;
    }

    public void publishGhostStats(PlacementGhostStats stats) {
        if (stats != null) {
            ghostStats = stats;
        }
    }

    /** @return 幽灵预览完整蓝图的 AABB（与服务端全域边界同义） */
    public RegionBounds getPreviewBounds() {
        return session == null ? null : session.scopedBounds();
    }

    public ClientPlacementSession getSession() {
        return session;
    }

    /**
     * 编辑屏障：所有会改会话状态的入口都要先过这里。
     *
     * <p><b>为什么把屏障放在业务侧</b>（第 52 路审查 F-1 ＋ 用户 2026-09-18 裁定）：此前
     * "提交中不可编辑"只表达在两处——面板按钮的禁用（UI 侧）与会话内部的异常（最后防线），
     * 两者之间是空的。世界内模式的滚轮就从这条缝里走过去，异常经 FML 事件总线重抛、
     * 最终变成客户端崩溃报告。屏障上移之后任何入口（面板、世界内模式、将来新增的交互）
     * 都走同一条判据，UI 只负责显示它。</p>
     *
     * @return 是否允许继续；false 表示已被拦下（本方法负责给出反馈）
     */
    public void setLayerOrder(int axis, boolean descending) {
        if (!requireEditableSession()) return;
        session.setLayerOrder(new club.heiqi.qz_architect.blueprint.placement.LayerOrder(axis, descending
            ? club.heiqi.qz_architect.blueprint.placement.LayerOrder.Direction.DESCENDING
            : club.heiqi.qz_architect.blueprint.placement.LayerOrder.Direction.ASCENDING));
        refreshWorldModeLine();
        refreshScreen("qz_architect.placement.status.ready");
    }

    public static String describeLayerOrder(club.heiqi.qz_architect.blueprint.placement.LayerOrder order) {
        return ClientFeedback.describe("qz_architect.placement.layer_order.value",
            new String[] { "X", "Y", "Z" }[order.getAxis()],
            ClientFeedback.describe(order.getDirection()
                == club.heiqi.qz_architect.blueprint.placement.LayerOrder.Direction.ASCENDING
                ? "qz_architect.placement.layer_order.ascending" : "qz_architect.placement.layer_order.descending"));
    }

    private boolean requireEditableSession() {
        if (session == null) {
            return false;
        }
        if (session.isEditable()) {
            return true;
        }
        // 提交中：拦下并说明原因。"点了没反应"比"明确说正在提交"难排查得多
        notifyFeedback(false, "qz_architect.placement.edit.locked");
        return false;
    }

    private boolean canStartPlacement() {
        if (minecraft.theWorld == null || minecraft.thePlayer == null || minecraft.theWorld.provider == null) {
            notifyPlayer("qz_architect.placement.result.world_changed");
            return false;
        }
        if (!minecraft.isSingleplayer()) {
            notifyPlayer("qz_architect.placement.result.owner_only");
            return false;
        }
        return true;
    }

    private void validatePlaceableStates(Blueprint blueprint, MinecraftContentRules rules) throws IOException {
        for (long cellIndex = 0; cellIndex < blueprint.getCellCount(); cellIndex++) {
            CubicCell cell = blueprint.getCell(cellIndex);
            for (int index = 0; index < CubicCell.VOLUME; index++) {
                BlueprintState state = cell.getPaletteState(cell.getPaletteId(index));
                if (!state.isEmpty() && rules.resolve(new club.heiqi.qz_architect.blueprint.model.BlueprintContent(
                    state, cell.getComponents(index))) == null) throw new IOException("Unsupported blueprint content");
            }
        }
    }

    /**
     * 把控制器级状态键推给在屏的那一个面板。
     *
     * <p>投影面板不登记到 {@code placementScreen}（它不属于放置会话），因此必须单独认一次——
     * 否则在面板里按下按钮，状态与失败在屏幕上一律无声，玩家要关屏去聊天栏才看得见。</p>
     */
    private void refreshScreen(String statusKey) {
        if (placementScreen != null) {
            placementScreen.refresh(statusKey);
            return;
        }
        ProjectionSurface surface = projectionSurface();
        if (surface != null) {
            surface.refresh(statusKey, getCurrentProjectionId(), ResultDetail.none());
        }
    }

    /** @return 当前在屏的投影操作面；没有打开时返回 null */
    private ProjectionSurface projectionSurface() {
        return minecraft.currentScreen instanceof ProjectionSurface ? (ProjectionSurface) minecraft.currentScreen : null;
    }

    private void finishBuildOperation() {
        OperationFocus operation = buildOperationFocus;
        buildOperationFocus = null;
        buildOperationRequestId = 0L;
        if (operation != null) {
            hudFocusController.finishOperation(operation);
        }
    }

    private void clearSession() {
        finishBuildOperation();
        if (worldModeOperationFocus != null) {
            hudFocusController.finishOperation(worldModeOperationFocus);
            worldModeOperationFocus = null;
        }
        // 会话结束必须一并退出世界内模式并**解除移动抑制**：否则玩家会带着"被按住的 WASD"留在世界里
        // （退世界、切维度、提交成功、回滚失败等所有清会话路径都会走到这里，是最可靠的收口点）
        worldMode.exit();
        setIfChanged(worldModeLine, "");
        PlayerMovementSuppressor.uninstall(minecraft.thePlayer);
        // 会话没了，模式的输入残值也必须一起清（第 52 路审查 F-3：此前只在退出模式那条路径清，
        // 「提交成功 / 退世界 / 切维度」这些直接清会话的路径会把残值留到下一次进入）
        wheelGesture.reset();
        pendingUpload = null;
        session = null;
        sessionWorld = null;
        placementScreen = null;
        ghostStats = PlacementGhostStats.EMPTY;
        progressState.select(currentProjectionId);
        refreshBuildProgressLine();
        lastFailureDetail = ResultDetail.none();
        // **不清投影视图与"当前投影"**：它们是服务端投影表的本地镜像，不是本地会话状态。
        // 清掉的话，刚创建成功的投影会立刻被自己忘掉，面板只能靠"视图第一项"重新猜一个目标
        // （第 53 路审查 I5：多投影并存时会猜中别人最旧的那份）。视图由服务端同步持续刷新，
        // 里面没有的投影会自动被 onProjectionView 校正掉。
    }

    /**
     * 反馈归属：界面在屏时走界面 toast，否则退回聊天栏——同一事件只出现一处。
     *
     * <p>同类工具的玩家诉求原话是「聊天在大面积覆盖层下很难读」，因此界面内事件不再只发聊天栏。</p>
     *
     * <p>玩家关掉 {@code client.showToasts} 后全部反馈都走聊天栏（包括界面在屏时）：这是「我不想要浮层提示」
     * 的显式选择，不是「只在没有界面时才用聊天栏」。开关值每次事件时现读，改了立即生效。</p>
     */
    private void notifyFeedback(boolean error, String translationKey, Object... arguments) {
        GuiScreen current = minecraft.currentScreen;
        FeedbackChannel.Kind channel = FeedbackChannel.resolve(
            QzArchitectClientConfig.showToasts(),
            current instanceof BlueprintPlacementScreen,
            current instanceof BlueprintBrowserScreen,
            current instanceof ProjectionSurface);
        if (!FeedbackChannel.reachesChat(channel)) {
            // toast 不经过聊天栏：留痕必须显式，否则玩家看到过的失败在日志里不存在（批次 152 的盲区）。
            ClientFeedback.logOnly(error, translationKey, arguments);
        }
        switch (channel) {
            case TOAST_PLACEMENT:
                ((BlueprintPlacementScreen) current).toast(error, ClientFeedback.describe(translationKey, arguments));
                return;
            case TOAST_BROWSER:
                ((BlueprintBrowserScreen) current).toast(error, ClientFeedback.describe(translationKey, arguments));
                return;
            case TOAST_PROJECTIONS:
                ((ProjectionSurface) current).toast(error, ClientFeedback.describe(translationKey, arguments));
                return;
            default:
                ClientFeedback.chat(minecraft.thePlayer, error, translationKey, arguments);
                return;
        }
    }

    private void notifyPlayer(String translationKey, Object... arguments) {
        ClientFeedback.info(minecraft.thePlayer, translationKey, arguments);
    }

}
