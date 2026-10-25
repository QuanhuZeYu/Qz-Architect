package club.heiqi.qz_architect.client.screen;

import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;

/** 任务页宿主；返回动作由首页注入，页面本身不持有导航。 */
public final class ManagementTasksScreen extends MinecraftSceneScreen {

    public ManagementTasksScreen(ClientBlueprintCaptureController capture, Runnable back) {
        super(ArchitectClientRuntime.domain(), new ManagementTasksPage(capture, back));
    }

    @Override
    public boolean doesGuiPauseGame() { return false; }

    @Override
    public void drawDefaultBackground() { }
}
