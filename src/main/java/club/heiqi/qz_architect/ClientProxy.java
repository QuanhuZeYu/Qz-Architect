package club.heiqi.qz_architect;

import club.heiqi.qz_architect.client.BlueprintPreviewRenderer;
import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import net.minecraft.client.Minecraft;

/** Client-side lifecycle boundary. */
public final class ClientProxy extends CommonProxy {

    private ClientBlueprintPlacementController placementController;

    @Override
    public void init(FMLInitializationEvent event) {
        super.init(event);
        placementController = new ClientBlueprintPlacementController(Minecraft.getMinecraft());
        placementController.register();
        ClientBlueprintCaptureController captureController = new ClientBlueprintCaptureController(
            Minecraft.getMinecraft(), placementController::openPlacement);
        captureController.register();
        new BlueprintPreviewRenderer(captureController, placementController).register();
    }

    @Override
    public void onPlacementResult(long requestId, int statusCode, long changedBlocks) {
        if (placementController != null) {
            placementController.onPlacementResult(requestId, statusCode, changedBlocks);
        }
    }
}
