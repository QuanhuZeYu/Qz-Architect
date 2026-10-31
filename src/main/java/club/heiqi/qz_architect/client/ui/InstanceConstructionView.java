package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 建造页组织配置、材料入口与作业回执；状态事实仍由实例模型提供。 */
final class InstanceConstructionView {

    private enum Direction {
        X_POSITIVE(Axis.X, false), X_NEGATIVE(Axis.X, true),
        Y_POSITIVE(Axis.Y, false), Y_NEGATIVE(Axis.Y, true),
        Z_POSITIVE(Axis.Z, false), Z_NEGATIVE(Axis.Z, true);

        final Axis axis;
        final boolean reverse;

        Direction(Axis axis, boolean reverse) {
            this.axis = axis;
            this.reverse = reverse;
        }

        String key() { return "order_" + name().toLowerCase(Locale.ROOT); }
    }

    private InstanceConstructionView() {}

    static SceneNode create(ScenePageContext page, PanelStyle ui, PanelText text, InstanceInteraction model,
        InstancePort port, Runnable showMaterials) {
        SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scroll(container);
        body.padding(0);
        SceneNode columns = PanelStyle.row(12);
        columns.bind(NodeBinding.value(
            () -> PanelStyle.panelWidth(page) >= PanelStyle.em(page) * 66 ? SceneNode.Axis.ROW : SceneNode.Axis.COLUMN,
            SceneNode::axis));
        body.add(columns);
        SceneNode settings = ui.card(PanelStyle.cell(columns));
        ConstructionModeView.add(page, settings, ui, text, model);
        SceneNode order = ui.section(settings, "order_title", "order_world_hint");
        List<SceneSelect.Option<Direction>> directions = new ArrayList<>();
        for (Direction value : Direction.values()) directions.add(new SceneSelect.Option<>(value, () -> text.text(value.key())));
        order.add(SceneSelect.create(page, () -> directions, () -> direction(model.facts.get()),
            next -> model.configure(next.axis, next.reverse), () -> text.text("order_title"), page.theme())
            .size(Size.fill(1), Size.natural())
            .bind(NodeBinding.value(model::canConfigure, SceneNode::enabled)));
        ui.text(settings, () -> model.constructionBusy() ? text.text("order_locked") : "", true);

        SceneNode preparation = ui.card(PanelStyle.cell(columns));
        ui.text(preparation, () -> text.text(model.creative.get() ? "restore_title" : "survival_title"), false);
        ui.text(preparation, () -> text.text(!model.creative.get() ? "survival_summary"
            : model.originalOrientation() ? "restore_summary" : "restore_semantic_summary"), true);
        ui.text(preparation, () -> text.text(model.creative.get() ? "workspace_restore_steps" : "workspace_build_steps"), true);
        ui.button(ui.actions(preparation), () -> text.text(model.creative.get() ? "workspace_view_materials" : "workspace_prepare_materials"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(model::current, showMaterials));
        ui.label(preparation, "restore_close_hint", true);
        ui.button(ui.actions(preparation), () -> text.text("transform_reset"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> model.canMove() && !model.originalOrientation(), model::resetOrientation))
            .bind(NodeBinding.value(() -> !model.originalOrientation(), SceneNode::visible));

        SceneNode result = ui.card(body);
        result.bind(NodeBinding.value(() -> model.construction.get() != null, SceneNode::visible));
        ui.heading(result, "workspace_job_detail");
        ui.text(result, () -> {
            ConstructionStatus status = model.construction.get();
            return status == null ? "" : text.text("state_" + status.state.name().toLowerCase(Locale.ROOT));
        }, false);
        ui.text(result, () -> {
            ConstructionStatus status = model.construction.get();
            return status == null ? "" : text.text("restore_progress", status.completed, status.total);
        }, true);
        ui.text(result, () -> model.constructionBusy() ? text.text("workspace_progress_hint") : "", true);
        ui.text(result, () -> ConstructionText.detail(text, model.construction.get()), true);

        SceneNode preview = ui.card(body);
        preview.bind(NodeBinding.value(() -> !port.previewProblem(model.id).isEmpty(), SceneNode::visible));
        ui.heading(preview, "preview_status");
        ui.text(preview, () -> port.previewProblem(model.id), true);
        ui.button(ui.actions(preview), () -> text.text("retry_preview"), PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> model.current() && port.previewFailed(model.id), () -> port.retryPreview(model.id)))
            .bind(NodeBinding.value(() -> port.previewFailed(model.id), SceneNode::visible));
        return container;
    }

    private static Direction direction(InstanceFacts facts) {
        if (facts == null) return null;
        for (Direction value : Direction.values())
            if (value.axis == facts.construction.axis && value.reverse == facts.construction.reverse) return value;
        throw new IllegalStateException("建造方向缺少对应选项");
    }
}
