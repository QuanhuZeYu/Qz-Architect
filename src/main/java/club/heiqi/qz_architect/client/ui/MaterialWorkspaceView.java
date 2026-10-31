package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.uilib.ui.host.minecraft.control.MinecraftInventory;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 网格是主工作区；小窗按需打开辅助区，大窗并列详情、背包和库存入口。 */
final class MaterialWorkspaceView {

    private enum Auxiliary {
        DETAIL,
        BACKPACK,
        INVENTORY
    }

    private final ScenePageContext page;
    private final MaterialPreparationModel model;
    private final Signal<Auxiliary> mode;
    private final Signal<Boolean> auxiliary;
    private final MaterialPreparationView cards;
    private final SceneNode node;

    MaterialWorkspaceView(ScenePageContext page, PanelStyle ui, PanelText text, MaterialPreparationModel model,
        MaterialSupplyModel supply, InstancePort port) {
        this.page = page;
        this.model = model;
        mode = page.domain()
            .signal(Auxiliary.DETAIL);
        auxiliary = page.domain()
            .signal(false);
        node = PanelStyle.full(PanelStyle.column())
            .gap(6);
        SceneNode perspectives = ui.actions(node);
        ui.choice(perspectives, () -> text.text("materials_remaining"), () -> !model.reference.get(),
            SceneCommand.of(model::available, () -> model.reference(false)));
        ui.choice(perspectives, () -> text.text("materials_total_reference"), model.reference,
            SceneCommand.of(model::available, () -> model.reference(true)));
        SceneNode actions = ui.actions(node);
        SceneNode replenish = ui.button(
            actions,
            () -> text.text("supply_replenish"),
            PanelStyle.ActionStyle.PRIMARY,
            SceneCommand.of(model::canTransfer, supply::replenish));
        SceneTooltip.attach(
            page,
            replenish,
            () -> SceneTooltip.Content
                .text(text.text(supply.creative() ? "supply_create_all_hint" : "supply_replenish_hint")));
        ui.button(
            actions,
            () -> text.text("refresh"),
            PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> supply.canRead() || model.canRefresh(), () -> {
                if (supply.canRead()) supply.refresh();
                if (model.canRefresh()) model.refresh();
            }));
        ui.button(
            actions,
            () -> text.text("supply_backpack"),
            PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(() -> true, () -> open(Auxiliary.BACKPACK)));
        ui.button(
            actions,
            () -> text.text("supply_inventory"),
            PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(() -> true, () -> open(Auxiliary.INVENTORY)));
        ui.label(node, "preparation_scope_hint", true)
            .bind(NodeBinding.value(() -> !PanelStyle.shortViewport(page), SceneNode::visible));
        cards = new MaterialPreparationView(page, ui, text, model, supply, port, item -> {
            model.select(item);
            open(Auxiliary.DETAIL);
        });
        SceneNode primary = cards.node()
            .bind(NodeBinding.value(() -> wide() || !auxiliary.get(), SceneNode::visible));
        SceneNode side = PanelStyle.full(PanelStyle.column())
            .gap(6)
            .padding(6);
        SceneNode sideActions = ui.actions(side);
        ui.button(
            sideActions,
            () -> text.text("preparation_back"),
            PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> true, this::back))
            .bind(NodeBinding.value(() -> !wide(), SceneNode::visible));
        for (Auxiliary value : Auxiliary.values()) ui.choice(
            sideActions,
            () -> text.text(
                "preparation_side_" + value.name()
                    .toLowerCase(java.util.Locale.ROOT)),
            () -> mode.get() == value,
            SceneCommand.of(() -> true, () -> open(value)));
        side.add(
            MaterialDetailView.create(page, ui, text, model, supply, port)
                .bind(NodeBinding.value(() -> mode.get() == Auxiliary.DETAIL, SceneNode::visible)));
        MinecraftInventory<Materials.Source> backpack = MaterialBackpackView.create(
            page,
            text,
            supply,
            port,
            () -> (wide() ? PanelStyle.em(page) * 29 : PanelStyle.panelWidth(page)) - PanelStyle.em(page) * 3,
            () -> model.selected.get() == null ? "" : model.selected.get().key);
        side.add(
            MaterialSupplyView.backpack(page, ui, backpack.node())
                .bind(NodeBinding.value(() -> mode.get() == Auxiliary.BACKPACK, SceneNode::visible)));
        side.add(
            MaterialSupplyView.inventory(page, ui, text, supply, port)
                .bind(NodeBinding.value(() -> mode.get() == Auxiliary.INVENTORY, SceneNode::visible)));
        SceneNode secondary = ui.workspace(side)
            .bind(NodeBinding.value(() -> wide() || auxiliary.get(), SceneNode::visible));
        secondary.bind(
            NodeBinding.value(
                this::wide,
                (self, split) -> self.size(split ? Size.fixed(PanelStyle.em(page) * 29) : Size.fill(1), Size.fill(1))));
        node.add(
            PanelStyle.full(PanelStyle.row(8))
                .add(primary)
                .add(secondary));
        node.add(MaterialSupplyView.status(page, ui, text, supply));
    }

    SceneNode node() {
        return node;
    }

    private boolean wide() {
        return PanelStyle.panelWidth(page) >= PanelStyle.em(page) * 76;
    }

    private void open(Auxiliary value) {
        mode.set(value);
        auxiliary.set(true);
    }

    boolean back() {
        if (!auxiliary.get() && model.selected.get() == null) return false;
        String key = model.selected.get() == null ? null : model.selected.get().key;
        auxiliary.set(false);
        model.selected.set(null);
        if (key != null) cards.focus(key);
        return true;
    }
}
