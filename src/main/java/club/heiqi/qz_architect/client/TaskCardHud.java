package club.heiqi.qz_architect.client;

import club.heiqi.uilib.ui.hud.api.ClientHudService;
import club.heiqi.uilib.ui.hud.api.HudAnchor;
import club.heiqi.uilib.ui.hud.api.HudRegistration;
import club.heiqi.uilib.ui.hud.api.HudSpec;
import club.heiqi.uilib.ui.hud.api.HudWindowFactory;
import club.heiqi.uilib.ui.reactive.Computed;
import java.util.List;
import java.util.function.Function;

import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.text.TextEllipsizer;
import club.heiqi.uilib.ui.scene.paint.SceneChromeTokens;
import club.heiqi.uilib.ui.scene.runtime.SceneRuntime;
import club.heiqi.uilib.ui.scene.theme.SceneThemes;

/** 统一任务卡片：右上显示当前任务、目标进度和主要阻碍。 */
public final class TaskCardHud implements HudWindowFactory {
    public static final String HUD_ID = "qz_architect:task_card";
    private static final int MARGIN_PX = 8;
    private static final int FONT_SIZE = 12;

    private final ReadableSignal<HudContentModel> content;
    private final ReadableSignal<HudFocus> focus;
    private final ReadableSignal<OperationFocus> activeOperation;
    private final Runnable refreshText;

    TaskCardHud(ReadableSignal<HudContentModel> content, ReadableSignal<HudFocus> focus, Runnable refreshText) {
        this(content, focus, null, refreshText);
    }

    TaskCardHud(ReadableSignal<HudContentModel> content, ReadableSignal<HudFocus> focus,
        ReadableSignal<OperationFocus> activeOperation, Runnable refreshText) {
        this.content = content;
        this.focus = focus;
        this.activeOperation = activeOperation;
        this.refreshText = refreshText == null ? () -> {} : refreshText;
    }

    public static HudRegistration register(ReadableSignal<HudContentModel> content,
        ReadableSignal<HudFocus> focus, Runnable refreshText) {
        return register(content, focus, null, refreshText);
    }

    public static HudRegistration register(ReadableSignal<HudContentModel> content,
        ReadableSignal<HudFocus> focus, ReadableSignal<OperationFocus> activeOperation, Runnable refreshText) {
        return ClientHudService.getInstance().register(
            HudSpec.builder(HUD_ID).anchor(HudAnchor.TOP_RIGHT).margin(MARGIN_PX).maxWidth(320).build(),
            new TaskCardHud(content, focus, activeOperation, refreshText));
    }

    public static HudAnchor defaultAnchor() { return HudAnchor.TOP_RIGHT; }

    @Override
    public SceneNode build(SceneRuntime rt) {
        SceneNode root = SceneNode.column(SceneChromeTokens.GAP_SM).setFillParentWidth(true);
        root.setHitTestable(false);
        ReadableSignal<Boolean> visible = Computed.create(Boolean.FALSE, () -> {
            HudContentModel value = content == null ? null : content.get();
            if (value == null || !value.isVisible()) return Boolean.FALSE;
            if (focus == null) return Boolean.TRUE;
            HudFocus selected = focus.get();
            OperationFocus operation = activeOperation == null ? null : activeOperation.get();
            long projectionId = value.getProjectionId();
            if (projectionId <= 0L) {
                return Boolean.valueOf(activeOperation == null || operation != null);
            }
            return Boolean.valueOf(selected != null && selected.getProjectionId() == projectionId
                || operation != null && operation.getProjectionId() == projectionId);
        });
        rt.show(root, visible, () -> {
            SceneNode card = SceneNode.column(SceneChromeTokens.GAP_SM).setFillParentWidth(true);
            card.setHitTestable(false);
            SceneNode label = textNode();
            SceneNode state = textNode();
            SceneNode title = textNode();
            SceneNode detail = textNode();
            SceneNode progress = textNode();
            SceneNode blocker = textNode();
            bindResponsiveText(rt, label, content, value -> label(value));
            bindResponsiveText(rt, state, content, value -> state(value));
            bindResponsiveText(rt, title, content, value -> title(value));
            bindResponsiveText(rt, detail, content, value -> detail(value));
            bindResponsiveText(rt, progress, content, value -> progress(value));
            bindResponsiveText(rt, blocker, content, value -> blocker(value));
            ReadableSignal<Integer> foreground = SceneThemes.foreground(rt);
            ReadableSignal<Integer> muted = SceneThemes.mutedForeground(rt);
            ReadableSignal<Integer> info = SceneThemes.foreground(rt);
            ReadableSignal<Integer> warning = SceneThemes.warningText(rt);
            ReadableSignal<Integer> danger = SceneThemes.errorText(rt);
            ReadableSignal<Integer> success = SceneThemes.successText(rt);
            rt.bind(foreground, label::setTextColor);
            rt.bind(muted, title::setTextColor);
            rt.bind(Computed.create(info.get(), () -> stateColor(content.get(), info, warning, danger, success)), state::setTextColor);
            rt.bind(Computed.create(muted.get(), () -> muted.get()), detail::setTextColor);
            rt.bind(Computed.create(warning.get(), () -> warning.get()), blocker::setTextColor);
            card.appendChild(label);
            card.appendChild(state);
            card.appendChild(title);
            card.appendChild(detail);
            card.appendChild(progress);
            card.appendChild(blocker);
            return card;
        });
        rt.bind(rt.fontEpochSignal(), ignored -> refreshText.run());
        return root;
    }

    /**
     * 文本宽度和本地化代次都由 UILib 环境决定；绑定布局/字体/帧代次后，语言或缩放变化
     * 会重新测量而不是把一次构建时的像素宽度当成永久真值。
     */
    private static void bindResponsiveText(SceneRuntime rt, SceneNode node,
        ReadableSignal<HudContentModel> content, Function<HudContentModel, String> value) {
        ResponsiveTextBinding binding = new ResponsiveTextBinding(rt, node, content, value);
        rt.bind(content, ignored -> binding.update());
        rt.bind(rt.layoutDoneSignal(), ignored -> binding.update());
        rt.bind(rt.fontEpochSignal(), ignored -> binding.update());
        rt.bind(rt.__frameTimeNanos(), ignored -> binding.update());
        binding.update();
    }

    private static final class ResponsiveTextBinding {
        private final SceneRuntime rt;
        private final SceneNode node;
        private final ReadableSignal<HudContentModel> content;
        private final Function<HudContentModel, String> value;
        private int width = -1;
        private int fontSize = -1;
        private int measureEpoch = -1;
        private long resourceEpoch = -1L;
        private long languageEpoch = -1L;
        private HudContentModel previousModel;
        private String previous = null;

        private ResponsiveTextBinding(SceneRuntime rt, SceneNode node,
            ReadableSignal<HudContentModel> content, Function<HudContentModel, String> value) {
            this.rt = rt;
            this.node = node;
            this.content = content;
            this.value = value;
        }

        private void update() {
            Object cached = node.getCachedLayout();
            if (!(cached instanceof LayoutBox)) return;
            int nextWidth = Math.max(1, ((LayoutBox) cached).getWidth());
            int nextFont = node.effectiveFontSize();
            int nextMeasure = rt.textMeasureEpoch();
            long nextResource = rt.environment().resources().resourceEpoch();
            long nextLanguage = rt.environment().locale().nameEpoch();
            boolean resized = width != nextWidth || fontSize != nextFont || measureEpoch != nextMeasure
                || resourceEpoch != nextResource || languageEpoch != nextLanguage;
            HudContentModel model = content == null ? null : content.get();
            if (!resized && model == previousModel) return;
            previousModel = model;
            String current = value.apply(model);
            if (current == null) current = "";
            if (!resized && current.equals(previous)) return;
            width = nextWidth;
            fontSize = nextFont;
            measureEpoch = nextMeasure;
            resourceEpoch = nextResource;
            languageEpoch = nextLanguage;
            node.setMaxTextWidth(width);
            List<String> lines = TextEllipsizer.wrapLines(
                text -> rt.measureTextWidth(text, fontSize), current, width, 0, true);
            node.setText(String.join("\n", lines));
            previous = current;
        }
    }

    private static SceneNode textNode() {
        return new SceneNode().setFontSize(FONT_SIZE).setHitTestable(false);
    }

    private static String label(HudContentModel value) {
        if (value == null) return "";
        String key;
        switch (value.getKind()) {
            case CAPTURE: key = "qz_architect.hud.task.capture"; break;
            case MOVE: key = "qz_architect.hud.task.move"; break;
            default: key = "qz_architect.hud.task.build"; break;
        }
        return localizedOr(value.getLabel(), key);
    }
    private static String state(HudContentModel value) {
        if (value == null) return "";
        return localizedOr(value.getStateLabel(),
            "qz_architect.hud.state." + value.getState().name().toLowerCase(java.util.Locale.ROOT));
    }
    private static String title(HudContentModel value) { return value == null ? "" : value.getTitle(); }
    private static String detail(HudContentModel value) { return value == null ? "" : value.getDetail(); }
    private static String progress(HudContentModel value) { return value == null ? "" : value.getProgressLabel(); }
    private static String blocker(HudContentModel value) {
        if (value == null || value.getBlocker().isEmpty()) return "";
        return localizedOr("Blocker: " + value.getBlocker(),
            "qz_architect.hud.blocker", value.getBlocker());
    }

    private static String localizedOr(String fallback, String key, Object... arguments) {
        String localized = ClientFeedback.describe(key, arguments);
        return localized.startsWith(key) ? fallback : localized;
    }
    private static int stateColor(HudContentModel value, ReadableSignal<Integer> info,
        ReadableSignal<Integer> warning, ReadableSignal<Integer> danger, ReadableSignal<Integer> success) {
        if (value == null) return info.get().intValue();
        switch (value.getState()) {
            case FAILED: return danger.get().intValue();
            case SETTLING: return warning.get().intValue();
            case COMPLETE: return success.get().intValue();
            default: return info.get().intValue();
        }
    }
}
