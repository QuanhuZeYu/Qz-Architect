package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.client.hud.ArchitectHudViews;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** HUD 与控制台共用的相位/计数读数；宽度、字体变化由正式标签同批度量并折行。 */
public final class BuildProgressText {
    private BuildProgressText() {}

    public static SceneNode create(ScenePageContext context, ReadableSignal<String> stage,
            ReadableSignal<String> details) {
        return ArchitectHudViews.owned(context, view -> view.column()
                .add(view.label(stage, .86f, false))
                .add(view.label(details, .82f, true)));
    }
}
