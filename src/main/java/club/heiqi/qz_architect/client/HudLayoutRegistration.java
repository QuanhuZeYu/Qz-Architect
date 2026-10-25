package club.heiqi.qz_architect.client;

import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.hud.ArchitectHudLayoutPage;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.host.minecraft.MinecraftHudEditorScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.hud.SceneHudPlacement;
import net.minecraft.client.gui.GuiScreen;

/**
 * 两个现装配 HUD 的正式布局接入；SceneHud 管几何/拖拽，客户端唯一 ConfigDocument 管持久化。
 * 不保留旧全局布局服务或第二份可写位置权威。
 */
public final class HudLayoutRegistration {
    private HudLayoutRegistration() {}

    public static SceneHudPlacement taskCardPlacement() {
        QzArchitectClientConfig.preferenceRevision().get();
        return QzArchitectClientConfig.hudPlacement(TaskCardHud.HUD_ID);
    }

    public static SceneHudPlacement operationHintPlacement() {
        QzArchitectClientConfig.preferenceRevision().get();
        return QzArchitectClientConfig.hudPlacement(OperationHintHud.HUD_ID);
    }

    public static GuiScreen screen(GuiScreen parent, ReadableSignal<Long> presentationRevision, BooleanSupplier available) {
        return new MinecraftHudEditorScreen(ArchitectClientRuntime.domain(),
                new ArchitectHudLayoutPage(parent, presentationRevision, available));
    }
}
