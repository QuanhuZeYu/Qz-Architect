package club.heiqi.qz_architect.client.interaction;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.interaction.ProjectionEntity;
import club.heiqi.qz_architect.blueprint.interaction.ProjectionEntitySpace;
import club.heiqi.qz_architect.blueprint.interaction.ProjectionHit;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.screen.ProjectionEntityScreen;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.qz_architect.integration.minecraft.client.ProjectionRaycast;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;

/** 投影工具的统一交互用例；物品的空气/方块回调只负责转交请求。 */
public final class ClientProjectionInteraction {
    private static final double MAX_DISTANCE = 64.0;
    private final Minecraft minecraft;
    private final ClientBlueprintPlacementController placement;
    private boolean closed;

    public ClientProjectionInteraction(Minecraft minecraft, ClientBlueprintPlacementController placement) {
        this.minecraft = Objects.requireNonNull(minecraft, "minecraft");
        this.placement = Objects.requireNonNull(placement, "placement");
    }

    /** 未命中返回 false 放行方块交互；仅空气请求提示瞄准，不把未命中伪装成选中。 */
    public boolean use(boolean hintOnMiss) {
        if (closed || minecraft.theWorld == null || minecraft.thePlayer == null || minecraft.currentScreen != null) return false;
        ProjectionEntitySpace space = placement.getProjectionEntities();
        ProjectionRaycast query = ProjectionRaycast.capture(minecraft, MAX_DISTANCE);
        ProjectionHit hit = space.pick(minecraft.theWorld.provider.dimensionId,
            query.getRay(), query.getObstructionDistance());
        if (hit == null) {
            if (hintOnMiss) placement.hintAimProjection();
            return false;
        }
        ProjectionEntity selected = hit.getEntity();
        WorldClient world = minecraft.theWorld;
        placement.selectProjection(selected.getId());
        // 输入批次不换屏；排队期间世界替换、实体移动/删除或服务关闭时撤销旧结果。
        ArchitectClientRuntime.post(() -> {
            if (closed || minecraft.theWorld != world || minecraft.currentScreen != null
                || placement.getCurrentProjectionId() != selected.getId()
                || placement.getProjectionEntities().entities().stream().noneMatch(selected::sameTarget)) return;
            minecraft.displayGuiScreen(new ProjectionEntityScreen(placement, selected.getId()));
        });
        return true;
    }

    public void close() { closed = true; }
}
