package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneField;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 显示、世界高度和辅助入口复用正式 scene 控件与页面 scope。 */
final class InstanceDisplayView {

    private InstanceDisplayView() {}

    static SceneNode create(ScenePageContext page, PanelStyle ui, PanelText text, InstanceDisplayModel model) {
        SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scroll(container);
        body.padding(0);
        SceneNode visibility = ui.section(body, "view_title", "view_hint");
        ui.choice(visibility, () -> text.text("view_enabled"),
            () -> model.view() != null && model.view().enabled,
            SceneCommand.of(model::available, () -> model.configure(model.view().enabled(!model.view().enabled))));
        for (InstanceFacts.Display display : InstanceFacts.Display.values()) {
            String key = display == InstanceFacts.Display.TERRAIN ? "view_terrain" : "view_blocks";
            ui.choice(visibility, () -> text.text(key), () -> model.view() != null && model.view().display == display,
                SceneCommand.of(model::available, () -> model.configure(model.view().display(display))));
        }
        SceneAppearance appearance = new SceneAppearance(page, page.theme());
        container.own(appearance.scope);
        field(page, ui, text, model, appearance, visibility, model.opacity, "view_opacity", model::opacity);
        SceneNode layers = ui.section(body, "view_layers", "view_layers_hint");
        ui.choice(layers, () -> text.text("view_all"), () -> model.view() != null && !model.view().layered,
            SceneCommand.of(model::available, () -> model.configure(model.view().layers(false, model.view().minY, model.view().maxY))));
        field(page, ui, text, model, appearance, layers, model.minimum, "view_minimum",
            submission -> model.layers(model.minimum, submission, false));
        field(page, ui, text, model, appearance, layers, model.maximum, "view_maximum",
            submission -> model.layers(model.maximum, submission, false));
        SceneNode actions = ui.actions(layers);
        ui.button(actions, () -> text.text("view_range"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(model::available, () -> model.layers(null, null, false)));
        ui.button(actions, () -> text.text("view_single"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(model::available, () -> model.layers(null, null, true)));
        SceneNode assist = ui.section(body, "assist_title", "assist_hint");
        ui.choice(assist, () -> text.text("assist_enabled"), () -> model.workspace().assisting().get(),
            SceneCommand.of(model::canAssist, () -> model.workspace().assist(!model.workspace().assisting().get())));
        ui.text(assist, () -> model.workspace().feedback().get(), true);
        return container;
    }

    private static void field(ScenePageContext page, PanelStyle ui, PanelText text, InstanceDisplayModel model,
        SceneAppearance appearance, SceneNode parent, SceneEditState state, String key,
        java.util.function.Consumer<SceneEditState.Submission> submit) {
        SceneNode editor = SceneTextField.create(page, state, () -> appearance.colors.get().editorTheme(),
            () -> !model.available(), submit, SceneTextField.SubmitPolicy.CONFIRM)
            .size(Size.fill(1), Size.natural());
        parent.add(SceneField.create(page, page.theme(), () -> new SceneField.Labels(text.text(key), "", PanelStyle.error(state)),
            new SceneField.Content(appearance.field(editor), editor, null)));
    }
}
