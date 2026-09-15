package club.heiqi.qz_architect.client.screen;

import java.util.List;
import java.util.Objects;

import org.lwjgl.input.Keyboard;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.client.ClientBlueprintLimitSync;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfigSchema;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession;
import club.heiqi.qz_architect.client.placement.PlacementGhostStats;
import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneButtonVariant;
import club.heiqi.uilib.ui.scene.control.SceneScrollContainer;
import club.heiqi.uilib.ui.scene.control.SceneToast;
import club.heiqi.uilib.ui.scene.control.SceneSegmented;
import club.heiqi.uilib.ui.scene.control.SceneToggle;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.host.AbstractSceneHostWidget;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglInputSource;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglStateReader;
import club.heiqi.uilib.ui.scene.layout.CrossAxisAlign;
import club.heiqi.uilib.ui.scene.layout.MainAxisAlign;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.MountHandle;
import club.heiqi.uilib.ui.scene.theme.SceneSurfaceStyle;
import club.heiqi.uilib.ui.scene.theme.SceneTheme;
import club.heiqi.uilib.ui.scene.theme.SceneThemes;
import club.heiqi.uilib.ui.screen.McScreenBridge;
import net.minecraft.client.resources.I18n;

/** Transparent modal placement console anchored to the right edge of the world view. */
public final class BlueprintPlacementScreen extends McScreenBridge {

    private final ClientBlueprintPlacementController controller;
    private final PlacementSurface surface;

    public BlueprintPlacementScreen(ClientBlueprintPlacementController controller) {
        this(controller, new PlacementSurface(controller.getSession()));
    }

    private BlueprintPlacementScreen(
        ClientBlueprintPlacementController controller,
        PlacementSurface surface) {
        super(null, surface);
        this.controller = Objects.requireNonNull(controller, "controller");
        this.surface = surface;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        super.drawScreen(mouseX, mouseY, partialTicks);
        // 只读预检读数每帧刷新：扫描由渲染器逐 tick 推进，面板不主动驱动它。
        surface.updateGhostStats(controller.getGhostStats());
        UiAction action = surface.consumeAction();
        if (action == null) {
            return;
        }
        switch (action.type) {
            case UiAction.MOVE:
                controller.movePlayerSpace(
                    action.first, action.second, action.third, surface.moveStep());
                return;
            case UiAction.YAW:
                controller.adjustYaw(action.first * surface.angleStep());
                return;
            case UiAction.PITCH:
                controller.adjustPitch(action.first * surface.angleStep());
                return;
            case UiAction.FORCE:
                controller.setForce(action.force);
                return;
            case UiAction.SKIP:
                controller.setSkipUnplaceable(action.force);
                return;
            case UiAction.TRANSFORM:
                controller.applyTransform(transformOperation(action.first));
                return;
            case UiAction.RESET_TRANSFORM:
                controller.resetTransform();
                return;
            case UiAction.UNDO:
                controller.undoTransform();
                return;
            case UiAction.SUBMIT:
                controller.submitPlacement();
                return;
            case UiAction.CANCEL:
                controller.cancelPlacement();
                return;
            default:
                throw new AssertionError(action.type);
        }
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        ClientPlacementSession session = controller.getSession();
        if (keyCode == Keyboard.KEY_ESCAPE && session != null && session.isSubmitting()) {
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    @Override
    public void onGuiClosed() {
        try {
            super.onGuiClosed();
        } finally {
            controller.onPlacementScreenClosed(this);
        }
    }

    @Override
    public void drawDefaultBackground() {}

    public void refresh(String statusKey) {
        surface.refresh(controller.getSession(), statusKey);
    }

    /** 只刷新「蓝图上限」读数：服务端下发新生效值时使用，不覆盖状态行。 */
    public void refreshLimit() {
        surface.refreshLimit();
    }

    /** 界面内反馈：错误用 ERROR toast、其余用 SUCCESS toast，不依赖聊天栏是否被顶走。 */
    public void toast(boolean error, String message) {
        surface.toast(error, message);
    }

    private static final class PlacementSurface extends AbstractSceneHostWidget {

        /** 姿态读数里的本地轴标签（与语言无关）。 */
        private static final String[] AXIS_LABELS = { "X", "Y", "Z" };
        /** 方向文案：行 = 世界轴（X/Y/Z），列 = 正/负方向。 */
        private static final String[][] DIRECTION_KEYS = {
            { "qz_architect.placement.pose.east", "qz_architect.placement.pose.west" },
            { "qz_architect.placement.pose.up", "qz_architect.placement.pose.down" },
            { "qz_architect.placement.pose.south", "qz_architect.placement.pose.north" },
        };

        private final SceneNode root;
        private final Signal<String> fileSignal;
        private final Signal<String> boundsSignal;
        private final Signal<String> sizeSignal;
        private final Signal<String> cameraSignal;
        private final Signal<String> statusSignal;
        private final Signal<String> poseSignal;
        private final Signal<Boolean> undoEnabledSignal;
        /**
         * 步进档位与默认选中项。
         *
         * <p>档位表真源是 {@link QzArchitectClientConfigSchema} 的梯子，配置的默认步长
         * （{@code client.defaultMoveStep} / {@code client.defaultAngleStep}）不在表内时并入，保证默认选中项
         * 一定就是配置值。{@link SceneSegmented} 的受控量是<b>下标</b>（{@code onSelect} 上抛下标、控件绝不自己
         * 改值），所以信号持下标、取值经 {@link #stepValue} 换算——旧实现把下标当档位值用，会让「面板显示的档位」
         * 与「实际步长」错位（选最小档时步长读成 0，被会话按非法步长拒绝）。</p>
         */
        private final int defaultMoveStep = QzArchitectClientConfig.moveStepDefault();
        private final int defaultAngleStep = QzArchitectClientConfig.angleStepDefault();
        private final List<String> moveStepOptions = QzArchitectClientConfigSchema.ladderWith(
            QzArchitectClientConfigSchema.MOVE_STEP_LADDER, defaultMoveStep);
        private final List<String> angleStepOptions = QzArchitectClientConfigSchema.ladderWith(
            QzArchitectClientConfigSchema.ANGLE_STEP_LADDER, defaultAngleStep);
        private final Signal<Integer> moveStepIndex =
            Signal.create(Integer.valueOf(selectedIndex(moveStepOptions, defaultMoveStep)));
        private final Signal<Integer> angleStepIndex =
            Signal.create(Integer.valueOf(selectedIndex(angleStepOptions, defaultAngleStep)));
        private final Signal<Boolean> forceSignal;
        private final Signal<Boolean> skipSignal;
        private final Signal<Boolean> editableSignal;
        private final Signal<UiAction> actionSignal = Signal.create(null);
        private final Signal<String> ghostSummarySignal = Signal.create("");
        private final Signal<String> statusHintSignal = Signal.create("");
        private final Signal<String> limitSignal = Signal.create("");
        private PlacementGhostStats lastGhostStats;

        private PlacementSurface(ClientPlacementSession session) {
            super(new LwjglInputSource(new LwjglStateReader()));
            if (session == null) {
                throw new IllegalStateException("Placement screen requires an active session");
            }

            fileSignal = Signal.create("");
            boundsSignal = Signal.create("");
            sizeSignal = Signal.create("");
            cameraSignal = Signal.create("");
            statusSignal = Signal.create("");
            poseSignal = Signal.create("");
            undoEnabledSignal = Signal.create(Boolean.FALSE);
            forceSignal = Signal.create(Boolean.FALSE);
            skipSignal = Signal.create(Boolean.FALSE);
            editableSignal = Signal.create(Boolean.TRUE);

            root = SceneNode.row();
            root.setFillParentWidth(true);
            root.setFillParentHeight(true);
            root.setMainAxisAlign(MainAxisAlign.END);
            root.setCrossAxisAlign(CrossAxisAlign.STRETCH);
            root.setPadding(18);
            root.setHitTestable(false);

            // 整个面板在 mount 构建作用域内建立：Computed/Effect/Tooltip 的归属由当前 Owner 决定，
            // 宿主构造函数里没有 Owner，在那里建派生会退化成全局调度器托管的独立 effect，
            // 界面关闭后仍存活并拖住整棵 runtime。mount 的返回值已 append 到 root，不能再 appendChild。
            runtime.mount(root, this::buildPanel);
            refresh(session, "qz_architect.placement.status.ready");
        }

        private SceneNode buildPanel() {
            SceneNode panel = SceneNode.column(10);
            panel.setPercentWidth(30);
            panel.setMinWidth(340);
            panel.setMaxWidth(440);
            panel.setFillParentHeight(true);
            panel.setPadding(16);
            panel.setHitTestable(false);
            BlueprintUi.bindSurface(runtime, panel, SceneTheme.Role.PANEL);

            SceneNode accent = BlueprintUi.rule(runtime, SceneThemes.accent(runtime));
            accent.setPreferredHeight(3);
            panel.appendChild(accent);
            panel.appendChild(BlueprintUi.text(
                runtime, I18n.format("qz_architect.placement.title"),
                SceneThemes.foreground(runtime), 23, 30));
            panel.appendChild(boundText(fileSignal, SceneThemes.accent(runtime), 14, 24));
            panel.appendChild(rule(SceneThemes.borderDefault(runtime)));

            SceneScrollContainer.attach(runtime, panel, 2, 10, 0x00000000, 0, content -> {
                content.appendChild(section("qz_architect.placement.section.position"));
                content.appendChild(readout(boundsSignal));
                content.appendChild(boundText(sizeSignal, SceneThemes.mutedForeground(runtime), 13, 22));
                content.appendChild(BlueprintUi.text(
                    runtime,
                    I18n.format("qz_architect.placement.ghost.legend"),
                    SceneThemes.mutedForeground(runtime),
                    11,
                    30));
                content.appendChild(BlueprintUi.boundText(
                    runtime, ghostSummarySignal, SceneThemes.foreground(runtime), 12, 34));
                content.appendChild(stepRow(
                    "qz_architect.placement.step.move", moveStepIndex, moveStepOptions));
                content.appendChild(movementButtons());
                content.appendChild(sectionRule());
                content.appendChild(section("qz_architect.placement.section.transform"));
                content.appendChild(readout(poseSignal));
                content.appendChild(transformButtons());
                content.appendChild(sectionRule());
                content.appendChild(section("qz_architect.placement.section.camera"));
                content.appendChild(readout(cameraSignal));
                content.appendChild(stepRow(
                    "qz_architect.placement.step.angle", angleStepIndex, angleStepOptions));
                content.appendChild(cameraButtons());
                content.appendChild(sectionRule());
                content.appendChild(section("qz_architect.placement.section.policy"));
                mountForceToggle(content);
                mountSkipToggle(content);
                content.appendChild(policyHint());
                content.appendChild(boundText(limitSignal, SceneThemes.mutedForeground(runtime), 11, 18));
                content.appendChild(statusCard());
            });

            panel.appendChild(rule(SceneThemes.borderDefault(runtime)));
            panel.appendChild(actionButtons());
            return panel;
        }

        @Override
        protected SceneNode getRoot() {
            return root;
        }

        int moveStep() {
            return stepValue(moveStepOptions, moveStepIndex);
        }

        int angleStep() {
            return stepValue(angleStepOptions, angleStepIndex);
        }

        /** 档位值在档位表里的下标；档位表由 {@code ladderWith} 构造，配置值必在其中。 */
        private static int selectedIndex(List<String> options, int value) {
            return options.indexOf(Integer.toString(value));
        }

        /** 当前选中档位值：下标 → 档位表取值（换算是唯一的，面板与控制器不再各持一套语义）。 */
        private static int stepValue(List<String> options, Signal<Integer> index) {
            return Integer.parseInt(options.get(index.get().intValue()));
        }

        void toast(boolean error, String message) {
            if (error) {
                SceneToast.showError(runtime, message);
            } else {
                SceneToast.showSuccess(runtime, message);
            }
        }

        private SceneNode movementButtons() {
            SceneNode column = SceneNode.column(5);
            column.setPreferredHeight(112);
            SceneNode horizontal = controlRow();
            mountButton(horizontal, "qz_architect.placement.direction.left", editableSignal,
                new UiAction(UiAction.MOVE, -1, 0, 0), 0);
            mountButton(horizontal, "qz_architect.placement.direction.right", editableSignal,
                new UiAction(UiAction.MOVE, 1, 0, 0), 0);
            column.appendChild(horizontal);
            SceneNode vertical = controlRow();
            mountButton(vertical, "qz_architect.placement.direction.down", editableSignal,
                new UiAction(UiAction.MOVE, 0, -1, 0), 0);
            mountButton(vertical, "qz_architect.placement.direction.up", editableSignal,
                new UiAction(UiAction.MOVE, 0, 1, 0), 0);
            column.appendChild(vertical);
            SceneNode depth = controlRow();
            mountButton(depth, "qz_architect.placement.direction.backward", editableSignal,
                new UiAction(UiAction.MOVE, 0, 0, -1), 0);
            mountButton(depth, "qz_architect.placement.direction.forward", editableSignal,
                new UiAction(UiAction.MOVE, 0, 0, 1), 0);
            column.appendChild(depth);
            return column;
        }

        private SceneNode cameraButtons() {
            SceneNode column = SceneNode.column(5);
            column.setPreferredHeight(73);
            SceneNode yaw = controlRow();
            mountButton(yaw, "qz_architect.placement.camera.yaw_negative", editableSignal,
                new UiAction(UiAction.YAW, -1, 0, 0), 0);
            mountButton(yaw, "qz_architect.placement.camera.yaw_positive", editableSignal,
                new UiAction(UiAction.YAW, 1, 0, 0), 0);
            column.appendChild(yaw);
            SceneNode pitch = controlRow();
            mountButton(pitch, "qz_architect.placement.camera.pitch_negative", editableSignal,
                new UiAction(UiAction.PITCH, -1, 0, 0), 0);
            mountButton(pitch, "qz_architect.placement.camera.pitch_positive", editableSignal,
                new UiAction(UiAction.PITCH, 1, 0, 0), 0);
            column.appendChild(pitch);
            return column;
        }

        /** 步长档位行：标签 + 分段控件（不摆「每档一个按钮」，那是同类工具一致避开的形态）。 */
        private SceneNode stepRow(String labelKey, Signal<Integer> selected, List<String> options) {
            SceneNode row = SceneNode.row(8);
            row.setFillParentWidth(true);
            row.setPreferredHeight(30);
            row.setCrossAxisAlign(CrossAxisAlign.CENTER);
            row.appendChild(BlueprintUi.text(
                runtime, I18n.format(labelKey), SceneThemes.mutedForeground(runtime), 11, 16));
            BlueprintUi.mount(runtime, row, SceneSegmented.create(runtime, new SceneSegmented.Props(
                selected,
                options,
                editableSignal,
                index -> selected.set(Integer.valueOf(index)))));
            return row;
        }

        private SceneNode transformButtons() {
            SceneNode column = SceneNode.column(5);
            column.setPreferredHeight(151);
            SceneNode rotations = controlRow();
            mountButton(rotations, "qz_architect.placement.transform.rotate_x", editableSignal,
                new UiAction(UiAction.TRANSFORM, 0, 0, 0), 104);
            mountButton(rotations, "qz_architect.placement.transform.rotate_y", editableSignal,
                new UiAction(UiAction.TRANSFORM, 1, 0, 0), 104);
            mountButton(rotations, "qz_architect.placement.transform.rotate_z", editableSignal,
                new UiAction(UiAction.TRANSFORM, 2, 0, 0), 104);
            column.appendChild(rotations);
            SceneNode mirrors = controlRow();
            mountButton(mirrors, "qz_architect.placement.transform.mirror_x", editableSignal,
                new UiAction(UiAction.TRANSFORM, 3, 0, 0), 104);
            mountButton(mirrors, "qz_architect.placement.transform.mirror_y", editableSignal,
                new UiAction(UiAction.TRANSFORM, 4, 0, 0), 104);
            mountButton(mirrors, "qz_architect.placement.transform.mirror_z", editableSignal,
                new UiAction(UiAction.TRANSFORM, 5, 0, 0), 104);
            column.appendChild(mirrors);
            SceneNode reset = SceneNode.row(6);
            reset.setPreferredHeight(34);
            mountButton(reset, "qz_architect.placement.transform.reset", editableSignal,
                new UiAction(UiAction.RESET_TRANSFORM, 0, 0, 0), 154);
            mountButton(reset, "qz_architect.placement.transform.undo", undoEnabledSignal,
                new UiAction(UiAction.UNDO, 0, 0, 0), 154);
            column.appendChild(reset);
            return column;
        }

        private static SceneNode controlRow() {
            SceneNode row = SceneNode.row(6);
            row.setPreferredHeight(34);
            return row;
        }

        /**
         * 策略提示行：force 未开时是中性说明，开启后整行换成警示文案与警示色。
         *
         * <p>破坏性开关必须当场可见——不能只靠玩家记得自己点过什么。</p>
         */
        private SceneNode policyHint() {
            SceneNode hint = new SceneNode();
            hint.setText("");
            hint.setFontSize(12);
            hint.setPreferredHeight(34);
            hint.setHitTestable(false);
            runtime.bindComputed(
                () -> I18n.format(Boolean.TRUE.equals(forceSignal.get())
                    ? "qz_architect.placement.force_warning"
                    : "qz_architect.placement.policy.normal"),
                hint::setText);
            final ReadableSignal<Integer> normal = SceneThemes.mutedForeground(runtime);
            final ReadableSignal<Integer> warning = SceneThemes.warningText(runtime);
            runtime.bindComputed(
                () -> Boolean.TRUE.equals(forceSignal.get()) ? warning.get() : normal.get(),
                hint::setTextColor);
            return hint;
        }

        private void mountForceToggle(SceneNode parent) {
            MountHandle handle = BlueprintUi.mountTooltipped(
                runtime,
                parent,
                SceneToggle.create(runtime, new SceneToggle.Props(
                    forceSignal,
                    Signal.create(I18n.format("qz_architect.placement.force")),
                    editableSignal,
                    next -> actionSignal.set(UiAction.force(Boolean.TRUE.equals(next))))),
                Signal.create(I18n.format("qz_architect.placement.force_tooltip")));
            handle.getRoot().setPreferredHeight(30);
        }

        private void mountSkipToggle(SceneNode parent) {
            MountHandle handle = runtime.mount(parent, SceneToggle.create(runtime, new SceneToggle.Props(
                skipSignal,
                Signal.create(I18n.format("qz_architect.placement.skip_unplaceable")),
                editableSignal,
                next -> actionSignal.set(UiAction.skip(Boolean.TRUE.equals(next))))));
            handle.getRoot().setPreferredHeight(30);
        }

        private SceneNode actionButtons() {
            SceneNode row = SceneNode.row(8);
            row.setPreferredHeight(38);
            SceneNode spacer = new SceneNode();
            spacer.setFlexGrow(1);
            spacer.setHitTestable(false);
            row.appendChild(spacer);
            // 出口统一：submitting 期间「取消」与 ESC 走同一条路——都被 editableSignal 挡住，
            // 不给在途请求留下第二种出口（旧实现是按钮禁用、ESC 静默忽略，两者语义不一致）。
            mountButton(row, "qz_architect.placement.cancel", editableSignal,
                new UiAction(UiAction.CANCEL, 0, 0, 0), 100);
            mountSubmitButton(row);
            return row;
        }

        /**
         * 提交按钮：{@code force} 开启时整块配方从主操作角色换成危险角色，并挂破坏性后果 tooltip。
         *
         * <p>配方按角色信号取，切换只重派生材质、不重建节点，也不写死色值。</p>
         */
        private void mountSubmitButton(SceneNode parent) {
            final ReadableSignal<SceneSurfaceStyle> normal =
                SceneThemes.surface(runtime, SceneTheme.Role.BUTTON_PRIMARY);
            final ReadableSignal<SceneSurfaceStyle> dangerous =
                SceneThemes.surface(runtime, SceneTheme.Role.BUTTON_DANGER);
            final ReadableSignal<SceneSurfaceStyle> submitSurface = Computed.create(
                normal.get(),
                () -> Boolean.TRUE.equals(forceSignal.get()) ? dangerous.get() : normal.get());
            MountHandle handle = BlueprintUi.mount(
                runtime,
                parent,
                SceneButton.create(runtime, new SceneButton.Props(
                    Signal.create(I18n.format("qz_architect.placement.submit")),
                    editableSignal,
                    () -> actionSignal.set(new UiAction(UiAction.SUBMIT, 0, 0, 0)),
                    SceneButtonVariant.PRIMARY,
                    submitSurface)));
            SceneNode node = handle.getRoot();
            node.setPreferredWidth(110);
            node.setPreferredHeight(34);
            SceneTooltip.attach(runtime, new SceneTooltip.Props(
                node,
                Signal.create(I18n.format("qz_architect.placement.force_submit_tooltip")),
                forceSignal,
                200,
                280,
                3));
        }

        private SceneNode statusCard() {
            SceneNode card = SceneNode.column(4);
            card.setPreferredHeight(58);
            card.setPadding(9);
            card.setHitTestable(false);
            BlueprintUi.bindSurface(runtime, card, SceneTheme.Role.GROUP);
            card.appendChild(BlueprintUi.text(
                runtime,
                I18n.format("qz_architect.placement.section.status"),
                SceneThemes.mutedForeground(runtime),
                11,
                16));
            card.appendChild(boundText(statusSignal, SceneThemes.foreground(runtime), 13, 24));
            card.appendChild(boundText(statusHintSignal, SceneThemes.warningText(runtime), 11, 30));
            return card;
        }

        private SceneNode readout(Signal<String> value) {
            SceneNode card = SceneNode.column();
            card.setPreferredHeight(38);
            card.setPadding(8);
            card.setHitTestable(false);
            BlueprintUi.bindSurface(runtime, card, SceneTheme.Role.GROUP);
            card.appendChild(boundText(value, SceneThemes.foreground(runtime), 14, 22));
            return card;
        }

        private SceneNode section(String translationKey) {
            return BlueprintUi.text(
                runtime, I18n.format(translationKey), SceneThemes.accent(runtime), 12, 20);
        }

        /** 区块之间的弱分隔线：元素级装饰槽，颜色取主题默认边框色。 */
        private SceneNode sectionRule() {
            return rule(SceneThemes.borderDefault(runtime));
        }

        private SceneNode boundText(
            Signal<String> value, ReadableSignal<Integer> color, int fontSize, int height) {
            return BlueprintUi.boundText(runtime, value, color, fontSize, height);
        }

        private void mountButton(
            SceneNode parent,
            String translationKey,
            Signal<Boolean> enabled,
            final UiAction action,
            int width) {
            MountHandle handle = runtime.mount(parent, SceneButton.create(runtime, new SceneButton.Props(
                Signal.create(I18n.format(translationKey)),
                enabled,
                () -> actionSignal.set(action),
                SceneButtonVariant.STANDARD)));
            if (width > 0) {
                handle.getRoot().setPreferredWidth(width);
            } else {
                handle.getRoot().setPercentWidth(47);
            }
            handle.getRoot().setPreferredHeight(34);
        }

        /**
         * 刷新只读预检读数。
         *
         * <p>扫描由渲染器每 tick 推进，多数帧读数不变；先比值再写信号，避免每帧无谓的文本重排。</p>
         */
        void updateGhostStats(PlacementGhostStats stats) {
            if (stats == null || stats.equals(lastGhostStats)) {
                return;
            }
            lastGhostStats = stats;
            ghostSummarySignal.set(I18n.format(
                "qz_architect.placement.ghost.summary",
                Long.valueOf(stats.getTotalCells()),
                Long.valueOf(stats.getOccupiedCells()),
                Long.valueOf(stats.getUnsupportedCells()),
                Long.valueOf(stats.getUnknownCells())));
        }

        private UiAction consumeAction() {
            UiAction action = actionSignal.get();
            if (action != null) {
                actionSignal.set(null);
                runtime.flush();
            }
            return action;
        }

        /**
         * 刷新「蓝图上限」读数：本机意愿与服务端生效值分列，未确认时明确标注。
         *
         * <p>先比值再写信号，避免重复文本重排（与 {@link #updateGhostStats} 同口径）。</p>
         */
        void refreshLimit() {
            String effectiveText = ClientBlueprintLimitSync.effectiveMaxBytes() > 0
                ? Integer.toString(ClientBlueprintLimitSync.effectiveMaxBytes())
                : I18n.format("qz_architect.placement.readout.limit_unconfirmed");
            String text = I18n.format(
                "qz_architect.placement.readout.limit",
                Integer.valueOf(QzArchitectClientConfig.maxBlueprintBytes()),
                effectiveText);
            if (text.equals(limitSignal.get())) {
                return;
            }
            limitSignal.set(text);
            runtime.flush();
        }

        private void refresh(ClientPlacementSession session, String statusKey) {
            if (session == null) {
                return;
            }
            refreshLimit();
            PlacementBounds bounds = session.getBounds();
            BlueprintHeader header = session.getBlueprint().getHeader();
            fileSignal.set(BlueprintUi.abbreviate(session.getFileName(), 44));
            boundsSignal.set(I18n.format(
                "qz_architect.placement.readout.origin",
                Integer.valueOf(bounds.minX()),
                Integer.valueOf(bounds.minY()),
                Integer.valueOf(bounds.minZ())));
            sizeSignal.set(I18n.format(
                "qz_architect.placement.readout.size",
                Long.valueOf(header.getSizeX()),
                Long.valueOf(header.getSizeY()),
                Long.valueOf(header.getSizeZ())));
            cameraSignal.set(I18n.format(
                "qz_architect.placement.readout.camera",
                Float.valueOf(session.getYawOffset()),
                Float.valueOf(session.getPitchOffset())));
            statusSignal.set(I18n.format(statusKey));
            statusHintSignal.set(statusHint(statusKey));
            poseSignal.set(I18n.format(
                "qz_architect.placement.readout.pose", describePose(session.getTransform())));
            undoEnabledSignal.set(Boolean.valueOf(
                !session.isSubmitting() && session.canUndoTransform()));
            forceSignal.set(Boolean.valueOf(session.isForce()));
            skipSignal.set(Boolean.valueOf(session.isSkipUnplaceable()));
            editableSignal.set(Boolean.valueOf(!session.isSubmitting()));
            runtime.flush();
        }

        private SceneNode rule(ReadableSignal<Integer> color) {
            return BlueprintUi.rule(runtime, color);
        }

        /**
         * 姿态读数：三个本地轴各自映射到的世界方向 + 是否含镜像。
         *
         * <p>用轴映射而不是「Y 270°」这类角度：带符号置换矩阵分解成（轴, 角度）依赖旋转正方向的
         * 约定，方向写反比不写更糟；轴映射是无歧义的完备描述。已穷举验证 48 个正交变换的读数
         * 两两不同，不会把两个不同姿态显示成同一条。</p>
         */
        private static String describePose(OrthogonalTransform transform) {
            StringBuilder builder = new StringBuilder();
            for (int column = 0; column < 3; column++) {
                if (column > 0) {
                    builder.append(" · ");
                }
                builder.append(AXIS_LABELS[column]).append('→');
                builder.append(directionLabel(transform, column));
            }
            builder.append(" · ").append(I18n.format(transform.determinant() < 0
                ? "qz_architect.placement.pose.mirrored"
                : "qz_architect.placement.pose.unmirrored"));
            return builder.toString();
        }

        /** 第 column 个本地轴映射到的世界方向（符号置换矩阵每列恰有一个非零单位分量）。 */
        private static String directionLabel(OrthogonalTransform transform, int column) {
            for (int row = 0; row < 3; row++) {
                int value = transform.get(row, column);
                if (value != 0) {
                    return I18n.format(DIRECTION_KEYS[row][value > 0 ? 0 : 1]);
                }
            }
            throw new IllegalArgumentException("Orthogonal transform column has no unit component");
        }

        /**
         * 状态 → 建议动作。
         *
         * <p>状态卡只说「失败了」不够，玩家需要知道下一步做什么。没有对应建议的状态返回空串
         * （而不是给一句放之四海的废话）。</p>
         */
        private static String statusHint(String statusKey) {
            if (statusKey == null) {
                return "";
            }
            String hintKey;
            switch (statusKey) {
                case "qz_architect.placement.status.out_of_bounds":
                    hintKey = "qz_architect.placement.status.out_of_bounds.hint";
                    break;
                case "qz_architect.placement.status.submitting":
                    hintKey = "qz_architect.placement.status.submitting.hint";
                    break;
                case "qz_architect.placement.result.conflict":
                    hintKey = "qz_architect.placement.result.conflict.hint";
                    break;
                case "qz_architect.placement.result.not_enough_items":
                    hintKey = "qz_architect.placement.result.not_enough_items.hint";
                    break;
                case "qz_architect.placement.result.unsupported_transform":
                    hintKey = "qz_architect.placement.result.unsupported_transform.hint";
                    break;
                case "qz_architect.placement.result.busy":
                    hintKey = "qz_architect.placement.result.busy.hint";
                    break;
                default:
                    return "";
            }
            return I18n.format(hintKey);
        }
    }

    private static OrthogonalTransform transformOperation(int code) {
        switch (code) {
            case 0: return OrthogonalTransform.quarterTurnX();
            case 1: return OrthogonalTransform.quarterTurnY();
            case 2: return OrthogonalTransform.quarterTurnZ();
            case 3: return OrthogonalTransform.mirrorX();
            case 4: return OrthogonalTransform.mirrorY();
            case 5: return OrthogonalTransform.mirrorZ();
            default: throw new IllegalArgumentException("Unknown placement transform operation: " + code);
        }
    }

    private static final class UiAction {

        private static final int MOVE = 1;
        private static final int YAW = 2;
        private static final int PITCH = 3;
        private static final int FORCE = 4;
        private static final int SUBMIT = 5;
        private static final int CANCEL = 6;
        private static final int TRANSFORM = 7;
        private static final int RESET_TRANSFORM = 8;
        private static final int SKIP = 9;
        private static final int UNDO = 10;

        private final int type;
        private final int first;
        private final int second;
        private final int third;
        private final boolean force;

        private UiAction(int type, int first, int second, int third) {
            this(type, first, second, third, false);
        }

        private UiAction(int type, int first, int second, int third, boolean force) {
            this.type = type;
            this.first = first;
            this.second = second;
            this.third = third;
            this.force = force;
        }

        private static UiAction force(boolean force) {
            return new UiAction(FORCE, 0, 0, 0, force);
        }

        private static UiAction skip(boolean enabled) {
            return new UiAction(SKIP, 0, 0, 0, enabled);
        }
    }
}
