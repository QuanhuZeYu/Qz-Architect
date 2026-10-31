package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneSearchField;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 查询与分页围绕材料表格组织，详情继续共享同一份材料事实。 */
final class MaterialPreparationView {

    private final MaterialTableView table;
    private final SceneNode node;

    MaterialPreparationView(ScenePageContext page, PanelStyle ui, PanelText text, MaterialPreparationModel model,
        MaterialSupplyModel supply, InstancePort port, Consumer<MaterialPreparation.Item> choose) {
        node = PanelStyle.full(PanelStyle.column())
            .gap(4);
        Runnable clearSearch = () -> {
            model.search.reset("");
            model.search("");
        };
        SceneSearchField.View search = SceneSearchField.create(page, model.search, page.theme(), submission -> {
            model.search.accept(submission, submission.text);
            model.search(submission.text);
        },
            SceneTextField.SubmitPolicy.INPUT,
            () -> text.text("materials_search"),
            () -> text.text("search_clear"),
            clearSearch);
        search.editor.bind(
            NodeBinding.semantics(
                () -> SceneSemantics.builder()
                    .name(text.text("materials_search"))
                    .build()));
        search.node.size(Size.fill(1), Size.natural())
            .bind(NodeBinding.value(model::available, SceneNode::enabled));
        List<SceneSelect.Option<MaterialPreparation.Filter>> filters = new ArrayList<>();
        for (MaterialPreparation.Filter value : MaterialPreparation.Filter.values()) filters.add(
            new SceneSelect.Option<>(
                value,
                () -> text.text(
                    "preparation_filter_" + value.name()
                        .toLowerCase(Locale.ROOT))));
        SceneNode filter = SceneSelect
            .create(
                page,
                () -> filters,
                model.filter,
                model::filter,
                () -> text.text("materials_filter"),
                page.theme())
            .bind(NodeBinding.value(() -> model.available() && !model.reference.get(), SceneNode::enabled))
            .bind(
                NodeBinding.value(
                    () -> PanelStyle.em(page) * 14,
                    (self, width) -> self.size(Size.natural().bounds(0, width), Size.natural())));
        // 分栏消费当前容器的真实约束；侧栏开合、翻译和字号变化都沿标准布局重排。
        node.add(
            SceneLayouts.split(
                search.node,
                filter,
                () -> new SceneLayouts.SplitOptions(PanelStyle.em(page) * 18, Math.max(6, PanelStyle.em(page) / 2))));
        MaterialTrackingView.add(page, node, ui, text, model);
        ui.text(
            node,
            () -> model.unresolved.get() > 0 ? text.text("materials_partial", model.unresolved.get()) : "",
            true);
        ui.text(node, () -> {
            MaterialPreparation.Page value = model.snapshot.get();
            return value == null || value.complete ? ""
                : text.text(
                    "preparation_progress",
                    value.processedCells,
                    value.totalCells,
                    value.processedExtras,
                    value.totalExtras,
                    value.processedMergeRows);
        }, true);
        ui.text(
            node,
            () -> !model.available() ? text.text("materials_unavailable")
                : !model.problem.get()
                    .isEmpty()
                        ? model.problem.get()
                        : model.loading.get() ? text.text("preparation_loading")
                            : model.known.get() && model.rows.get()
                                .isEmpty() ? text.text("materials_no_match")
                                    : !model.known.get() ? text.text("materials_initial") : "",
            true);
        SceneNode recovery = ui.actions(node)
            .bind(NodeBinding.value(() -> model.rows.get().isEmpty() || !model.problem.get().isEmpty(), SceneNode::visible));
        ui.button(
            recovery,
            () -> text.text("search_clear"),
            PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(
                () -> model.available() && !model.search.text().get().isEmpty(),
                () -> { clearSearch.run(); search.focus.tryExecute(); }))
            .bind(NodeBinding.value(() -> !model.search.text().get().isEmpty(), SceneNode::visible));
        ui.button(
            recovery,
            () -> text.text("materials_reset_filter"),
            PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(
                () -> model.available() && !model.reference.get(),
                () -> model.filter(MaterialPreparation.Filter.ALL)))
            .bind(NodeBinding.value(() -> !model.reference.get() && model.filter.get() != MaterialPreparation.Filter.ALL, SceneNode::visible));
        ui.button(
            recovery,
            () -> text.text("materials_retry"),
            PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(model::canRefresh, model::refresh));
        table = new MaterialTableView(page, ui, text, model, supply, port, choose);
        node.add(table.node());
        node.add(
            ScenePagination.create(
                page,
                page.theme(),
                () -> text.text("page", model.index.get() + 1),
                () -> text.text("first_page"),
                SceneCommand.of(() -> model.canRead() && model.index.get() > 0, model::first),
                () -> text.text("next_page"),
                SceneCommand.of(() -> model.canRead() && model.next.get() != null, model::next)));
    }

    SceneNode node() {
        return node;
    }

    void focus(String key) {
        table.focus(key);
    }

    static String state(MaterialPreparation.Item item) {
        return !item.complete ? "preparation_counting"
            : item.missing == 0 ? "preparation_ready"
                : item.available > 0 ? "preparation_can_load" : "preparation_missing";
    }

    static void metrics(PanelStyle ui, PanelText text, SceneNode parent,
        ReadableSignal<MaterialPreparation.Item> item, ReadableSignal<Boolean> remaining, ReadableSignal<Boolean> reference) {
        SceneNode first = PanelStyle.row(8), second = PanelStyle.row(8);
        parent.add(first)
            .add(second);
        metric(
            ui,
            text,
            first,
            () -> !item.get().complete ? "preparation_counted"
                : remaining.get() ? "preparation_remaining" : "preparation_required",
            () -> item.get().material.count);
        SceneNode stored = PanelStyle.column();
        first.add(stored.bind(NodeBinding.value(() -> !reference.get(), SceneNode::visible)));
        metric(ui, text, stored, "preparation_stored", () -> item.get().stored);
        second.bind(NodeBinding.value(() -> !reference.get(), SceneNode::visible));
        metric(ui, text, second, "preparation_available", () -> item.get().available);
        metric(
            ui,
            text,
            second,
            () -> item.get().complete ? "preparation_shortage" : "preparation_missing_counted",
            () -> item.get().missing);
    }

    private static void metric(PanelStyle ui, PanelText text, SceneNode parent, String label,
        ReadableSignal<Long> value) {
        metric(ui, text, parent, () -> label, value);
    }

    private static void metric(PanelStyle ui, PanelText text, SceneNode parent, ReadableSignal<String> label,
        ReadableSignal<Long> value) {
        SceneNode cell = PanelStyle.cell(parent);
        ui.text(cell, () -> text.text("preparation_metric", text.text(label.get()), value.get()), false);
    }

    static String feedback(PanelText text, MaterialSupplyModel supply, String key) {
        if (!key.equals(supply.operationKey.get())) return "";
        if (supply.moving.get()) return text.text("supply_transferring");
        if (!supply.problem.get()
            .isEmpty()) return supply.problem.get();
        return MaterialSupplyView.feedback(text, supply);
    }
}
