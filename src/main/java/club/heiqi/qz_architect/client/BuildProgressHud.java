package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.client.hud.ArchitectHudViews;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 可复用的建造读数场景；当前装配由统一任务卡承担，本类不登记额外宿主或布局。 */
public final class BuildProgressHud {
    public static final String HUD_ID = "qz_architect:build_progress";

    private BuildProgressHud() {}

    public static SceneNode create(ScenePageContext context, ReadableSignal<String> stage, ReadableSignal<String> line) {
        ArchitectHudViews view = new ArchitectHudViews(context);
        return view.present(view.card(BuildProgressText.create(context, stage, line)),
                () -> ArchitectHudViews.enabled() && !line.get().isEmpty());
    }
}
