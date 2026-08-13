package club.heiqi.qz_architect.client.screen;

import java.util.Objects;

import org.lwjgl.input.Keyboard;

import club.heiqi.qz_architect.blueprint.model.BlueprintNameRules;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneButtonVariant;
import club.heiqi.uilib.ui.scene.control.SceneInputType;
import club.heiqi.uilib.ui.scene.control.SceneTextInput;
import club.heiqi.uilib.ui.scene.host.AbstractSceneHostWidget;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglInputSource;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglStateReader;
import club.heiqi.uilib.ui.scene.layout.CrossAxisAlign;
import club.heiqi.uilib.ui.scene.layout.MainAxisAlign;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.MountHandle;
import club.heiqi.uilib.ui.screen.McScreenBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;

/**
 * 模态蓝图命名弹窗（Scene UI）：预填默认/当前显示名，确认（校验通过）或跳过后关闭。
 * ESC 等价于跳过按钮；确认时名字经 {@link BlueprintNameRules#validate} 校验，非法则就地提示不关屏。
 */
public final class BlueprintNameScreen extends McScreenBridge {

    /** 命名结果回调：onConfirm 携带校验规范化后的名字；onSkip 表示跳过（语义由调用方决定）。 */
    public interface NameCallback {

        void onConfirm(String name);

        void onSkip();
    }

    private final GuiScreen returnScreen;
    private final NameCallback callback;
    private final NameSurface surface;
    private boolean completed;

    public BlueprintNameScreen(GuiScreen returnScreen, String initialValue, String skipLabel, NameCallback callback) {
        this(returnScreen, callback, new NameSurface(initialValue, skipLabel));
    }

    private BlueprintNameScreen(GuiScreen returnScreen, NameCallback callback, NameSurface surface) {
        super(returnScreen, surface);
        this.returnScreen = returnScreen;
        this.callback = Objects.requireNonNull(callback, "callback");
        this.surface = surface;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        super.drawScreen(mouseX, mouseY, partialTicks);
        NameResult result = surface.consumeResult();
        if (result == null || completed) {
            return;
        }
        completed = true;
        Minecraft.getMinecraft().displayGuiScreen(returnScreen);
        if (result.confirmed) {
            callback.onConfirm(result.name);
        } else {
            callback.onSkip();
        }
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        if (keyCode == Keyboard.KEY_ESCAPE) {
            surface.requestSkip();
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    @Override
    public void drawDefaultBackground() {}

    private static final class NameSurface extends AbstractSceneHostWidget {

        private static final int PANEL_BG = 0xF20B1116;
        private static final int PANEL_BORDER = 0xFF35505D;
        private static final int ACCENT = 0xFF72D9C8;
        private static final int TITLE = 0xFFF3F7F6;
        private static final int MUTED = 0xFF9BB0B7;
        private static final int ERROR = 0xFFFF8A7A;

        private final SceneNode root;
        private final Signal<String> textSignal;
        private final Signal<String> errorSignal;
        private final Signal<Boolean> skipRequested = Signal.create(Boolean.FALSE);
        private final Signal<Boolean> confirmRequested = Signal.create(Boolean.FALSE);

        private NameSurface(String initialValue, String skipLabel) {
            super(new LwjglInputSource(new LwjglStateReader()));
            Objects.requireNonNull(initialValue, "initialValue");
            Objects.requireNonNull(skipLabel, "skipLabel");
            textSignal = Signal.create(initialValue);
            errorSignal = Signal.create("");

            root = SceneNode.column();
            root.setFillParentWidth(true);
            root.setFillParentHeight(true);
            root.setCrossAxisAlign(CrossAxisAlign.CENTER);
            root.setMainAxisAlign(MainAxisAlign.CENTER);
            root.setBackgroundColor(0x6603070A);

            SceneNode panel = SceneNode.column(10);
            panel.setPercentWidth(62);
            panel.setMaxWidth(540);
            panel.setPreferredHeight(250);
            panel.setPadding(20);
            panel.setBorderWidth(1);
            panel.setBorderColor(PANEL_BORDER);
            panel.setCornerRadius(6);
            panel.setBackgroundColor(PANEL_BG);
            root.appendChild(panel);

            panel.appendChild(text(I18n.format("qz_architect.name.title"), TITLE, 23, 32));
            panel.appendChild(text(I18n.format(
                "qz_architect.name.hint", Integer.valueOf(BlueprintNameRules.MAX_UTF8_BYTES)), MUTED, 12, 34));

            MountHandle input = runtime.mount(panel, SceneTextInput.create(runtime, new SceneTextInput.Props(
                textSignal,
                Signal.create(Boolean.TRUE),
                Signal.create(Boolean.FALSE),
                I18n.format("qz_architect.name.placeholder"),
                BlueprintNameRules.MAX_UTF8_BYTES,
                SceneInputType.TEXT,
                next -> {
                    textSignal.set(next);
                    errorSignal.set("");
                })));
            input.getRoot().setPreferredHeight(40);

            SceneNode error = text("", ERROR, 12, 20);
            runtime.bind(errorSignal, error::setText);
            panel.appendChild(error);

            SceneNode spacer = new SceneNode();
            spacer.setFlexGrow(1);
            spacer.setHitTestable(false);
            panel.appendChild(spacer);

            panel.appendChild(rule());

            SceneNode footer = SceneNode.row(8);
            footer.setPreferredHeight(38);
            footer.setMainAxisAlign(MainAxisAlign.END);
            panel.appendChild(footer);
            MountHandle skip = runtime.mount(footer, SceneButton.create(runtime, new SceneButton.Props(
                Signal.create(skipLabel),
                Signal.create(Boolean.TRUE),
                () -> skipRequested.set(Boolean.TRUE))));
            skip.getRoot().setPreferredWidth(150);
            skip.getRoot().setPreferredHeight(36);
            MountHandle confirm = runtime.mount(footer, SceneButton.create(runtime, new SceneButton.Props(
                Signal.create(I18n.format("qz_architect.name.confirm")),
                Signal.create(Boolean.TRUE),
                () -> confirmRequested.set(Boolean.TRUE),
                SceneButtonVariant.PRIMARY)));
            confirm.getRoot().setPreferredWidth(150);
            confirm.getRoot().setPreferredHeight(36);

            runtime.flush();
        }

        @Override
        protected SceneNode getRoot() {
            return root;
        }

        private void requestSkip() {
            skipRequested.set(Boolean.TRUE);
        }

        private NameResult consumeResult() {
            if (Boolean.TRUE.equals(confirmRequested.get())) {
                confirmRequested.set(Boolean.FALSE);
                String normalized;
                try {
                    normalized = BlueprintNameRules.validate(textSignal.get());
                } catch (IllegalArgumentException invalid) {
                    errorSignal.set(I18n.format(
                        "qz_architect.name.invalid", Integer.valueOf(BlueprintNameRules.MAX_UTF8_BYTES)));
                    runtime.flush();
                    return null;
                }
                return NameResult.confirmed(normalized);
            }
            if (Boolean.TRUE.equals(skipRequested.get())) {
                skipRequested.set(Boolean.FALSE);
                return NameResult.skipped();
            }
            return null;
        }

        private static SceneNode text(String value, int color, int fontSize, int height) {
            SceneNode node = new SceneNode();
            node.setText(value);
            node.setTextColor(color);
            node.setFontSize(fontSize);
            node.setPreferredHeight(height);
            node.setHitTestable(false);
            return node;
        }

        private static SceneNode rule() {
            SceneNode node = new SceneNode();
            node.setPreferredHeight(1);
            node.setBackgroundColor(ACCENT);
            node.setHitTestable(false);
            return node;
        }
    }

    private static final class NameResult {

        private final boolean confirmed;
        private final String name;

        private NameResult(boolean confirmed, String name) {
            this.confirmed = confirmed;
            this.name = name;
        }

        private static NameResult confirmed(String name) {
            return new NameResult(true, name);
        }

        private static NameResult skipped() {
            return new NameResult(false, null);
        }
    }
}
