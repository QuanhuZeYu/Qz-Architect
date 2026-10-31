package club.heiqi.qz_architect.client.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import club.heiqi.uilib.host.desktop.DesktopPageServices;
import club.heiqi.uilib.host.desktop.DesktopWindow;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.localization.LocalizationBinding;
import club.heiqi.uilib.ui.scene.localization.LocalizationFlow;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.settings.SettingsPage;

/** Architect 自有桌面入口；同一实例声明由 UILib 正式宿主完成输入、字体、布局与绘制。 */
public final class ArchitectDesktop {

    private ArchitectDesktop() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 0) throw new IllegalArgumentException("建筑师桌面入口仅供人工预览，无需参数。");
        Path directory = Paths.get("architect-preview")
            .toAbsolutePath();
        Files.createDirectories(directory);
        ClassLoader loader = ArchitectDesktop.class.getClassLoader();
        String languageCode = System.getProperty("architect.language", "zh_CN");
        try (LocalizationFlow language = new LocalizationFlow(
            languageCode,
            Locale.forLanguageTag(languageCode.replace('_', '-')),
            selected -> {
                java.io.InputStream input = loader
                    .getResourceAsStream("assets/qz_architect/lang/" + selected + ".lang");
                if (input == null) throw new java.io.FileNotFoundException("Architect language: " + selected);
                return input;
            })) {
            try (DesktopWindow window = DesktopWindow.openWithServices(
                directory.resolve("desktop.yaml"),
                services -> new Preview(services, language, directory))) {
                while (!window.shouldClose()) window.frame();
            }

        }
    }

    private static final class Preview implements ScenePage {

        private enum Page {
            HOME,
            INSTANCE,
            SETTINGS
        }

        private final DesktopPageServices services;
        private final LocalizationFlow language;
        private final Path directory;
        private Signal<Page> selected;
        private Signal<List<SceneNode>> instance;
        private DesktopInstanceExample example;
        private InstancePanel panel;
        private ScenePageContext page;
        private PanelText text;
        private club.heiqi.uilib.ui.reactive.ReadableSignal<String> languageId;
        private SettingsPage settings;
        private boolean closed;
        private final java.util.concurrent.ExecutorService languageLoader = new java.util.concurrent.ThreadPoolExecutor(
            1,
            1,
            0,
            java.util.concurrent.TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(1),
            task -> {
                Thread thread = new Thread(task, "architect-language");
                thread.setDaemon(true);
                return thread;
            },
            new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());

        Preview(DesktopPageServices services, LocalizationFlow language, Path directory) {
            this.services = services;
            this.language = language;
            this.directory = directory;
        }

        @Override
        public void build(ScenePageContext page) {
            this.page = page;
            LocalizationBinding labels = page.localization(language);
            languageId = labels.language();
            text = (key, arguments) -> labels.snapshot()
                .get()
                .format("qz_architect.tools." + key, arguments);
            selected = page.domain()
                .signal(Page.HOME);
            instance = page.domain()
                .signal(Collections.emptyList());
            PanelStyle ui = new PanelStyle(page, text);
            SceneNode menu = PanelStyle.full(PanelStyle.column());
            ui.surface(menu);
            ui.header(menu, "desktop_title", "desktop_hint", () -> selected.set(Page.HOME));
            SceneNode body = ui.scroll(menu);
            ui.button(
                body,
                () -> text.text("desktop_position"),
                PanelStyle.ActionStyle.PRIMARY,
                SceneCommand.of(
                    () -> !closed,
                    () -> choose(DesktopInstanceExample.Scenario.CREATIVE, InstancePanel.Section.POSITION)));
            ui.button(
                body,
                () -> text.text("desktop_materials"),
                PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(
                    () -> !closed,
                    () -> choose(DesktopInstanceExample.Scenario.SURVIVAL, InstancePanel.Section.MATERIALS)));
            for (DesktopInstanceExample.Scenario scenario : DesktopInstanceExample.Scenario.values()) {
                String key = "desktop_" + scenario.name()
                    .toLowerCase(Locale.ROOT);
                ui.button(
                    body,
                    () -> text.text(key),
                    PanelStyle.ActionStyle.STANDARD,
                    SceneCommand.of(() -> !closed, () -> choose(scenario)));
            }
            ui.button(
                body,
                () -> text.text("desktop_settings"),
                PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(() -> !closed, () -> selected.set(Page.SETTINGS)));
            ui.button(
                body,
                () -> "中文 / English",
                PanelStyle.ActionStyle.STANDARD,
                SceneCommand
                    .of(() -> !closed, () -> selectLanguage("zh_CN".equals(languageId.get()) ? "en_US" : "zh_CN")));
            SceneNode home = PanelStyle.frame(page, menu);
            home.bind(NodeBinding.value(() -> selected.get() == Page.HOME, SceneNode::visible));
            settings = new SettingsPage(services.settings(), this::home);
            SceneNode configuration = settings.create(page);
            configuration.bind(NodeBinding.value(() -> selected.get() == Page.SETTINGS, SceneNode::visible));
            SceneNode active = PanelStyle.full(PanelStyle.column())
                .gap(0)
                .bind(NodeBinding.value(() -> selected.get() == Page.INSTANCE, SceneNode::visible))
                .bind(NodeBinding.ownedChildren(instance));
            page.mountOwned(
                PanelStyle.full(PanelStyle.column())
                    .gap(0)
                    .add(home)
                    .add(configuration)
                    .add(active));
            services.onCloseRequested(
                complete -> page.domain()
                    .execute(() -> {
                        if (selected.get() == Page.SETTINGS) settings.requestClose(complete);
                        else complete.run();
                    }));
            services.onReloadRequested(
                reload -> page.domain()
                    .execute(() -> {
                        selectLanguage(languageId.get());
                        if (selected.get() == Page.SETTINGS) settings.requestReload();
                        else reload.run();
                    }));
            page.own(() -> {
                closed = true;
                languageLoader.shutdownNow();
                if (example != null) example.close();
            });
        }

        private void selectLanguage(String selected) {
            if (closed) return;
            // 语言资源由后台加载，经 LocalizationBinding 回域发布；页面关闭后丢弃完成回执。
            CompletableFuture.runAsync(() -> {
                try {
                    language.select(selected);
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            }, languageLoader)
                .whenComplete(
                    (ignored, failure) -> page.domain()
                        .enqueue(() -> {
                            if (closed) return;
                            if (failure != null) throw new IllegalStateException("桌面语言加载失败：" + selected, failure);
                            if (example != null) {
                                example.refreshLanguage();
                                if (panel != null) panel.poll();
                            }
                        }));
        }

        private void choose(DesktopInstanceExample.Scenario scenario) {
            choose(scenario, InstancePanel.Section.BUILD);
        }

        private void choose(DesktopInstanceExample.Scenario scenario, InstancePanel.Section initial) {
            if (example != null) example.close();
            example = new DesktopInstanceExample(page, directory, scenario, text, services.images());
            panel = new InstancePanel(page, example, example.id, text, this::home, initial);
            instance.set(Collections.singletonList(panel.node()));
            selected.set(Page.INSTANCE);
            panel.poll();
        }

        private void home() {
            if (example != null) {
                example.close();
                example = null;
            }
            panel = null;
            instance.set(Collections.emptyList());
            selected.set(Page.HOME);
        }
    }
}
