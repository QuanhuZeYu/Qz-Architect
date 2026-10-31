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
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 一种精确材料对应一张备料卡片，数字与操作就近呈现。 */
final class MaterialPreparationView {

    private final MaterialGridView<MaterialPreparation.Item, String> grid;
    private final SceneNode node;

    MaterialPreparationView(ScenePageContext page, PanelStyle ui, PanelText text, MaterialPreparationModel model,
        MaterialSupplyModel supply, InstancePort port, Consumer<MaterialPreparation.Item> choose) {
        node = PanelStyle.full(PanelStyle.column())
            .gap(4);
        SceneNode query = PanelStyle.row(6);
        node.add(query);
        SceneSearchField.View search = SceneSearchField.create(page, model.search, page.theme(), submission -> {
            model.search.accept(submission, submission.text);
            model.search(submission.text);
        },
            SceneTextField.SubmitPolicy.INPUT,
            () -> text.text("materials_search"),
            () -> text.text("search_clear"),
            () -> {
                model.search.reset("");
                model.search("");
            });
        search.editor.bind(
            NodeBinding.semantics(
                () -> SceneSemantics.builder()
                    .name(text.text("materials_search"))
                    .build()));
        query.add(
            search.node.size(Size.fill(1), Size.natural())
                .bind(NodeBinding.value(model::available, SceneNode::enabled)));
        List<SceneSelect.Option<MaterialPreparation.Filter>> filters = new ArrayList<>();
        for (MaterialPreparation.Filter value : MaterialPreparation.Filter.values()) filters.add(
            new SceneSelect.Option<>(
                value,
                () -> text.text(
                    "preparation_filter_" + value.name()
                        .toLowerCase(Locale.ROOT))));
        query.add(
            SceneSelect
                .create(
                    page,
                    () -> filters,
                    model.filter,
                    model::filter,
                    () -> text.text("preparation_filter_all"),
                    page.theme())
                .bind(NodeBinding.value(() -> !model.reference.get(), SceneNode::enabled))
                .bind(
                    NodeBinding.value(
                        () -> PanelStyle.em(page) * 10,
                        (self, width) -> self.size(Size.fixed(width), Size.natural()))));
        MaterialTrackingView.add(node, ui, text, model);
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
                                .isEmpty() ? text.text("materials_no_match") : "",
            true);
        grid = new MaterialGridView<>(page, model.rows, item -> item.key);
        node.add(grid.create(row -> card(page, ui, text, model, supply, port, row, choose)));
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
        grid.focus(key);
    }

    private SceneNode card(ScenePageContext page, PanelStyle ui, PanelText text, MaterialPreparationModel model,
        MaterialSupplyModel supply, InstancePort port, ReadableSignal<MaterialPreparation.Item> row,
        Consumer<MaterialPreparation.Item> choose) {
        String key = row.get().key;
        SceneNode holder = PanelStyle.column(), card = ui.card(holder)
            .bind(NodeBinding.value(() -> Math.max(4, PanelStyle.em(page) / 4), SceneNode::padding));
        SceneNode content = PanelStyle.column()
            .gap(4);
        SceneNode heading = PanelStyle.row(8);
        content.add(heading);
        heading.add(
            port.materialIcon(page, () -> row.get().material)
                .bind(
                    NodeBinding.value(
                        () -> PanelStyle.em(page) * 5 / 2,
                        (node, size) -> node.size(Size.fixed(size), Size.fixed(size)))));
        SceneNode names = PanelStyle.cell(heading)
            .clip(true);
        ui.ellipsis(names, () -> port.materialName(row.get().material), false)
            .size(Size.fill(1), Size.natural());
        ui.ellipsis(names, () -> {
            String feedback = feedback(text, supply, key);
            return model.reference.get() ? text.text("materials_reference_hint")
                : feedback.isEmpty() ? text.text(state(row.get())) : feedback;
        }, true)
            .size(Size.fill(1), Size.natural());
        metrics(ui, text, content, row, () -> model.snapshot.get() != null && model.snapshot.get().remaining, model.reference);
        SceneNode open = ui
            .entry(
                card,
                () -> text.text("preparation_open", port.materialName(row.get().material)),
                content,
                () -> model.selected.get() != null && key.equals(model.selected.get().key),
                SceneCommand.of(() -> true, () -> choose.accept(row.get())))
            .size(Size.fill(1), Size.natural());
        grid.track(key, "detail", open);
        SceneTooltip.attach(
            page,
            open,
            () -> SceneTooltip.Content.text(
                port.materialTooltip(row.get().material) + "\n"
                    + row.get().material.identity
                    + "\n"
                    + MaterialBackpackView
                        .details(text, row.get().material.damage, row.get().material.dataBytes() > 0, key)));
        SceneNode actions = ui.actions(card);
        SceneNode load = ui.retainedButton(
            actions,
            () -> text.text(
                model.reference.get() ? "materials_reference" : !row.get().complete ? "preparation_counting"
                    : row.get().missing == 0 ? "preparation_ready" : "preparation_load"),
            PanelStyle.ActionStyle.PRIMARY,
            () -> model.loadable(row.get()) > 0 && !supply.locked(),
            SceneCommand.of(
                () -> model.canTransfer() && model.loadable(row.get()) > 0,
                () -> model.replenish(row.get(), row.get().missing)));
        grid.track(key, "load", load);
        SceneTooltip.attach(
            page,
            load,
            () -> SceneTooltip.Content
                .text(text.text(supply.creative() ? "supply_create_hint" : "supply_replenish_hint")));
        grid.track(
            key,
            "more",
            ui.button(
                actions,
                () -> text.text("preparation_more"),
                PanelStyle.ActionStyle.QUIET,
                SceneCommand.of(() -> true, () -> choose.accept(row.get()))));
        return holder;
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
