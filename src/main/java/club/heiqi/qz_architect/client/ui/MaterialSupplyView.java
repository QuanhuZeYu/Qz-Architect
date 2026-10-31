package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 实例库存与背包各自维护展示和操作；同页排版归材料工作区。 */
final class MaterialSupplyView {

    private MaterialSupplyView() {}

    static SceneNode status(ScenePageContext page, PanelStyle ui, PanelText text, MaterialSupplyModel model) {
        SceneNode status = PanelStyle.column()
            .gap(2);
        ui.text(
            status,
            () -> model.moving.get() ? text.text("supply_transferring")
                : model.loading.get() ? text.text("supply_loading")
                    : !model.available() ? text.text("unavailable") : "",
            true);
        ui.text(status, () -> model.locked() ? text.text("supply_locked") : "", true);
        ui.text(status, model.problem, false);
        ui.text(status, () -> feedback(text, model), false);
        SceneNode feedback = SceneScrollArea.create(page, status)
            .node()
            .bind(NodeBinding.value(() -> {
                return model.moving.get() || model.loading.get()
                    || !model.available()
                    || model.locked()
                    || !model.problem.get()
                        .isEmpty()
                    || model.result.get() != null;
            }, SceneNode::visible));
        feedback.bind(
            NodeBinding.value(
                () -> PanelStyle.shortViewport(page) ? PanelStyle.em(page) * 3 / 2 : PanelStyle.em(page) * 4,
                (node, height) -> node.size(Size.fill(1), Size.fixed(height))));
        return feedback;
    }

    static String feedback(PanelText text, MaterialSupplyModel model) {
        Materials.Result result = model.result.get();
        return result == null ? ""
            : text
                .text(model.filling.get() ? "supply_filled" : "supply_withdrawn", result.actualMoved, result.requested)
                + (result.code == Materials.Code.STALE ? " · " + text.text("supply_changed") : "")
                + (result.unresolved > 0 ? " · " + text.text("supply_unresolved", result.unresolved) : "")
                + (result.reconstructionUnavailable ? " · " + text.text("supply_reconstruction_unavailable") : "")
                + (result.diagnostic.isEmpty() ? "" : " · " + result.diagnostic);
    }

    static SceneNode inventory(ScenePageContext page, PanelStyle ui, PanelText text, MaterialSupplyModel model,
        InstancePort port) {
        SceneNode container = PanelStyle.full(PanelStyle.column());
        ui.heading(container, "supply_inventory");
        ui.label(container, "supply_withdraw_hint", true)
            .bind(NodeBinding.value(() -> !PanelStyle.shortViewport(page), SceneNode::visible));
        SceneNode body = PanelStyle.column();
        container.add(body);
        ui.text(
            body,
            () -> model.snapshot.get() != null && model.rows.get()
                .isEmpty() ? text.text("supply_inventory_empty") : "",
            true);
        MaterialGridView<Materials.Row, String> grid = new MaterialGridView<>(page, model.rows, row -> row.key);
        container.add(grid.create(row -> stored(page, ui, text, model, port, row, grid)));
        container.add(
            ScenePagination.create(
                page,
                page.theme(),
                () -> text.text("page", model.index.get() + 1),
                () -> text.text("first_page"),
                SceneCommand.of(() -> model.canRead() && model.index.get() > 0, model::first),
                () -> text.text("next_page"),
                SceneCommand.of(() -> model.canRead() && model.hasNext(), model::next)));
        return container;
    }

    private static SceneNode stored(ScenePageContext page, PanelStyle ui, PanelText text, MaterialSupplyModel model,
        InstancePort port, ReadableSignal<Materials.Row> row, MaterialGridView<Materials.Row, String> grid) {
        Owner owner = page.scope()
            .child();
        ReadableSignal<MaterialDemand.Row> display = page.domain()
            .computed(
                owner,
                () -> row.get()
                    .material());
        ReadableSignal<String> name = page.domain()
            .computed(
                owner,
                () -> MaterialItemView.name(
                    port,
                    display.get(),
                    row.get()
                        .displayProblem()));
        SceneNode holder = PanelStyle.column()
            .own(owner), card = ui.card(holder);
        card.padding(0);
        SceneNode content = PanelStyle.column();
        content.add(
            MaterialItemView.create(
                page,
                port,
                display,
                () -> row.get()
                    .displayProblem())
                .bind(
                    NodeBinding.value(
                        () -> PanelStyle.em(page) * 2,
                        (node, size) -> node.size(Size.fixed(size), Size.fixed(size)))));
        SceneNode names = PanelStyle.column()
            .clip(true);
        content.add(names);
        ui.ellipsis(names, name, false)
            .size(Size.fill(1), Size.natural());
        ui.ellipsis(names, () -> details(text, row.get().damage, row.get().hasTag, row.get().key), true)
            .size(Size.fill(1), Size.natural());
        SceneNode amount = PanelStyle.column();
        content.add(amount);
        ui.text(amount, () -> text.text("supply_stored", row.get().stored), false);
        ui.label(amount, "supply_withdraw", true);
        SceneNode action = ui
            .retainedAction(
                card,
                () -> text.text("supply_stored_card", name.get(), row.get().stored),
                content,
                () -> row.get().stored > 0,
                SceneCommand.of(() -> model.canTransfer() && row.get().stored > 0, () -> model.withdraw(row.get())))
            .size(Size.fill(1), Size.natural());
        grid.track(row.get().key, "detail", action);
        SceneTooltip.attach(
            page,
            action,
            () -> SceneTooltip.Content.text(
                MaterialItemView.tooltip(
                    port,
                    display.get(),
                    row.get()
                        .displayProblem())
                    + "\n"
                    + row.get().identity
                    + "\n"
                    + details(text, row.get().damage, row.get().hasTag, row.get().key)));
        return holder;
    }

    static SceneNode backpack(ScenePageContext page, PanelStyle ui, SceneNode slots) {
        SceneNode container = PanelStyle.full(PanelStyle.column());
        ui.heading(container, "supply_backpack");
        ui.label(container, "supply_fill_hint", true);
        SceneNode body = PanelStyle.column();
        body.add(slots);
        container.add(
            SceneScrollArea.create(page, body, new SceneScrollArea.Options().axes(SceneScrollArea.Axes.BOTH))
                .node());
        return container;
    }

    private static String details(PanelText text, int damage, boolean hasTag, String key) {
        return MaterialBackpackView.details(text, damage, hasTag, key);
    }
}
