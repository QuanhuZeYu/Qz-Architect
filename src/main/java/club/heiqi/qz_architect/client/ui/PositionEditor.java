package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneField;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 精确草稿与方向移动共用一次提交；服务端成功后才接受坐标，失败保留可修正的输入。 */
final class PositionEditor {

    private final PositionDraft draft;
    final SceneNode node;

    PositionEditor(ScenePageContext page, PanelStyle ui, InstanceInteraction model, PanelText text) {
        draft = model.position;
        SceneAppearance appearance = new SceneAppearance(page, page.theme());
        node = PanelStyle.column()
            .gap(12)
            .own(appearance.scope);
        SceneNode toolbar = ui.actions(node);
        ui.label(toolbar, "position_step", true);
        for (long amount : new long[] { 1, 4, 16 }) {
            SceneNode option = appearance
                .action(
                    () -> text.text("position_step_amount", amount),
                    appearance.label(() -> text.text("position_step_amount", amount), 1, false),
                    () -> draft.step.set(amount),
                    SceneAppearance.Role.ENTRY,
                    () -> draft.step.get() == amount)
                .padding(6)
                .bind(
                    NodeBinding.semantics(
                        () -> SceneSemantics.builder(SceneSemantics.Role.BUTTON)
                            .name(text.text("position_step_amount", amount))
                            .selected(draft.step.get() == amount)
                            .build()));
            toolbar.add(option);
        }
        SceneNode columns = PanelStyle.row(20);
        node.add(columns);
        columns.bind(
            NodeBinding.value(
                () -> PanelStyle.panelWidth(page) < PanelStyle.em(page) * 48 ? SceneNode.Axis.COLUMN
                    : SceneNode.Axis.ROW,
                SceneNode::axis));
        SceneNode exact = PanelStyle.cell(columns);
        ui.heading(exact, "position_exact");
        for (Axis axis : Axis.values()) {
            SceneEditState state = draft.coordinates[axis.ordinal()];
            SceneNode editor = SceneTextField.create(page, state, () -> {
                SceneAppearance.Palette colors = appearance.colors.get();
                return colors.editorTheme()
                    .withColors(
                        colors.surface,
                        colors.border,
                        colors.hover,
                        colors.selected,
                        colors.muted,
                        colors.surface,
                        colors.muted,
                        colors.primary,
                        colors.onPrimary);
            },
                () -> !draft.canEdit(),
                submission -> draft.commit(null, 0, axis, submission),
                SceneTextField.SubmitPolicy.CONFIRM)
                .size(Size.fill(1), Size.natural());
            SceneNode row = PanelStyle.row(4);
            for (int sign : new int[] { -1, 1 }) {
                if (sign > 0) row.add(
                    appearance.field(editor)
                        .size(Size.fill(1), Size.natural()));
                SceneNode symbol = SceneLayouts.center(appearance.label(() -> sign > 0 ? "+" : "−", 1.1f, false))
                    .size(Size.fill(1), Size.fill(1));
                row.add(
                    appearance
                        .action(
                            () -> text
                                .text("position_axis_action", axis.name(), sign > 0 ? "+" : "−", draft.step.get()),
                            symbol,
                            () -> draft.commit(axis, draft.step.get() * sign, null, null),
                            SceneAppearance.Role.OUTLINE,
                            () -> false)
                        .padding(0)
                        .bind(
                            NodeBinding.value(
                                () -> PanelStyle.em(page) * 5 / 2,
                                (item, size) -> item.size(Size.fixed(size), Size.fixed(size))))
                        .bind(NodeBinding.value(draft::canAdjust, SceneNode::enabled)));
            }
            exact.add(
                SceneField.create(
                    page,
                    page.theme(),
                    () -> new SceneField.Labels(text.text("position_coordinate", axis.name()), "", draft.error(axis)),
                    new SceneField.Content(row, editor, null)));
        }
        ui.text(exact, draft::problem, true);
        ui.label(exact, "position_exact_hint", true);
        SceneNode actions = ui.actions(exact);
        ui.button(
            actions,
            () -> text.text("position_apply"),
            PanelStyle.ActionStyle.PRIMARY,
            SceneCommand.of(() -> draft.canAdjust() && draft.dirty(), () -> draft.commit(null, 0, null, null)));
        ui.button(
            actions,
            () -> text.text("position_discard"),
            PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(() -> draft.canEdit() && draft.dirty(), draft::reset));
        SceneNode movement = PanelStyle.cell(columns);
        ui.heading(movement, "position_planar");
        ui.text(
            movement,
            () -> text
                .text("position_reference", text.text("position_" + model.forward.key), model.forward.coordinate()),
            true);
        ReadableSignal<Boolean> adjustable = draft::canAdjust;
        movement.add(
            PositionPad.create(
                page,
                text,
                model.forward,
                draft.step,
                adjustable,
                (axis, amount) -> draft.commit(axis, amount, null, null)));
        ui.text(node, () -> model.constructionBusy() ? text.text("position_locked") : "", true);
    }
}
