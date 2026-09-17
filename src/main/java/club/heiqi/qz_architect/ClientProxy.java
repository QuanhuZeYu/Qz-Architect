package club.heiqi.qz_architect;

import club.heiqi.qz_architect.client.BlueprintPreviewRenderer;
import club.heiqi.qz_architect.client.CaptureStatusHud;
import club.heiqi.qz_architect.client.WorldModeHud;
import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.ClientBlueprintLimitSync;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.uilib.ui.hud.api.HudRegistration;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import net.minecraft.client.Minecraft;

/** Client-side lifecycle boundary. */
public final class ClientProxy extends CommonProxy {

    private ClientBlueprintPlacementController placementController;
    private ClientBlueprintLimitSync limitSync;
    /** HUD 注册句柄常驻：断线、换世界都不重注册，也不 close。 */
    private HudRegistration captureStatusHud;
    /** 世界内模式读数 HUD 的注册句柄（同上，常驻不重注册）。 */
    private HudRegistration worldModeHud;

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
    }

    @Override
    public void init(FMLInitializationEvent event) {
        super.init(event);
        placementController = new ClientBlueprintPlacementController(Minecraft.getMinecraft());
        placementController.register();
        ClientBlueprintCaptureController captureController =
            new ClientBlueprintCaptureController(Minecraft.getMinecraft());
        captureController.register();
        new BlueprintPreviewRenderer(captureController, placementController).register();
        captureStatusHud = CaptureStatusHud.register(captureController.getStatusLine());
        // 世界内模式的常驻读数：该模式不打开面板，坐标/尺寸/层只能从这里看
        worldModeHud = WorldModeHud.register(placementController.getWorldModeLine());
        limitSync = new ClientBlueprintLimitSync(Minecraft.getMinecraft());
        limitSync.register();
    }

    /**
     * 建筑师工具右键。
     *
     * <p>裁定④：世界内模式的**唯一入口是这个物品**（指令与快捷键都不保留）。已有会话时右键
     * 切换"世界内模式 ↔ 面板"；没有会话时按既有流程打开档案——这样第一次右键是"选蓝图"，
     * 选完之后再右键才进世界内模式，不需要第二个入口。</p>
     */
    @Override
    public void onArchitectToolUsed() {
        if (placementController != null) {
            placementController.toggleWorldMode();
        }
    }

    @Override
    public void onPlacementAccepted(long requestId) {
        if (placementController != null) {
            placementController.onPlacementAccepted(requestId);
        }
    }

    @Override
    public void onPlacementResult(BlueprintPlacementProtocol.Result result) {
        if (placementController != null) {
            placementController.onPlacementResult(result);
        }
    }

    @Override
    public void onPlacementDetail(BlueprintPlacementProtocol.PreflightDetail detail) {
        if (placementController != null) {
            placementController.onPlacementDetail(detail);
        }
    }

    @Override
    public void onPlacementProgress(long requestId, int stage, long done, long total) {
        if (placementController != null) {
            placementController.onPlacementProgress(requestId, stage, done, total);
        }
    }

    @Override
    public void onPlacementCancelRejected(long requestId, int reason) {
        if (placementController != null) {
            placementController.onPlacementCancelRejected(requestId, reason);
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
