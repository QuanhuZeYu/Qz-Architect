package club.heiqi.qz_architect.client.screen;

import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;

/** 管理台首页宿主；只接页面生命周期。 */
public final class ManagementHomeScreen extends MinecraftSceneScreen {

    public ManagementHomeScreen(ClientBlueprintCaptureController capture, ClientBlueprintPlacementController placement) {
        super(ArchitectClientRuntime.domain(), page(capture, placement));
    }

    private static ManagementHomePage page(ClientBlueprintCaptureController capture,
                                           ClientBlueprintPlacementController placement) {
        ManagementHomePage page = new ManagementHomePage(capture, placement);
        page.closeWith(() -> BlueprintUi.close(null));
        return page;
    }

    @Override
    public boolean doesGuiPauseGame() { return false; }

    @Override
    public void drawDefaultBackground() { }
}
