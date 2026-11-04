package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;

import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneTabs;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.BindingActivation;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 游戏和桌面共用实例工作面；业务作业独立于页面，确认和返回由正式 scene 层处理。 */
final class InstancePanel implements AutoCloseable {

    enum Section {
        BUILD,
        MATERIALS,
        POSITION,
        DISPLAY,
        MANAGE
    }

    private final ScenePageContext page;
    private final PanelStyle ui;
    private final InstanceInteraction model;
    private final MaterialPreparationModel materials;
    private MaterialWorkspaceView materialWorkspace;
    private final MaterialSupplyModel supply;
    private final InstanceDisplayModel display;
    private final Signal<Section> selected;
    private final PanelText text;
    private final Runnable onLeave;
    private final SceneNode root;
    private final InstancePort port;
    private boolean closed, closing;

    InstancePanel(ScenePageContext page, InstancePort port, UUID instance, PanelText text, Runnable onLeave) {
        this(page, port, instance, text, onLeave, Section.BUILD);
    }

    InstancePanel(ScenePageContext page, InstancePort port, UUID instance, PanelText text, Runnable onLeave,
        Section initial) {
        this.page = page;
        this.text = text;
        this.onLeave = onLeave;
        this.port = port;
        ui = new PanelStyle(page, text);
        model = new InstanceInteraction(page, port, instance, text);
        display = new InstanceDisplayModel(page, model, port, text);
        supply = new MaterialSupplyModel(page, model, port);
        materials = new MaterialPreparationModel(page, model, supply, port);
        selected = page.domain()
            .signal(initial);
        SceneNode panel = PanelStyle.full(PanelStyle.column());
        ui.surface(panel);
        // 页签内容会卸载重建；模型由整个实例根持有，退出意图后到真正卸载前保持可读。
        panel.own(display);
        ui.header(panel, "interaction", "interaction_hint", this::leave);
        overview(panel);
        panel.add(
            ui.pages(
                () -> Arrays.asList(
                    new SceneTabs.Tab<>(Section.BUILD, () -> text.text("tab_build"), this::build),
                    new SceneTabs.Tab<>(Section.MATERIALS, () -> text.text("tab_materials"), () -> materials(port)),
                    new SceneTabs.Tab<>(Section.POSITION, () -> text.text("tab_position"), this::position),
                    new SceneTabs.Tab<>(Section.DISPLAY, () -> text.text("tab_display"),
                        () -> InstanceDisplayView.create(page, ui, text, display)),
                    new SceneTabs.Tab<>(Section.MANAGE, () -> text.text("tab_manage"), this::manage)),
                selected,
                next -> {
                    if (!closed && !closing && !model.confirming()) {
                        select(next);
                    }
                })
                .bind(NodeBinding.value(() -> PanelStyle.shortViewport(page) ? 6 : 12, SceneNode::padding)));
        footer(panel);
        root = SceneLayouts.overlay()
            .add(PanelStyle.frame(page, panel, () -> selected.get() == Section.MATERIALS));
        root.add(confirmation(false));
        root.add(confirmation(true));
        root.onEscape(() -> {
            if (model.confirming()) model.cancelConfirm();
            else if (selected.get() != Section.MATERIALS || materialWorkspace == null || !materialWorkspace.back())
                leave();
            return true;
        });
        club.heiqi.uilib.ui.reactive.Owner factsOwner = page.scope()
            .child();
        root.own(factsOwner);
        // 回读与作业事实变化主动驱动材料页；桌面和游戏宿主沿同一信号闭环。
        page.domain()
            .effect(factsOwner, () -> {
                selected.get();
                model.facts.get();
                model.construction.get();
                supply.snapshot.get();
                port.post(() -> { if (!closed && !closing) pollMaterials(); });
            });
        root.bind((runtime, node, bindingOwner) -> new BindingActivation() {

            @Override
            public void refresh() {}

            @Override
            public void close() {
                InstancePanel.this.close();
            }
        });
    }

    private void overview(SceneNode panel) {
        SceneNode context = PanelStyle.column().gap(4)
            .bind(NodeBinding.value(() -> PanelStyle.shortViewport(page) ? 4 : 10, SceneNode::padding));
        panel.add(context);
        SceneNode identity = ui.actions(context);
        ui.text(identity, () -> text.text("workspace_current", PanelStyle.shortId(model.id)), false)
            .size(Size.natural(), Size.natural());
        ui.text(identity, () -> {
            InstanceFacts facts = model.facts.get();
            return facts == null ? "" : text.text("workspace_dimension", facts.dimension);
        }, true).size(Size.natural(), Size.natural());
        SceneNode metadata = ui.actions(context);
        ui.text(metadata, () -> {
            InstanceFacts facts = model.facts.get();
            return facts == null ? "" : text.text("anchor", facts.transform.anchor(Axis.X),
                facts.transform.anchor(Axis.Y), facts.transform.anchor(Axis.Z));
        }, true).size(Size.natural(), Size.natural());
        ui.text(metadata, () -> {
            InstanceFacts facts = model.facts.get();
            return facts == null ? "" : text.text("workspace_blueprint_size", facts.sizeX, facts.sizeY, facts.sizeZ);
        }, true).size(Size.natural(), Size.natural());
        ui.text(metadata, () -> {
            InstanceFacts facts = model.facts.get();
            return facts == null ? "" : text.text("workspace_tracking", text.text("tracking_"
                + facts.construction.tracking.name().toLowerCase(Locale.ROOT) + "_short"));
        }, true).size(Size.natural(), Size.natural())
            .bind(NodeBinding.value(() -> !PanelStyle.shortViewport(page), SceneNode::visible));
        ui.text(metadata, () -> display.view() == null ? ""
            : text.text(display.view().enabled ? "workspace_projection_visible" : "workspace_projection_hidden"), true)
            .size(Size.natural(), Size.natural())
            .bind(NodeBinding.value(() -> !PanelStyle.shortViewport(page), SceneNode::visible));
    }

    private void select(Section next) {
        if (closed || closing || model.confirming()) return;
        selected.set(next);
        pollMaterials();
    }

    private SceneNode materials(InstancePort port) {
        materialWorkspace = new MaterialWorkspaceView(page, ui, text, materials, supply, port);
        return materialWorkspace.node();
    }

    private void pollMaterials() {
        boolean active = selected.get() == Section.MATERIALS;
        supply.poll(active);
        materials.poll(active);
    }

    private SceneNode build() {
        return InstanceConstructionView.create(page, ui, text, model, port, () -> select(Section.MATERIALS));
    }

    private SceneNode position() {
        SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scroll(container);
        body.padding(0);
        SceneNode position = ui.card(body);
        ui.heading(position, "position_title");
        position.add(new PositionEditor(page, ui, model, text).node);
        button(ui.actions(position), "position_grab", PanelStyle.ActionStyle.STANDARD, model::canGrab, model::grab);
        ui.label(position, "position_hint", true);
        body.add(new OrientationEditor(page, ui, model, text).node);
        return container;
    }

    private SceneNode manage() {
        SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scroll(container);
        body.padding(0);
        SceneNode identity = ui.card(body);
        ui.heading(identity, "instance_detail");
        ui.text(identity, () -> {
            InstanceFacts f = model.facts.get();
            return f == null ? "" : text.text("workspace_identifier", f.id);
        }, true);
        SceneNode removal = ui.card(body);
        ui.heading(removal, "interaction_remove_title");
        ui.label(removal, "interaction_remove_hint", true);
        button(ui.actions(removal), "workspace_recover_materials", PanelStyle.ActionStyle.STANDARD,
            model::current, () -> select(Section.MATERIALS));
        ui.text(removal, () -> model.constructionBusy() ? text.text("interaction_remove_stop_first") : "", true);
        button(
            ui.actions(removal),
            "interaction_remove",
            PanelStyle.ActionStyle.DANGER,
            model::canRemove,
            model::askRemove);
        return container;
    }

    private void footer(SceneNode panel) {
        SceneNode footer = ui.footer(panel), status = ui.actions(footer);
        status.bind(
            NodeBinding.value(
                () -> !PanelStyle.shortViewport(page) || selected.get() != Section.MATERIALS
                    || model.construction.get() != null,
                SceneNode::visible));
        ui.text(status, () -> {
            ConstructionStatus restore = model.construction.get();
            return restore == null ? text.text("restore_idle")
                : text.text(
                    "state_" + restore.state.name()
                        .toLowerCase(Locale.ROOT));
        }, false)
            .size(Size.natural(), Size.natural());
        ui.text(status, () -> {
            ConstructionStatus restore = model.construction.get();
            return restore == null ? "" : text.text("restore_progress", restore.completed, restore.total);
        }, true)
            .size(Size.natural(), Size.natural());
        ui.text(status, () -> {
            ConstructionStatus restore = model.construction.get();
            return restore == null ? "" : text.text("construction_stage_" + restore.stage.name().toLowerCase(Locale.ROOT));
        }, true).size(Size.natural(), Size.natural());
        button(status, "workspace_job_detail", PanelStyle.ActionStyle.QUIET, () -> true, () -> select(Section.BUILD))
            .bind(NodeBinding.value(() -> model.construction.get() != null && selected.get() != Section.BUILD, SceneNode::visible));
        SceneNode feedback = PanelStyle.column();
        SceneNode viewport = SceneScrollArea.create(page, feedback)
            .node();
        footer.add(viewport);
        viewport.bind(
            NodeBinding.value(
                () -> Math.max(
                    1,
                    Math.min(
                        PanelStyle.em(page) * 3,
                        page.viewportHeight()
                            .get() / 6)),
                (node, height) -> node.size(
                    Size.fill(1),
                    Size.natural()
                        .bounds(0, height))));
        ui.text(feedback, () -> {
            String key = model.notice.get();
            return key.isEmpty() ? "" : text.text(key);
        }, true);

        ui.text(feedback, model::feedback, false);
        viewport.bind(NodeBinding.value(() -> {
            return !model.notice.get()
                .isEmpty()
                || !model.feedback()
                    .isEmpty();
        }, SceneNode::visible));
        SceneNode actions = ui.actions(footer);
        button(
            actions,
            () -> text.text(model.constructionBusy() ? "state_stopping"
                : model.creative.get() ? "restore_start" : "survival_start"),
            PanelStyle.ActionStyle.PRIMARY,
            model::canStart,
            model::askRestore).bind(NodeBinding.value(() -> !model.running(), SceneNode::visible));
        button(actions, "restore_stop", PanelStyle.ActionStyle.STANDARD, model::canStop, model::stop)
            .bind(NodeBinding.value(model::running, SceneNode::visible));
        button(actions, "return_world", PanelStyle.ActionStyle.QUIET, () -> true, this::leave);
    }

    private SceneNode confirmation(boolean remove) {
        ReadableSignal<String> title = () -> text.text(
            remove ? "interaction_remove_confirm_title"
                : model.creative.get() ? "restore_confirm_title" : "survival_confirm_title");
        SceneNode header = PanelStyle.column();
        ui.text(header, title, false);
        SceneNode body = PanelStyle.full(PanelStyle.column())
            .scrollable(true)
            .clip(true);
        ui.text(
            body,
            () -> text.text(
                remove ? "interaction_remove_confirm_hint"
                    : !model.creative.get() ? "survival_confirm_hint"
                        : model.originalOrientation() ? "restore_confirm_hint" : "restore_semantic_confirm_hint",
                PanelStyle.shortId(model.id)),
            true);
        ui.text(body, () -> {
            InstanceFacts facts = model.facts.get();
            return facts == null ? "" : text.text("anchor", facts.transform.anchor(Axis.X),
                facts.transform.anchor(Axis.Y), facts.transform.anchor(Axis.Z));
        }, false);
        if (!remove) ui.text(
            body,
            () -> text.text(
                !model.creative.get() ? "survival_warning"
                    : model.originalOrientation() ? "restore_warning" : "restore_semantic_warning"),
            true);
        SceneNode actions = SceneLayouts.wrap(8);
        SceneNode cancel = button(
            actions,
            "cancel",
            PanelStyle.ActionStyle.STANDARD,
            () -> !model.operating.get(),
            model::cancelConfirm);
        button(
            actions,
            () -> text.text(
                remove ? "interaction_remove_confirm" : model.creative.get() ? "restore_confirm" : "survival_confirm"),
            PanelStyle.ActionStyle.DANGER,
            () -> remove ? model.removeConfirm.get() && model.canRemove() : model.confirm.get() && model.canStart(),
            remove ? model::remove : model::start);
        return SceneDialog.create(
            page,
            page.theme(),
            remove ? model.removeConfirm : model.confirm,
            () -> new SceneDialog.Options(
                title.get(),
                PanelStyle.em(page) * 38,
                Math.max(
                    1,
                    Math.min(
                        page.viewportHeight()
                            .get() - PanelStyle.em(page) * 2,
                        PanelStyle.em(page) * (remove ? 15 : 19)))),
            new SceneDialog.Content(header, body, actions, cancel, model::cancelConfirm));
    }

    SceneNode node() {
        return root;
    }

    void feedback(String message) {
        model.problem.set(message);
    }

    private SceneNode button(SceneNode parent, String key, PanelStyle.ActionStyle style,
        ReadableSignal<Boolean> enabled, Runnable action) {
        return button(parent, () -> text.text(key), style, enabled, action);
    }

    private SceneNode button(SceneNode parent, ReadableSignal<String> label, PanelStyle.ActionStyle style,
        ReadableSignal<Boolean> enabled, Runnable action) {
        return ui.button(
            parent,
            label,
            style,
            SceneCommand.of(() -> !closed && !closing && model.current() && enabled.get(), action));
    }

    void poll() {
        if (closed || closing) return;
        if (!model.current()) {
            leave();
            return;
        }
        model.poll();
        display.synchronize();
        pollMaterials();
    }

    private void leave() {
        if (closed || closing) return;
        closing = true;
        supply.close();
        materials.close();
        model.close();
        onLeave.run();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        supply.close();
        materials.close();
        model.close();
    }
}
