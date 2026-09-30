package club.heiqi.qz_architect;

import java.io.File;

import club.heiqi.qz_architect.client.BlueprintPreviewRenderer;
import club.heiqi.qz_architect.client.CaptureStatusHud;
import club.heiqi.qz_architect.client.BuildProgressHud;
import club.heiqi.qz_architect.client.WorldModeHud;
import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.ClientBlueprintLimitSync;
import club.heiqi.qz_architect.client.ArchitectToolIntent;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.capture.CaptureReception;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.server.ObservationInvalidation;
import club.heiqi.uilib.ui.hud.api.HudRegistration;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import net.minecraft.client.Minecraft;

/** Client-side lifecycle boundary. */
public final class ClientProxy extends CommonProxy {

    private ClientBlueprintPlacementController placementController;
    private ClientBlueprintCaptureController captureController;
    private ClientBlueprintLimitSync limitSync;
    /** HUD 注册句柄常驻：断线、换世界都不重注册，也不 close。 */
    private HudRegistration captureStatusHud;
    /** 世界内模式读数 HUD 的注册句柄（同上，常驻不重注册）。 */
    private HudRegistration worldModeHud;
    private HudRegistration buildProgressHud;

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
        placementController = new ClientBlueprintPlacementController(Minecraft.getMinecraft());
        placementController.register();
        captureController = new ClientBlueprintCaptureController(Minecraft.getMinecraft());
        captureController.register();
        new BlueprintPreviewRenderer(captureController, placementController).register();
        captureStatusHud = CaptureStatusHud.register(
            captureController.getStatusLine(), captureController.getSupplyLine());
        // 世界内模式的常驻读数：该模式不打开面板，坐标/尺寸/层只能从这里看
        worldModeHud = WorldModeHud.register(placementController.getWorldModeLine());
        buildProgressHud = BuildProgressHud.register(
            placementController.getBuildProgressStage(), placementController.getBuildProgressLine(),
            placementController::refreshBuildProgressLine);
        limitSync = new ClientBlueprintLimitSync(Minecraft.getMinecraft());
        limitSync.register();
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
