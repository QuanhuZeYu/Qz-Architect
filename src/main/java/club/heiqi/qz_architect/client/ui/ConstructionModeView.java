package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 模式属于服务器施工配置，沿用同一配置命令与忙碌互斥。 */
final class ConstructionModeView {

    private ConstructionModeView() {}

    static void add(SceneNode parent, PanelStyle ui, PanelText text, InstanceInteraction model) {
        SceneNode modes = ui.section(parent, "tracking_title", "tracking_hint");
        for (Tracking tracking : Tracking.values()) {
            String key = tracking == Tracking.STATIC ? "tracking_static" : "tracking_dynamic";
            ui.choice(modes, () -> text.text(key),
                () -> model.facts.get() != null && model.facts.get().construction.tracking == tracking,
                SceneCommand.of(model::canConfigure, () -> model.tracking(tracking)));
        }
    }
}
