package club.heiqi.qz_architect.client.screen;

import java.util.Objects;

import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;

/** 投影控制台宿主；只接页面生命周期，操作资格和读数由控制器及协议提供。 */
public final class ProjectionConsoleScreen extends MinecraftSceneScreen implements ProjectionSurface {
    private final ProjectionConsolePage console;

    public ProjectionConsoleScreen(ClientBlueprintPlacementController controller) {
        this(Objects.requireNonNull(controller, "controller"), new ProjectionConsolePage(controller));
    }

    private ProjectionConsoleScreen(ClientBlueprintPlacementController controller, ProjectionConsolePage console) {
        super(ArchitectClientRuntime.domain(), console);
        this.console = console;
        console.closeWith(() -> BlueprintUi.close(null));
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        ArchitectClientRuntime.execute(console::observe);
    }

    @Override
    public boolean doesGuiPauseGame() { return false; }

    @Override
    public void drawDefaultBackground() { }

    /** 控制器原有公开刷新合同保留；不在绘制帧中推进业务或重建页面。 */
    public void refresh(String statusKey) { ArchitectClientRuntime.execute(() -> console.refresh(statusKey)); }

    /** 操作回执必须携带原目标和载荷；迟到回执不重新归属给当前选择。 */
    @Override
    public void refresh(String statusKey, long projectionId, ResultDetail detail) {
        ArchitectClientRuntime.execute(() -> console.refresh(statusKey, projectionId, detail));
    }

    @Override
    public void toast(boolean error, String message) {
        ArchitectClientRuntime.execute(() -> console.toast(error, message));
    }
}
