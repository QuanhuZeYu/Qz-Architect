package club.heiqi.qz_architect.client.screen;

import java.util.List;
import java.util.Objects;

import org.lwjgl.input.Keyboard;

import club.heiqi.qz_architect.blueprint.model.BlueprintGroupNames;
import club.heiqi.qz_architect.blueprint.model.BlueprintNameRules;
import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.qz_architect.client.placement.BlueprintFileLoader;
import club.heiqi.uilib.ui.reactive.Computed;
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
 * 「移到分组」弹窗：给已勾选的蓝图指定目标分组，确认后关闭并回到档案界面。
 *
 * <h3>为什么是一个独立界面而不是对话框</h3>
 * <p>分组名是自由文本，而 {@code SceneDialog} 只接受定值文案 + 按钮，装不下输入框；要支持「新建分组」
 * 就必须有文本输入。命名界面（{@link BlueprintNameScreen}）已经确立了同款形态：独立小屏 + 实时校验 +
 * 就地报错，本界面照此实现。</p>
 *
 * <h3>为什么用「输入名字」而不是「从列表里挑」</h3>
 * <p>「移到已有分组」与「移到新分组」在文件系统里是同一件事——目标目录存在或不存在。用一个输入框表达
 * 两种意图，界面不必为分组数量分页，也不会随分组变多而变长；已有分组名以一行提示给出，用户照着打或
 * 自己起新名都行。留空 = 移回根目录（未分组）。</p>
 *
 * <p>校验用 {@link BlueprintGroupNames}（用户可见目录名口径）：非法时就地报错、确认按钮禁用，不关屏；
 * 合法但目录不存在时由落盘侧建出来。</p>
 */
public final class BlueprintGroupScreen extends McScreenBridge {

    /** 结果回调：{@code group} 为规范化后的目标分组名，{@code null} 表示根目录（未分组）。 */
    public interface GroupCallback {

        void onConfirm(String group);
    }

    /** 已有分组名的提示上限：再多也只是提示，列太长会挤掉正文。 */
    private static final int MAX_LISTED_GROUPS = 5;

    private final GuiScreen returnScreen;
    private final GroupCallback callback;
    private final GroupSurface surface;
    private boolean completed;

    public BlueprintGroupScreen(
        GuiScreen returnScreen,
        List<BlueprintFileLoader.Entry> entries,
        List<String> knownGroups,
        GroupCallback callback) {
        this(returnScreen, callback, new GroupSurface(entries, knownGroups));
    }

    private BlueprintGroupScreen(GuiScreen returnScreen, GroupCallback callback, GroupSurface surface) {
        super(returnScreen, surface);
        this.returnScreen = returnScreen;
        this.callback = Objects.requireNonNull(callback, "callback");
        this.surface = surface;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        super.drawScreen(mouseX, mouseY, partialTicks);
        GroupResult result = surface.consumeResult();
        if (result == null || completed) {
            return;
        }
        completed = true;
        Minecraft.getMinecraft().displayGuiScreen(returnScreen);
        if (result.confirmed) {
            callback.onConfirm(result.group);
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

    private static final class GroupSurface extends AbstractSceneHostWidget {

        private final SceneNode root;
        private final int selectedCount;
        private final List<String> knownGroups;
        private final Signal<String> textSignal = Signal.create("");
        private final Signal<String> errorSignal = Signal.create("");
        private final Signal<Boolean> skipRequested = Signal.create(Boolean.FALSE);
        private final Signal<Boolean> confirmRequested = Signal.create(Boolean.FALSE);

        private GroupSurface(List<BlueprintFileLoader.Entry> entries, List<String> knownGroups) {
            super(new LwjglInputSource(new LwjglStateReader()));
            Objects.requireNonNull(entries, "entries");
            Objects.requireNonNull(knownGroups, "knownGroups");
            selectedCount = entries.size();
            this.knownGroups = knownGroups;

            root = SceneNode.column();
            root.setFillParentWidth(true);
            root.setFillParentHeight(true);
            root.setCrossAxisAlign(CrossAxisAlign.CENTER);
            root.setMainAxisAlign(MainAxisAlign.CENTER);
            root.setBackgroundColor(BlueprintUi.SCRIM);

            // 整棵树建在 mount 构建作用域内：宿主构造函数里没有 Owner，在那里建派生会退化成全局调度器
            // 托管的独立 effect，界面关闭后仍存活并拖住整棵 runtime（与另两个界面同款理由）。
            runtime.mount(root, this::buildPanel);
            runtime.flush();
        }

        @Override
        protected SceneNode getRoot() {
            return root;
        }

        private SceneNode buildPanel() {
            SceneNode panel = SceneNode.column(10);
            panel.setPercentWidth(64);
            panel.setMinWidth(360);
            panel.setMaxWidth(560);
            panel.setPreferredHeight(292);
            panel.setPadding(20);
            BlueprintUi.bindSurface(runtime, panel, SceneTheme.Role.PANEL);

            panel.appendChild(BlueprintUi.text(
                runtime, ClientFeedback.describe("qz_architect.group.title"), SceneThemes.foreground(runtime), 23, 32));
            panel.appendChild(BlueprintUi.text(
                runtime,
                ClientFeedback.describe("qz_architect.group.selected", Integer.valueOf(selectedCount)),
                SceneThemes.mutedForeground(runtime),
                13,
                20));
            panel.appendChild(BlueprintUi.text(
                runtime,
                ClientFeedback.describe("qz_architect.group.hint"),
                SceneThemes.mutedForeground(runtime),
                12,
                32));
            panel.appendChild(BlueprintUi.text(
                runtime,
                existingGroupsText(),
                SceneThemes.mutedForeground(runtime),
                12,
                32));
            // 分隔线用中性边框色，不用 accent（理由见 BlueprintPlacementScreen 同处注释）。
            panel.appendChild(BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime)));

            MountHandle input = runtime.mount(panel, SceneTextInput.create(runtime, new SceneTextInput.Props(
                textSignal,
                Signal.create(Boolean.TRUE),
                Signal.create(Boolean.FALSE),
                ClientFeedback.describe("qz_architect.group.placeholder"),
                BlueprintGroupNames.MAX_UTF8_BYTES,
                SceneInputType.TEXT,
                next -> {
                    textSignal.set(next);
                    errorSignal.set("");
                })));
            input.getRoot().setPreferredHeight(40);
            panel.appendChild(byteCounter());
            panel.appendChild(errorLine());

            SceneNode spacer = new SceneNode();
            spacer.setFlexGrow(1);
            spacer.setHitTestable(false);
            panel.appendChild(spacer);

            SceneNode footer = SceneNode.row(8);
            footer.setPreferredHeight(38);
            footer.setMainAxisAlign(MainAxisAlign.END);
            panel.appendChild(footer);
            MountHandle cancel = runtime.mount(footer, SceneButton.create(runtime, new SceneButton.Props(
                Signal.create(ClientFeedback.describe("qz_architect.placement.cancel")),
                Signal.create(Boolean.TRUE),
                () -> skipRequested.set(Boolean.TRUE))));
            cancel.getRoot().setPreferredWidth(150);
            cancel.getRoot().setPreferredHeight(36);
            // 非法输入时确认按钮直接禁用：拦在点击之前，而不是点完再报错。
            final ReadableSignal<Boolean> canConfirm = Computed.create(
                Boolean.FALSE, () -> Boolean.valueOf(isTargetValid()));
            MountHandle confirm = runtime.mount(footer, SceneButton.create(runtime, new SceneButton.Props(
                Signal.create(ClientFeedback.describe("qz_architect.group.confirm")),
                canConfirm,
                () -> confirmRequested.set(Boolean.TRUE),
                SceneButtonVariant.PRIMARY)));
            confirm.getRoot().setPreferredWidth(150);
            confirm.getRoot().setPreferredHeight(36);
            return panel;
        }

        /**
         * @return 目标是否可提交。完全留空 = 移回根目录（合法）；<b>只有空白</b> = 非法——用户多半是误敲，
         *         静默当成「移回根目录」会把整批蓝图取消分组，这个后果不该由一次空格触发。
         */
        private boolean isTargetValid() {
            String raw = textSignal.get();
            if (raw.isEmpty()) {
                return true;
            }
            String trimmed = BlueprintGroupNames.sanitize(raw);
            return !trimmed.isEmpty() && BlueprintGroupNames.isValid(trimmed);
        }

        /** @return 已有分组提示；没有分组时给一句说明，而不是留空 */
        private String existingGroupsText() {
            if (knownGroups.isEmpty()) {
                return ClientFeedback.describe("qz_architect.group.none");
            }
            StringBuilder names = new StringBuilder();
            int shown = Math.min(knownGroups.size(), MAX_LISTED_GROUPS);
            for (int index = 0; index < shown; index++) {
                if (names.length() > 0) {
                    names.append(", ");
                }
                names.append(knownGroups.get(index));
            }
            if (knownGroups.size() > shown) {
                names.append(", …");
            }
            return ClientFeedback.describe(
                "qz_architect.group.existing", names.toString(), Integer.valueOf(knownGroups.size()));
        }

        /**
         * 实时字节计数。
         *
         * <p>输入框的 {@code maxLength} 是<b>码点</b>口径（依赖件 7 参 Props 固定 CODEPOINT），而真正的
         * 约束是 64 UTF-8 字节——中文 3 字节/字，即最多 21 个汉字。不显示计数的话，用户只会看到确认按钮
         * 突然变灰。命名界面为此专门做了同一个计数行，这里沿用同一口径与同一条理由。</p>
         */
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
                    "qz_architect.group.byte_counter",
                    Integer.valueOf(BlueprintNameRules.utf8Bytes(textSignal.get())),
                    Integer.valueOf(BlueprintGroupNames.MAX_UTF8_BYTES)),
                counter::setText);
            runtime.bindComputed(
                () -> BlueprintNameRules.utf8Bytes(textSignal.get()) > BlueprintGroupNames.MAX_UTF8_BYTES
                    ? overflow.get()
                    : normal.get(),
                counter::setTextColor);
            return counter;
        }

        /** 错误行：实时校验失败，或显示上一次提交被拒的原因（两者汇成一条，避免同一行被两个写入者争用）。 */
        private SceneNode errorLine() {
            SceneNode error = new SceneNode();
            error.setText("");
            error.setFontSize(12);
            error.setPreferredHeight(20);
            error.setHitTestable(false);
            runtime.bind(SceneThemes.errorText(runtime), error::setTextColor);
            runtime.bindComputed(
                () -> isTargetValid() ? errorSignal.get() : ClientFeedback.describe("qz_architect.group.invalid"),
                error::setText);
            return error;
        }

        private void requestSkip() {
            skipRequested.set(Boolean.TRUE);
        }

        private GroupResult consumeResult() {
            if (Boolean.TRUE.equals(confirmRequested.get())) {
                confirmRequested.set(Boolean.FALSE);
                String raw = textSignal.get();
                if (raw.isEmpty()) {
                    // 留空 = 移回根目录（未分组）。只有空白不算留空，走下面的校验去报错。
                    return new GroupResult(true, null);
                }
                try {
                    return new GroupResult(true, BlueprintGroupNames.validate(raw));
                } catch (IllegalArgumentException invalid) {
                    errorSignal.set(ClientFeedback.describe("qz_architect.group.invalid"));
                    runtime.flush();
                    return null;
                }
            }
            if (Boolean.TRUE.equals(skipRequested.get())) {
                skipRequested.set(Boolean.FALSE);
                return new GroupResult(false, null);
            }
            return null;
        }
    }

    private static final class GroupResult {

        private final boolean confirmed;
        private final String group;

        private GroupResult(boolean confirmed, String group) {
            this.confirmed = confirmed;
            this.group = group;
        }
    }
}
