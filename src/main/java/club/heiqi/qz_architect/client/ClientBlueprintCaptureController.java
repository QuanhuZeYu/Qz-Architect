package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import org.lwjgl.input.Keyboard;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintNameRules;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.client.capture.AtomicBlueprintStore;
import club.heiqi.qz_architect.client.capture.CapturePreview;
import club.heiqi.qz_architect.client.capture.CapturePreviewSession;
import club.heiqi.qz_architect.client.capture.CaptureRegion;
import club.heiqi.qz_architect.client.capture.CaptureSupplyReadout;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.screen.BlueprintNameScreen;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.MinecraftWorldCaptureSource;
import club.heiqi.qz_architect.network.BlueprintCaptureNetwork.CaptureCall;
import club.heiqi.qz_architect.network.BlueprintCaptureNetwork;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyProgress;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.qz_architect.client.ui.ClientState;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ChunkProviderClient;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.world.chunk.Chunk;

/** 客户端选区与捕获生命周期；服务端下载结果的原子保存独立于客户端线程。 */
public final class ClientBlueprintCaptureController {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT)
        .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter
        .ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT)
        .withZone(ZoneOffset.UTC);

    /** 单后台写入、最多等待一份；已受理的原子写不因选区取消而中断。空闲后线程自行退出。 */
    private static final ThreadPoolExecutor CAPTURE_SAVE_IO = new ThreadPoolExecutor(
        0, 1, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(1), runnable -> {
            Thread thread = new Thread(runnable, "Qz-Architect capture saver");
            thread.setDaemon(true);
            return thread;
        });

    private final Minecraft minecraft;
    private HudFocusController hudFocusController;
    /**
     * 唯一的捕获键：按一次设第一角 → 再按进入预览（设第二角）→ 再按保存；潜行 + 同键取消。
     *
     * <p>Q1 裁定「三键合并为一键」：绑定数从 3 降到 1 是冲突面最小的形态。</p>
     *
     * <p><b>默认不绑定</b>（2026-09-16 用户裁定）：GTNH 键位表拥挤，任何默认键都可能与整合包冲突，
     * 交给玩家自己在「选项 → 控制 → Qz Architect」里指定。代价是「装完就有入口」不能靠热键达成，
     * 因此入口由两条不依赖键位的路径兜底：建筑师工具物品（右键，可合成）与进入世界时的一次性提示
     * （见 {@link #announceOnce()}，未绑定时给专门的改键指引）。</p>
     */
    private static final KeyBinding ADVANCE_KEY = new KeyBinding(
        "key.qz_architect.capture.advance",
        Keyboard.KEY_NONE,
        "key.categories.qz_architect");
    private static boolean advanceKeyRegistered;
    private final KeyBinding advanceKey = ADVANCE_KEY;
    private boolean closed;
    private String statusKey;
    private Object[] statusArguments = new Object[0];
    private SupplyProgress lastSupplyProgress;
    private final AtomicBlueprintStore store;
    /** 捕获过程状态行（HUD 用）：空串表示没有进行中的选区，HUD 随之隐藏。 */
    private final ClientState<String> statusLine = ClientState.create("");
    private boolean captureHudActive;
    private final ClientState<HudContentModel.State> captureHudState = ClientState.create(HudContentModel.State.RUNNING);
    /**
     * 服务端供给读数行（HUD 用）：空串表示没有读数，HUD 的那一段随之隐藏。
     *
     * <p>与 {@link #statusLine} 分开两条信号，是因为两者的写入者与生命周期都不同：状态行由本控制器
     * 在状态迁移点写，供给读数由服务端每秒推来的观测帧写。合成一条会让「提交后选区已清、下载还没开始」
     * 那段时间（正是最长的供给阶段）没有地方放读数。</p>
     */
    private final ClientState<String> supplyLine = ClientState.create("");

    private WorldClient selectionWorld;
    /** 选区代际只在客户端线程换代；完成通知不得清理取消后重新创建的草稿。 */
    private Object selectionToken = new Object();
    /** 非空即正在保存，和网络下载的 pendingCapture 是相邻且互斥的阶段。 */
    private PendingCaptureSave pendingSave;
    private int selectionDimension;
    private int firstX;
    private int firstY;
    private int firstZ;
    private final CapturePreviewSession previewSession = new CapturePreviewSession();
    private boolean advanceKeyWasPressed;
    private long nextRequestId = 1L;
    private long pendingRequestId;
    private CaptureCall pendingCapture;
    /** 本次捕获的提交时刻（客户端时钟）：供给读数的「预计剩余」据它算已耗时。 */
    private long pendingSubmittedAtMillis;
    private CaptureIdentity pendingIdentity;
    private WorldClient pendingWorld;
    private club.heiqi.qz_architect.integration.minecraft.CaptureRecoveryInspector localRecovery;
    private WorldClient localRecoveryWorld;
    private Path localRecoveryPath;
    private boolean localRecoveryFinishing;
    private boolean localRecoveryInterrupted;
    private boolean localRecoveryFailed;
    private int pendingDimension;

    public ClientBlueprintCaptureController(Minecraft minecraft) {
        this.minecraft = Objects.requireNonNull(minecraft, "minecraft");
        store = new AtomicBlueprintStore(minecraft.mcDataDir);
    }

    public void attachHudFocusController(HudFocusController controller) {
        hudFocusController = controller;
    }

    public String getAdvanceKeyName() {
        return keyName();
    }

    public int getAdvanceKeyCode() { return advanceKey.getKeyCode(); }

    public void register() {
        closed = false;
        if (!advanceKeyRegistered) {
            ClientRegistry.registerKeyBinding(ADVANCE_KEY);
            advanceKeyRegistered = true;
        }
        FMLCommonHandler.instance().bus().register(this);
    }

    public void unregister() {
        closed = true;
        try {
            clearPendingCapture(true);
            if (localRecovery != null) {
                try { localRecovery.close(); } catch (IOException failure) {
                    throw new IllegalStateException("捕获恢复资源尚未关闭", failure);
                }
                localRecovery = null;
            }
        } finally {
            clearSelection();
            FMLCommonHandler.instance().bus().unregister(this);
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (closed || event.phase != TickEvent.Phase.END) {
            return;
        }

        WorldClient world = minecraft.theWorld;
        advanceLocalRecovery(world);
        if (selectionWorld != null
            && (selectionWorld != world || world == null || selectionDimension != world.provider.dimensionId)) {
            clearSelection();
        }

        boolean pressed = advanceKey.getIsKeyPressed();
        boolean advanceEdge = pressed && !advanceKeyWasPressed;
        advanceKeyWasPressed = pressed;

        if (world == null || minecraft.thePlayer == null) {
            return;
        }
        announceOnce();
        if (minecraft.currentScreen != null || !advanceEdge) {
            return;
        }
        // 潜行 + 捕获键 = 唯一的中止入口，取代原先「第一角键在预览态兼任取消」的双义键位。
        if (minecraft.thePlayer.isSneaking()) {
            cancelSelection();
        } else {
            advanceCapture(world);
        }
    }

    /**
     * 建筑师工具瞄准方块时的入口（153 方案 A）：与捕获键**共用同一套状态机**——潜行 = 取消，否则推进。
     *
     * <p>键位从此只是快捷方式，工具才是入口。约束与键位路径一致：不在世界里、界面在屏时都不参与，
     * 免得在界面里误触选区。归属（世界内放置模式优先）由 {@code ArchitectToolIntent} 判定后再进到这里。</p>
     */
    public void advanceFromTool(WorldClient world) {
        if (world == null || minecraft.thePlayer == null || minecraft.currentScreen != null) {
            return;
        }
        if (minecraft.thePlayer.isSneaking()) {
            cancelSelection();
        } else {
            advanceCapture(world);
        }
    }

    /** 单键状态机：无选区 → 设第一角；已有第一角 → 进入预览；预览中 → 确认保存。 */
    private void advanceCapture(WorldClient world) {
        if (pendingSave != null) { notifyPlayer("qz_architect.capture.server_pending"); return; }
        if (localRecovery != null) { notifyPlayer("qz_architect.capture.recovery_checking"); return; }
        if (previewSession.isActive()) {
            confirmPreview(world);
            return;
        }
        if (selectionWorld == null) {
            setFirstCorner(world);
            return;
        }
        enterPreview(world);
    }

    /** 潜行 + 捕获键：取消预览或清除已设的第一角。 */
    private void cancelSelection() {
        if (localRecovery != null) {
            localRecoveryInterrupted = true; localRecoveryFinishing = true; localRecoveryFailed = false;
            return;
        }
        if (previewSession.isActive()) {
            cancelPreview();
            return;
        }
        if (selectionWorld != null) {
            clearSelection();
            notifyPlayer("qz_architect.capture.selection_cleared");
        } else if (captureHudActive) {
            clearSelection();
        }
    }

    /**
     * 一次性可发现性提示（真正只提示一次，跨启动持久化）。
     *
     * <p>Q1 的兜底可发现性：装完模组不按任何键，也要知道「模组装上了、当前键是哪个、在哪改」。</p>
     *
     * <p>标记落在客户端偏好文件 {@code client.welcomeShown}（配置界面层 Q8 的产物），因此不再像本批之前那样
     * 「每次启动提示一次」。写盘失败只让下次启动再提示一次：调用点在 tick 内，{@code markWelcomeShown} 内部
     * 吞掉异常并先把进程内快照置为已提示，同一会话不会重复刷屏。玩家想再看一次时，在配置页取消勾选该键即可。</p>
     */
    private void announceOnce() {
        if (QzArchitectClientConfig.welcomeShown()) {
            return;
        }
        QzArchitectClientConfig.markWelcomeShown();
        int keyCode = advanceKey.getKeyCode();
        if (keyCode == Keyboard.KEY_NONE) {
            notifyPlayer("qz_architect.capture.welcome_unbound");
            return;
        }
        notifyPlayer("qz_architect.capture.welcome", keyName());
    }

    /**
     * 捕获过程状态行（只读）。
     *
     * <p>HUD 是纯展示层，状态文本由本控制器在状态迁移点写入，读侧不做任何推断。</p>
     */
    public ReadableSignal<String> getStatusLine() {
        return statusLine;
    }

    public HudContentModel buildHudContentSnapshot() {
        String status = statusLine.get();
        HudContentModel.State state = captureHudState.get();
        return HudContentModel.builder().kind(HudContentModel.Kind.CAPTURE).state(state)
            .title(ClientFeedback.describe("qz_architect.hud.task.capture"))
            .detail(status).progressText(supplyLine.get())
            .blocker(state == HudContentModel.State.FAILED ? status : "")
            .visible(status != null && !status.trim().isEmpty()).build();
    }

    /**
     * 服务端供给读数行（只读，HUD 消费）。
     *
     * @return 读数行信号；空串表示没有读数
     */
    public ReadableSignal<String> getSupplyLine() {
        return supplyLine;
    }

    /**
     * 服务端推来的供给读数（S2C realtime，可丢弃）。
     *
     * <p><b>只接受本次作业的帧</b>：{@code requestId} 对不上就丢弃——上一次捕获的迟到帧会把「已读 4096/4096」
     * 画到新一次捕获的 HUD 上，而 realtime 通道本身允许乱序与丢弃（这正是它便宜的原因）。</p>
     *
     * <p>预计剩余按「本控制器记下的提交时刻」算，不用帧里的时间戳：服务端时钟与客户端时钟不保证同源，
     * 而提交时刻是本机自己记的，不受时钟漂移影响。</p>
     *
     * <p><b>本地化走 {@link ClientFeedback#describe}</b>而不是直接 {@code I18n::format}：后者在语言表
     * 不可用时抛 NPE（1.7.10 的 {@code I18n.format} 直接解引用 {@code i18nLocale}），而本方法是 FML 事件
     * 派发链上的一环——网络层经 {@code runOnMainThread} 落到客户端主线程，调用它的 tick 监听挂在
     * {@code FMLCommonHandler} 总线上，而 1.7.10 的 {@code EventBus.post} 是「记录后重新抛出」，一次文案
     * 失败会打断<b>该 tick 的后续监听者</b>（第 79 路 F79-3 实测 NPE 从 {@code CaptureSupplyReadout.line}
     * 直接逃出）。{@code describe} 的契约是「永不为 null 的非空文本」：本地化不可用时降级成「语言键 + 参数」，
     * 读数照样能显示数字。观测帧的缺失不得改变业务结论，也不得影响别的模组。</p>
     *
     * @param progress 供给进度
     */
    public void onSupplyProgress(SupplyProgress progress) {
        if (closed || progress == null || pendingCapture == null || progress.getRequestId() != pendingRequestId) {
            return;
        }
        if (pendingSubmittedAtMillis == 0L) {
            // 没有提交时刻就没有已耗时，「预计剩余」会算成一个荒谬的大数；宁可整段不给
            return;
        }
        try {
            lastSupplyProgress = progress;
            setSupplyLine(CaptureSupplyReadout.line(
                progress, System.currentTimeMillis() - pendingSubmittedAtMillis, ClientFeedback::describe));
        } catch (RuntimeException failure) {
            // describe 的契约已是「永不抛」，所以这条分支目前走不到（第 80 路 M11 实测：删掉它全仓零反应）。
            // 保留它是因为这里是 tick 派发链上的最后一跳：将来任何一处新加的逻辑（换格式化实现、
            // 读进度时顺手算点别的）一旦会抛，异常就会经 EventBus.post 打断该 tick 的后续监听者。
            // 这是**边界防御**，不是可达路径——如实标注，免得后来者以为它已被覆盖。
            QzArchitect.LOG.warn("Discarding capture supply readout for request " + progress.getRequestId(), failure);
        }
    }

    public boolean hasPreviewFor(WorldClient world) {
        return previewSession.isActive()
            && world != null
            && world.provider != null
            && previewSession.getPreview().belongsTo(world, world.provider.dimensionId);
    }

    public CaptureRegion getPreviewRegion() {
        return previewSession.getPreview() == null ? null : previewSession.getPreview().getRegion();
    }

    private void setFirstCorner(WorldClient world) {
        MovingObjectPosition hit = targetedBlock();
        if (hit == null) {
            notifyPlayer("qz_architect.capture.no_target");
            return;
        }
        if (hudFocusController != null) {
            hudFocusController.beginOperation(OperationFocus.capture(0L));
        }
        selectionToken = new Object();
        selectionWorld = world;
        selectionDimension = world.provider.dimensionId;
        firstX = hit.blockX;
        firstY = hit.blockY;
        firstZ = hit.blockZ;
        previewSession.clear();
        notifyPlayer("qz_architect.capture.first_set", firstX, firstY, firstZ);
        captureHudState.set(HudContentModel.State.RUNNING);
        setStatusKey("qz_architect.hud.corner1", firstX, firstY, firstZ, keyName());
    }

    private void enterPreview(WorldClient world) {
        if (selectionWorld == null) {
            notifyPlayer("qz_architect.capture.first_missing");
            return;
        }
        if (selectionWorld != world || selectionDimension != world.provider.dimensionId) {
            clearSelection();
            notifyPlayer("qz_architect.capture.world_changed");
            return;
        }

        MovingObjectPosition hit = targetedBlock();
        if (hit == null) {
            notifyPlayer("qz_architect.capture.no_target");
            return;
        }

        try {
            CaptureRegion region = CaptureRegion.between(
                firstX,
                firstY,
                firstZ,
                hit.blockX,
                hit.blockY,
                hit.blockZ);
            previewSession.begin(new CapturePreview(world, world.provider.dimensionId, region));
            notifyPlayer("qz_architect.capture.preview_ready", region.sizeX(), region.sizeY(), region.sizeZ());
            captureHudState.set(HudContentModel.State.RUNNING);
            setStatusKey("qz_architect.hud.preview", region.sizeX(), region.sizeY(), region.sizeZ(), keyName(), keyName());
            return;
        } catch (RuntimeException failure) {
            setStatus("");
            QzArchitect.LOG.error("Could not create blueprint capture preview", failure);
            notifyPlayer("qz_architect.capture.failed");
        }
    }

    // 创建与放置解耦（2026-09-19 用户裁定：巨构不设上限）。这里此前按「放置解码策略 + 可发送字节上限」
    // 预检选区（CaptureSelectionLimits），理由是「放不下的蓝图别白采样」。裁定后该理由不再成立：蓝图能建、
    // 能存、能按 id 下载，能不能放置由放置受理按它自己的预算回答，因此创建侧不再有任何尺寸 / 单元 / 字节预检
    // （服务端生成侧与入库侧本来也不设上限，已核）。放置侧保护未被削弱：ServerProjectionRegistry 仍按
    // decodePolicy 拒绝超限档案（BLUEPRINT_TOO_LARGE）。


    private void confirmPreview(final WorldClient world) {
        CapturePreview currentPreview = previewSession.getPreview();
        if (currentPreview == null) {
            return;
        }
        if (!currentPreview.belongsTo(world, world.provider.dimensionId)) {
            clearSelection();
            notifyPlayer("qz_architect.capture.world_changed");
            return;
        }
        final CaptureRegion region = currentPreview.getRegion();
        final int dimension = world.provider.dimensionId;

        if (pendingCapture != null || pendingSave != null) {
            notifyPlayer("qz_architect.capture.server_pending");
            return;
        }
        final CaptureIdentity identity = CaptureIdentity.create();
        final String defaultName = BlueprintNameRules.defaultName(identity.displayTime);
        if (hudFocusController != null) hudFocusController.beginOperation(OperationFocus.capture(0L));
        captureHudState.set(HudContentModel.State.RUNNING);
        setStatusKey("qz_architect.hud.saving");
        ArchitectClientRuntime.post(new Runnable() {

            @Override
            public void run() {
                if (closed || minecraft.currentScreen != null) {
                    return;
                }
                minecraft.displayGuiScreen(new BlueprintNameScreen(
                    null,
                    defaultName,
                    ClientFeedback.describe("qz_architect.name.use_default"),
                    new BlueprintNameScreen.NameCallback() {

                        @Override
                        public void onConfirm(String name) {
                            dispatchNamedCapture(world, region, dimension, identity, name);
                        }

                        @Override
                        public void onSkip() {
                            dispatchNamedCapture(world, region, dimension, identity, defaultName);
                        }
                    }));
            }
        });
    }

    private void captureLocally(
        final WorldClient world,
        final CaptureRegion region,
        CaptureIdentity identity,
        String name) {
        if (localRecovery != null) {
            notifyPlayer("qz_architect.capture.recovery_checking");
            return;
        }
        Path saved;
        MinecraftContentRules rules;
        try {
            if (!allChunksLoaded(world, region)) {
                setCaptureFailure("qz_architect.capture.chunk_unloaded");
                notifyPlayer("qz_architect.capture.chunk_unloaded");
                return;
            }

            final BlueprintHeader header = new BlueprintHeader(
                new ContentId(QzArchitect.MODID, "capture/" + identity.token),
                name,
                region.sizeX(),
                region.sizeY(),
                region.sizeZ(),
                originX(region),
                originY(region),
                originZ(region));
            // 与服务端共用同一个平台实现；坐标仍用带区域范围检查的 region 版本（两端语义有意不同）
            rules = MinecraftContributions.current();
            MinecraftWorldCaptureSource captureSource = new MinecraftWorldCaptureSource(
                world,
                rules,
                new MinecraftWorldCaptureSource.LocalToWorld() {

                    @Override
                    public int x(long localX) {
                        return region.worldX(localX);
                    }

                    @Override
                    public int y(long localY) {
                        return region.worldY(localY);
                    }

                    @Override
                    public int z(long localZ) {
                        return region.worldZ(localZ);
                    }
                });
            CellSource source = new DenseBlueprintCellSource(header, captureSource, rules.policy());
            saved = store.save(header, source::getCell, "capture-" + identity.token);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Blueprint capture failed", failure);
            setCaptureFailure("qz_architect.capture.failed");
            notifyPlayer("qz_architect.capture.failed");
            return;
        } catch (LinkageError failure) {
            QzArchitect.LOG.error("Blueprint capture failed due to an incompatible block implementation", failure);
            setCaptureFailure("qz_architect.capture.failed");
            notifyPlayer("qz_architect.capture.failed");
            return;
        }
        previewSession.confirm();
        clearSelection();
        beginLocalRecovery(saved, rules, world);
    }

    /** 文件已经原子保存；检查只借用存储，不再次调用活世界来源。检查中断也保留已保存观察。 */
    private void beginLocalRecovery(Path saved, MinecraftContentRules rules, WorldClient world) {
        try {
            localRecovery = club.heiqi.qz_architect.integration.minecraft.CaptureRecoveryInspector.open(
                saved, new byte[0], rules,
                club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWarnings.MAX_SAMPLES);
            localRecoveryWorld = world; localRecoveryPath = saved;
            localRecoveryFinishing = false; localRecoveryInterrupted = false; localRecoveryFailed = false;
            setStatusKey("qz_architect.capture.recovery_checking");
        } catch (IOException | RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Could not inspect saved capture", failure);
            setCaptureFailure("qz_architect.capture.recovery_unchecked");
            notifyPlayer("qz_architect.capture.saved", relativeDisplayPath(saved));
            notifyPlayer("qz_architect.capture.recovery_unchecked");
        }
    }

    private void advanceLocalRecovery(WorldClient world) {
        if (localRecovery == null) return;
        if (world != localRecoveryWorld || minecraft.thePlayer == null) {
            localRecoveryInterrupted = true; localRecoveryFinishing = true;
        }
        if (!localRecoveryFinishing) {
            long deadline = System.nanoTime()
                + club.heiqi.qz_architect.integration.ServerPlacementConfig.getPlacementBudgetNanos();
            try {
                localRecovery.advance(() -> System.nanoTime() - deadline < 0L);
                localRecoveryFinishing = localRecovery.isComplete();
            } catch (IOException | RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("Saved capture recovery inspection failed", failure);
                localRecoveryFailed = true;
                localRecoveryInterrupted = true; localRecoveryFinishing = true;
            }
        }
        if (!localRecoveryFinishing) return;
        try {
            localRecovery.close();
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not release capture inspection; retaining cleanup responsibility", failure);
            localRecoveryFailed = true;
            setCaptureFailure("qz_architect.capture.recovery_unchecked");
            return;
        }
        long affected = localRecovery.affectedPositions();
        for (club.heiqi.qz_architect.blueprint.placement.PlacementDiagnostic diagnostic : localRecovery.diagnostics()) {
            QzArchitect.LOG.warn(diagnostic.toString());
        }
        Path saved = localRecoveryPath;
        boolean notify = world == localRecoveryWorld && minecraft.thePlayer != null;
        localRecovery = null; localRecoveryWorld = null; localRecoveryPath = null;
        if (localRecoveryFailed && notify) setCaptureFailure("qz_architect.capture.recovery_unchecked");
        else setStatus("");
        if (notify) {
            notifyPlayer("qz_architect.capture.saved", relativeDisplayPath(saved));
            if (localRecoveryInterrupted) notifyPlayer("qz_architect.capture.recovery_unchecked");
            else if (affected > 0) notifyPlayer("qz_architect.capture.recovery_incomplete", affected);
        }
    }

    /**
     * 第一角在选区内的局部 X，即「放置原点」的 X。
     *
     * <p>原点语义（用户 2026-09-17 裁定）：蓝图希望以自身哪个格子对齐到放置锚点。第一角是捕获者
     * 亲手指定的参考点（另一角只是拉出的范围），因此它天然就是意图锚点；把它记进蓝图后，
     * 放置时默认对齐「视线前方 3 格 / 指向的方块」才不会每次都落在 AABB 的角上。</p>
     *
     * <p><b>反向拉出也成立</b>：{@link CaptureRegion#between} 对两角取 min/max 归一化，而第一角的
     * 局部坐标恒为 {@code first − min ∈ [0, size)}（第一角必落在 AABB 的某一角），因此无论用户先点哪一角、
     * 另一个角往哪个方向拉，这里都得到合法原点；不需要任何夹取（{@link CaptureRegion#worldX(long)}
     * 反而是越界即抛的实现）。</p>
     */
    private long originX(CaptureRegion region) {
        return (long) firstX - region.minX();
    }

    /** 第一角在选区内的局部 Y，即放置原点的 Y（见 {@link #originX}）。 */
    private long originY(CaptureRegion region) {
        return (long) firstY - region.minY();
    }

    /** 第一角在选区内的局部 Z，即放置原点的 Z（见 {@link #originX}）。 */
    private long originZ(CaptureRegion region) {
        return (long) firstZ - region.minZ();
    }

    private void requestServerCapture(WorldClient world, CaptureRegion region, CaptureIdentity identity, String name) {
        long requestId = nextRequestId++;
        if (requestId <= 0) {
            nextRequestId = 2L;
            requestId = 1L;
        }
        final long submittedRequestId = requestId;
        pendingRequestId = requestId;
        pendingSubmittedAtMillis = System.currentTimeMillis();
        pendingIdentity = identity;
        pendingWorld = world;
        pendingDimension = world.provider.dimensionId;
        try {
            pendingCapture = BlueprintCaptureNetwork.request(
                new BlueprintCaptureProtocol.Request(
                    requestId,
                    pendingDimension,
                    region.minX(),
                    region.minY(),
                    region.minZ(),
                    region.maxX(),
                    region.maxY(),
                    region.maxZ(),
                    QzArchitect.MODID + ":capture/" + identity.token,
                    name,
                    originX(region),
                    originY(region),
                    originZ(region)),
                // S7-3/S7-4：接收侧暂存会话落在游戏目录下，断线续收据此重建进度
                Minecraft.getMinecraft().mcDataDir,
                // 下载进度写进 HUD 状态行：同一行在选区阶段显示角点 / 预览提示，而捕获已提交、选区已清，
                // 这条状态行正是「后台还在做什么」的显示面（消费者是现成的 CaptureStatusHud）
                new BlueprintCaptureNetwork.Progress() {

                    @Override
                    public void progress(String blueprintId, int received, int total) {
                        if (!closed && submittedRequestId == pendingRequestId) {
                            setStatusKey("qz_architect.hud.downloading", received, total);
                        }
                    }
                },
                new BlueprintCaptureNetwork.Completion() {

                    @Override
                    public void complete(
                        long completedRequestId,
                        Status status,
                        ResultDetail detail,
                        byte[] qzbp,
                        Throwable failure) {
                        onServerCaptureResult(completedRequestId, status, detail, qzbp, failure);
                    }
                });
            notifyPlayer("qz_architect.capture.server_pending");
        } catch (RuntimeException failure) {
            clearPendingCapture(false);
            QzArchitect.LOG.error("Could not request server-authoritative blueprint capture "
                + submittedRequestId, failure);
            setCaptureFailure("qz_architect.capture.server_failed");
            notifyPlayer("qz_architect.capture.server_failed");
        }
    }

    private void onServerCaptureResult(
        long requestId,
        Status status,
        ResultDetail detail,
        byte[] qzbp,
        Throwable failure) {
        if (closed || requestId != pendingRequestId) {
            return;
        }
        CaptureIdentity identity = pendingIdentity;
        WorldClient requestedWorld = pendingWorld;
        int requestedDimension = pendingDimension;
        clearPendingCapture(false);
        // 下载结束只清供给读数；失败保留任务与选区，成功保存后才释放捕获关注。
        setSupplyLine("");
        if (failure != null || status != Status.SUCCESS || qzbp == null) {
            if (failure != null) {
                QzArchitect.LOG.warn("Server-authoritative blueprint capture request " + requestId + " failed", failure);
            } else {
                QzArchitect.LOG.warn("Server-authoritative blueprint capture request {} returned {}",
                    Long.valueOf(requestId), status);
            }
            setCaptureFailure(CaptureFailureText.messageKey(status),
                detail != null && detail.getKind() == ResultDetail.Kind.POSITION
                    ? new Object[] { detail.getX(), detail.getY(), detail.getZ() } : new Object[0]);
            notifyCaptureFailure(status, detail);
            return;
        }
        CapturePreview preview = previewSession.getPreview();
        if (identity == null
            || requestedWorld == null
            || minecraft.theWorld != requestedWorld
            || requestedWorld.provider == null
            || requestedWorld.provider.dimensionId != requestedDimension
            || preview == null
            || !preview.belongsTo(requestedWorld, requestedDimension)) {
            clearSelection();
            notifyPlayer("qz_architect.capture.world_changed");
            return;
        }
        PendingCaptureSave save = new PendingCaptureSave(selectionToken, requestedWorld, requestedDimension, preview);
        pendingSave = save;
        captureHudState.set(HudContentModel.State.RUNNING);
        setStatusKey("qz_architect.hud.saving");
        // 下载交付的独占字节与稳定文件名移交后台；大数组复制和 fsync 都由 AtomicBlueprintStore 在后台完成。
        AtomicBlueprintStore destination = store;
        String fileStem = "capture-" + identity.token;
        BiConsumer<Path, Throwable> completion = (saved, saveFailure) -> completeCaptureSave(save, saved, saveFailure);
        try {
            CAPTURE_SAVE_IO.execute(() -> persistDownloadedCapture(destination, qzbp, fileStem, completion));
        } catch (RuntimeException rejected) {
            pendingSave = null;
            QzArchitect.LOG.error("Could not accept server-authoritative blueprint capture save", rejected);
            setCaptureFailure("qz_architect.capture.failed");
            notifyPlayer("qz_architect.capture.failed");
        }
    }

    /** 后台仅接文件存储、独占字节和文件名；不读取控制器、世界、预览或 Signal。 */
    private static void persistDownloadedCapture(AtomicBlueprintStore destination, byte[] bytes, String fileStem,
            BiConsumer<Path, Throwable> completion) {
        Path saved = null;
        Throwable failure = null;
        try { saved = destination.saveBytes(bytes, fileStem); }
        catch (IOException | RuntimeException saveFailure) { failure = saveFailure; }
        final Path completedPath = saved;
        final Throwable completedFailure = failure;
        ArchitectClientRuntime.postCompletion(() -> completion.accept(completedPath, completedFailure));
    }

    /** 只有原选区仍然有效时消费完成结果；失效只丢弃 UI 后果，不撤销已受理的原子保存。 */
    private void completeCaptureSave(PendingCaptureSave save, Path saved, Throwable failure) {
        if (pendingSave != save) return;
        pendingSave = null;
        if (closed || selectionToken != save.selectionToken || selectionWorld != save.world
            || minecraft.theWorld != save.world || save.world.provider == null
            || save.world.provider.dimensionId != save.dimension || selectionDimension != save.dimension
            || previewSession.getPreview() != save.preview || !save.preview.belongsTo(save.world, save.dimension)) return;
        if (failure != null) {
            QzArchitect.LOG.error("Could not save server-authoritative blueprint capture", failure);
            setCaptureFailure("qz_architect.capture.failed");
            notifyPlayer("qz_architect.capture.failed");
            return;
        }
        previewSession.confirm();
        clearSelection();
        notifyPlayer("qz_architect.capture.saved", relativeDisplayPath(saved));
    }

    /**
     * 服务端拒绝时按<b>原因</b>出文案，而不是一律「失败了请重试」。
     *
     * <p>实机那次 501×93×501 捕获失败，聊天栏只有通用文案、精确状态码只进了客户端 WARN 日志，
     * 只能靠翻日志才知道是 {@code CHUNK_UNLOADED}。细分原因 + 区块坐标是裁定 ③
     * 「需要报告失败和原因，追踪它」的落点。</p>
     */
    private void notifyCaptureFailure(Status status, ResultDetail detail) {
        String key = CaptureFailureText.messageKey(status);
        if (detail != null && detail.getKind() == ResultDetail.Kind.POSITION) {
            notifyPlayer(key,
                Integer.valueOf(detail.getX()), Integer.valueOf(detail.getY()), Integer.valueOf(detail.getZ()));
        } else {
            notifyPlayer(key);
        }
    }

    private void dispatchNamedCapture(
        WorldClient world,
        CaptureRegion region,
        int dimension,
        CaptureIdentity identity,
        String name) {
        if (closed) return;
        if (pendingCapture != null || pendingSave != null) {
            notifyPlayer("qz_architect.capture.server_pending");
            return;
        }
        CapturePreview preview = previewSession.getPreview();
        if (preview == null
            || world == null
            || minecraft.theWorld != world
            || world.provider == null
            || world.provider.dimensionId != dimension
            || !preview.belongsTo(world, dimension)) {
            clearSelection();
            notifyPlayer("qz_architect.capture.world_changed");
            return;
        }
        if (minecraft.isSingleplayer()) {
            requestServerCapture(world, region, identity, name);
        } else {
            notifyPlayer("qz_architect.capture.client_fallback");
            captureLocally(world, region, identity, name);
        }
    }

    private MovingObjectPosition targetedBlock() {
        MovingObjectPosition hit = minecraft.objectMouseOver;
        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            return null;
        }
        return hit;
    }

    private static boolean allChunksLoaded(WorldClient world, CaptureRegion region) {
        if (world.getChunkProvider() == null || world.getChunkProvider().getClass() != ChunkProviderClient.class) {
            return false;
        }
        ChunkProviderClient provider = (ChunkProviderClient) world.getChunkProvider();
        for (long chunkX = region.minChunkX(); chunkX <= region.maxChunkX(); chunkX++) {
            for (long chunkZ = region.minChunkZ(); chunkZ <= region.maxChunkZ(); chunkZ++) {
                // 先 chunkExists 再取：provideChunk 在缺失时会**创建**一个空 chunk 并写进 chunkMapping，
                // 于是「校验选区是否已加载」这个只读判断会顺手污染客户端的区块表。
                if (!provider.chunkExists((int) chunkX, (int) chunkZ)) {
                    return false;
                }
                Chunk chunk = provider.provideChunk((int) chunkX, (int) chunkZ);
                if (chunk == null
                    || chunk.isEmpty()
                    || !chunk.isChunkLoaded
                    || !chunk.isAtLocation((int) chunkX, (int) chunkZ)) {
                    return false;
                }
            }
        }
        return true;
    }

    private String relativeDisplayPath(Path saved) {
        Path gameDirectory = minecraft.mcDataDir.toPath().toAbsolutePath().normalize();
        Path normalized = saved.toAbsolutePath().normalize();
        if (normalized.startsWith(gameDirectory)) {
            return gameDirectory.relativize(normalized).toString().replace('\\', '/');
        }
        return normalized.toString();
    }

    private void notifyPlayer(String translationKey, Object... arguments) {
        ClientFeedback.info(minecraft.thePlayer, translationKey, arguments);
    }

    private void clearSelection() {
        selectionToken = new Object();
        if (hudFocusController != null) {
            hudFocusController.finishOperation(OperationFocus.capture(0L));
        }
        clearPendingCapture(true);
        selectionWorld = null;
        previewSession.clear();
        setStatus("");
        setSupplyLine("");
    }

    /**
     * 角点状态行：模板 {@code qz_architect.hud.corner1} 有 4 个占位符，实参必须也是 4 个。
     *
     * <p><b>为什么抽成包内可见的静态方法</b>：文案与实参的配对是「玩家看到什么」的唯一来源，
     * 而它此前只能靠实机点一次捕获键才走得到。抽出来之后，用例可以用真实语言表逐字符断言渲染结果
     * ——第 81 路 F81-2 的坏文案（模板 5 个占位符只给 4 个实参 ⇒ 屏上显示
     * {@code Format error: 预览 %s x %s …}）就是这么漏掉的：它既没有日志，也没有用例变红。</p>
     *
     * @param x       第一角世界坐标 X
     * @param y       第一角世界坐标 Y
     * @param z       第一角世界坐标 Z
     * @param keyName 捕获键的显示名
     * @return 状态行文本
     */
    static String cornerLine(int x, int y, int z, String keyName) {
        return ClientFeedback.describe(
            "qz_architect.hud.corner1",
            Integer.valueOf(x),
            Integer.valueOf(y),
            Integer.valueOf(z),
            keyName);
    }

    /**
     * 预览状态行：模板 {@code qz_architect.hud.preview} 有 <b>5</b> 个占位符
     * （「预览 %s x %s x %s · 再按 %s 保存 / 潜行 + %s 取消」），实参必须也是 5 个。
     *
     * <p>第 81 路 F81-2 实测的正是这里：此前只传 4 个（少一个键名），
     * {@code String.format} 抛 {@code MissingFormatArgumentException} 后被
     * {@code Locale.formatMessage} 吞成 {@code "Format error: " + 模板} 并当作正常文本返回——
     * 玩家进入预览看到的就是那行坏文案。</p>
     *
     * @param sizeX   选区 X 尺寸
     * @param sizeY   选区 Y 尺寸
     * @param sizeZ   选区 Z 尺寸
     * @param keyName 捕获键的显示名（保存与取消两处各用一次）
     * @return 状态行文本
     */
    static String previewLine(long sizeX, long sizeY, long sizeZ, String keyName) {
        return ClientFeedback.describe(
            "qz_architect.hud.preview",
            Long.valueOf(sizeX),
            Long.valueOf(sizeY),
            Long.valueOf(sizeZ),
            keyName,
            keyName);
    }

    /** 捕获键在界面上的显示名；未绑定时给明确文案而不是空白。 */
    private String keyName() {
        int keyCode = advanceKey.getKeyCode();
        if (keyCode == Keyboard.KEY_NONE) {
            return ClientFeedback.describe("qz_architect.hud.key_unbound");
        }
        return ClientKeyNames.name(advanceKey);
    }

    private void setCaptureFailure(String key, Object... arguments) {
        captureHudState.set(HudContentModel.State.FAILED);
        setStatusKey(key, arguments);
    }

    private void setStatusKey(String key, Object... arguments) {
        statusKey = key;
        statusArguments = arguments;
        writeStatus(ClientFeedback.describe(key, arguments));
    }

    /** 文案意图随环境代际重算；不从旧译文猜测业务阶段。 */
    public void refreshHudText() {
        if (statusKey != null) {
            if ("qz_architect.hud.corner1".equals(statusKey)) statusArguments[3] = keyName();
            if ("qz_architect.hud.preview".equals(statusKey)) {
                statusArguments[3] = keyName(); statusArguments[4] = keyName();
            }
            writeStatus(ClientFeedback.describe(statusKey, statusArguments));
        }
        if (lastSupplyProgress != null) {
            setSupplyLine(CaptureSupplyReadout.line(lastSupplyProgress, System.currentTimeMillis() - pendingSubmittedAtMillis, ClientFeedback::describe));
        }
    }

    private void setStatus(String text) {
        statusKey = null;
        statusArguments = new Object[0];
        writeStatus(text);
    }

    private void writeStatus(String text) {
        String value = text == null ? "" : text;
        boolean active = !value.trim().isEmpty();
        if (hudFocusController != null && active != captureHudActive) {
            if (active) hudFocusController.beginOperation(OperationFocus.capture(0L));
            else hudFocusController.finishOperation(OperationFocus.capture(0L));
        }
        captureHudActive = active;
        statusLine.set(value);
    }

    /** 供给读数：先比值再写信号，避免每秒一次的无谓写入让文本层每帧重排（与放置侧读数同一口径）。 */
    private void setSupplyLine(String text) {
        String value = text == null ? "" : text;
        if (value.isEmpty()) lastSupplyProgress = null;
        if (!value.equals(supplyLine.get())) {
            supplyLine.set(value);
        }
    }

    private void clearPendingCapture(boolean cancel) {
        // 保存事务已经独立受理；取消只撤销完成通知的 UI 资格，不中断落盘。
        if (cancel) pendingSave = null;
        CaptureCall call = pendingCapture;
        pendingCapture = null;
        pendingRequestId = 0L;
        pendingSubmittedAtMillis = 0L;
        pendingIdentity = null;
        pendingWorld = null;
        pendingDimension = 0;
        if (cancel && call != null) {
            call.cancel();
        }
    }

    private void cancelPreview() {
        clearSelection();
        notifyPlayer("qz_architect.capture.preview_cancelled");
    }

    /** 只由客户端完成回调读取的身份票据；后台不访问其中的平台引用。 */
    private static final class PendingCaptureSave {
        private final Object selectionToken;
        private final WorldClient world;
        private final int dimension;
        private final CapturePreview preview;
        private PendingCaptureSave(Object selectionToken, WorldClient world, int dimension, CapturePreview preview) {
            this.selectionToken = selectionToken;
            this.world = world;
            this.dimension = dimension;
            this.preview = preview;
        }
    }

    private static final class CaptureIdentity {

        private final String token;
        private final String displayTime;

        private CaptureIdentity(String token, String displayTime) {
            this.token = token;
            this.displayTime = displayTime;
        }

        private static CaptureIdentity create() {
            Instant now = Instant.now();
            String uuid = UUID.randomUUID().toString().replace("-", "");
            return new CaptureIdentity(FILE_TIME.format(now) + '-' + uuid, DISPLAY_TIME.format(now));
        }
    }
}
