package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneMasterDetail;
import club.heiqi.uilib.ui.scene.control.ScenePagination;
import club.heiqi.uilib.ui.scene.control.SceneSearchField;
import club.heiqi.uilib.ui.scene.control.SceneTabs;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 浏览与实例管理各有独立内容区；选择更新详情，输入、分页与页面节点持续复用。 */
final class LibraryPage {

    private LibraryPage() {}

    static void open(ClientRuntime client, long[] target, double[] look, boolean instances) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) return;
        GuiScreen origin = mc.currentScreen;
        World world = mc.theWorld;
        EntityPlayer player = mc.thePlayer;
        int dimension = player.dimension;
        SingleplayerSession session = client.session();
        long[] point = target.clone();
        double[] direction = look.clone();
        client.enqueueUi(() -> {
            if (mc.currentScreen != origin || mc.theWorld != world
                || mc.thePlayer != player
                || player.dimension != dimension
                || client.session() != session) return;
            mc.displayGuiScreen(null);
            mc.displayGuiScreen(new Screen(client, point, direction, instances));
        });
    }

    private static final class Screen extends MinecraftSceneScreen {

        private final ClientRuntime client;
        private final Surface[] surface;

        Screen(ClientRuntime client, long[] target, double[] look, boolean instances) {
            this(client, target, look, instances, new Surface[1]);
        }

        private Screen(ClientRuntime client, long[] target, double[] look, boolean instances, Surface[] surface) {
            super(client.uiDomain(), page -> surface[0] = new Surface(page, client, target, look, instances));
            this.client = client;
            this.surface = surface;
        }

        @Override
        public void updateScreen() {
            super.updateScreen();
            client.post(() -> { if (surface[0] != null) surface[0].poll(); });
        }

        @Override
        public boolean doesGuiPauseGame() {
            return false;
        }

        @Override
        public void drawDefaultBackground() {
            if (Minecraft.getMinecraft().theWorld == null) super.drawDefaultBackground();
        }
    }

    private static final class Surface implements AutoCloseable {

        private final ScenePageContext page;
        private final ClientRuntime client;
        private final PanelStyle ui;
        private final LibraryBrowser model;
        private final Signal<Boolean> instanceTab;
        private final SceneEditState search;
        private final Signal<List<SceneNode>> activeInstance;
        private final Signal<Boolean> manageBlueprint;
        private InstancePanel interaction;
        private boolean closed, closing;

        Surface(ScenePageContext page, ClientRuntime client, long[] target, double[] look, boolean instances) {
            this.page = page;
            this.client = client;
            ui = new PanelStyle(page, ToolText::trackedText);
            model = new LibraryBrowser(page, client, target, look);
            instanceTab = page.domain()
                .signal(instances);
            search = new SceneEditState(page.domain(), "");
            activeInstance = page.domain()
                .signal(Collections.emptyList());
            manageBlueprint = page.domain()
                .signal(false);
            page.own(this);
            SceneNode panel = PanelStyle.full(PanelStyle.column());
            ui.surface(panel);
            ui.header(panel, "browser", "library_hint", this::leave);
            SceneNode navigation = ui.actions(panel)
                .padding(12);
            SceneNode tabs = ui.tabs(navigation);
            tab(tabs, "library", false);
            tab(tabs, "instances", true);
            button(
                navigation,
                "settings",
                PanelStyle.ActionStyle.QUIET,
                () -> true,
                () -> DiagnosticsPage.open(client));
            library(panel);
            instances(panel);
            SceneNode footer = ui.footer(panel);
            footer.scrollable(true)
                .clip(true)
                .bind(
                    NodeBinding.value(
                        () -> Math.max(
                            1,
                            Math.min(
                                PanelStyle.em(page) * 5,
                                page.viewportHeight()
                                    .get() / 5)),
                        (node, height) -> node.size(
                            Size.fill(1),
                            Size.natural()
                                .bounds(0, height))));
            footer.bind(
                NodeBinding.value(
                    () -> !model.message()
                        .isEmpty(),
                    SceneNode::visible));
            ui.text(footer, model::message, true);
            SceneNode browser = SceneLayouts.overlay()
                .add(PanelStyle.frame(page, panel));
            browser.bind(
                NodeBinding.value(
                    () -> activeInstance.get()
                        .isEmpty(),
                    SceneNode::visible));
            browser.add(LibraryManagement.confirmation(page, ui, model));
            browser.add(removeConfirmation());
            browser.onEscape(this::back);
            SceneNode workspace = PanelStyle.full(PanelStyle.column())
                .gap(0)
                .bind(NodeBinding.ownedChildren(activeInstance));
            workspace.bind(
                NodeBinding.value(
                    () -> !activeInstance.get()
                        .isEmpty(),
                    SceneNode::visible));
            page.mountOwned(
                SceneLayouts.overlay()
                    .add(browser)
                    .add(workspace));
            page.domain()
                .effect(page.scope(), () -> { if (model.placed.get() != null) instanceTab.set(true); });
            model.poll();
        }

        private boolean wide() {
            return PanelStyle.panelWidth(page) >= PanelStyle.em(page) * 48;
        }

        private boolean interactive() {
            return !closing && !closed
                && model.actionable()
                && !model.deleting()
                && !search.snapshot()
                    .get().composing
                && !model.name.snapshot()
                    .get().composing;
        }

        private void tab(SceneNode parent, String key, boolean instances) {
            SceneNode content = PanelStyle.column()
                .size(Size.natural(), Size.natural());
            ui.label(content, key, false);
            ui.entry(
                parent,
                () -> ToolText.trackedText(key),
                content,
                () -> instanceTab.get() == instances,
                SceneCommand.of(this::interactive, () -> instanceTab.set(instances)))
                .size(Size.natural(), Size.natural());
        }

        private SceneNode section(SceneNode panel, boolean instances) {
            SceneNode section = PanelStyle.full(PanelStyle.column())
                .padding(12);
            panel.add(section);
            section.bind(NodeBinding.value(() -> instanceTab.get() == instances, SceneNode::visible));
            return section;
        }

        private void split(SceneNode parent, SceneNode list, SceneNode detail, ReadableSignal<Boolean> selected) {
            parent.add(SceneMasterDetail.create(page, list, detail, () -> {
                boolean split = wide();
                return new SceneMasterDetail.Policy(split, split || selected.get(), 2, 3, 0, 0);
            })
                .gap(6));
        }

        private void library(SceneNode panel) {
            SceneNode section = section(panel, false);
            SceneNode list = PanelStyle.full(PanelStyle.column()), detail = PanelStyle.full(PanelStyle.column());
            split(section, list, detail, () -> model.selected.get() != null);
            SceneNode toolbar = PanelStyle.row(8);
            list.add(toolbar);
            toolbar.add(SceneSearchField.create(page, search, page.theme(), submission -> {
                search.accept(submission, submission.text);
                model.search(submission.text);
            },
                SceneTextField.SubmitPolicy.INPUT,
                () -> ToolText.trackedText("search"),
                () -> ToolText.trackedText("search_clear"),
                () -> {
                    search.reset("");
                    model.search("");
                }).node.bind(NodeBinding.value(() -> !model.operating.get(), SceneNode::enabled)));
            SceneNode refresh = button(
                toolbar,
                "refresh",
                PanelStyle.ActionStyle.STANDARD,
                () -> !model.loading.get(),
                model::refresh);
            refresh.bind(
                NodeBinding
                    .value(() -> PanelStyle.em(page) * 6, (n, width) -> n.size(Size.fixed(width), Size.natural())));
            toolbar.bind(
                NodeBinding
                    .value(this::wide, (node, value) -> node.axis(value ? SceneNode.Axis.ROW : SceneNode.Axis.COLUMN)));
            ui.text(
                list,
                () -> ToolText.trackedText(
                    "library_result_count",
                    model.cards.get()
                        .size()),
                true);
            SceneNode results = ui.scroll(list);
            ui.text(results, () -> {
                if (!model.ready.get()) return model.availability();
                if (model.loading.get()) return ToolText.trackedText("loading");
                if (!model.queryProblem.get()
                    .isEmpty()) return model.queryProblem.get();
                return model.cards.get()
                    .isEmpty() ? ToolText.trackedText("empty") : "";
            }, true)
                .bind(
                    NodeBinding.value(
                        () -> !model.ready.get() || model.loading.get()
                            || !model.queryProblem.get()
                                .isEmpty()
                            || model.cards.get()
                                .isEmpty(),
                        SceneNode::visible));
            SceneNode rows = PanelStyle.column();
            results.add(rows);
            // 本页条目按蓝图身份协调，选择、加载和状态更新复用既有内容树。
            rows.bind(NodeBinding.repeat(model.cards, card -> card.identity.id, card -> {
                SceneNode content = PanelStyle.column();
                ui.ellipsis(content, () -> card.get().name, false);
                ui.text(content, () -> size(card.get()), true);
                SceneNode owner = PanelStyle.column();
                ui.entry(
                    owner,
                    () -> card.get().name,
                    content,
                    () -> model.selected.get() != null && model.selected.get().identity.equals(card.get().identity),
                    SceneCommand.of(() -> interactive() && !model.loading.get(), () -> model.select(card.get())))
                    .size(Size.fill(1), Size.natural());
                return owner;
            }));
            list.add(
                ScenePagination.create(
                    page,
                    page.theme(),
                    () -> ToolText.trackedText("page", model.cardPage.get() + 1),
                    () -> ToolText.trackedText("first_page"),
                    SceneCommand
                        .of(() -> interactive() && !model.loading.get() && model.cardPage.get() > 0, model::firstPage),
                    () -> ToolText.trackedText("next_page"),
                    SceneCommand
                        .of(() -> interactive() && !model.loading.get() && model.next.get() != null, model::nextPage)));
            button(detail, "back_list", PanelStyle.ActionStyle.STANDARD, () -> true, () -> model.select(null))
                .bind(NodeBinding.value(() -> !wide(), SceneNode::visible));
            SceneNode identity = PanelStyle.column();
            detail.add(identity);
            ui.heading(identity, "blueprint_detail");
            ui.ellipsis(
                identity,
                () -> model.selected.get() == null ? ToolText.trackedText("select_blueprint")
                    : model.selected.get().name,
                false);
            ui.text(identity, () -> model.selected.get() == null ? "" : size(model.selected.get()), true);
            detail.add(
                ui.pages(
                    () -> Arrays.asList(
                        new SceneTabs.Tab<>(false, () -> ToolText.trackedText("library_placement"), () -> placement()),
                        new SceneTabs.Tab<>(
                            true,
                            () -> ToolText.trackedText("tab_manage"),
                            () -> blueprintManagement())),
                    manageBlueprint,
                    next -> { if (interactive()) manageBlueprint.set(next); }));
            SceneNode actions = ui.footer(detail);
            actions.bind(NodeBinding.value(() -> !manageBlueprint.get(), SceneNode::visible));
            SceneNode buttons = ui.actions(actions);
            button(
                buttons,
                "place",
                PanelStyle.ActionStyle.PRIMARY,
                () -> !model.loading.get() && model.selected.get() != null,
                model::place);
        }

        private SceneNode placement() {
            SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scroll(container);
            SceneNode placement = ui.card(body);
            ui.heading(placement, "placement_target");
            ui.label(placement, "target", false, model.target[0], model.target[1], model.target[2]);
            ui.label(placement, "placement_hint", true);
            return container;
        }

        private SceneNode blueprintManagement() {
            SceneNode container = PanelStyle.full(PanelStyle.column()), body = ui.scroll(container);
            LibraryManagement.editor(body, ui, model, this::interactive);
            SceneNode management = ui.section(body, "library_delete", "library_manage_hint");
            management.bind(NodeBinding.value(() -> model.selected.get() != null, SceneNode::visible));
            button(
                ui.actions(management),
                "library_delete",
                PanelStyle.ActionStyle.DANGER,
                () -> !model.loading.get() && model.selected.get() != null,
                model::requestDelete);
            return container;
        }

        private void instances(SceneNode panel) {
            SceneNode section = section(panel, true);
            SceneNode list = PanelStyle.full(PanelStyle.column()), detail = PanelStyle.full(PanelStyle.column());
            split(section, list, detail, () -> model.selectedInstance.get() != null);
            ui.text(
                list,
                () -> ToolText.trackedText(
                    "instance_count",
                    model.instances.get()
                        .size()),
                true);
            SceneNode rows = ui.scroll(list);
            ui.label(rows, "instances_empty", true)
                .bind(
                    NodeBinding.value(
                        () -> model.instances.get()
                            .isEmpty(),
                        SceneNode::visible));
            SceneNode entries = PanelStyle.column();
            rows.add(entries);
            entries.bind(NodeBinding.repeat(model::visibleInstances, facts -> facts.id, facts -> {
                SceneNode content = PanelStyle.column();
                ui.text(content, () -> instanceTitle(facts.get()), false);
                ui.text(content, () -> anchor(facts.get()), true);
                SceneNode owner = PanelStyle.column();
                ui.entry(
                    owner,
                    () -> instanceTitle(facts.get()),
                    content,
                    () -> facts.get().id.equals(model.selectedInstance.get()),
                    SceneCommand.of(this::interactive, () -> model.selectInstance(facts.get().id)))
                    .size(Size.fill(1), Size.natural());
                return owner;
            }));
            list.add(
                ScenePagination.create(
                    page,
                    page.theme(),
                    () -> ToolText.trackedText("page", model.instancePage.get() + 1),
                    () -> ToolText.trackedText("previous_page"),
                    SceneCommand.of(() -> interactive() && model.instancePage.get() > 0, () -> model.turnInstances(-1)),
                    () -> ToolText.trackedText("next_page"),
                    SceneCommand.of(
                        () -> interactive() && (model.instancePage.get() + 1) * 32 < model.instances.get()
                            .size(),
                        () -> model.turnInstances(1))));
            button(detail, "back_list", PanelStyle.ActionStyle.STANDARD, () -> true, () -> {
                model.selectedInstance.set(null);
                model.removeConfirm.set(null);
            }).bind(NodeBinding.value(() -> !wide(), SceneNode::visible));
            SceneNode body = ui.scroll(detail);
            ui.heading(body, "instance_detail");
            ui.text(
                body,
                () -> model.instance() == null ? ToolText.trackedText("select_instance")
                    : instanceTitle(model.instance()),
                false);
            ui.text(body, () -> model.instance() == null ? "" : anchor(model.instance()), true);
            ui.text(body, () -> model.instance() == null ? "" : size(model.instance()), true);
            ui.text(
                body,
                () -> model.instance() == null || model.instance().contentProblem == null ? ""
                    : model.instance().contentProblem,
                true);
            ui.text(body, this::previewProblem, true)
                .bind(NodeBinding.value(() -> !previewProblem().isEmpty(), SceneNode::visible));
            button(
                body,
                "retry_preview",
                PanelStyle.ActionStyle.STANDARD,
                () -> model.instance() != null && client.previewFailed(model.instance().id),
                () -> client.retryPreview(model.instance().id)).bind(
                    NodeBinding.value(
                        () -> model.instance() != null && client.previewFailed(model.instance().id),
                        SceneNode::visible));
            ui.text(
                body,
                () -> model.instance() != null && !model.currentDimension()
                    ? ToolText.trackedText("instance_other_dimension", model.instance().dimension)
                    : "",
                true);
            SceneNode management = ui.section(body, "interaction_remove_title", "interaction_remove_hint");
            management.bind(NodeBinding.value(() -> model.instance() != null, SceneNode::visible));
            ui.text(
                management,
                () -> model.instance() != null && !model.canRemove()
                    ? ToolText.trackedText("interaction_remove_stop_first")
                    : "",
                true);
            button(
                ui.actions(management),
                "remove",
                PanelStyle.ActionStyle.DANGER,
                model::canRemove,
                () -> model.removeConfirm.set(model.selectedInstance.get()));
            SceneNode actions = ui.actions(ui.footer(detail));
            button(
                actions,
                "open_instance",
                PanelStyle.ActionStyle.PRIMARY,
                model::currentDimension,
                this::openInstance);
        }

        private SceneNode removeConfirmation() {
            SceneNode header = PanelStyle.column();
            ui.heading(header, "interaction_remove_confirm_title");
            SceneNode body = PanelStyle.full(PanelStyle.column())
                .scrollable(true)
                .clip(true);
            ui.text(
                body,
                () -> model.selectedInstance.get() == null ? ""
                    : ToolText.trackedText(
                        "interaction_remove_confirm_hint",
                        PanelStyle.shortId(model.selectedInstance.get())),
                false);
            ui.text(body, model::message, true);
            SceneNode footer = SceneLayouts.wrap(8);
            SceneNode cancel = ui.button(
                footer,
                () -> ToolText.trackedText("cancel"),
                PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(() -> !model.operating.get(), () -> model.removeConfirm.set(null)));
            ui.button(
                footer,
                () -> ToolText.trackedText("remove_confirm"),
                PanelStyle.ActionStyle.DANGER,
                SceneCommand.of(model::canRemove, model::remove));
            return SceneDialog.create(
                page,
                page.theme(),
                this::confirming,
                () -> new SceneDialog.Options(
                    ToolText.trackedText("interaction_remove_confirm_title"),
                    PanelStyle.em(page) * 38,
                    Math.max(
                        1,
                        Math.min(
                            page.viewportHeight()
                                .get() - PanelStyle.em(page) * 2,
                            PanelStyle.em(page) * 24))),
                new SceneDialog.Content(
                    header,
                    body,
                    footer,
                    cancel,
                    () -> { if (!model.operating.get()) model.removeConfirm.set(null); }));
        }

        private void openInstance() {
            if (!interactive() || !model.currentDimension()) return;
            interaction = InstancePage.panel(page, client, model.selectedInstance.get(), () -> {
                interaction = null;
                activeInstance.set(Collections.emptyList());
            });
            activeInstance.set(Collections.singletonList(interaction.node()));
            interaction.poll();
        }

        private boolean back() {
            if (model.deleting()) {
                model.cancelDelete();
                return true;
            }
            if (confirming()) {
                if (!model.operating.get()) model.removeConfirm.set(null);
                return true;
            }
            if (!wide()) {
                if (instanceTab.get() && model.selectedInstance.get() != null) {
                    model.selectedInstance.set(null);
                    return true;
                }
                if (!instanceTab.get() && model.selected.get() != null) {
                    model.select(null);
                    return true;
                }
            }
            leave();
            return true;
        }

        private boolean confirming() {
            return model.selectedInstance.get() != null
                && Objects.equals(model.selectedInstance.get(), model.removeConfirm.get());
        }

        private String previewProblem() {
            client.previewRevision()
                .get();
            return model.instance() == null ? "" : client.previewProblem(model.instance().id);
        }

        private String size(BlueprintSummary card) {
            return ToolText.trackedText("size", card.sizeX, card.sizeY, card.sizeZ);
        }

        private String size(InstanceFacts facts) {
            return ToolText.trackedText("size", facts.sizeX, facts.sizeY, facts.sizeZ);
        }

        private String instanceTitle(InstanceFacts facts) {
            return ToolText.trackedText("instance", PanelStyle.shortId(facts.id), facts.dimension);
        }

        private String anchor(InstanceFacts facts) {
            return ToolText.trackedText(
                "anchor",
                facts.transform.anchor(SpatialTransform.Axis.X),
                facts.transform.anchor(SpatialTransform.Axis.Y),
                facts.transform.anchor(SpatialTransform.Axis.Z));
        }

        private SceneNode button(SceneNode parent, String key, PanelStyle.ActionStyle style,
            ReadableSignal<Boolean> enabled, Runnable action) {
            return ui.button(
                parent,
                () -> ToolText.trackedText(key),
                style,
                SceneCommand.of(() -> interactive() && enabled.get(), action));
        }

        void poll() {
            if (closed) return;
            if (!model.current()) {
                leave();
                return;
            }
            model.poll();
            if (interaction != null) interaction.poll();
        }

        private void leave() {
            if (closed || closing) return;
            closing = true;
            client.enqueueUi(() -> {
                GuiScreen active = Minecraft.getMinecraft().currentScreen;
                if (active instanceof Screen && ((Screen) active).surface[0] == this) Minecraft.getMinecraft()
                    .displayGuiScreen(null);
            });
        }

        @Override
        public void close() {
            closed = true;
            if (interaction != null) interaction.close();
        }
    }
}
