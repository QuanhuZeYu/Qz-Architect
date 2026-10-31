package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDataTable;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.control.SceneVirtualList;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.runtime.BindingActivation;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 材料事实逐行对照；表头、双向滚动、虚拟化和稳定键焦点统一归标准数据表。 */
final class MaterialTableView {

    private final ScenePageContext page;
    private final PanelStyle ui;
    private final PanelText text;
    private final MaterialPreparationModel model;
    private final MaterialSupplyModel supply;
    private final InstancePort port;
    private final Consumer<MaterialPreparation.Item> detail;
    private final SceneAppearance appearance;
    private final SceneDataTable<MaterialPreparation.Item, String, String> table;
    private String pendingFocus;
    private BooleanSupplier focusCurrent;

    MaterialTableView(ScenePageContext page, PanelStyle ui, PanelText text, MaterialPreparationModel model,
        MaterialSupplyModel supply, InstancePort port, Consumer<MaterialPreparation.Item> detail) {
        this.page = page;
        this.ui = ui;
        this.text = text;
        this.model = model;
        this.supply = supply;
        this.port = port;
        this.detail = detail;
        appearance = new SceneAppearance(page, page.theme());
        List<SceneDataTable.Column<MaterialPreparation.Item, String>> columns = Arrays.asList(
            new SceneDataTable.Column<>("material", () -> Size.fill(1).bounds(PanelStyle.em(page) * 22, Integer.MAX_VALUE),
                () -> header(() -> text.text("materials_column_material"), false), this::material),
            number("demand", () -> text.text(model.reference.get() ? "materials_column_total" : "materials_column_demand"),
                item -> (item.complete ? "" : "≥ ") + item.material.count),
            number("stored", () -> text.text("preparation_stored"), item -> Long.toString(item.stored)),
            number("available", () -> text.text("preparation_available"), item -> Long.toString(item.available)),
            number("missing", () -> text.text("preparation_shortage"),
                item -> (item.complete ? "" : "≥ ") + item.missing),
            new SceneDataTable.Column<>("status", () -> Size.fixed(PanelStyle.em(page) * 10),
                () -> header(() -> text.text("materials_column_status"), false), this::status),
            new SceneDataTable.Column<>("actions", () -> Size.fixed(PanelStyle.em(page) * 12),
                () -> header(() -> text.text("materials_column_actions"), false), this::actions));
        table = SceneDataTable.create(page, model.rows, item -> item.key, () -> columns,
            () -> new SceneDataTable.Options().rows(new SceneVirtualList.Options()
                .estimatedRowHeight(PanelStyle.em(page) * 3).overscan(PanelStyle.em(page) * 6)),
            page.domain().computed(appearance.scope, () -> appearance.colors.get().editorTheme()));
        table.node().bind((runtime, self, scope) -> {
            scope.own(runtime.observeGeometry(self, geometry -> {
                if (pendingFocus == null) return;
                if (!focusCurrent.getAsBoolean()) { pendingFocus = null; return; }
                if (!runtime.interactive(self)) return;
                String key = pendingFocus;
                pendingFocus = null;
                table.rows().focus(key);
            }));
            return new BindingActivation() {
                @Override public void refresh() {}
                @Override public void close() { pendingFocus = null; focusCurrent = null; }
            };
        });
        table.node().own(appearance.scope)
            .bind(NodeBinding.semantics(() -> SceneSemantics.builder().name(text.text("materials_table")).build()));
    }

    SceneNode node() { return table.node(); }

    void focus(String key) {
        // 窄窗返回先改变可见性意图，等标准呈现提交后再交给虚拟行恢复焦点。
        pendingFocus = key;
        focusCurrent = page.runtime().focusRouter().captureRange()::current;
    }

    private SceneDataTable.Column<MaterialPreparation.Item, String> number(String key, ReadableSignal<String> title,
        java.util.function.Function<MaterialPreparation.Item, String> value) {
        ReadableSignal<Size> width = page.domain().computed(appearance.scope, () -> {
            // 按完整值与列头保守预留字符空间，字号、语言和当前页更新时共同失效。
            int characters = Math.max(4, title.get().length());
            if (!model.reference.get() || key.equals("demand"))
                for (MaterialPreparation.Item item : model.rows.get()) characters = Math.max(characters, value.apply(item).length());
            return Size.fixed(PanelStyle.em(page) * (characters + 2));
        });
        return new SceneDataTable.Column<>(key, width,
            () -> header(title, true), row -> {
                SceneNode content = numeric(() -> model.reference.get() && !key.equals("demand") ? "—" : value.apply(row.get()));
                return cell(row, content, false);
            });
    }

    private SceneNode header(ReadableSignal<String> title, boolean number) {
        SceneNode content;
        if (number) content = numeric(title);
        else {
            content = PanelStyle.column().gap(0);
            ui.ellipsis(content, title, false).size(Size.fill(1), Size.natural());
        }
        SceneNode header = cell(null, content, true);
        SceneTooltip.attach(page, header, () -> SceneTooltip.Content.text(title.get() + "\n" + text.text("materials_table_hint")));
        return header;
    }

    private SceneNode numeric(ReadableSignal<String> value) {
        SceneNode line = PanelStyle.row(0);
        line.add(new SceneNode().size(Size.fill(1), Size.fixed(1)));
        SceneNode label = ui.ellipsis(line, value, false).size(Size.natural(), Size.natural());
        SceneTooltip.attach(page, label, () -> SceneTooltip.Content.text(value.get()));
        return line;
    }

    private SceneNode material(ReadableSignal<MaterialPreparation.Item> row) {
        SceneNode content = PanelStyle.row(6);
        content.add(port.materialIcon(page, () -> row.get().material).bind(NodeBinding.value(
            () -> Math.max(1, PanelStyle.em(page) * 3 / 2),
            (self, size) -> self.size(Size.fixed(size), Size.fixed(size)))));
        ui.ellipsis(content, () -> port.materialName(row.get().material), false).size(Size.fill(1), Size.natural());
        SceneNode holder = PanelStyle.column().gap(0);
        SceneNode choose = ui.entry(holder, () -> text.text("materials_select_row", port.materialName(row.get().material)),
            content, () -> selected(row), SceneCommand.of(model::available, () -> model.select(row.get())))
            .size(Size.fill(1), Size.natural());
        SceneTooltip.attach(page, choose, () -> SceneTooltip.Content.text(port.materialTooltip(row.get().material) + "\n"
            + row.get().material.identity + "\n" + MaterialBackpackView.details(text, row.get().material.damage,
                row.get().material.dataBytes() > 0, row.get().key)));
        return cell(row, holder, false);
    }

    private SceneNode status(ReadableSignal<MaterialPreparation.Item> row) {
        SceneNode content = PanelStyle.column().gap(0);
        ui.ellipsis(content, () -> {
            if (model.reference.get()) return text.text("materials_column_reference");
            String feedback = MaterialPreparationView.feedback(text, supply, row.get().key);
            return feedback.isEmpty() ? text.text(MaterialPreparationView.state(row.get())) : feedback;
        }, true).size(Size.fill(1), Size.natural());
        return cell(row, content, false);
    }

    private SceneNode actions(ReadableSignal<MaterialPreparation.Item> row) {
        SceneNode content = PanelStyle.row(4);
        SceneNode load = ui.retainedButton(content, () -> text.text("materials_load_row"), PanelStyle.ActionStyle.STANDARD,
            () -> model.loadable(row.get()) > 0 && !supply.locked(),
            SceneCommand.of(() -> model.canTransfer() && model.loadable(row.get()) > 0, () -> {
                model.select(row.get());
                model.replenish(row.get(), row.get().missing);
            })).bind(NodeBinding.value(() -> !model.reference.get(), SceneNode::visible))
            .bind(NodeBinding.semantics(() -> SceneSemantics.builder()
                .name(text.text("materials_load_named", port.materialName(row.get().material))).build()));
        SceneTooltip.attach(page, load, () -> SceneTooltip.Content.text(
            text.text(supply.creative() ? "supply_create_hint" : "supply_replenish_hint")));
        ui.button(content, () -> text.text("preparation_more"), PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(model::available, () -> detail.accept(row.get())))
            .bind(NodeBinding.semantics(() -> SceneSemantics.builder()
                .name(text.text("preparation_open", port.materialName(row.get().material))).build()));
        return cell(row, content, false);
    }

    private boolean selected(ReadableSignal<MaterialPreparation.Item> row) {
        return model.selected.get() != null && row.get().key.equals(model.selected.get().key);
    }

    private SceneNode cell(ReadableSignal<MaterialPreparation.Item> row, SceneNode content, boolean header) {
        SceneNode inside = SceneLayouts.center(content)
            .bind(NodeBinding.value(() -> Math.max(2, PanelStyle.em(page) / 4), SceneNode::padding))
            .bind(NodeBinding.value(() -> header ? appearance.colors.get().hover
                : selected(row) ? appearance.colors.get().selected : appearance.colors.get().background, SceneNode::background));
        SceneNode cell = PanelStyle.column().gap(0).padding(1).add(inside)
            .bind(NodeBinding.value(() -> PanelStyle.em(page) * 3,
                (self, height) -> self.size(Size.fill(1), Size.fixed(height))))
            .bind(NodeBinding.value(() -> appearance.colors.get().border, SceneNode::background));
        if (!header) cell.onClick(() -> { if (model.available()) model.select(row.get()); });
        return cell;
    }
}
