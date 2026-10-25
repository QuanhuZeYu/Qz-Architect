package club.heiqi.qz_architect.client.hud;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.qz_architect.client.HudContentModel;
import club.heiqi.qz_architect.client.HudFocus;
import club.heiqi.qz_architect.client.OperationHintHud;
import club.heiqi.qz_architect.client.OperationHintModel;
import club.heiqi.qz_architect.client.TaskCardHud;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfigSchema;
import club.heiqi.qz_architect.client.screen.BlueprintUi;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.config.ConfigDocument;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneDialog;
import club.heiqi.uilib.ui.scene.control.SceneSelect;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.hud.SceneHud;
import club.heiqi.uilib.ui.scene.hud.SceneHudPlacement;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.motion.PresenceOptions;
import club.heiqi.uilib.ui.scene.motion.SceneMotion;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.settings.SettingsFields;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

/** 两个实际 HUD 的显式编辑页面；草稿仅归本页，正式 SceneHud 完成拖放/吸附/取消。 */
public final class ArchitectHudLayoutPage implements ScenePage {
    private final GuiScreen parent;
    private final ReadableSignal<Long> revision;
    private final BooleanSupplier available;

    public ArchitectHudLayoutPage(GuiScreen parent, ReadableSignal<Long> revision, BooleanSupplier available) {
        this.parent = parent;
        this.revision = revision;
        this.available = available;
    }

    @Override
    public void build(ScenePageContext context) { new Editor(context).mount(); }

    private final class Editor {
        private final ScenePageContext context;
        private final SceneAppearance appearance;
        private final ReadableSignal<SceneTheme> theme;
        private final ConfigDocument baseline;
        private final Draft task;
        private final Draft hint;
        private final Signal<Integer> snap;
        private final Signal<Boolean> tools;
        private final Signal<Boolean> busy;
        private final Signal<Boolean> confirm;
        private final Signal<Throwable> failure;
        private boolean active = true;

        Editor(ScenePageContext context) {
            this.context = context;
            theme = BlueprintUi.theme(context);
            appearance = new SceneAppearance(context, theme);
            baseline = QzArchitectClientConfig.document();
            task = new Draft(TaskCardHud.HUD_ID);
            hint = new Draft(OperationHintHud.HUD_ID);
            snap = context.domain().signal(8);
            tools = context.domain().signal(true);
            busy = context.domain().signal(false);
            confirm = context.domain().signal(false);
            failure = context.domain().signal(null);
            context.own(() -> active = false);
        }

        void mount() {
            // 编辑样本只存在于显式预览页；普通 HUD 始终读取控制器真实采样。
            ReadableSignal<HudContentModel> taskExample = context.domain().computed(context.scope(), () -> {
                revision.get();
                return HudContentModel.example();
            });
            ReadableSignal<OperationHintModel> hintExample = context.domain().computed(context.scope(), () -> {
                revision.get();
                return OperationHintModel.builder().kind(OperationHintModel.Kind.MOVE).label("MOVE")
                        .controls(ClientFeedback.describe("qz_architect.hud.move_origin", 0, 64, 0))
                        .hint(ClientFeedback.describe("qz_architect.hud.condition.unobserved")).blocked(true).build();
            });
            HudFocus exampleFocus = HudFocus.projection(1L);
            SceneNode canvas = SceneLayouts.overlay()
                    .add(SceneHud.edit(context, TaskCardHud.create(context, taskExample, () -> exampleFocus, null, revision),
                            task.placement, snap, SceneHud.Fit.CONTAIN))
                    .add(SceneHud.edit(context, OperationHintHud.create(context, hintExample, revision),
                            hint.placement, snap, SceneHud.Fit.CONTAIN))
                    .bind(NodeBinding.value(() -> !busy.get(), SceneNode::enabled));
            SceneNode root = SceneLayouts.overlay().add(canvas).add(toolbar()).add(dialog())
                    .onEscape(() -> { requestBack(); return true; });
            context.mountOwned(root);
        }

        private SceneNode toolbar() {
            SettingsFields fields = new SettingsFields(context, theme);
            SceneNode controls = column();
            controls.add(appearance.label(text("title"), 1.05f, false))
                    .add(appearance.label(text("help"), .82f, true)).add(appearance.line())
                    .add(placementFields(fields, task, "task"))
                    .add(appearance.line()).add(placementFields(fields, hint, "hint"));
            List<SceneSelect.Option<Integer>> steps = new ArrayList<SceneSelect.Option<Integer>>();
            for (int step : new int[] {0, 4, 8, 16}) steps.add(new SceneSelect.Option<Integer>(step, () -> Integer.toString(step)));
            controls.add(fields.choice(text("snap"), () -> "", () -> steps, snap, () -> !busy.get(), () -> ""));
            controls.add(action(text("defaults"), this::reset, SceneAppearance.Role.OUTLINE));
            SceneNode actions = SceneLayouts.wrap(() -> theme.get().gap)
                    .add(action(text("save"), this::save, SceneAppearance.Role.PRIMARY, this::canSave))
                    .add(action(text("discard"), this::back, SceneAppearance.Role.GHOST));
            controls.add(actions).add(appearance.error(notice()));
            SceneNode scroll = SceneScrollArea.create(context, controls, () -> new SceneScrollArea.Options(), theme).node();
            SceneNode card = appearance.card(scroll).size(Size.fill(1), Size.fill(1))
                    .bind(SceneMotion.presence(tools, () -> new PresenceOptions(theme.get().feedbackMotion).budget(1)));
            SceneNode toggle = action(() -> {
                revision.get();
                return ClientFeedback.describe("qz_architect.hud.layout." + (tools.get() ? "hide_tools" : "show_tools"));
            }, () -> tools.set(!tools.get()), SceneAppearance.Role.OUTLINE);
            SceneNode panel = column().size(Size.natural(), Size.fill(1)).add(toggle).add(card)
                    .bind(NodeBinding.value(() -> {
                        SceneTheme value = theme.get();
                        return Math.max(1, Math.min(context.viewportWidth().get(), Math.round(value.textStyle.logicalEm * 20)));
                    }, (node, width) -> node.size(Size.fixed(width), Size.fill(1))));
            return new SceneNode().axis(SceneNode.Axis.ROW).size(Size.fill(1), Size.fill(1))
                    .add(new SceneNode().size(Size.fill(1), Size.fill(1))).add(panel);
        }

        private SceneNode placementFields(SettingsFields fields, Draft draft, String title) {
            List<SceneSelect.Option<SceneHudPlacement.Anchor>> anchors = new ArrayList<SceneSelect.Option<SceneHudPlacement.Anchor>>();
            for (SceneHudPlacement.Anchor anchor : SceneHudPlacement.Anchor.values()) {
                anchors.add(new SceneSelect.Option<SceneHudPlacement.Anchor>(anchor, text("anchor." + anchor.name())));
            }
            return column().add(appearance.label(text(title), .94f, false))
                    .add(fields.choice(text("anchor"), () -> "", () -> anchors, () -> draft.placement.get().anchor,
                            anchor -> {
                                SceneHudPlacement previous = draft.placement.get();
                                draft.placement.set(new SceneHudPlacement(anchor, previous.offsetX, previous.offsetY, previous.scale));
                            }, () -> !busy.get(), () -> ""))
                    .add(fields.text(text("scale"), () -> "", draft.scale, () -> !busy.get(), draft.error));
        }

        private SceneNode column() {
            return new SceneNode().size(Size.fill(1), Size.natural())
                    .bind(NodeBinding.value(theme, (node, value) -> node.gap(value.gap).padding(value.padding)));
        }

        private SceneNode action(ReadableSignal<String> label, Runnable action, SceneAppearance.Role role) {
            return action(label, action, role, () -> true);
        }

        private SceneNode action(ReadableSignal<String> label, Runnable action, SceneAppearance.Role role,
                ReadableSignal<Boolean> executable) {
            return appearance.action(label, (club.heiqi.uilib.ui.scene.control.SceneIconButton.Symbol) null,
                    SceneCommand.of(() -> active && available.getAsBoolean() && !busy.get() && executable.get(), action), role);
        }

        private ReadableSignal<String> text(String suffix) {
            return context.domain().computed(context.scope(), () -> {
                revision.get();
                return ClientFeedback.describe("qz_architect.hud.layout." + suffix);
            });
        }

        private ReadableSignal<String> notice() {
            return context.domain().computed(context.scope(), () -> {
                revision.get();
                if (busy.get()) return ClientFeedback.describe("qz_architect.hud.layout.saving");
                Throwable error = failure.get();
                return error == null ? "" : ClientFeedback.describe("qz_architect.hud.layout.failed", error.getMessage());
            });
        }

        private boolean canSave() { return task.error.get().isEmpty() && hint.error.get().isEmpty(); }

        private boolean dirty() { return task.dirty() || hint.dirty(); }

        private void reset() {
            context.domain().batch(() -> { task.reset(); hint.reset(); });
            failure.set(null);
        }

        private void save() {
            if (!active || !available.getAsBoolean() || busy.get() || !canSave()) return;
            if (QzArchitectClientConfig.document() != baseline) {
                failure.set(new IllegalStateException(ClientFeedback.describe("qz_architect.hud.layout.changed")));
                return;
            }
            Map<String, SceneHudPlacement> updates = new LinkedHashMap<String, SceneHudPlacement>();
            updates.put(task.id, task.placement.get());
            updates.put(hint.id, hint.placement.get());
            failure.set(null);
            busy.set(true);
            // 保存由唯一 ConfigDocument 事务执行；关屏不撤销已确认的磁盘操作。
            QzArchitectClientConfig.commitHudPlacements(updates).whenComplete((saved, error) ->
                    ArchitectClientRuntime.execute(() -> {
                        if (!active || !available.getAsBoolean()) return;
                        busy.set(false);
                        if (error == null) back(); else failure.set(error);
                    }));
        }

        private void requestBack() {
            if (busy.get()) return;
            if (dirty()) confirm.set(true); else back();
        }

        private void back() { Minecraft.getMinecraft().displayGuiScreen(parent); }

        private SceneNode dialog() {
            SceneNode keep = action(text("keep"), () -> confirm.set(false), SceneAppearance.Role.GHOST);
            SceneNode actions = SceneLayouts.wrap(() -> theme.get().gap)
                    .add(action(text("save"), () -> { confirm.set(false); save(); }, SceneAppearance.Role.PRIMARY, this::canSave))
                    .add(action(text("discard"), this::back, SceneAppearance.Role.OUTLINE)).add(keep);
            return SceneDialog.create(context, theme, confirm, () -> {
                SceneTheme value = theme.get();
                return new SceneDialog.Options("architect-hud-unsaved", Math.round(value.textStyle.logicalEm * 28),
                        Math.round(value.textStyle.logicalEm * 14), value.padding);
            }, new SceneDialog.Content(appearance.label(text("title"), 1.05f, false),
                    appearance.label(text("unsaved"), .94f, true), actions, keep, () -> confirm.set(false)));
        }

        private final class Draft {
            final String id;
            final SceneHudPlacement initial;
            final Signal<SceneHudPlacement> placement;
            final Signal<String> scale;
            final ReadableSignal<String> error;

            Draft(String id) {
                this.id = id;
                initial = QzArchitectClientConfig.hudPlacement(id);
                placement = context.domain().signal(initial);
                scale = context.domain().signal(number(initial.scale));
                error = context.domain().computed(context.scope(), () -> {
                    revision.get();
                    return parsedScale(scale.get()) == null ? ClientFeedback.describe("qz_architect.hud.layout.invalid_scale") : "";
                });
                context.domain().effect(context.scope(), () -> {
                    Float value = parsedScale(scale.get());
                    if (value == null) return;
                    SceneHudPlacement previous = placement.get();
                    if (Float.compare(value, previous.scale) != 0)
                        placement.set(new SceneHudPlacement(previous.anchor, previous.offsetX, previous.offsetY, value));
                });
            }

            boolean dirty() {
                Float current = parsedScale(scale.get());
                return !placement.get().equals(initial) || current == null || Float.compare(current, initial.scale) != 0;
            }

            void reset() {
                SceneHudPlacement defaults = QzArchitectClientConfigSchema.DEFAULT_HUD_PLACEMENTS.get(id);
                scale.set(number(defaults.scale));
                placement.set(defaults);
            }
        }
    }

    private static Float parsedScale(String raw) {
        try {
            float value = Float.parseFloat(raw.trim());
            return Float.isFinite(value) && value > 0 ? value : null;
        } catch (IllegalArgumentException invalid) { return null; }
    }

    private static String number(float value) { return new BigDecimal(Float.toString(value)).stripTrailingZeros().toPlainString(); }
}
