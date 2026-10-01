package club.heiqi.qz_architect;

import java.io.File;

import club.heiqi.qz_architect.client.BlueprintPreviewRenderer;
import club.heiqi.qz_architect.client.HudContentModel;
import club.heiqi.qz_architect.client.HudLayoutRegistration;
import club.heiqi.qz_architect.client.OperationHintHud;
import club.heiqi.qz_architect.client.OperationHintModel;
import club.heiqi.qz_architect.client.OperationFocus;
import club.heiqi.qz_architect.client.TaskCardHud;
import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.ClientBlueprintLimitSync;
import club.heiqi.qz_architect.client.ArchitectToolIntent;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.qz_architect.client.capture.CaptureReception;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.server.ObservationInvalidation;
import club.heiqi.uilib.ui.hud.api.HudRegistration;
import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.env.ProcessUiEnvironment;
import club.heiqi.qz_architect.client.ClientKeyNames;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.FMLCommonHandler;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;

/** Client-side lifecycle boundary. */
public final class ClientProxy extends CommonProxy {

    private ClientBlueprintPlacementController placementController;
    private ClientBlueprintCaptureController captureController;
    private ClientBlueprintLimitSync limitSync;
    /** 统一任务卡片注册句柄：断线、换世界都复用同一份 UILib 注册。 */
    private Owner hudOwner;
    private final Signal<Long> hudEnvironmentRevision = Signal.create(Long.valueOf(0L));
    private long hudEnvironmentGeneration;
    private long hudLanguageEpoch = -1L;
    private long hudResourceEpoch = -1L;
    private final int[] hudKeyCodes = new int[8];
    private boolean hudEnvironmentRegistered;
    private HudRegistration taskCardHud;
    /** 独立操作提示注册句柄，与任务卡片分离。 */
    private HudRegistration operationHintHud;
    /** 编辑目标注册句柄，运行态与编辑态使用相同稳定 id。 */
    private HudRegistration hudEditRegistration;
    private BlueprintPreviewRenderer previewRenderer;

    /**
     * 客户端偏好权威与公共初始化同批建立。
     *
     * <p>{@link CommonProxy#preInit} 先起服务端限额（{@code config/qz_architect.yaml}），随后本方法再起客户端
     * 偏好（{@code config/qz_architect_client.yaml}）：两个文件、两个 manager，读写互不影响。放在 preInit 是因为
     * 配置页随时可能被打开，且 HUD / 反馈开关在 init 注册 HUD 之前就必须可读。</p>
     */
    @Override
    public void preInit(FMLPreInitializationEvent event) {
        super.preInit(event);
        QzArchitectClientConfig.bootstrap(event.getModConfigurationDirectory());
        pruneExpiredCaptureSessions(event);
    }

    /**
     * 清理过期的捕获暂存会话（S7-4）：接收中途退出会在游戏目录留下孤儿目录，启动时按保留窗口清一次。
     *
     * <p>用 config 目录的父目录当游戏目录，而不是 {@code Minecraft.getMinecraft().mcDataDir}——preInit 阶段
     * 前者一定可用，且它就是同一个根：Forge 的 {@code Loader.initializeLoader} 以
     * {@code new File(minecraftDir, "config")} 构造配置目录，{@code Main} 的 {@code --gameDir} 最终落到
     * {@code mcDataDir}（第 67 路 R67-O2 用 javap 核实）。只记 WARN 不抛异常：清理失败不该拦住启动。</p>
     */
    private static void pruneExpiredCaptureSessions(FMLPreInitializationEvent event) {
        File configDirectory = event.getModConfigurationDirectory();
        File gameDirectory = configDirectory == null ? null : configDirectory.getParentFile();
        if (gameDirectory == null) {
            return;
        }
        try {
            int removed = CaptureReception.prune(
                gameDirectory, CaptureReception.PENDING_RETENTION_MILLIS, System.currentTimeMillis());
            if (removed > 0) {
                QzArchitect.LOG.info("Pruned {} expired capture reception session(s)", Integer.valueOf(removed));
            }
        } catch (RuntimeException failure) {
            QzArchitect.LOG.warn("Could not prune expired capture reception sessions", failure);
        }
    }

    @Override
    public void init(FMLInitializationEvent event) {
        super.init(event);
        closeClientRegistrations();
        final Minecraft minecraft = Minecraft.getMinecraft();
        try {
            placementController = new ClientBlueprintPlacementController(minecraft);
            placementController.register();
            captureController = new ClientBlueprintCaptureController(minecraft);
            captureController.attachHudFocusController(placementController.getHudFocusController());
            captureController.register();
            previewRenderer = new BlueprintPreviewRenderer(captureController, placementController);
            previewRenderer.register();
            hudOwner = new Owner();
            hudOwner.run(() -> {
                ReadableSignal<HudContentModel> captureContent = Computed.create(HudContentModel.empty(), () -> {
                    hudEnvironmentRevision.get();
                    return captureController.buildHudContentSnapshot();
                });
                ReadableSignal<HudContentModel> buildContent = Computed.create(HudContentModel.empty(), () -> {
                    hudEnvironmentRevision.get();
                    placementController.getHudContentRevision().get();
                    placementController.getHudFocus().get();
                    return placementController.buildHudContentSnapshot();
                });
                ReadableSignal<HudContentModel> taskContent = HudContentModel.combine(
                    captureContent, buildContent, placementController.getWorldModeLine(),
                    placementController.getHudFocus(), placementController.getHudFocusController().activeOperationSignal());
                ReadableSignal<OperationHintModel> operationHint = Computed.create(OperationHintModel.empty(), () -> {
                    hudEnvironmentRevision.get();
                    OperationFocus operation = placementController.getHudFocusController().activeOperationSignal().get();
                    String capture = captureController.getStatusLine().get();
                    if (operation != null && operation.getKind() == OperationFocus.Kind.CAPTURE
                        && capture != null && !capture.trim().isEmpty()) {
                        return OperationHintModel.builder().kind(OperationHintModel.Kind.CAPTURE).label("CAPTURE")
                            .controls(ClientFeedback.describe("qz_architect.hud.operation.capture_hint",
                                captureController.getAdvanceKeyName(), capture)).build();
                    }
                    String move = placementController.getWorldModeLine().get();
                    if (operation != null && operation.getKind() == OperationFocus.Kind.MOVE
                        && move != null && !move.trim().isEmpty()) {
                        if (!placementController.isWorldModeActive()) {
                            return OperationHintModel.builder().kind(OperationHintModel.Kind.MOVE)
                                .label("MOVE").controls(move).build();
                        }
                        return OperationHintModel.builder().kind(OperationHintModel.Kind.MOVE).label("MOVE")
                            .controls(ClientFeedback.describe("qz_architect.hud.operation.move_hint",
                                keyName(minecraft.gameSettings.keyBindForward), keyName(minecraft.gameSettings.keyBindLeft),
                                keyName(minecraft.gameSettings.keyBindBack), keyName(minecraft.gameSettings.keyBindRight),
                                keyName(minecraft.gameSettings.keyBindJump), keyName(minecraft.gameSettings.keyBindSneak),
                                ClientFeedback.describe("qz_architect.hud.mouse_wheel"),
                                ClientFeedback.describe("qz_architect.hud.architect_tool"), move)).build();
                    }
                    HudContentModel build = buildContent.get();
                    if (build != null && build.isVisible()) {
                        return OperationHintModel.builder().kind(OperationHintModel.Kind.BUILD).label("BUILD")
                            .controls(ClientFeedback.describe("qz_architect.hud.operation.build_hint",
                                keyName(minecraft.gameSettings.keyBindUseItem), build.getTitle())).build();
                    }
                    return OperationHintModel.empty();
                });
                ReadableSignal<Boolean> hudEnabled = Computed.create(Boolean.TRUE, () -> {
                    QzArchitectClientConfig.preferenceRevision().get();
                    return Boolean.valueOf(QzArchitectClientConfig.showCaptureHud());
                });
                ReadableSignal<HudContentModel> displayedTaskContent = Computed.create(HudContentModel.empty(), () ->
                    hudEnabled.get().booleanValue() ? taskContent.get() : HudContentModel.empty());
                ReadableSignal<OperationHintModel> displayedOperationHint = Computed.create(OperationHintModel.empty(), () ->
                    hudEnabled.get().booleanValue() ? operationHint.get() : OperationHintModel.empty());
                taskCardHud = TaskCardHud.register(displayedTaskContent, placementController.getHudFocus(),
                    placementController.getHudFocusController().activeOperationSignal(), placementController::refreshBuildProgressLine);
                operationHintHud = OperationHintHud.register(displayedOperationHint, placementController::refreshBuildProgressLine);
                hudEditRegistration = HudLayoutRegistration.registerAll();
            });
            FMLCommonHandler.instance().bus().register(this);
            hudEnvironmentRegistered = true;
            limitSync = new ClientBlueprintLimitSync(minecraft);
            limitSync.register();
        } catch (RuntimeException | LinkageError failure) {
            try { closeClientRegistrations(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private static String keyName(KeyBinding binding) { return ClientKeyNames.name(binding); }

    /** UILib 环境是代际直读端口；只在代际或真实绑定变化时通知响应式内容。 */
    @SubscribeEvent
    public void onHudEnvironmentTick(TickEvent.ClientTickEvent event) {
        if (!hudEnvironmentRegistered || event.phase != TickEvent.Phase.END) return;
        long language = ProcessUiEnvironment.INSTANCE.locale().nameEpoch();
        long resources = ProcessUiEnvironment.INSTANCE.resources().resourceEpoch();
        boolean changed = language != hudLanguageEpoch || resources != hudResourceEpoch;
        hudLanguageEpoch = language;
        hudResourceEpoch = resources;
        Minecraft minecraft = Minecraft.getMinecraft();
        changed |= changedBinding(0, captureController.getAdvanceKeyCode());
        changed |= changedBinding(1, minecraft.gameSettings.keyBindForward.getKeyCode());
        changed |= changedBinding(2, minecraft.gameSettings.keyBindLeft.getKeyCode());
        changed |= changedBinding(3, minecraft.gameSettings.keyBindBack.getKeyCode());
        changed |= changedBinding(4, minecraft.gameSettings.keyBindRight.getKeyCode());
        changed |= changedBinding(5, minecraft.gameSettings.keyBindJump.getKeyCode());
        changed |= changedBinding(6, minecraft.gameSettings.keyBindSneak.getKeyCode());
        changed |= changedBinding(7, minecraft.gameSettings.keyBindUseItem.getKeyCode());
        if (!changed) return;
        captureController.refreshHudText();
        placementController.refreshHudText();
        hudEnvironmentRevision.set(Long.valueOf(++hudEnvironmentGeneration));
    }

    private boolean changedBinding(int slot, int value) {
        if (hudKeyCodes[slot] == value) return false;
        hudKeyCodes[slot] = value;
        return true;
    }

    /** 每个边界都尝试逆序释放；失败句柄保留，调用方不得继续重新初始化。 */
    private void closeClientRegistrations() {
        RuntimeException failure = null;
        failure = release(() -> { if (limitSync != null) { limitSync.unregister(); limitSync = null; } }, failure);
        failure = release(() -> { if (hudEnvironmentRegistered) {
            FMLCommonHandler.instance().bus().unregister(this); hudEnvironmentRegistered = false;
        } }, failure);
        failure = release(() -> { if (hudEditRegistration != null) {
            hudEditRegistration.close(); hudEditRegistration = null;
        } }, failure);
        failure = release(() -> { if (operationHintHud != null) {
            operationHintHud.close(); operationHintHud = null;
        } }, failure);
        failure = release(() -> { if (taskCardHud != null) { taskCardHud.close(); taskCardHud = null; } }, failure);
        failure = release(() -> { if (hudOwner != null) { hudOwner.dispose(); hudOwner = null; } }, failure);
        failure = release(() -> { if (previewRenderer != null) { previewRenderer.unregister(); previewRenderer = null; } }, failure);
        failure = release(() -> { if (captureController != null) { captureController.unregister(); captureController = null; } }, failure);
        failure = release(() -> { if (placementController != null) { placementController.unregister(); placementController = null; } }, failure);
        if (failure != null) throw failure;
    }

    private static RuntimeException release(Runnable cleanup, RuntimeException previous) {
        try { cleanup.run(); } catch (RuntimeException | LinkageError failure) {
            if (previous == null) return new IllegalStateException("客户端资源尚未释放", failure);
            previous.addSuppressed(failure);
        }
        return previous;
    }

    /** 显式释放客户端注册；Forge 1.7.10 没有客户端停止事件，重初始化与失败回滚复用此关闭路径。 */
    public void clientStopping() {
        closeClientRegistrations();
    }

    /**
     * 建筑师工具右键（<b>对空</b>，未命中方块）。
     *
     * <p>裁定④：世界内模式的**唯一入口是这个物品**（指令与快捷键都不保留）。已有会话时右键
     * 切换"世界内模式 ↔ 面板"；没有会话时按既有流程打开档案——这样第一次右键是"选蓝图"，
     * 选完之后再右键才进世界内模式，不需要第二个入口。</p>
     */
    @Override
    public void onArchitectToolUsed() {
        if (placementController == null) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        // 具名局部变量而不是内联表达式：这条装配线依赖 Minecraft 单例，纯 JVM 里驱动不到，
        // 判定被抽成纯函数（ArchitectToolIntent.ofAir）才有用例；这里只负责把玩家状态喂给它。
        // **消费点本身仍无防线**（与 F74-I2 登记的那条边界同性质）：两个实参互换或改回内联判定，
        // 六条用例照样全绿而实机行为整体反转。要补的话走 WorldModeWheelWiringTest 那套字节码契约手法。
        boolean sneaking = mc.thePlayer != null && mc.thePlayer.isSneaking();
        boolean worldModeActive = placementController.isWorldModeActive();
        switch (ArchitectToolIntent.ofAir(worldModeActive, sneaking)) {
            case OPEN_PROJECTIONS:
                placementController.openProjectionConsole();
                return;
            case TOGGLE_WORLD_MODE:
                placementController.toggleWorldMode();
                return;
            default:
                throw new IllegalStateException("Unhandled architect tool air intent");
        }
    }

    /**
     * 建筑师工具右键<b>命中方块</b>（153 方案 A：角点选择并入工具）。
     *
     * <p>归属判定在 {@link ArchitectToolIntent}（纯函数、有用例）：世界内放置模式优先，其次捕获状态机，
     * 潜行 = 取消选区。命中方块与对空分开是因为原版会把「右键方块」先送给方块交互——工具在
     * {@code ArchitectTool#onItemUse} 里消费掉这次交互（返回 true），所以这里只处理本模组的意图。</p>
     */
    @Override
    public void onArchitectToolUsedOnBlock() {
        Minecraft mc = Minecraft.getMinecraft();
        // 具名局部变量而不是内联两个表达式：这两个布尔一旦在调用点被互换，判定就整体反转（世界内模式里
        // 右键方块会开始框选、框选中右键方块会切模式），而这条装配线依赖 Minecraft 单例，纯 JVM 里驱动不到
        // ——第 74 路 F74-I2 把「消费点无防线」登记为边界，可读性是这里唯一能加的护栏。
        boolean worldModeActive = placementController != null && placementController.isWorldModeActive();
        boolean sneaking = mc.thePlayer != null && mc.thePlayer.isSneaking();
        ArchitectToolIntent.Action action = ArchitectToolIntent.of(worldModeActive, sneaking);
        switch (action) {
            case TOGGLE_WORLD_MODE:
                placementController.toggleWorldMode();
                return;
            case CANCEL_CAPTURE:
            case ADVANCE_CAPTURE:
                if (captureController != null) {
                    captureController.advanceFromTool(mc.theWorld);
                }
                return;
            default:
                throw new IllegalStateException("Unhandled architect tool intent: " + action);
        }
    }

    @Override
    public void onProjectionReceipt(BlueprintPlacementProtocol.Receipt receipt) {
        if (placementController != null) {
            placementController.onProjectionReceipt(receipt);
        }
    }

    @Override
    public void onProjectionInvalidation(ObservationInvalidation invalidation) {
        if (placementController != null) {
            placementController.onObservationInvalidation(invalidation);
        }
    }

    @Override
    public void onProjectionView(BlueprintPlacementProtocol.View view) {
        if (placementController != null) {
            placementController.onProjectionView(view);
        }
    }

    @Override
    public void onBlueprintUploadStatus(BlueprintPlacementProtocol.UploadStatus status) {
        if (placementController != null) {
            placementController.onBlueprintUploadStatus(status);
        }
    }

    @Override
    public void onProjectionProgress(BlueprintPlacementProtocol.RunSnapshot snapshot, int sequence) {
        if (placementController != null) {
            placementController.onProjectionProgress(snapshot, sequence);
        }
    }

    @Override
    public void onCaptureSupplyProgress(BlueprintCaptureProtocol.SupplyProgress progress) {
        if (captureController != null) {
            captureController.onSupplyProgress(progress);
        }
    }

    @Override
    public void onBlueprintLimitResult(int effectiveMaxBytes) {
        ClientBlueprintLimitSync.acceptEffectiveLimit(effectiveMaxBytes);
        if (placementController != null) {
            placementController.onBlueprintLimitChanged();
        }
    }
}
