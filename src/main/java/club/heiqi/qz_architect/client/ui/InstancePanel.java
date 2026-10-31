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
        ui.header(panel, "interaction", "interaction_hint", this::leave);
        SceneNode identity = PanelStyle.column()
            .bind(NodeBinding.value(() -> PanelStyle.shortViewport(page) ? 4 : 12, SceneNode::padding));
        panel.add(identity);
        ui.text(identity, () -> text.text("workspace_current", PanelStyle.shortId(model.id)), false);
        ui.text(identity, () -> {
            InstanceFacts f = model.facts.get();
            return f == null ? ""
                : text.text(
                    "instance_summary",
                    f.transform.anchor(Axis.X),
                    f.transform.anchor(Axis.Y),
                    f.transform.anchor(Axis.Z),
                    f.sizeX,
                    f.sizeY,
                    f.sizeZ);
        }, true);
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
                        selected.set(next);
                        pollMaterials();
                    }
                })
                .bind(NodeBinding.value(() -> PanelStyle.shortViewport(page) ? 6 : 12, SceneNode::padding)));
        footer(panel);
        root = SceneLayouts.overlay()
            .add(PanelStyle.frame(page, panel));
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
        SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scroll(container);
        body.padding(0);
        ConstructionModeView.add(body, ui, text, model);
        SceneNode order = ui.section(body, "order_title", "order_world_hint");
        SceneNode directions = PanelStyle.row(order);
        directions.bind(
            NodeBinding.value(
                () -> PanelStyle.panelWidth(page) < PanelStyle.em(page) * 44 ? SceneNode.Axis.COLUMN
                    : SceneNode.Axis.ROW,
                SceneNode::axis));
        for (Axis axis : Axis.values()) {
            SceneNode pair = PanelStyle.row(4);
            directions.add(pair);
            direction(pair, axis, false);
            direction(pair, axis, true);
        }
        ui.text(order, () -> model.constructionBusy() ? text.text("order_locked") : "", true);
        SceneNode restore = ui.card(body);
        ui.text(restore, () -> text.text(model.creative.get() ? "restore_title" : "survival_title"), false);
        ui.text(
            restore,
            () -> text.text(
                !model.creative.get() ? "survival_summary"
                    : model.originalOrientation() ? "restore_summary" : "restore_semantic_summary"),
            true);
        ui.label(restore, "restore_close_hint", true);
        SceneNode preview = ui.section(body, "preview_status", null);
        ui.text(preview, () -> port.previewProblem(model.id), true);
        ui.button(
            ui.actions(preview),
            () -> text.text("retry_preview"),
            PanelStyle.ActionStyle.STANDARD,
            SceneCommand.of(() -> model.current() && port.previewFailed(model.id), () -> port.retryPreview(model.id)))
            .bind(NodeBinding.value(() -> port.previewFailed(model.id), SceneNode::visible));
        preview.bind(
            NodeBinding.value(
                () -> !port.previewProblem(model.id)
                    .isEmpty(),
                SceneNode::visible));
        button(
            ui.actions(restore),
            "transform_reset",
            PanelStyle.ActionStyle.STANDARD,
            () -> model.canMove() && !model.originalOrientation(),
            model::resetOrientation).bind(NodeBinding.value(() -> !model.originalOrientation(), SceneNode::visible));
        return container;
    }

    private SceneNode position() {
        SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scroll(container);
        body.padding(0);
        body.add(new PositionEditor(page, ui, model, text).node);
        button(ui.actions(body), "position_grab", PanelStyle.ActionStyle.STANDARD, model::canGrab, model::grab);
        body.add(new OrientationEditor(page, ui, model, text).node);
        return container;
    }

    private SceneNode manage() {
        SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scroll(container);
        body.padding(0);
        SceneNode identity = ui.section(body, "instance_detail", null);
        ui.text(identity, () -> {
            InstanceFacts f = model.facts.get();
            return f == null ? "" : text.text("instance", PanelStyle.shortId(f.id), f.dimension);
        }, true);
        SceneNode removal = ui.section(body, "interaction_remove_title", "interaction_remove_hint");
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
        SceneNode feedback = PanelStyle.column();
        SceneNode viewport = SceneScrollArea.create(page, feedback)
            .node();
        footer.add(viewport);
        viewport.bind(
            NodeBinding.value(
                () -> Math.max(
                    1,
                    Math.min(
                        PanelStyle.em(page) * 4,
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
        ui.text(feedback, () -> {
            ConstructionStatus restore = model.construction.get();
            return ConstructionText.detail(text, restore);
        }, true);
        ui.text(feedback, model::feedback, false);
        viewport.bind(NodeBinding.value(() -> {
            ConstructionStatus restore = model.construction.get();
            return !model.notice.get()
                .isEmpty() || restore != null
                || !model.feedback()
                    .isEmpty();
        }, SceneNode::visible));
        SceneNode actions = ui.actions(footer);
        button(
            actions,
            () -> text.text(model.creative.get() ? "restore_start" : "survival_start"),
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

    private void direction(SceneNode parent, Axis axis, boolean reverse) {
        String key = "order_" + axis.name()
            .toLowerCase(Locale.ROOT) + (reverse ? "_negative" : "_positive");
        SceneNode content = PanelStyle.column();
        ui.text(content, axis.name() + (reverse ? "−" : "+"), false);
        ui.entry(
            parent,
            () -> text.text(key),
            content,
            () -> model.direction(axis, reverse),
            SceneCommand.of(() -> !closed && !closing && model.canConfigure(), () -> model.configure(axis, reverse)))
            .size(Size.fill(1), Size.natural());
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
