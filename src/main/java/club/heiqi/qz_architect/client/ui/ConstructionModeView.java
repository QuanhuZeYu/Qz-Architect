package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.List;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneRadioGroup;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 模式属于服务器施工配置，沿用同一配置命令与忙碌互斥。 */
final class ConstructionModeView {

    private ConstructionModeView() {}

    static void add(ScenePageContext page, SceneNode parent, PanelStyle ui, PanelText text, InstanceInteraction model) {
        SceneNode modes = ui.section(parent, "tracking_title", null);
        ReadableSignal<Tracking> selected = () -> model.facts.get() == null ? null
            : model.facts.get().construction.tracking;
        List<SceneRadioGroup.Option<Tracking>> options = Arrays.asList(
            new SceneRadioGroup.Option<>(Tracking.STATIC, () -> text.text("tracking_static_short"), model::canConfigure),
            new SceneRadioGroup.Option<>(Tracking.DYNAMIC, () -> text.text("tracking_dynamic_short"), model::canConfigure));
        modes.add(
            SceneRadioGroup
                .create(page, () -> options, selected, value -> { if (model.canConfigure()) model.tracking(value); },
                    new SceneRadioGroup.Options().variant(SceneRadioGroup.Variant.SEGMENTED))
                .node()
                .axis(SceneNode.Axis.ROW)
                .size(Size.natural(), Size.natural())
                .bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(text.text("tracking_title")).build())));
        ui.text(
            modes,
            () -> selected.get() == null ? ""
                : text.text(selected.get() == Tracking.STATIC ? "tracking_static_hint" : "tracking_dynamic_hint"),
            true);
    }
}
