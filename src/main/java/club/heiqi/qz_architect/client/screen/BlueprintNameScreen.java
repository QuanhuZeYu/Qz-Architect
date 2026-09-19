package club.heiqi.qz_architect.client.screen;

import java.util.Objects;

import org.lwjgl.input.Keyboard;

import club.heiqi.qz_architect.blueprint.model.BlueprintNameRules;
import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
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
import club.heiqi.uilib.ui.scene.theme.SceneTheme;
import club.heiqi.uilib.ui.scene.theme.SceneThemes;
import club.heiqi.uilib.ui.screen.McScreenBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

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

        private final SceneNode root;
        private final String skipLabel;
        private final Signal<String> textSignal;
        private final Signal<String> errorSignal;
        private final Signal<Boolean> skipRequested = Signal.create(Boolean.FALSE);
        private final Signal<Boolean> confirmRequested = Signal.create(Boolean.FALSE);

        private NameSurface(String initialValue, String skipLabel) {
            super(new LwjglInputSource(new LwjglStateReader()));
            Objects.requireNonNull(initialValue, "initialValue");
            this.skipLabel = Objects.requireNonNull(skipLabel, "skipLabel");
            textSignal = Signal.create(initialValue);
            errorSignal = Signal.create("");

            root = SceneNode.column();
            root.setFillParentWidth(true);
            root.setFillParentHeight(true);
            root.setCrossAxisAlign(CrossAxisAlign.CENTER);
            root.setMainAxisAlign(MainAxisAlign.CENTER);
            root.setBackgroundColor(BlueprintUi.SCRIM);

            // 整个面板在 mount 构建作用域内建立：Computed/Effect/Tooltip 的归属由当前 Owner 决定，
            // 宿主构造函数里没有 Owner，在那里建派生会退化成全局调度器托管的独立 effect，
            // 界面关闭后仍存活并拖住整棵 runtime。mount 的返回值已 append 到 root，不能再 appendChild。
            runtime.mount(root, this::buildPanel);
            runtime.flush();
        }

        private SceneNode buildPanel() {
            SceneNode panel = SceneNode.column(10);
            panel.setPercentWidth(62);
            panel.setMinWidth(320);
            panel.setMaxWidth(540);
            panel.setPreferredHeight(250);
            panel.setPadding(20);
            BlueprintUi.bindSurface(runtime, panel, SceneTheme.Role.PANEL);

            panel.appendChild(BlueprintUi.text(
                runtime, ClientFeedback.describe("qz_architect.name.title"), SceneThemes.foreground(runtime), 23, 32));
            panel.appendChild(BlueprintUi.text(
                runtime,
                ClientFeedback.describe("qz_architect.name.hint", Integer.valueOf(BlueprintNameRules.MAX_UTF8_BYTES)),
                SceneThemes.mutedForeground(runtime),
                12,
                34));

            MountHandle input = runtime.mount(panel, SceneTextInput.create(runtime, new SceneTextInput.Props(
                textSignal,
                Signal.create(Boolean.TRUE),
                Signal.create(Boolean.FALSE),
                ClientFeedback.describe("qz_architect.name.placeholder"),
                BlueprintNameRules.MAX_UTF8_BYTES,
                SceneInputType.TEXT,
                next -> {
                    textSignal.set(next);
                    errorSignal.set("");
                })));
            input.getRoot().setPreferredHeight(40);

            // 长度口径错位修复（既有缺陷）：输入框的 maxLength 是码点/UTF-16 口径，而真正的约束是
            // UTF-8 字节数。码点上界取 MAX_UTF8_BYTES 只会过宽、不会过严（1 字符 >= 1 字节），
            // 真正的字节约束由下面这条实时计数与即时错误承载，不再等到点「确认」才报错。
            panel.appendChild(byteCounter());
            panel.appendChild(errorLine());

            SceneNode spacer = new SceneNode();
            spacer.setFlexGrow(1);
            spacer.setHitTestable(false);
            panel.appendChild(spacer);

            // 分隔线用中性边框色，不用 accent（理由见 BlueprintPlacementScreen 同处注释）。
            panel.appendChild(BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime)));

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
                Signal.create(ClientFeedback.describe("qz_architect.name.confirm")),
                Signal.create(Boolean.TRUE),
                () -> confirmRequested.set(Boolean.TRUE),
                SceneButtonVariant.PRIMARY)));
            confirm.getRoot().setPreferredWidth(150);
            confirm.getRoot().setPreferredHeight(36);
            return panel;
        }

        @Override
        protected SceneNode getRoot() {
            return root;
        }

        /** 实时字节计数：超限时整行换警示色。 */
        private SceneNode byteCounter() {
            SceneNode counter = new SceneNode();
            counter.setText("");
            counter.setFontSize(12);
            counter.setPreferredHeight(18);
            counter.setHitTestable(false);
            final ReadableSignal<Integer> normal = SceneThemes.mutedForeground(runtime);
            final ReadableSignal<Integer> overflow = SceneThemes.errorText(runtime);
            runtime.bindComputed(
                () -> ClientFeedback.describe(
                    "qz_architect.name.byte_counter",
                    Integer.valueOf(BlueprintNameRules.utf8Bytes(textSignal.get())),
                    Integer.valueOf(BlueprintNameRules.MAX_UTF8_BYTES)),
                counter::setText);
            runtime.bindComputed(
                () -> BlueprintNameRules.utf8Bytes(textSignal.get()) > BlueprintNameRules.MAX_UTF8_BYTES
                    ? overflow.get()
                    : normal.get(),
                counter::setTextColor);
            return counter;
        }

        /**
         * 错误行：超限即时显示，或显示上一次提交被拒的原因。
         *
         * <p>两者汇成一条，避免同一行被两个写入者争用。</p>
         */
        private SceneNode errorLine() {
            SceneNode error = new SceneNode();
            error.setText("");
            error.setFontSize(12);
            error.setPreferredHeight(20);
            error.setHitTestable(false);
            runtime.bind(SceneThemes.errorText(runtime), error::setTextColor);
            runtime.bindComputed(
                () -> BlueprintNameRules.utf8Bytes(textSignal.get()) > BlueprintNameRules.MAX_UTF8_BYTES
                    ? ClientFeedback.describe(
                        "qz_architect.name.invalid", Integer.valueOf(BlueprintNameRules.MAX_UTF8_BYTES))
                    : errorSignal.get(),
                error::setText);
            return error;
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
                    errorSignal.set(ClientFeedback.describe(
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
