package club.heiqi.qz_architect;

import club.heiqi.qz_architect.client.BlueprintPreviewRenderer;
import club.heiqi.qz_architect.client.CaptureStatusHud;
import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.uilib.ui.hud.api.HudRegistration;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import net.minecraft.client.Minecraft;

/** Client-side lifecycle boundary. */
public final class ClientProxy extends CommonProxy {

    private ClientBlueprintPlacementController placementController;
    /** HUD 注册句柄常驻：断线、换世界都不重注册，也不 close。 */
    private HudRegistration captureStatusHud;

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
    }

    @Override
    public void onArchitectToolUsed() {
        if (placementController != null) {
            placementController.openPlacement();
        }
    }

    @Override
    public void onPlacementResult(long requestId, int statusCode, long changedBlocks) {
        if (placementController != null) {
            placementController.onPlacementResult(requestId, statusCode, changedBlocks);
        }
    }
}
