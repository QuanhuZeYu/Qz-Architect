package club.heiqi.qz_architect.client.screen;

import java.util.Objects;

import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;

/**
 * 投影实体宿主：世界内对着投影右键后，只与命中的那一份投影交互。
 *
 * <p>它不是投影队列的另一个入口——队列归管理台；这里的页面没有列表、也没有
 * 换目标的路径，关闭即回到世界。共用控制台的详情构建，避免两套动作与读数漂移。</p>
 */
public final class ProjectionEntityScreen extends MinecraftSceneScreen implements ProjectionSurface {

    private final ProjectionConsolePage entity;

    public ProjectionEntityScreen(ClientBlueprintPlacementController controller, long projectionId) {
        this(new ProjectionConsolePage(Objects.requireNonNull(controller, "controller"), projectionId));
    }

    private ProjectionEntityScreen(ProjectionConsolePage entity) {
        super(ArchitectClientRuntime.domain(), entity);
        this.entity = entity;
        entity.closeWith(() -> BlueprintUi.close(null));
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        ArchitectClientRuntime.execute(entity::observe);
    }

    @Override
    public boolean doesGuiPauseGame() { return false; }

    @Override
    public void drawDefaultBackground() { }

    /** 操作回执沿用控制台合同；迟到的回执仍按原目标归属。 */
    @Override
    public void refresh(String statusKey, long projectionId, ResultDetail detail) {
        ArchitectClientRuntime.execute(() -> entity.refresh(statusKey, projectionId, detail));
    }

    @Override
    public void toast(boolean error, String message) {
        ArchitectClientRuntime.execute(() -> entity.toast(error, message));
    }
}
