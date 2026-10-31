package club.heiqi.qz_architect.client.ui;

import java.util.UUID;

import club.heiqi.qz_architect.client.ToolController;
import club.heiqi.uilib.ui.reactive.Observation;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneField;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 字段草稿留在编辑状态，接受范围归工具；关闭解绑页面，工具继续持有草稿。 */
final class CaptureDraftEditor {

    private final PanelStyle ui;
    private final ToolController controller;
    private final UUID identity;
    private final SceneEditState[][] coordinates = new SceneEditState[2][3];
    private final SceneEditState name;
    private Observation observation;
    private final ReadableSignal<Boolean> editable;
    final SceneNode node;

    CaptureDraftEditor(ScenePageContext page, PanelStyle ui, ToolController controller,
        ReadableSignal<Boolean> editable, Runnable leave) {
        this.ui = ui;
        this.controller = controller;
        this.editable = editable;
        identity = controller.draftId();
        Owner owner = page.scope()
            .child();
        node = PanelStyle.column()
            .own(owner);
        for (int corner = 0; corner < 2; corner++) for (int axis = 0; axis < 3; axis++)
            coordinates[corner][axis] = new SceneEditState(page.domain(), controller.coordinate(corner, axis));
        name = new SceneEditState(page.domain(), controller.captureName());
        SceneNode naming = PanelStyle.column();
        node.add(naming);
        naming.add(
            field(
                name,
                () -> new SceneField.Labels(
                    ToolText.trackedText("name"),
                    ToolText.trackedText("name_hint"),
                    name.snapshot()
                        .get().composing ? ""
                            : controller.nameProblem(
                                name.text()
                                    .get()))));
        SceneNode region = ui.section(node, "capture_region", "region_hint");
        SceneNode corners = PanelStyle.row(region);
        corners.bind(
            NodeBinding.value(
                () -> PanelStyle.panelWidth(page) < PanelStyle.em(page) * 44 ? SceneNode.Axis.COLUMN
                    : SceneNode.Axis.ROW,
                SceneNode::axis));
        for (int corner = 0; corner < 2; corner++) {
            final int index = corner;
            SceneNode group = ui.card(corners);
            SceneNode title = ui.actions(group);
            ui.label(title, index == 0 ? "corner_a" : "corner_b", false);
            ui.button(
                title,
                () -> ToolText.trackedText("reselect"),
                PanelStyle.ActionStyle.QUIET,
                SceneCommand.of(this::canEdit, () -> {
                    controller.reselect(index);
                    leave.run();
                }));
            // 窄窗通过换轴复用字段，保留组字状态和完整输入宽度。
            SceneNode row = PanelStyle.row(group);
            row.bind(
                NodeBinding.value(
                    () -> PanelStyle.panelWidth(page) < PanelStyle.em(page) * 32 ? SceneNode.Axis.COLUMN
                        : SceneNode.Axis.ROW,
                    SceneNode::axis));
            for (int axis = 0; axis < 3; axis++) {
                final int coordinateAxis = axis;
                SceneEditState state = coordinates[corner][axis];
                SceneNode cell = PanelStyle.cell(row);
                cell.add(field(state, () -> {
                    ToolText.track();
                    return new SceneField.Labels(
                        "XYZ".substring(coordinateAxis, coordinateAxis + 1),
                        "",
                        state.snapshot()
                            .get().composing ? ""
                                : controller.coordinateProblem(
                                    coordinateAxis,
                                    state.text()
                                        .get()));
                }));
            }
        }
        ui.text(region, () -> {
            track();
            return controller.captureDimensions();
        }, false);
        ui.text(node, () -> {
            track();
            return composing() ? ToolText.trackedText("composing") : "";
        }, true);
        observation = page.domain()
            .observe(owner, this::track, () -> {
                observation.refresh();
                persist();
            });
        observation.refresh();
        persist();
    }

    private SceneNode field(SceneEditState state, ReadableSignal<SceneField.Labels> labels) {
        return ui.field(state, labels, () -> !canEdit(), submission -> {
            persist();
            String error = state == name ? controller.nameProblem(submission.text)
                : coordinateProblem(state, submission.text);
            if (error.isEmpty()) state.accept(submission, submission.text);
            else state.reject(submission, error);
        });
    }

    private String coordinateProblem(SceneEditState state, String value) {
        for (SceneEditState[] corner : coordinates) for (int axis = 0; axis < 3; axis++)
            if (corner[axis] == state) return controller.coordinateProblem(axis, value);
        throw new IllegalStateException("坐标编辑器未归属当前草稿");
    }

    private void track() {
        ToolText.track();
        name.snapshot()
            .get();
        for (SceneEditState[] corner : coordinates) for (SceneEditState state : corner) state.snapshot()
            .get();
    }

    private boolean composing() {
        if (name.snapshot()
            .get().composing) return true;
        for (SceneEditState[] corner : coordinates) for (SceneEditState state : corner) if (state.snapshot()
            .get().composing) return true;
        return false;
    }

    private boolean canEdit() {
        return editable.get() && controller.draftCurrent(identity)
            && controller.captureState() == ToolController.CaptureState.EDITING;
    }

    private void persist() {
        if (!controller.draftCurrent(identity) || controller.captureState() != ToolController.CaptureState.EDITING)
            return;
        String[][] values = new String[2][3];
        for (int corner = 0; corner < 2; corner++)
            for (int axis = 0; axis < 3; axis++) values[corner][axis] = coordinates[corner][axis].text()
                .get();
        controller.editCapture(
            identity,
            values,
            name.text()
                .get(),
            composing());
    }

    String problem() {
        track();
        if (!controller.draftCurrent(identity)) return ToolText.trackedText("draft_world");
        return controller.captureProblem();
    }

    boolean ready() {
        track();
        return canEdit() && !composing() && problem().isEmpty();
    }

    void requireReady() {
        persist();
        if (!ready())
            throw new IllegalStateException(problem().isEmpty() ? ToolText.trackedText("draft_invalid") : problem());
    }
}
