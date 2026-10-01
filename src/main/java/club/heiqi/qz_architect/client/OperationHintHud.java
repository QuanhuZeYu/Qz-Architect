package club.heiqi.qz_architect.client;

import java.util.List;
import java.util.function.Function;

import club.heiqi.uilib.ui.hud.api.ClientHudService;
import club.heiqi.uilib.ui.hud.api.HudAnchor;
import club.heiqi.uilib.ui.hud.api.HudRegistration;
import club.heiqi.uilib.ui.hud.api.HudSpec;
import club.heiqi.uilib.ui.hud.api.HudWindowFactory;
import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.text.TextEllipsizer;
import club.heiqi.uilib.ui.scene.paint.SceneChromeTokens;
import club.heiqi.uilib.ui.scene.runtime.SceneRuntime;
import club.heiqi.uilib.ui.scene.theme.SceneThemes;

/** 左下独立操作提示；阻碍条件单独挂载，不覆盖任务卡片。 */
public final class OperationHintHud implements HudWindowFactory {
    public static final String HUD_ID = "qz_architect:operation_hint";
    private static final int MARGIN_PX = 8;
    private static final int FONT_SIZE = 12;

    private final ReadableSignal<OperationHintModel> content;
    private final Runnable refreshText;

    OperationHintHud(ReadableSignal<OperationHintModel> content, Runnable refreshText) {
        this.content = content;
        this.refreshText = refreshText == null ? () -> {} : refreshText;
    }

    public static HudRegistration register(ReadableSignal<OperationHintModel> content, Runnable refreshText) {
        return ClientHudService.getInstance().register(
            HudSpec.builder(HUD_ID).anchor(HudAnchor.BOTTOM_LEFT).margin(MARGIN_PX).maxWidth(320).build(),
            new OperationHintHud(content, refreshText));
    }

    public static HudAnchor defaultAnchor() { return HudAnchor.BOTTOM_LEFT; }

    @Override
    public SceneNode build(SceneRuntime rt) {
        SceneNode root = SceneNode.column(SceneChromeTokens.GAP_SM).setFillParentWidth(true);
        root.setHitTestable(false);
        ReadableSignal<Boolean> visible = Computed.create(Boolean.FALSE, () -> {
            OperationHintModel value = content == null ? null : content.get();
            return Boolean.valueOf(value != null && value.isVisible());
        });
        rt.show(root, visible, () -> {
            SceneNode hint = SceneNode.column(SceneChromeTokens.GAP_SM).setFillParentWidth(true);
            hint.setHitTestable(false);
            SceneNode label = new SceneNode().setFontSize(FONT_SIZE).setHitTestable(false);
            SceneNode controls = new SceneNode().setFontSize(FONT_SIZE).setHitTestable(false);
            SceneNode condition = new SceneNode().setFontSize(FONT_SIZE).setHitTestable(false);
            bindResponsiveText(rt, label, content, value -> label(value));
            bindResponsiveText(rt, controls, content, value -> value == null ? "" : value.getControls());
            bindResponsiveText(rt, condition, content, value -> condition(value));
            rt.bind(SceneThemes.foreground(rt), label::setTextColor);
            rt.bind(SceneThemes.foreground(rt), controls::setTextColor);
            rt.bind(SceneThemes.warningText(rt), condition::setTextColor);
            hint.appendChild(label);
            hint.appendChild(controls);
            hint.appendChild(condition);
            return hint;
        });
        rt.bind(rt.fontEpochSignal(), ignored -> refreshText.run());
        return root;
    }

    private static String label(OperationHintModel value) {
        if (value == null) return "";
        String fallback = value.getLabel();
        String key;
        switch (value.getKind()) {
            case CAPTURE: key = "qz_architect.hud.operation.capture"; break;
            case BUILD: key = "qz_architect.hud.operation.build"; break;
            case MOVE: key = "qz_architect.hud.operation.move"; break;
            default: return fallback;
        }
        String localized = ClientFeedback.describe(key);
        return localized.startsWith(key) ? fallback : localized;
    }

    private static String condition(OperationHintModel value) { return value == null ? "" : value.getHint(); }

    private static void bindResponsiveText(SceneRuntime rt, SceneNode node,
        ReadableSignal<OperationHintModel> content, Function<OperationHintModel, String> value) {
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
        private final ReadableSignal<OperationHintModel> content;
        private final Function<OperationHintModel, String> value;
        private int width = -1;
        private int fontSize = -1;
        private int measureEpoch = -1;
        private long resourceEpoch = -1L;
        private long languageEpoch = -1L;
        private OperationHintModel previousModel;
        private String previous;

        private ResponsiveTextBinding(SceneRuntime rt, SceneNode node,
            ReadableSignal<OperationHintModel> content, Function<OperationHintModel, String> value) {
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
            OperationHintModel model = content == null ? null : content.get();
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
}
