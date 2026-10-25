package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.client.hud.ArchitectHudViews;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 世界内模式的可复用读数场景；只映射控制器实际发布的文本，不推算层或世界状态。 */
public final class WorldModeHud {
    public static final String HUD_ID = "qz_architect:world_mode";

    private WorldModeHud() {}

    public static SceneNode create(ScenePageContext context, ReadableSignal<String> line) {
        ArchitectHudViews view = new ArchitectHudViews(context);
        return view.present(view.card(view.column().add(view.label(line, .86f, false))),
                () -> ArchitectHudViews.enabled() && !line.get().isEmpty());
    }
}
