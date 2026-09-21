package club.heiqi.qz_architect.client.screen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfigSchema;
import club.heiqi.qz_architect.client.placement.PlacementFailureText;
import club.heiqi.qz_architect.client.placement.PlacementStatusKeys;
import club.heiqi.qz_architect.client.placement.ProjectionConsole;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWarnings;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneButtonVariant;
import club.heiqi.uilib.ui.scene.control.SceneScrollContainer;
import club.heiqi.uilib.ui.scene.control.SceneSegmented;
import club.heiqi.uilib.ui.scene.control.SceneToast;
import club.heiqi.uilib.ui.scene.control.SceneVirtualGrid;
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

/**
 * 投影面板：<b>已经放下的那些蓝图</b>。
 *
 * <p><b>为什么必须与放置面板分开</b>：投影是服务端实体——有归属者、有状态机、材料存在它自己的虚拟容器里；
 * 本地会话则是"一份还没交付的蓝图"。提交成功那一刻会话就结束了，而投影才刚开始它的生命周期。
 * 此前两者共用一个面板，后果是"想看一眼前一份投影的材料够不够，必须先随便挑一份蓝图进来"
 * （放置面板的 surface 构造时 {@code session == null} 直接抛）。</p>
 *
 * <p><b>入口不依赖会话</b>：建筑师工具潜行右键空气，归属判定在 {@code ArchitectToolIntent.ofAir}。</p>
 *
 * <p><b>按移动态收敛可用性</b>：{@code 移动 / 确认移动 / 取消移动} 是同一个状态机的三个互斥态，
 * 同时可见可点会让玩家点了才知道当前在哪一态。拨动期间只留「确认移动 / 取消移动」与<b>方向键及步长</b>
 * （拨的就是目标偏移，它们只在移动模式下有意义），其余五个操作关闭——目标还没确认就把投影移除掉，
 * 是玩家不该付的代价。</p>
 */
public final class ProjectionConsoleScreen extends McScreenBridge {

    private final ClientBlueprintPlacementController controller;
    private final ConsoleSurface surface;

    public ProjectionConsoleScreen(ClientBlueprintPlacementController controller) {
        this(controller, new ConsoleSurface(controller));
    }

    private ProjectionConsoleScreen(ClientBlueprintPlacementController controller, ConsoleSurface surface) {
        super(null, surface);
        this.controller = Objects.requireNonNull(controller, "controller");
        this.surface = surface;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        super.drawScreen(mouseX, mouseY, partialTicks);
        // 每帧只检查视图/选择与环境水位；预算解析和本地化只在读数变化时发生。
        surface.updateReadouts(controller);
        if (surface.consumeCloseRequested()) {
            Minecraft.getMinecraft().displayGuiScreen(null);
        }
    }

    /** 界面内反馈：错误用 ERROR toast、其余用 SUCCESS toast。控制器按 {@code FeedbackChannel} 分流到这里。 */
    public void toast(boolean error, String message) {
        surface.toast(error, message);
    }

    /** 控制器级状态键（提交/取消/移动在途）。面板在屏时它是玩家唯一看得见的回声。 */
    public void refresh(String statusKey) {
        surface.setStatus(statusKey);
    }

    @Override
    public void drawDefaultBackground() {}

    private static final class ConsoleSurface extends AbstractSceneHostWidget {

        /** 列表单行的宽度与高度；行文本是单行读数。 */
        private static final int CELL_WIDTH = 300;
        private static final int CELL_HEIGHT = 24;
        private static final int VISIBLE_ROWS = 8;

        private final ClientBlueprintPlacementController controller;
        private final SceneNode root;
        /** 列表数据源：key = 投影 id（keyed reconcile 据此复用行节点）。 */
        private final Signal<List<SceneVirtualGrid.Item>> rows =
            Signal.create(Collections.<SceneVirtualGrid.Item>emptyList());
        private final Signal<Integer> highlight = Signal.create(Integer.valueOf(-1));
        private final Signal<String> moveTargetSignal = Signal.create("");
        private final Signal<String> failureSignal = Signal.create("");
        private final Signal<String> budgetSignal = Signal.create("");
        private final Signal<String> materialDetailSignal = Signal.create("");
        private final Signal<List<SceneVirtualGrid.Item>> materialRows =
            Signal.create(Collections.<SceneVirtualGrid.Item>emptyList());
        private final Signal<Integer> materialHighlight = Signal.create(Integer.valueOf(-1));
        private final Signal<Boolean> hasMaterials = Signal.create(Boolean.FALSE);
        private List<ProjectionReadout> lastReadouts = Collections.emptyList();
        private long lastViewRevision = -1L;
        private long lastResourceEpoch = -1L;
        private long lastLanguageEpoch = -1L;
        private ProjectionReadout selectedReadout;
        /** 会话态文案（"正在请求取消投影…"这类）。面板在屏时它在控制器与玩家之间唯一的回声。 */
        private final Signal<String> statusSignal = Signal.create("");
        /**
         * 关屏请求。
         *
         * <p>按钮回调只是渲染管线里的一站：在那里直接 {@code displayGuiScreen(null)} 会让
         * {@code onGuiClosed → dispose} 发生在本帧中途，而本帧的 FLUSH/PAINT 还在用同一个 runtime。
         * 同仓另外三个屏都是"回调只落请求、drawScreen 在 super 之后消费"，这里跟上。</p>
         */
        private final Signal<Boolean> closeRequested = Signal.create(Boolean.FALSE);
        /** 移动步长档位：投影面板自己也能拨位置，就不该只有放置面板能选步长。 */
        private final int defaultMoveStep = QzArchitectClientConfig.moveStepDefault();
        private final List<String> moveStepOptions = QzArchitectClientConfigSchema.ladderWith(
            QzArchitectClientConfigSchema.MOVE_STEP_LADDER, defaultMoveStep);
        private final Signal<Integer> moveStepIndex = Signal.create(
            Integer.valueOf(moveStepOptions.indexOf(Integer.toString(defaultMoveStep))));
        /** 移动模式下「确认/取消」才可用；其余四个键在移动模式下关闭（拨动期间不该还能触发别的操作）。 */
        private final Signal<Boolean> movingSignal = Signal.create(Boolean.FALSE);
        private final Signal<Boolean> idleSignal = Signal.create(Boolean.TRUE);

        private ConsoleSurface(ClientBlueprintPlacementController controller) {
            super(new LwjglInputSource(new LwjglStateReader()));
            this.controller = controller;

            root = SceneNode.row();
            root.setFillParentWidth(true);
            root.setFillParentHeight(true);
            root.setMainAxisAlign(MainAxisAlign.END);
            root.setCrossAxisAlign(CrossAxisAlign.STRETCH);
            root.setPadding(18);
            root.setHitTestable(false);
            runtime.mount(root, this::buildPanel);
        }

        @Override
        protected SceneNode getRoot() {
            return root;
        }

        private SceneNode buildPanel() {
            SceneNode panel = SceneNode.column(10);
            panel.setPercentWidth(34);
            panel.setMinWidth(360);
            panel.setMaxWidth(480);
            panel.setFillParentHeight(true);
            panel.setPadding(16);
            panel.setHitTestable(false);
            BlueprintUi.bindSurface(runtime, panel, SceneTheme.Role.PANEL);

            panel.appendChild(BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime)));
            panel.appendChild(BlueprintUi.text(
                runtime,
                ClientFeedback.describe("qz_architect.placement.section.console"),
                SceneThemes.foreground(runtime),
                23,
                30));
            panel.appendChild(BlueprintUi.text(
                runtime,
                ClientFeedback.describe("qz_architect.placement.console.hint"),
                SceneThemes.mutedForeground(runtime),
                12,
                18));
            panel.appendChild(BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime)));

            SceneScrollContainer.attach(runtime, panel, 2, 10, 0x00000000, 0, content -> {
                content.appendChild(grid());
                content.appendChild(section("qz_architect.placement.layer_order.disabled"));
                SceneNode budget = boundText(budgetSignal, SceneThemes.foreground(runtime), 12, 0);
                content.appendChild(budget);
                BlueprintUi.bindWrapping(runtime, content, budget);
                runtime.show(content, hasMaterials, this::materialGrid);
                SceneNode material = boundText(materialDetailSignal, SceneThemes.mutedForeground(runtime), 12, 0);
                content.appendChild(material);
                BlueprintUi.bindWrapping(runtime, content, material);
                content.appendChild(boundText(statusSignal, SceneThemes.warningText(runtime), 12, 18));
                content.appendChild(section("qz_architect.placement.section.position"));
                content.appendChild(boundText(moveTargetSignal, SceneThemes.foreground(runtime), 12, 18));
                content.appendChild(movementPad());
                content.appendChild(rule());
                content.appendChild(section("qz_architect.placement.section.console"));
                content.appendChild(actions());
                content.appendChild(BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime)));
                content.appendChild(BlueprintUi.text(
                    runtime,
                    ClientFeedback.describe("qz_architect.placement.detail.authority"),
                    SceneThemes.mutedForeground(runtime),
                    11,
                    16));
                SceneNode progress = boundText(
                    controller.getBuildProgressLine(), SceneThemes.mutedForeground(runtime), 12, 0);
                content.appendChild(progress);
                BlueprintUi.bindWrapping(runtime, content, progress);
                // 失败行与进度行同口径：失败载荷最长可以是"首码 + 阶段 + 坐标 + 两条 512 字节摘要"，
                // 而面板宽度只有 360..480。固定行高（18）且不换行时，尾部（实际值 / 截断提示）会被
                // 视口直接裁掉且无法横向查看——诊断信息到达了客户端却读不到，等于没到。
                SceneNode failure = boundText(failureSignal, SceneThemes.warningText(runtime), 12, 0);
                content.appendChild(failure);
                BlueprintUi.bindWrapping(runtime, content, failure);
            });

            panel.appendChild(BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime)));
            panel.appendChild(closeRow());
            return panel;
        }

        /**
         * 投影列表：一行一份，点击即把它设为当前操作目标。
         *
         * <p>高亮<b>受控</b>（外部信号）：当前目标由控制器决定，让控件自管会出现"面板高亮一份、
         * 实际操作另一份"。</p>
         */
        private SceneNode grid() {
            SceneVirtualGrid.Result grid = SceneVirtualGrid.create(runtime, new SceneVirtualGrid.Props(
                rows,
                1,
                CELL_WIDTH,
                CELL_HEIGHT,
                0,
                4,
                VISIBLE_ROWS,
                Signal.create(Boolean.TRUE),
                item -> {
                    if (item.key() instanceof Long) {
                        guarded(() -> controller.selectProjection(((Long) item.key()).longValue()));
                    }
                },
                highlight,
                null,
                null));
            SceneNode node = grid.root();
            node.setPreferredHeight(CELL_HEIGHT * VISIBLE_ROWS);
            return node;
        }

        /**
         * 位置拨动：三行按钮，每行一条玩家空间轴，外加步长档位。
         *
         * <p><b>为什么投影面板必须自带这一套</b>：偏移的唯一入口此前只有放置面板的 d-pad 与世界内模式，
         * 两者都要求存在放置会话。而"不要求会话"正是这个面板存在的理由——少了它，「移动」在这个场景里
         * 只能是"进入 → 确认 → 服务端判 MOVE_OVERLAP"，玩家在整个面板里看不到任何解释。</p>
         *
         * <p>参数语义（右 / 上 / 前）与步长档位都与放置面板同源。</p>
         */
        private SceneNode movementPad() {
            SceneNode column = SceneNode.column(6);
            column.appendChild(moveRow(
                new Move("qz_architect.placement.direction.left", -1, 0, 0),
                new Move("qz_architect.placement.direction.right", 1, 0, 0)));
            column.appendChild(moveRow(
                new Move("qz_architect.placement.direction.down", 0, -1, 0),
                new Move("qz_architect.placement.direction.up", 0, 1, 0)));
            column.appendChild(moveRow(
                new Move("qz_architect.placement.direction.backward", 0, 0, -1),
                new Move("qz_architect.placement.direction.forward", 0, 0, 1)));
            SceneNode steps = SceneNode.row(8);
            steps.setPreferredHeight(30);
            steps.setCrossAxisAlign(CrossAxisAlign.CENTER);
            steps.appendChild(BlueprintUi.text(
                runtime,
                ClientFeedback.describe("qz_architect.placement.step.move"),
                SceneThemes.foreground(runtime),
                12,
                16));
            BlueprintUi.mount(runtime, steps, SceneSegmented.create(runtime, new SceneSegmented.Props(
                moveStepIndex,
                moveStepOptions,
                movingSignal,
                index -> moveStepIndex.set(Integer.valueOf(index)))));
            column.appendChild(steps);
            return column;
        }

        private SceneNode moveRow(Move... moves) {
            SceneNode row = SceneNode.row(6);
            row.setPreferredHeight(32);
            for (Move move : moves) {
                MountHandle handle = runtime.mount(row, SceneButton.create(runtime, new SceneButton.Props(
                    Signal.create(ClientFeedback.describe(move.labelKey)),
                    // **移动模式下才可用**：控制器只在 isMoving() 时把这三轴拨到目标偏移上，
                    // 其余时候走的是本地会话蓝图的位置——在投影面板里没有会话，按下去什么也不会发生
                    movingSignal,
                    () -> guarded(() -> controller.movePlayerSpace(
                        move.right, move.up, move.forward, moveStep())),
                    SceneButtonVariant.STANDARD)));
                handle.getRoot().setPreferredWidth(150);
                handle.getRoot().setPreferredHeight(30);
            }
            return row;
        }

        private int moveStep() {
            return Integer.parseInt(moveStepOptions.get(moveStepIndex.get().intValue()));
        }

        /** 一条方向：玩家空间的单位轴（右 / 上 / 前）。 */
        private static final class Move {

            private final String labelKey;
            private final int right;
            private final int up;
            private final int forward;

            private Move(String labelKey, int right, int up, int forward) {
                this.labelKey = labelKey;
                this.right = right;
                this.up = up;
                this.forward = forward;
            }
        }

        private SceneNode actions() {
            SceneNode column = SceneNode.column(6);
            column.appendChild(buttonRow(
                new Button("qz_architect.placement.projection.fill_button", 150, idleSignal,
                    controller::fillProjection),
                new Button("qz_architect.placement.projection.reedit_button", 150, idleSignal,
                    controller::reeditProjection)));
            column.appendChild(buttonRow(
                new Button("qz_architect.placement.projection.move_button", 150, idleSignal,
                    controller::beginMove),
                new Button("qz_architect.placement.projection.move_confirm_button", 150, movingSignal,
                    controller::submitMove)));
            column.appendChild(buttonRow(
                new Button("qz_architect.placement.projection.move_cancel_button", 150, movingSignal,
                    controller::cancelMove),
                new Button("qz_architect.placement.projection.remove_button", 150, idleSignal,
                    controller::removeProjection)));
            // 取消 ≠ 移除：取消让投影消失、世界里一个方块都不动、材料不返还；
            // 移除是清块 + 掉落返还。规范把两者列为相邻的两行，缺任何一个都会让玩家少一种收场方式。
            column.appendChild(buttonRow(
                new Button("qz_architect.placement.projection.cancel_button", 150, idleSignal,
                    controller::cancelProjection)));
            return column;
        }

        private SceneNode buttonRow(Button... buttons) {
            SceneNode row = SceneNode.row(6);
            row.setPreferredHeight(32);
            for (Button spec : buttons) {
                MountHandle handle = runtime.mount(row, SceneButton.create(runtime, new SceneButton.Props(
                    Signal.create(ClientFeedback.describe(spec.translationKey)),
                    spec.enabled,
                    () -> guarded(spec.action),
                    SceneButtonVariant.STANDARD)));
                handle.getRoot().setPreferredWidth(spec.width);
                handle.getRoot().setPreferredHeight(30);
            }
            return row;
        }

        private SceneNode closeRow() {
            SceneNode row = SceneNode.row(8);
            row.setPreferredHeight(34);
            SceneNode spacer = new SceneNode();
            spacer.setFlexGrow(1);
            spacer.setHitTestable(false);
            row.appendChild(spacer);
            MountHandle handle = runtime.mount(row, SceneButton.create(runtime, new SceneButton.Props(
                Signal.create(ClientFeedback.describe("qz_architect.placement.console.close")),
                Signal.create(Boolean.TRUE),
                () -> closeRequested.set(Boolean.TRUE),
                SceneButtonVariant.STANDARD)));
            handle.getRoot().setPreferredWidth(110);
            handle.getRoot().setPreferredHeight(30);
            return row;
        }

        void toast(boolean error, String message) {
            if (error) {
                SceneToast.showError(runtime, message);
            } else {
                SceneToast.showSuccess(runtime, message);
            }
        }

        void setStatus(String statusKey) {
            setIfChanged(statusSignal, ClientFeedback.describe(statusKey));
        }

        /** 关屏请求只在此处被取走：见 {@link #closeRequested}。 */
        boolean consumeCloseRequested() {
            if (!closeRequested.get().booleanValue()) {
                return false;
            }
            closeRequested.set(Boolean.FALSE);
            return true;
        }

        private SceneNode rule() {
            return BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime));
        }

        private SceneNode section(String translationKey) {
            return BlueprintUi.text(
                runtime, ClientFeedback.describe(translationKey), SceneThemes.foreground(runtime), 12, 20);
        }

        private void updateReadouts(ClientBlueprintPlacementController controller) {
            View view = controller.getProjectionView();
            long revision = view == null ? -1L : view.getRevision();
            long resourceEpoch = runtime.environment().resources().resourceEpoch();
            long languageEpoch = runtime.environment().locale().nameEpoch();
            boolean environmentChanged = resourceEpoch != lastResourceEpoch || languageEpoch != lastLanguageEpoch;
            List<ProjectionReadout> readouts = view == null
                ? Collections.<ProjectionReadout>emptyList() : view.getProjections();
            // 同 revision 的有效清单也可能因可靠删除回执减少一项；比较行引用保留该失效通道。
            if (revision != lastViewRevision || !readouts.equals(lastReadouts) || environmentChanged) {
                List<SceneVirtualGrid.Item> next = new ArrayList<SceneVirtualGrid.Item>();
                for (ProjectionReadout readout : readouts) {
                    next.add(new SceneVirtualGrid.Item(Long.valueOf(readout.getId()), null, rowText(readout)));
                }
                rows.set(next);
                lastReadouts = readouts;
                lastViewRevision = revision;
                lastResourceEpoch = resourceEpoch;
                lastLanguageEpoch = languageEpoch;
            }
            int index = ProjectionConsole.selectedIndex(view, controller.getCurrentProjectionId());
            ProjectionReadout selected = index < 0 ? null : readouts.get(index);
            if (selected != selectedReadout || environmentChanged) {
                updateBudget(selected);
            }
            if (highlight.get().intValue() != index) {
                highlight.set(Integer.valueOf(index));
            }
            setIfChanged(moveTargetSignal, controller.isMoving()
                ? ClientFeedback.describe(
                    "qz_architect.placement.console.move_target",
                    Integer.valueOf(controller.getMoveTargetX()),
                    Integer.valueOf(controller.getMoveTargetY()),
                    Integer.valueOf(controller.getMoveTargetZ()))
                : "");
            setIfChanged(failureSignal, PlacementFailureText.describe(controller.getLastFailureDetail()));
            boolean moving = controller.isMoving();
            if (movingSignal.get().booleanValue() != moving) {
                movingSignal.set(Boolean.valueOf(moving));
                idleSignal.set(Boolean.valueOf(!moving));
            }
        }

        /**
         * 一条界面动作在运行时抛了异常：记日志并给一句玩家可见的失败文案。
         *
         * <p>这条边界是<b>预防性</b>的——动作由渲染路径分发，没接住的运行时异常会从那里冒出去。
         * 与放置面板的 {@code handleAction} 是同一条理由，但<b>口径不同</b>：那里交给控制器
         * {@code reportActionFailure} 分流，这里只有一种文案。UI 自身的缺陷（NPE、类型错）因此也会
         * 显示成"请求发送失败"——精确归因等出现第二种失败语义再说，不为它先加一层分类。</p>
         *
         * <p>{@code AssertionError} 与 {@code LinkageError} 有意不接：那是代码错与依赖版本错，
         * 应该吵出来。</p>
         */
        private void guarded(Runnable action) {
            try {
                action.run();
            } catch (RuntimeException failure) {
                QzArchitect.LOG.error("Architect projection console action failed", failure);
                SceneToast.showError(
                    runtime, ClientFeedback.describe("qz_architect.placement.status.send_failed"));
            }
        }

        private static void setIfChanged(Signal<String> signal, String text) {
            if (!text.equals(signal.get())) {
                signal.set(text);
            }
        }

        private SceneNode boundText(
            ReadableSignal<String> value, ReadableSignal<Integer> color, int fontSize, int height) {
            return BlueprintUi.boundText(runtime, value, color, fontSize, height);
        }

        /**
         * 列表行文本：把"该显示什么"（{@link ProjectionConsole}）翻成当前语言。
         *
         * <p>判据留在无 i18n 的纯逻辑类里、措辞留在 UI 层——与放置面板同一条分层：{@code ClientFeedback}
         * 是全仓唯一的 {@code I18n.format} 调用点，纯 JVM 里没有语言管理器。</p>
         */
        private static String rowText(ProjectionReadout readout) {
            return ClientFeedback.describe(
                "qz_architect.placement.console.row",
                Long.valueOf(readout.getId()),
                readout.getOwnerName(),
                ClientFeedback.describe(PlacementStatusKeys.projectionStateKey(readout.getState())),
                ClientFeedback.describe("qz_architect.placement.budget.row", budgetStatusText(readout))
                    + runText(readout));
        }

        /**
         * 运行读数：这次运行整体到哪一步了。
         *
         * <p><b>三种情况都要说清楚，不留空让玩家自己猜</b>：在途给出相位、刚结束给出终态与结果、
         * 从没有过运行才说"没有"。只区分"有/没有"时，一次失败收口之后就只剩"没有在途运行"——
         * 玩家看不出这次是建成了、还是失败了、还是被取消了。相位来自运行身份（跨作业种类统一），
         * 子相位是执行器自己的细粒度读数。</p>
         */
        private static String runText(ProjectionReadout readout) {
            RunOutcome outcome = readout.getOutcome();
            if (outcome != null) {
                return ClientFeedback.describe("qz_architect.placement.run.line.terminal",
                    ClientFeedback.describe(PlacementStatusKeys.runPhaseKey(outcome.getPhase())),
                    ClientFeedback.describe(PlacementStatusKeys.keyOf(outcome.getStatus())))
                    + storageText(outcome.getWarnings());
            }
            RunSnapshot run = readout.getRun();
            if (run == null) {
                return ClientFeedback.describe("qz_architect.placement.run.line.none");
            }
            String stage = run.getStage() == null
                ? ""
                : ClientFeedback.describe(PlacementStatusKeys.stageKey(run.getStage()));
            return ClientFeedback.describe("qz_architect.placement.run.line.active",
                ClientFeedback.describe(PlacementStatusKeys.runPhaseKey(run.getPhase())), stage)
                + storageText(run.getWarnings());
        }

        /**
         * 持久化不可靠必须显示（Q8 / Q16）：此前服务端已接线、客户端与控制台却完全不消费，
         * "存储故障"对玩家等于静默。终态与在途读数都带 {@code RunWarnings}，两处都补上。
         *
         * <p><b>覆盖登记</b>：本方法是客户端私有静态路径（依赖客户端会话与本地化装载），纯 JVM 没有
         * 判据——<b>仅实机覆盖</b>，本仓不为它硬凑测试。</p>
         */
        private static String storageText(RunWarnings warnings) {
            return warnings != null && warnings.isPersistentlyUnreliable()
                ? ClientFeedback.describe("qz_architect.placement.run.storage_unreliable")
                : "";
        }

        /** 材料条目只挂载可见窗口；长名称和 long 读数在下方按面板宽度换行。 */
        private SceneNode materialGrid() {
            SceneNode host = SceneNode.column();
            runtime.mount(host, () -> {
                // 虚拟表的轨道高须随生效字体重建；不能让大字号破坏滚动窗口的固定 stride。
                runtime.fontEpochSignal().get();
                int rowHeight = Math.max(CELL_HEIGHT, runtime.lineHeight(12) + 16);
                return SceneVirtualGrid.create(runtime, new SceneVirtualGrid.Props(
                    materialRows, 1, CELL_WIDTH, rowHeight, 0, 4, 4, BlueprintUi.ALWAYS_ENABLED,
                    item -> selectMaterial(((Integer) item.key()).intValue()),
                    materialHighlight, index -> selectMaterial(index.intValue()), null)).root();
            });
            return host;
        }

        private void updateBudget(ProjectionReadout readout) {
            boolean sameGeneration = selectedReadout != null && readout != null
                && selectedReadout.getId() == readout.getId()
                && selectedReadout.getBudgetGeneration() == readout.getBudgetGeneration();
            selectedReadout = readout;
            if (readout == null) {
                setIfChanged(budgetSignal, ClientFeedback.describe("qz_architect.placement.budget.no_selection"));
                materialRows.set(Collections.<SceneVirtualGrid.Item>emptyList());
                hasMaterials.set(Boolean.FALSE);
                selectMaterial(-1);
                return;
            }
            StringBuilder summary = new StringBuilder(budgetStatusText(readout));
            // FAILED 可能没有可解析体积，0/0 不能被解释成扫描完成。
            if (readout.isBudgetEnabled() && (readout.getBudgetStatus() == BudgetStatus.PARTIAL
                || readout.getBudgetStatus() == BudgetStatus.VALID)) {
                summary.append("\n").append(ClientFeedback.describe("qz_architect.placement.budget.progress",
                    Long.valueOf(readout.getBudgetScannedPrefix()), Long.valueOf(readout.getBudgetExpectedVolume())));
            }
            if (readout.getMaterials().isEmpty() && !readout.isTruncated()) {
                summary.append("\n").append(ClientFeedback.describe("qz_architect.placement.budget.empty_balance"));
            }
            summary.append("\n").append(ClientFeedback.describe("qz_architect.placement.budget.meaning"));
            // P4 才有可信的尚未消费义务 D；不能用 need-have 或默认 runMissing=0 冒充本轮缺口。
            summary.append("\n").append(ClientFeedback.describe("qz_architect.placement.budget.run_missing_disabled"));
            if (readout.isTruncated()) {
                summary.append("\n").append(ClientFeedback.describe(
                    "qz_architect.placement.projection.materials_truncated"));
            }
            setIfChanged(budgetSignal, summary.toString());
            List<SceneVirtualGrid.Item> next = new ArrayList<SceneVirtualGrid.Item>();
            for (int index = 0; index < readout.getMaterials().size(); index++) {
                next.add(new SceneVirtualGrid.Item(Integer.valueOf(index), null,
                    materialName(readout.getMaterials().get(index))));
            }
            materialRows.set(next);
            hasMaterials.set(Boolean.valueOf(!next.isEmpty()));
            int selected = sameGeneration ? materialHighlight.get().intValue() : 0;
            selectMaterial(next.isEmpty() ? -1 : Math.max(0, Math.min(selected, next.size() - 1)));
        }

        private void selectMaterial(int index) {
            if (materialHighlight.get().intValue() != index) {
                materialHighlight.set(Integer.valueOf(index));
            }
            if (selectedReadout == null || index < 0 || index >= selectedReadout.getMaterials().size()) {
                setIfChanged(materialDetailSignal, "");
                return;
            }
            ProjectionReadout.MaterialLine line = selectedReadout.getMaterials().get(index);
            BudgetStatus status = selectedReadout.getBudgetStatus();
            boolean prefixKnown = selectedReadout.isBudgetEnabled()
                && (status == BudgetStatus.PARTIAL || status == BudgetStatus.VALID);
            String unavailable = ClientFeedback.describe("qz_architect.placement.budget.unavailable");
            setIfChanged(materialDetailSignal, ClientFeedback.describe("qz_architect.placement.budget.material",
                materialName(line), prefixKnown ? Long.toString(line.getBudgetPrefix()) : unavailable,
                selectedReadout.isBudgetEnabled() && status == BudgetStatus.VALID
                    ? Long.toString(line.getBudgetTotal()) : unavailable,
                Long.valueOf(line.getBufferBalance())));
        }

        private static String materialName(ProjectionReadout.MaterialLine line) {
            return ClientFeedback.describe("qz_architect.placement.budget.material_name",
                line.getName(), Integer.valueOf(line.getDamage()), line.isNbtMatched()
                    ? ClientFeedback.describe("qz_architect.placement.budget.nbt_matched") : "");
        }

        private static String budgetStatusText(ProjectionReadout readout) {
            if (!readout.isBudgetEnabled()) {
                return ClientFeedback.describe("qz_architect.placement.budget.disabled");
            }
            switch (readout.getBudgetStatus()) {
                case PARTIAL:
                    return ClientFeedback.describe("qz_architect.placement.budget.partial");
                case VALID:
                    return ClientFeedback.describe(readout.getMaterials().isEmpty() && !readout.isTruncated()
                        ? "qz_architect.placement.budget.valid_empty" : "qz_architect.placement.budget.valid");
                case FAILED:
                    return ClientFeedback.describe("qz_architect.placement.budget.failed");
                default:
                    return ClientFeedback.describe("qz_architect.placement.budget.unknown");
            }
        }

        /** 一个按钮的规格：文案键 + 可用信号 + 动作。 */
        private static final class Button {

            private final String translationKey;
            private final int width;
            private final ReadableSignal<Boolean> enabled;
            private final Runnable action;

            private Button(String translationKey, int width, ReadableSignal<Boolean> enabled, Runnable action) {
                this.translationKey = translationKey;
                this.width = width;
                this.enabled = enabled;
                this.action = action;
            }
        }
    }
}
