package club.heiqi.qz_architect.client.screen;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.client.ClientBlueprintLimitSync;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfigSchema;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession;
import club.heiqi.qz_architect.client.placement.PlacementGhostStats;
import club.heiqi.qz_architect.client.placement.PlacementStatusKeys;
import club.heiqi.qz_architect.client.placement.ProjectionConsole;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Progress;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import club.heiqi.uilib.ui.event.UiKeyCodes;
import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.render.UiRenderBackend;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneButtonVariant;
import club.heiqi.uilib.ui.scene.control.SceneScrollContainer;
import club.heiqi.uilib.ui.scene.control.SceneToast;
import club.heiqi.uilib.ui.scene.control.SceneSegmented;
import club.heiqi.uilib.ui.scene.control.SceneToggle;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.control.SceneVirtualGrid;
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

/** Transparent modal placement console anchored to the right edge of the world view. */
public final class BlueprintPlacementScreen extends McScreenBridge {

    private final ClientBlueprintPlacementController controller;
    private final PlacementSurface surface;

    public BlueprintPlacementScreen(ClientBlueprintPlacementController controller) {
        this(controller, new PlacementSurface(controller, controller.getSession()));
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
        surface.updateServerReadouts(controller);
        UiAction action = surface.consumeAction();
        if (action == null) {
            return;
        }
        handleAction(action);
    }

    /**
     * 分发一条界面动作。
     *
     * <p><b>为什么异常在这里止步</b>：本方法由 {@code drawScreen} 调用，一条没接住的运行时异常会直接从
     * 渲染路径冒出去。这是一道<b>预防性</b>边界，不是某次实机故障的修复——2026-09-20 那次提交失败
     * （UILib 的 16 MiB 逻辑上限）其实被 {@code submitPlacement} 自己的 {@code catch (RuntimeException)}
     * 接住了，实机日志里是 {@code [ERROR] Could not send the projection create request} 加异常堆栈，
     * 客户端没有崩；堆栈里出现 {@code drawScreen} 只是因为异常在 {@code submitPlacement} 里抛出时，
     * 调用它的 {@code drawScreen} 还在栈上。</p>
     *
     * <p>派单方曾把"堆栈里有 {@code drawScreen}"读成"异常从渲染路径逃出去"并写进提交信息，那是错的。
     * 这条注释按实机日志订正。</p>
     *
     * <p>{@code AssertionError} 与 {@code LinkageError} 有意不接：前者是「这个动作码不该存在」，
     * 后者是「依赖版本对不上」，都属于代码错，应该吵出来而不是被渲染循环悄悄吞掉。</p>
     *
     * @param action 本帧消费到的动作
     */
    private void handleAction(UiAction action) {
        try {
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
                case UiAction.FILL:
                    controller.fillProjection();
                    return;
                case UiAction.CANCEL_PROJECTION:
                    controller.cancelProjection();
                    return;
                case UiAction.REEDIT:
                    controller.reeditProjection();
                    return;
                case UiAction.REMOVE_PROJECTION:
                    controller.removeProjection();
                    return;
                case UiAction.BEGIN_MOVE:
                    controller.beginMove();
                    return;
                case UiAction.SUBMIT_MOVE:
                    controller.submitMove();
                    return;
                case UiAction.CANCEL_MOVE:
                    controller.cancelMove();
                    return;
                case UiAction.LAYER_AXIS:
                    surface.applyLayerAxis();
                    return;
                case UiAction.LAYER_STEP:
                    surface.stepLayer(action.first);
                    return;
                case UiAction.LAYER_ALL:
                    surface.clearLayer();
                    return;
                default:
                    throw new AssertionError(action.type);
            }
        } catch (RuntimeException failure) {
            QzArchitect.LOG.error("Architect placement action " + action.type + " failed", failure);
            controller.reportActionFailure(action.type);
        }
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        ClientPlacementSession session = controller.getSession();
        if (keyCode == UiKeyCodes.KEY_ESCAPE && session != null && session.isSubmitting()) {
            return;
        }
        // 移动键在文本通道之前消费（命中即离散步进一格，且不再进 surface.onKeyTyped）：本面板没有文本
        // 输入控件，故不存在「键位与打字」的竞争；将来若给本面板加入文本输入，这里必须先判焦点归属。
        if (surface.handleMovementKey(keyCode)) {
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
    private final Signal<String> progressSignal = Signal.create("");
    private final Signal<String> failureSignal = Signal.create("");
    /** 投影控制台列表的数据源：key = 投影 id（keyed reconcile 据此复用行节点）。 */
    private final Signal<List<SceneVirtualGrid.Item>> consoleItems = Signal.create(
        java.util.Collections.<SceneVirtualGrid.Item>emptyList());
    /** 列表的受控高亮：当前操作目标在列表中的下标，-1 表示没有目标。 */
    private final Signal<Integer> consoleHighlight = Signal.create(Integer.valueOf(-1));
    /** 移动模式的目标读数（空串 ＝ 没有在移动）。玩家拨的是<b>偏移量</b>，得让他看见它落到哪个坐标。 */
    private final Signal<String> moveTargetSignal = Signal.create("");

    private final Signal<Integer> layerAxisIndex = Signal.create(Integer.valueOf(1));
    private final Signal<String> layerSignal = Signal.create("");
    private final List<String> layerAxisOptions = Arrays.asList("X", "Y", "Z");


    /** 投影控制台列表：单列网格的单元尺寸与可见行数（行文本是单行读数）。 */
    private static final int CONSOLE_CELL_WIDTH = 260;
    private static final int CONSOLE_CELL_HEIGHT = 22;
    private static final int CONSOLE_VISIBLE_ROWS = 4;

    private static final String[] LAYER_AXIS_LABELS = { "X", "Y", "Z" };
        private PlacementGhostStats lastGhostStats;
        /**
         * 已按下、但尚未观测到释放的移动键位（位掩码，位序 = {@link #MOVEMENT_KEYS} 下标）。
         *
         * <p>只用于按下沿判定：MC 只在按下时回调 {@code keyTyped}，而本仓宿主开了键盘重复事件
         * （{@code McScreenBridge.initGui} → {@code Keyboard.enableRepeatEvents}），按住不放会持续投递
         * 重复事件——不去重就会连发。</p>
         */
        private int pressedMovementKeys;
        /** 非破坏性键盘当前态读取器，与输入源共用同一实例；只用于判定移动键是否已松开。 */
        private final LwjglStateReader keyStateReader;
        /** 面板的动作出口：分层控件等按钮回调需要直接驱动控制器。 */
        private final ClientBlueprintPlacementController controller;

        private PlacementSurface(ClientBlueprintPlacementController controller, ClientPlacementSession session) {
            this(controller, session, new LwjglStateReader());
        }

        /**
         * @param keyStateReader 键盘当前态读取器；与 {@link LwjglInputSource} 共用（读取器无状态，
         *                       共用只为让「谁在读键盘」只有一个实例）
         */
        private PlacementSurface(
            ClientBlueprintPlacementController controller,
            ClientPlacementSession session,
            LwjglStateReader keyStateReader) {
            super(new LwjglInputSource(keyStateReader));
            this.controller = controller;
            this.keyStateReader = keyStateReader;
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

            // 分隔线一律走中性边框色，不用 accent：accent 是库内文档指定的「色点/徽标」强调色，
            // 用作横贯面板的分隔线会在液态玻璃上显成扎眼的紫线，且与同页其它 borderDefault 分隔线不一致。
            SceneNode topRule = BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime));
            topRule.setPreferredHeight(3);
            panel.appendChild(topRule);
            panel.appendChild(BlueprintUi.text(
                runtime, ClientFeedback.describe("qz_architect.placement.title"),
                SceneThemes.foreground(runtime), 23, 30));
            panel.appendChild(boundText(fileSignal, SceneThemes.foreground(runtime), 14, 24));
            panel.appendChild(rule(SceneThemes.borderDefault(runtime)));

            SceneScrollContainer.attach(runtime, panel, 2, 10, 0x00000000, 0, content -> {
                content.appendChild(section("qz_architect.placement.section.position"));
                content.appendChild(readout(boundsSignal));
                content.appendChild(boundText(sizeSignal, SceneThemes.foreground(runtime), 13, 22));
                content.appendChild(BlueprintUi.text(
                    runtime,
                    ClientFeedback.describe("qz_architect.placement.ghost.legend"),
                    SceneThemes.mutedForeground(runtime),
                    12,
                    30));
                content.appendChild(BlueprintUi.boundText(
                    runtime, ghostSummarySignal, SceneThemes.foreground(runtime), 12, 34));
                content.appendChild(stepRow(
                    "qz_architect.placement.step.move", moveStepIndex, moveStepOptions));
                content.appendChild(BlueprintUi.text(
                    runtime,
                    ClientFeedback.describe("qz_architect.placement.move_hint"),
                    SceneThemes.mutedForeground(runtime),
                    12,
                    18));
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
                content.appendChild(boundText(limitSignal, SceneThemes.foreground(runtime), 12, 18));
                content.appendChild(sectionRule());
                content.appendChild(section("qz_architect.placement.section.layer"));
                content.appendChild(layerControls());
                content.appendChild(sectionRule());
                content.appendChild(section("qz_architect.placement.section.console"));
                content.appendChild(BlueprintUi.text(
                    runtime,
                    ClientFeedback.describe("qz_architect.placement.console.hint"),
                    SceneThemes.mutedForeground(runtime),
                    11,
                    16));
                content.appendChild(projectionConsole());
                content.appendChild(sectionRule());
                content.appendChild(section("qz_architect.placement.section.server"));
                content.appendChild(BlueprintUi.text(
                    runtime,
                    ClientFeedback.describe("qz_architect.placement.detail.authority"),
                    SceneThemes.mutedForeground(runtime),
                    11,
                    16));
                content.appendChild(boundText(progressSignal, SceneThemes.mutedForeground(runtime), 12, 18));
                content.appendChild(boundText(failureSignal, SceneThemes.warningText(runtime), 12, 18));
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

        /**
         * 方向按钮：保留点击入口（本仓可发现性的唯一来源），并在文案上标注等价键位。
         *
         * <p>三行排布（左右 / 下上 / 后前）与键位表的顺序无关——按钮各按键码取自己那一条，调整表不会错位。</p>
         */
        private SceneNode movementButtons() {
            SceneNode column = SceneNode.column(5);
            column.setPreferredHeight(112);
            SceneNode horizontal = controlRow();
            mountMovementButton(horizontal, UiKeyCodes.KEY_A);
            mountMovementButton(horizontal, UiKeyCodes.KEY_D);
            column.appendChild(horizontal);
            SceneNode vertical = controlRow();
            mountMovementButton(vertical, UiKeyCodes.KEY_NEXT);
            mountMovementButton(vertical, UiKeyCodes.KEY_PRIOR);
            column.appendChild(vertical);
            SceneNode depth = controlRow();
            mountMovementButton(depth, UiKeyCodes.KEY_S);
            mountMovementButton(depth, UiKeyCodes.KEY_W);
            column.appendChild(depth);
            return column;
        }

        /** 带键位标注的方向按钮：文案 = 方向名 + 键名，键名与键盘拦截取自同一张键位表。 */
        private void mountMovementButton(SceneNode parent, int keyCode) {
            MovementKey key = movementKey(keyCode);
            mountButton(parent, key.labelKey, key.keyLabel, editableSignal, key.action(), 0);
        }

        /**
         * 移动键位表：按钮文案与键盘拦截的<b>唯一</b>真源，两者不可能漂移。
         *
         * <p>方向语义照抄会话契约的「玩家空间单轴单位向量」：{@code forward=+1} 是玩家面朝方向、
         * {@code right=+1} 是玩家右手方向、{@code up=+1} 是世界 Y 正方向（俯仰不参与），见
         * {@link ClientPlacementSession#movePlayerSpace}；单轴约束不因键盘入口放宽。</p>
         *
         * <p>W/S/A/D 是最直觉的相机相对方向；上下两向取 PageUp/PageDown——单键、物理位置自带上下语义，
         * 且避开面板里已有归属的按键（Space/Enter 是 scene 控件的键盘激活键、Tab 是焦点遍历、ESC 是关屏）。
         * 不取 Shift+空格这类组合键：组合键只能写进 tooltip，而本面板的键位要能直接标在按钮上。</p>
         */
        private static final MovementKey[] MOVEMENT_KEYS = {
            new MovementKey(UiKeyCodes.KEY_W, "qz_architect.placement.direction.forward", "W", 0, 0, 1),
            new MovementKey(UiKeyCodes.KEY_S, "qz_architect.placement.direction.backward", "S", 0, 0, -1),
            new MovementKey(UiKeyCodes.KEY_A, "qz_architect.placement.direction.left", "A", -1, 0, 0),
            new MovementKey(UiKeyCodes.KEY_D, "qz_architect.placement.direction.right", "D", 1, 0, 0),
            new MovementKey(UiKeyCodes.KEY_PRIOR, "qz_architect.placement.direction.up", "PgUp", 0, 1, 0),
            new MovementKey(UiKeyCodes.KEY_NEXT, "qz_architect.placement.direction.down", "PgDn", 0, -1, 0),
        };

        /** 一条移动键位：键码 + 方向文案语言键 + 键名字面量 + 该键在玩家空间里的单位轴。 */
        private static final class MovementKey {

            /** 键码（{@link UiKeyCodes}，与 MC {@code keyTyped} 传入值同源）。 */
            private final int keyCode;
            /** 方向名语言键（按钮文案与提示共用）。 */
            private final String labelKey;
            /** 键名字面量（键盘印字，语言无关）。 */
            private final String keyLabel;
            private final int right;
            private final int up;
            private final int forward;

            private MovementKey(int keyCode, String labelKey, String keyLabel, int right, int up, int forward) {
                this.keyCode = keyCode;
                this.labelKey = labelKey;
                this.keyLabel = keyLabel;
                this.right = right;
                this.up = up;
                this.forward = forward;
            }

            /** 与按钮完全相同的移动动作：键盘与点击共用 {@code actionSignal} 通道，不另开控制路径。 */
            private UiAction action() {
                return new UiAction(UiAction.MOVE, right, up, forward);
            }
        }

        private static int movementKeyIndex(int keyCode) {
            for (int index = 0; index < MOVEMENT_KEYS.length; index++) {
                if (MOVEMENT_KEYS[index].keyCode == keyCode) {
                    return index;
                }
            }
            return -1;
        }

        /** 按键码取键位；未知键码属编程错误（调用点只写具体常量）。 */
        private static MovementKey movementKey(int keyCode) {
            int index = movementKeyIndex(keyCode);
            if (index < 0) {
                throw new IllegalArgumentException("Unknown movement key code: " + keyCode);
            }
            return MOVEMENT_KEYS[index];
        }

        /**
         * 宿主 {@code keyTyped} 转来的按键拦截入口（屏幕壳只做转发与消费判定）。
         *
         * <p><b>只认按下沿</b>：命中键位即记录，并按一次步长投递一个移动动作；同一按键的重复事件（按住不放）
         * 直接丢弃——离散步进、不连发。提交中（{@code editableSignal} 为假）同样消费按键但不投递动作，
         * 与按钮被禁用的语义一致。投递后由屏幕帧循环取走并走 {@code controller.movePlayerSpace(...)}，
         * 与点击按钮完全同一条路径。</p>
         *
         * @param keyCode MC {@code keyTyped} 传入的原生键码
         * @return true 表示该键属本面板移动键位并已被消费（不再进 scene 文本通道，也不会走到 ESC 关屏路径）
         */
        private boolean handleMovementKey(int keyCode) {
            int index = movementKeyIndex(keyCode);
            if (index < 0) {
                return false;
            }
            int bit = 1 << index;
            if ((pressedMovementKeys & bit) == 0) {
                pressedMovementKeys |= bit;
                if (Boolean.TRUE.equals(editableSignal.get())) {
                    actionSignal.set(MOVEMENT_KEYS[index].action());
                }
            }
            return true;
        }

        /**
         * 清除已松开移动键的「按下」标记（每帧渲染前结算一次）。
         *
         * <p>MC 不回调释放，按下沿只能由「当前是否仍按着」补齐：{@link LwjglStateReader#__keyDown} 是 UILib 的
         * 非破坏性当前态读取（不消费键盘事件队列，与宿主输入源共用同一 reader）。窗口失焦时平台会清空按键
         * 状态，这里随之清除，不会留下「以为还按着」的死标记。</p>
         */
        private void releaseMovementKeys() {
            for (int index = 0; index < MOVEMENT_KEYS.length; index++) {
                int bit = 1 << index;
                if ((pressedMovementKeys & bit) != 0
                        && !keyStateReader.__keyDown(MOVEMENT_KEYS[index].keyCode)) {
                    pressedMovementKeys &= ~bit;
                }
            }
        }

        @Override
        public void render(int w, int h, UiRenderBackend ctx, int absX, int absY) {
            // 输入状态先于本帧渲染结算：keyTyped 发生在帧之间的 tick 里，这里补齐按下沿的释放侧。
            releaseMovementKeys();
            super.render(w, h, ctx, absX, absY);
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
                runtime, ClientFeedback.describe(labelKey), SceneThemes.foreground(runtime), 12, 16));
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
                () -> ClientFeedback.describe(Boolean.TRUE.equals(forceSignal.get())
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
                    Signal.create(ClientFeedback.describe("qz_architect.placement.force")),
                    editableSignal,
                    next -> actionSignal.set(UiAction.force(Boolean.TRUE.equals(next))))),
                Signal.create(ClientFeedback.describe("qz_architect.placement.force_tooltip")));
            handle.getRoot().setPreferredHeight(30);
        }

        private void mountSkipToggle(SceneNode parent) {
            MountHandle handle = runtime.mount(parent, SceneToggle.create(runtime, new SceneToggle.Props(
                skipSignal,
                Signal.create(ClientFeedback.describe("qz_architect.placement.skip_unplaceable")),
                editableSignal,
                next -> actionSignal.set(UiAction.skip(Boolean.TRUE.equals(next))))));
            handle.getRoot().setPreferredHeight(30);
        }

        /**
         * 投影控制台：服务端投影列表 + 作用于选中项的四个操作入口（蓝图 §1.2 的操作面）。
         *
         * <p><b>为什么列表要可点选</b>：多投影并存时，"按按钮作用于哪一份"必须由玩家自己决定。
         * 此前靠"最近创建的那一份"兜底，别人的投影与自己的混在同一行读数里，按下去动的是哪一份
         * 只能靠猜。</p>
         *
         * <p><b>「移动」不在这一排</b>：它是世界内交互（像放置时那样拖动投影），与「移除投影」共用
         * 同一套遍历机制、服务端执行体已就绪；缺的是拖动交互，因此面板上暂不给这个按钮——
         * 给一个按下去什么都不会发生的按钮比不给更糟。</p>
         */
        private SceneNode projectionConsole() {
            SceneNode column = SceneNode.column(8);
            column.appendChild(consoleGrid());
            column.appendChild(consoleButtons());
            return column;
        }

        /**
         * 投影列表：单列网格，一行一份投影；点击即把它设为当前操作目标。
         *
         * <p>高亮<b>受控</b>（外部信号）：当前目标由控制器决定（视图变化时的兜底或玩家点选），
         * 让控件自管会出现"面板高亮一份、实际操作另一份"。</p>
         */
        private SceneNode consoleGrid() {
            SceneVirtualGrid.Result grid = SceneVirtualGrid.create(runtime, new SceneVirtualGrid.Props(
                consoleItems,
                1,
                CONSOLE_CELL_WIDTH,
                CONSOLE_CELL_HEIGHT,
                0,
                4,
                CONSOLE_VISIBLE_ROWS,
                Signal.create(Boolean.TRUE),
                item -> {
                    if (item.key() instanceof Long) {
                        controller.selectProjection(((Long) item.key()).longValue());
                    }
                },
                consoleHighlight,
                null,
                null));
            SceneNode root = grid.root();
            root.setPreferredHeight(CONSOLE_CELL_HEIGHT * CONSOLE_VISIBLE_ROWS);
            // 目标读数挂在列表下面：移动模式下它是唯一的"我要搬到哪"的反馈（列表只显示投影当前位置）
            SceneNode column = SceneNode.column(4);
            column.appendChild(root);
            column.appendChild(boundText(moveTargetSignal, SceneThemes.foreground(runtime), 12, 18));
            return column;
        }

        /** 四个操作入口：填充建造 / 再编辑 / 移除投影 / 取消投影，作用于列表里选中的那一份。 */
        private SceneNode consoleButtons() {
            SceneNode row = SceneNode.row(6);
            row.setPreferredHeight(34);
            mountButton(row, "qz_architect.placement.projection.fill_button", Signal.create(Boolean.TRUE),
                new UiAction(UiAction.FILL, 0, 0, 0), 96);
            mountButton(row, "qz_architect.placement.projection.reedit_button", Signal.create(Boolean.TRUE),
                new UiAction(UiAction.REEDIT, 0, 0, 0), 96);
            mountButton(row, "qz_architect.placement.projection.remove_button", Signal.create(Boolean.TRUE),
                new UiAction(UiAction.REMOVE_PROJECTION, 0, 0, 0), 96);
            mountButton(row, "qz_architect.placement.projection.move_button", Signal.create(Boolean.TRUE),
                new UiAction(UiAction.BEGIN_MOVE, 0, 0, 0), 96);
            mountButton(row, "qz_architect.placement.projection.move_confirm_button",
                Signal.create(Boolean.TRUE), new UiAction(UiAction.SUBMIT_MOVE, 0, 0, 0), 96);
            mountButton(row, "qz_architect.placement.projection.move_cancel_button",
                Signal.create(Boolean.TRUE), new UiAction(UiAction.CANCEL_MOVE, 0, 0, 0), 96);
            mountButton(row, "qz_architect.placement.projection.cancel_button", Signal.create(Boolean.TRUE),
                new UiAction(UiAction.CANCEL_PROJECTION, 0, 0, 0), 96);
            return row;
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
            // 投影级操作已移进「投影控制台」区：它们作用于列表里选中的那一份，且**刻意不受
            // editableSignal 约束**——投影一旦创建就移交服务端，本地会话在不在编辑态与
            // "能不能填充/取消这份投影"毫无关系。面板底部只留会话级出口（取消）与提交。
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
                    Signal.create(ClientFeedback.describe("qz_architect.placement.submit")),
                    editableSignal,
                    () -> actionSignal.set(new UiAction(UiAction.SUBMIT, 0, 0, 0)),
                    SceneButtonVariant.PRIMARY,
                    submitSurface)));
            SceneNode node = handle.getRoot();
            node.setPreferredWidth(110);
            node.setPreferredHeight(34);
            SceneTooltip.attach(runtime, new SceneTooltip.Props(
                node,
                Signal.create(ClientFeedback.describe("qz_architect.placement.force_submit_tooltip")),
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
                ClientFeedback.describe("qz_architect.placement.section.status"),
                SceneThemes.foreground(runtime),
                12,
                16));
            card.appendChild(boundText(statusSignal, SceneThemes.foreground(runtime), 13, 24));
            card.appendChild(boundText(statusHintSignal, SceneThemes.warningText(runtime), 12, 30));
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
                runtime, ClientFeedback.describe(translationKey), SceneThemes.foreground(runtime), 12, 20);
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
            mountButton(parent, translationKey, null, enabled, action, width);
        }

        /**
         * 带键位标注的按钮：文案追加 {@code " (键名)"}，让「点按钮」与「按键盘」两种方式互相提示。
         *
         * @param keyLabel 键名字面量（键盘印字，语言无关）；null 表示该按钮没有键盘等价键
         */
        private void mountButton(
            SceneNode parent,
            String translationKey,
            String keyLabel,
            Signal<Boolean> enabled,
            final UiAction action,
            int width) {
            String label = ClientFeedback.describe(translationKey);
            if (keyLabel != null) {
                label = label + " (" + keyLabel + ")";
            }
            MountHandle handle = runtime.mount(parent, SceneButton.create(runtime, new SceneButton.Props(
                Signal.create(label),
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
            ghostSummarySignal.set(ClientFeedback.describe(
                "qz_architect.placement.ghost.summary",
                Long.valueOf(stats.getTotalCells()),
                Long.valueOf(stats.getOccupiedCells()),
                Long.valueOf(stats.getUnsupportedCells()),
                Long.valueOf(stats.getUnknownCells())));
        }

        /**
         * 分层放置控件：轴选择 + 逐层步进 + 「全部层」。
         *
         * <p>生存模式的主用法是逐层放，因此默认档位是「单层」；层规格只收缩事务边界——服务端遍历范围
         * 与客户端预览、本地预检读数、外框同域（见 {@code ClientPlacementSession#scope()}）——不改原点，
         * 所以位置读数不受影响。</p>
         */
        private SceneNode layerControls() {
            SceneNode column = SceneNode.column(5);
            column.setPreferredHeight(78);
            SceneNode axisRow = SceneNode.row(8);
            axisRow.setFillParentWidth(true);
            axisRow.setPreferredHeight(30);
            axisRow.setCrossAxisAlign(CrossAxisAlign.CENTER);
            axisRow.appendChild(BlueprintUi.text(
                runtime, ClientFeedback.describe("qz_architect.placement.layer.axis"),
                SceneThemes.foreground(runtime), 12, 16));
            BlueprintUi.mount(runtime, axisRow, SceneSegmented.create(runtime, new SceneSegmented.Props(
                layerAxisIndex,
                layerAxisOptions,
                editableSignal,
                index -> {
                    layerAxisIndex.set(Integer.valueOf(index));
                    applyLayerAxis();
                })));
            column.appendChild(axisRow);

            SceneNode steps = SceneNode.row(6);
            steps.setPreferredHeight(34);
            mountButton(steps, "qz_architect.placement.layer.previous", editableSignal,
                new UiAction(UiAction.LAYER_STEP, -1, 0, 0), 86);
            mountButton(steps, "qz_architect.placement.layer.next", editableSignal,
                new UiAction(UiAction.LAYER_STEP, 1, 0, 0), 86);
            mountButton(steps, "qz_architect.placement.layer.all", editableSignal,
                new UiAction(UiAction.LAYER_ALL, 0, 0, 0), 86);
            column.appendChild(steps);
            column.appendChild(boundText(layerSignal, SceneThemes.mutedForeground(runtime), 12, 18));
            return column;
        }

        private void clearLayer() {
            controller.clearLayer();
            refreshLayerReadout(controller.getSession());
        }

        private void applyLayerAxis() {
            ClientPlacementSession session = controller.getSession();
            if (session == null) {
                return;
            }
            int axis = layerAxisIndex.get().intValue();
            int index = session.hasLayer() && session.getLayerAxis() == axis ? session.getLayerStart() : 0;
            controller.setLayerSingle(axis, index);
            refreshLayerReadout(controller.getSession());
        }

        private void stepLayer(int delta) {
            ClientPlacementSession session = controller.getSession();
            if (session == null) {
                return;
            }
            int axis = session.hasLayer() ? session.getLayerAxis() : layerAxisIndex.get().intValue();
            layerAxisIndex.set(Integer.valueOf(axis));
            long size = axisSize(session, axis);
            int current = session.hasLayer() ? session.getLayerStart() : 0;
            int next = (int) Math.max(0L, Math.min(size - 1L, (long) current + delta));
            controller.setLayerSingle(axis, next);
            refreshLayerReadout(controller.getSession());
        }

        private void refreshLayerReadout(ClientPlacementSession session) {
            if (session == null) {
                setIfChanged(layerSignal, "");
                return;
            }
            if (!session.hasLayer()) {
                setIfChanged(layerSignal, ClientFeedback.describe("qz_architect.placement.layer.readout_all"));
                return;
            }
            setIfChanged(layerSignal, ClientFeedback.describe(
                "qz_architect.placement.layer.readout",
                Integer.valueOf(session.getLayerStart() + 1),
                Long.valueOf(axisSize(session, session.getLayerAxis())),
                LAYER_AXIS_LABELS[session.getLayerAxis()]));
        }

        private static long axisSize(ClientPlacementSession session, int axis) {
            BlueprintHeader header = session.getBlueprint().getHeader();
            if (axis == 1) {
                return header.getSizeY();
            }
            return axis == 2 ? header.getSizeZ() : header.getSizeX();
        }

        /**
         * 服务端观测读数（材料明细 / 进度 / 终态定位）每帧刷新。
         *
         * <p>先比值再写信号，避免无谓文本重排（与 {@link #updateGhostStats} 同口径）。这些读数只反映
         * 服务端权威数据，不参与任何控制流（I3 / I4）；进度可能丢帧跳变，属预期。</p>
         *
         * @param controller 放置控制器
         */
        void updateServerReadouts(ClientBlueprintPlacementController controller) {
            setIfChanged(progressSignal, describeProgress(controller.getPlacementProgress()));
            setIfChanged(failureSignal, describeFailure(controller.getLastFailureDetail()));
            syncConsole(controller.getProjectionView(), controller.getCurrentProjectionId());
        }

        /**
         * 把服务端视图同步进控制台列表与受控高亮。
         *
         * <p><b>内容不变就不写信号</b>：{@code SceneVirtualGrid} 按 key 做最小重建，但每帧都写一次新列表
         * 会让它每帧比对（并可能重建行节点）。与 {@code setIfChanged} 同口径：先比值、再写信号。</p>
         */
        private void syncConsole(View view, long currentProjectionId) {
            List<SceneVirtualGrid.Item> rows = new java.util.ArrayList<SceneVirtualGrid.Item>();
            if (view != null) {
                for (ProjectionReadout readout : view.getProjections()) {
                    rows.add(new SceneVirtualGrid.Item(
                        Long.valueOf(readout.getId()),
                        null,
                        rowText(readout)));
                }
            }
            if (!rows.equals(consoleItems.get())) {
                consoleItems.set(rows);
            }
            int highlight = ProjectionConsole.selectedIndex(view, currentProjectionId);
            if (consoleHighlight.get().intValue() != highlight) {
                // 与列表内容同口径：值没变就不写信号，免得每帧都触发一次重排检查
                consoleHighlight.set(Integer.valueOf(highlight));
            }
            // 移动模式的目标坐标：列表显示的是投影<b>现在</b>在哪，目标只有这里能看到
            String target = "";
            if (controller.isMoving()) {
                target = ClientFeedback.describe(
                    "qz_architect.placement.console.move_target",
                    Integer.valueOf(controller.getMoveTargetX()),
                    Integer.valueOf(controller.getMoveTargetY()),
                    Integer.valueOf(controller.getMoveTargetZ()));
            }
            setIfChanged(moveTargetSignal, target);
        }

        private static void setIfChanged(Signal<String> signal, String text) {
            if (!text.equals(signal.get())) {
                signal.set(text);
            }
        }

        /**
         * 列表行文本：把"该显示什么"（{@link ProjectionConsole}）翻成当前语言。
         *
         * <p><b>为什么文本拼接留在这一层</b>：格式化走 {@link ClientFeedback#describe}（全仓唯一的
         * {@code I18n.format} 调用点），它需要客户端语言管理器——纯 JVM 里 {@code I18n.i18nLocale}
         * 为 null 会直接抛 NPE，{@code describe} 负责把它降级成「键 + 参数」。判据留在无 i18n 的纯逻辑类里、
         * 措辞留在 UI 层——与 {@code WorldModeReadout} 同一条分层。</p>
         */
        private static String rowText(ProjectionReadout readout) {
            return ClientFeedback.describe(
                "qz_architect.placement.console.row",
                Long.valueOf(readout.getId()),
                readout.getOwnerName(),
                ClientFeedback.describe(PlacementStatusKeys.projectionStateKey(readout.getState())),
                Long.valueOf(readout.getDone()),
                Long.valueOf(readout.getTotal()),
                materialsText(readout));
        }

        /**
         * 材料读数：未统计 / 已备齐 / 还缺几种（三态由 {@link ProjectionConsole} 判定）。
         *
         * <p>只报"有材料"而不区分够不够，等于把判断推迟到玩家按下「填充建造」之后——
         * 那正是"失败才知道缺什么"的最差时点。</p>
         */
        private static String materialsText(ProjectionReadout readout) {
            if (ProjectionConsole.materialState(readout) == ProjectionConsole.MaterialState.UNKNOWN) {
                return ClientFeedback.describe("qz_architect.placement.projection.materials_unknown");
            }
            StringBuilder text = new StringBuilder();
            text.append(ProjectionConsole.materialState(readout) == ProjectionConsole.MaterialState.READY
                ? ClientFeedback.describe("qz_architect.placement.projection.materials_ready")
                : ClientFeedback.describe(
                    "qz_architect.placement.projection.materials_short",
                    Integer.valueOf(ProjectionConsole.missingKinds(readout))));
            if (readout.isTruncated()) {
                text.append(ClientFeedback.describe("qz_architect.placement.projection.materials_truncated"));
            }
            return text.toString();
        }

        private static String describeProgress(Progress progress) {
            if (progress == null) {
                return ClientFeedback.describe("qz_architect.placement.progress.idle");
            }
            return ClientFeedback.describe(
                "qz_architect.placement.progress.line",
                Long.valueOf(progress.getProjectionId()),
                Long.valueOf(progress.getDone()),
                Long.valueOf(progress.getTotal()));
        }

        private static String describeFailure(ResultDetail detail) {
            if (detail == null || detail.getKind() == ResultDetail.Kind.NONE) {
                return "";
            }
            return ClientFeedback.describe(
                "qz_architect.placement.failure.position",
                Integer.valueOf(detail.getX()),
                Integer.valueOf(detail.getY()),
                Integer.valueOf(detail.getZ()));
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
                : ClientFeedback.describe("qz_architect.placement.readout.limit_unconfirmed");
            String text = ClientFeedback.describe(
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
            boundsSignal.set(ClientFeedback.describe(
                "qz_architect.placement.readout.origin",
                Integer.valueOf(bounds.minX()),
                Integer.valueOf(bounds.minY()),
                Integer.valueOf(bounds.minZ())));
            sizeSignal.set(ClientFeedback.describe(
                "qz_architect.placement.readout.size",
                Long.valueOf(header.getSizeX()),
                Long.valueOf(header.getSizeY()),
                Long.valueOf(header.getSizeZ())));
            if (session.hasLayer()) {
                layerAxisIndex.set(Integer.valueOf(session.getLayerAxis()));
            }
            refreshLayerReadout(session);
            cameraSignal.set(ClientFeedback.describe(
                "qz_architect.placement.readout.camera",
                Float.valueOf(session.getYawOffset()),
                Float.valueOf(session.getPitchOffset())));
            statusSignal.set(ClientFeedback.describe(statusKey));
            statusHintSignal.set(statusHint(statusKey));
            poseSignal.set(ClientFeedback.describe(
                "qz_architect.placement.readout.pose", describePose(session.getTransform())));
            undoEnabledSignal.set(Boolean.valueOf(
                !session.isSubmitting() && session.canUndoTransform()));
            forceSignal.set(Boolean.valueOf(session.isForce()));
            skipSignal.set(Boolean.valueOf(session.isSkipUnplaceable()));
            // 与业务侧同一判据（会话自己说了算），UI 不复制判断
            editableSignal.set(Boolean.valueOf(session.isEditable()));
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
            builder.append(" · ").append(ClientFeedback.describe(transform.determinant() < 0
                ? "qz_architect.placement.pose.mirrored"
                : "qz_architect.placement.pose.unmirrored"));
            return builder.toString();
        }

        /** 第 column 个本地轴映射到的世界方向（符号置换矩阵每列恰有一个非零单位分量）。 */
        private static String directionLabel(OrthogonalTransform transform, int column) {
            for (int row = 0; row < 3; row++) {
                int value = transform.get(row, column);
                if (value != 0) {
                    return ClientFeedback.describe(DIRECTION_KEYS[row][value > 0 ? 0 : 1]);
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
                default:
                    return "";
            }
            return ClientFeedback.describe(hintKey);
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
        private static final int LAYER_AXIS = 11;
        private static final int LAYER_STEP = 12;
        private static final int LAYER_ALL = 13;
        /** 投影级操作：填充建造（对当前投影）。 */
        private static final int FILL = 14;
        /** 投影级操作：取消投影（对当前投影）。 */
        private static final int CANCEL_PROJECTION = 15;
        private static final int REEDIT = 16;
        private static final int REMOVE_PROJECTION = 17;
        /** 投影级操作：进入移动模式（d-pad 改为拨动目标偏移）。 */
        private static final int BEGIN_MOVE = 18;
        /** 投影级操作：提交移动（把目标锚点与投影原姿态 / 层规格一起发给服务端）。 */
        private static final int SUBMIT_MOVE = 19;
        /** 投影级操作：退出移动模式（不发请求、世界不动）。 */
        private static final int CANCEL_MOVE = 20;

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
