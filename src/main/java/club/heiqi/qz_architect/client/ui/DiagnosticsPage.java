package club.heiqi.qz_architect.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.qz_architect.proxy.ClientProxy;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.settings.SettingsFields;

/**
 * 配置草稿归页面；保存独立于世界与页面，回执更新范围限于仍在前台的同一页。
 * 配置字段沿正式 UILib 控件呈现，与工具页共用视口、透明表面及固定操作区。
 */
public final class DiagnosticsPage {

    private DiagnosticsPage() {}

    static void open(ClientRuntime client) {
        Minecraft mc = Minecraft.getMinecraft();
        GuiScreen parent = mc.currentScreen;
        client.enqueueUi(() -> { if (mc.currentScreen == parent) mc.displayGuiScreen(new Screen(client, parent)); });
    }

    /** Forge 通过公开的 GuiScreen 父页构造器反射进入，与浏览器入口共用整个页面。 */
    public static final class Screen extends MinecraftSceneScreen {

        private final Surface[] surface;

        public Screen(GuiScreen parent) {
            this(((ClientProxy) QzArchitect.proxy).clientRuntime(), parent);
        }

        private Screen(ClientRuntime client, GuiScreen parent) {
            this(client, parent, new Surface[1]);
        }

        private Screen(ClientRuntime client, GuiScreen parent, Surface[] surface) {
            super(client.uiDomain(), page -> new Surface(page, client, parent, surface));
            this.surface = surface;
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

        private final ClientRuntime client;
        private final GuiScreen parent;
        private final Signal<Boolean> debug, efficiency;
        private final Signal<String> message;
        private String problem = "";
        private boolean closed, leaving, edited;

        Surface(ScenePageContext page, ClientRuntime client, GuiScreen parent, Surface[] surface) {
            // 先登记 Surface 身份，供挂载时立即求值的 enabled 绑定核验。
            this.client = client;
            this.parent = parent;
            surface[0] = this;
            page.own(this);
            debug = page.domain()
                .signal(ArchitectDiagnostics.debugEnabled());
            efficiency = page.domain()
                .signal(ArchitectDiagnostics.efficiencyEnabled());
            message = page.domain()
                .signal("");
            // 保存中的页面可关闭并重开；新页未编辑时，在共享保存完成后接收最新事实。
            page.domain()
                .effect(page.scope(), () -> {
                    if (!client.diagnosticsSaving()
                        .get() && !edited) {
                        debug.set(ArchitectDiagnostics.debugEnabled());
                        efficiency.set(ArchitectDiagnostics.efficiencyEnabled());
                    }
                });
            PanelStyle ui = new PanelStyle(page, ToolText::trackedText);
            SceneNode panel = PanelStyle.full(PanelStyle.column());
            ui.surface(panel);
            ui.header(panel, "settings", "settings_hint", this::leave);
            SceneNode body = ui.scroll(panel);
            body.bind(NodeBinding.value(() -> PanelStyle.em(page) * 2, SceneNode::gap));
            ui.section(body, "settings_diagnostics", null)
                .add(diagnostics(page, ui));
            ui.section(body, "settings_efficiency_section", null)
                .add(efficiency(page, ui));
            SceneNode footer = ui.footer(panel), feedback = PanelStyle.column();
            SceneNode feedbackViewport = SceneScrollArea.create(page, feedback)
                .node();
            footer.add(feedbackViewport);
            feedbackViewport.bind(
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
            ReadableSignal<String> status = status();
            ui.text(feedback, status, true);
            feedbackViewport.bind(
                NodeBinding.value(
                    () -> !status.get()
                        .isEmpty(),
                    SceneNode::visible));
            SceneNode actions = ui.actions(footer);
            ui.button(
                actions,
                () -> ToolText.trackedText("settings_defaults"),
                PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(this::editable, this::defaults));
            ui.button(
                actions,
                () -> ToolText.trackedText("cancel"),
                PanelStyle.ActionStyle.QUIET,
                SceneCommand.of(this::current, this::leave));
            ui.button(
                actions,
                saveLabel(),
                PanelStyle.ActionStyle.PRIMARY,
                SceneCommand.of(this::editable, this::save));
            page.mountOwned(
                PanelStyle.frame(page, panel)
                    .onEscape(() -> {
                        leave();
                        return true;
                    }));
        }

        /** 字段与说明沿共享正文滚动，间距随主题字号更新。 */
        private SceneNode diagnostics(ScenePageContext page, PanelStyle ui) {
            SettingsFields fields = new SettingsFields(page);
            SceneNode content = PanelStyle.column()
                .bind(NodeBinding.value(() -> PanelStyle.em(page), SceneNode::gap));
            content.add(
                fields.toggle(
                    () -> ToolText.trackedText("settings_debug"),
                    () -> ToolText.trackedText("settings_debug_hint"),
                    debug,
                    next -> edit(debug, next),
                    this::editable,
                    () -> ""));
            ui.label(content, "settings_draft_hint", true);
            return ui.own(content);
        }

        private SceneNode efficiency(ScenePageContext page, PanelStyle ui) {
            SettingsFields fields = new SettingsFields(page);
            SceneNode content = PanelStyle.column();
            content.add(
                fields.toggle(
                    () -> ToolText.trackedText("settings_efficiency"),
                    () -> ToolText.trackedText("settings_efficiency_hint"),
                    efficiency,
                    next -> edit(efficiency, next),
                    this::editable,
                    () -> ""));
            ui.label(content, "settings_persistence", true);
            return ui.own(content);
        }

        private ReadableSignal<String> saveLabel() {
            return () -> ToolText.trackedText(
                client.diagnosticsSaving()
                    .get() ? "settings_saving" : "settings_save");
        }

        private ReadableSignal<String> status() {
            return () -> {
                if (client.diagnosticsSaving()
                    .get()) return ToolText.trackedText("settings_saving");
                String current = message.get();
                return current.isEmpty() ? "" : ToolText.trackedText(current, problem);
            };
        }

        private void edit(Signal<Boolean> value, boolean next) {
            if (editable()) {
                edited = true;
                value.set(next);
                message.set("");
            }
        }

        private boolean current() {
            GuiScreen active = Minecraft.getMinecraft().currentScreen;
            return !closed && !leaving && active instanceof Screen && ((Screen) active).surface[0] == this;
        }

        private boolean editable() {
            return current() && !client.diagnosticsSaving()
                .get();
        }

        private void defaults() {
            if (!editable()) return;
            edited = true;
            debug.set(false);
            efficiency.set(false);
            message.set("settings_defaults_pending");
        }

        private void save() {
            if (!editable()) return;
            message.set("");
            try {
                client.configureDiagnostics(debug.get(), efficiency.get(), result -> {
                    if (!current()) return;
                    if (result.success()) {
                        edited = false;
                        message.set("settings_saved");
                    } else {
                        problem = result.error;
                        message.set("settings_save_failed");
                    }
                });
            } catch (IllegalStateException error) {
                problem = error.getMessage();
                message.set("settings_save_failed");
            }
        }

        private void leave() {
            if (!current()) return;
            leaving = true;
            client.enqueueUi(() -> {
                GuiScreen active = Minecraft.getMinecraft().currentScreen;
                if (active instanceof Screen && ((Screen) active).surface[0] == this) Minecraft.getMinecraft()
                    .displayGuiScreen(parent);
            });
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
