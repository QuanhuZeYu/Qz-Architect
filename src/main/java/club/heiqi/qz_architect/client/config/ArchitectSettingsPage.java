package club.heiqi.qz_architect.client.config;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.GuiScreen;
import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.ClientProxy;
import club.heiqi.qz_architect.client.screen.BlueprintUi;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.config.ConfigDocument;
import club.heiqi.uilib.ui.config.ConfigKey;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneAppearance.Role;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneIconButton;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.settings.SettingsFields;
import club.heiqi.uilib.ui.settings.SettingsTemplate;

/** 草稿留在页面业务层，表单控件只表达 typed schema；成功提交后才刷新运行态。 */
final class ArchitectSettingsPage implements ScenePage {
    private final GuiScreen parent;
    private final Map<ConfigKey<?>, Signal<?>> values = new LinkedHashMap<>();
    private final Map<ConfigKey<?>, Signal<String>> errors = new LinkedHashMap<>();
    private ScenePageContext page;
    private SceneAppearance ui;
    private ConfigDocument baseline;
    private Signal<Boolean> busy, confirm;
    private Signal<String> notice;
    private boolean mounted;
    private Runnable afterDiscard;

    ArchitectSettingsPage(GuiScreen parent) { this.parent = parent; }

    @Override public void build(ScenePageContext context) {
        page = context;
        mounted = true;
        context.own(() -> mounted = false);
        ui = BlueprintUi.appearance(context);
        busy = context.domain().signal(false);
        confirm = context.domain().signal(false);
        notice = context.domain().signal("");
        baseline = QzArchitectClientConfig.document();
        if (baseline == null) throw new IllegalStateException("客户端偏好配置不可用，请查看启动日志");
        for (String path : QzArchitectClientConfigSchema.paths()) {
            ConfigKey<?> key = QzArchitectClientConfigSchema.keyOfPath(path);
            Object value = read(baseline, key);
            values.put(key, context.domain().signal(value instanceof Boolean ? value : String.valueOf(value)));
            errors.put(key, context.domain().signal(""));
        }
        SettingsTemplate template = new SettingsTemplate(() -> text("title"))
            .theme(BlueprintUi.theme(context)).description(() -> text("description"))
            .labels(() -> text("close"), () -> text("sections"))
            .section("view", () -> text("view"), c -> fields(c, true))
            .section("transfer", () -> text("transfer"), c -> fields(c, false))
            .notice(() -> !notice.get().isEmpty() ? notice.get() : busy.get() ? text("saving")
                : dirty() ? text("dirty") : text("ready"))
            .action(() -> text("save"), SceneCommand.of(() -> !busy.get() && dirty(), this::save), true)
            .action(() -> text("reload"), SceneCommand.of(() -> !busy.get(),
                () -> leave(this::reload)), false)
            .headerAction(() -> text("theme"), SceneIconButton.Symbol.MONITOR,
                SceneCommand.of(() -> !busy.get(), BlueprintUi::toggleTheme))
            .headerAction(() -> text("hud"), SceneIconButton.Symbol.SLIDERS,
                SceneCommand.of(() -> !busy.get(), () -> leave(() -> {
                    if (QzArchitect.proxy instanceof ClientProxy)
                        BlueprintUi.show(((ClientProxy) QzArchitect.proxy).hudLayoutScreen(parent));
                })))
            .onClose(() -> leave(() -> BlueprintUi.close(parent)));
        SceneNode root = SceneLayouts.overlay().size(Size.fill(1), Size.fill(1));
        root.add(template.create(context)).add(discardDialog());
        root.onEscape(() -> { leave(() -> BlueprintUi.close(parent)); return true; });
        context.mountOwned(root);
    }

    private SceneNode fields(ScenePageContext context, boolean display) {
        SceneNode content = BlueprintUi.column(12).size(Size.fill(1), Size.natural());
        SettingsFields fields = new SettingsFields(context, BlueprintUi.theme(context));
        for (String path : QzArchitectClientConfigSchema.paths()) {
            boolean transfer = path.contains("shard") || path.contains("maxBlueprint");
            if (transfer == display || path.endsWith("welcomeShown")) continue;
            ConfigKey<?> key = QzArchitectClientConfigSchema.keyOfPath(path);
            Signal<?> value = values.get(key);
            if (value.get() instanceof Boolean) {
                content.add(fields.toggle(() -> label(key), () -> description(key), booleanValue(key),
                    () -> !busy.get(), errors.get(key)));
            } else content.add(fields.text(() -> label(key), () -> description(key), stringValue(key),
                () -> !busy.get(), errors.get(key)));
        }
        return content;
    }
    private String label(ConfigKey<?> key) { BlueprintUi.tr("qz_architect.settings.title"); return QzArchitectConfigLocalization.label(key); }
    private String description(ConfigKey<?> key) { BlueprintUi.tr("qz_architect.settings.title"); return QzArchitectConfigLocalization.tooltip(key); }
    private String text(String key) { return BlueprintUi.tr("qz_architect.settings." + key); }
    @SuppressWarnings("unchecked") private Signal<Boolean> booleanValue(ConfigKey<?> key) { return (Signal<Boolean>) values.get(key); }
    @SuppressWarnings("unchecked") private Signal<String> stringValue(ConfigKey<?> key) { return (Signal<String>) values.get(key); }
    private static <T> T read(ConfigDocument document, ConfigKey<T> key) { return document.get(key); }

    private boolean dirty() {
        for (Map.Entry<ConfigKey<?>, Signal<?>> row : values.entrySet()) {
            Object current = row.getValue().get(), committed = read(baseline, row.getKey());
            if (!Objects.equals(current, committed instanceof Boolean ? committed : String.valueOf(committed))) return true;
        }
        return false;
    }
    private Map<ConfigKey<?>, Object> updates() {
        Map<ConfigKey<?>, Object> result = new LinkedHashMap<>();
        boolean invalid = false;
        for (Map.Entry<ConfigKey<?>, Signal<?>> row : values.entrySet()) {
            ConfigKey<?> key = row.getKey(); Object value = row.getValue().get();
            errors.get(key).set("");
            if (value instanceof Boolean) result.put(key, value);
            else {
                try {
                    long parsed = Long.parseLong((String) value);
                    QzArchitectClientConfigSchema.Range range = QzArchitectClientConfigSchema.rangeOfPath(key.name());
                    if (range != null && (parsed < range.min() || parsed > range.max())) throw new NumberFormatException();
                    result.put(key, Long.valueOf(parsed));
                } catch (NumberFormatException bad) { errors.get(key).set(text("integer")); invalid = true; }
            }
        }
        return invalid ? null : result;
    }
    private void save() {
        Map<ConfigKey<?>, Object> updates = updates();
        if (updates == null) return;
        busy.set(true); notice.set("");
        complete(QzArchitectClientConfig.commit(baseline, updates), false);
    }
    private void reload() { busy.set(true); notice.set(""); complete(QzArchitectClientConfig.reload(), true); }
    private void complete(CompletableFuture<ConfigDocument> operation, boolean reload) {
        operation.whenComplete((document, failure) -> ArchitectClientRuntime.post(() -> {
            if (!mounted) return;
            busy.set(false);
            if (failure != null) {
                Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
                notice.set(BlueprintUi.tr("qz_architect.settings.failed", cause.getMessage()));
                return;
            }
            baseline = document;
            for (Map.Entry<ConfigKey<?>, Signal<?>> row : values.entrySet()) reset(row.getKey(), read(document, row.getKey()));
            notice.set(text(reload ? "reloaded" : "saved"));
        }));
    }
    @SuppressWarnings("unchecked") private void reset(ConfigKey<?> key, Object value) {
        ((Signal<Object>) values.get(key)).set(value instanceof Boolean ? value : String.valueOf(value));
        errors.get(key).set("");
    }
    private void leave(Runnable next) {
        if (busy.get()) return;
        if (!dirty()) next.run();
        else { afterDiscard = next; confirm.set(true); }
    }
    private SceneNode discardDialog() {
        SceneNode keep = ui.action(() -> text("keep"), null, () -> confirm.set(false), Role.OUTLINE);
        SceneNode discard = ui.action(() -> text("discard"), null, () -> {
            confirm.set(false);
            Runnable next = afterDiscard; afterDiscard = null;
            if (next != null) next.run();
        }, Role.PRIMARY);
        return SceneDialog.create(page, BlueprintUi.theme(page), confirm,
            () -> new SceneDialog.Options(text("unsaved"), 440, 260),
            new SceneDialog.Content(ui.label(() -> text("unsaved"), 1.1f, false),
                ui.label(() -> text("discard_hint"), 1f, true), BlueprintUi.row(10).add(keep).add(discard),
                keep, () -> confirm.set(false)));
    }
}
