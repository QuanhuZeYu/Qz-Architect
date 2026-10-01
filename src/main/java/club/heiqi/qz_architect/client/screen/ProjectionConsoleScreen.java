package club.heiqi.qz_architect.client.screen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.blueprint.projection.SupplyMode;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.qz_architect.client.BuildProgressText;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfigSchema;
import club.heiqi.qz_architect.client.placement.PlacementFailureText;
import club.heiqi.qz_architect.client.placement.PlacementStatusKeys;
import club.heiqi.qz_architect.client.placement.ProjectionConsole;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.DemandStatus;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWarnings;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.SupplySnapshot;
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
 * （拨的就是目标偏移，它们只在移动模式下有意义），其余操作关闭——目标还没确认就把投影移除掉，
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
        private final Signal<String> layerOrderSignal = Signal.create("");
        private final Signal<Integer> highlight = Signal.create(Integer.valueOf(-1));
        private final Signal<String> moveTargetSignal = Signal.create("");
        private final Signal<String> failureSignal = Signal.create("");
        private final Signal<String> observationSignal = Signal.create("");
        private long lastObservationRevision = -1L;
        private long lastObservationProjection;
        private final Signal<String> budgetSignal = Signal.create("");
        private final Signal<String> mainRunSignal = Signal.create("");
        /** 本地化文案随语言与资源纪元失效；仅保存本面板使用的有限键。 */
        private final Map<String, Signal<String>> localizedLabels = new LinkedHashMap<String, Signal<String>>();
        private String statusKey = "";
        private final SupplyReadout normalSupply = new SupplyReadout();
        private final SupplyReadout replenishment = new SupplyReadout();
        private final Signal<String> materialDetailSignal = Signal.create("");
        private final Signal<List<SceneVirtualGrid.Item>> materialRows =
            Signal.create(Collections.<SceneVirtualGrid.Item>emptyList());
        private final Signal<Integer> materialHighlight = Signal.create(Integer.valueOf(-1));
        private final Signal<Boolean> hasMaterials = Signal.create(Boolean.FALSE);
        /** CLOSING 只允许终结重试，材料和位置入口共同冻结。 */
        private final Signal<Boolean> operationsEnabled = Signal.create(Boolean.FALSE);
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
        /** 移动模式下「确认/取消」才可用；供料、建造等其他意图关闭，避免作用于未确认的位置。 */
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
            panel.setPercentWidth(92);
            panel.setMinWidth(420);
            panel.setMaxWidth(960);
            panel.setFillParentHeight(true);
            panel.setPadding(16);
            panel.setHitTestable(false);
            BlueprintUi.bindSurface(runtime, panel, SceneTheme.Role.PANEL);

            panel.appendChild(BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime)));
            SceneNode title = boundText(localized("qz_architect.placement.section.console"),
                SceneThemes.foreground(runtime), 23, 0);
            panel.appendChild(title);
            BlueprintUi.bindWrapping(runtime, panel, title);
            appendWrapped(panel, localized("qz_architect.placement.console.hint"),
                SceneThemes.mutedForeground(runtime));
            panel.appendChild(BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime)));

            SceneNode workspace = SceneNode.row(12);
            workspace.setFillParentWidth(true);
            workspace.setFlexGrow(1);
            SceneNode queue = SceneNode.column(8);
            queue.setPercentWidth(30);
            queue.setMinWidth(180);
            queue.setMaxWidth(280);
            queue.setPadding(10);
            BlueprintUi.bindSurface(runtime, queue, SceneTheme.Role.GROUP);
            queue.appendChild(section("qz_architect.placement.section.projection_selection"));
            queue.appendChild(grid());
            queue.appendChild(boundText(mainRunSignal, SceneThemes.mutedForeground(runtime), 12, 48));
            workspace.appendChild(queue);
            SceneNode detail = SceneNode.column();
            detail.setFlexGrow(1);
            SceneScrollContainer.attach(runtime, detail, 2, 10, 0x00000000, 0, content -> {
                content.appendChild(section("qz_architect.placement.section.run_summary"));
                appendWrapped(content, mainRunSignal, SceneThemes.foreground(runtime));
                appendWrapped(content, controller.getBuildProgressStage(), SceneThemes.foreground(runtime));
                appendWrapped(content, controller.getBuildProgressLine(), SceneThemes.mutedForeground(runtime));
                appendWrapped(content, statusSignal, SceneThemes.warningText(runtime));
                content.appendChild(section("qz_architect.placement.section.action_stats"));
                appendWrapped(content, controller.getBuildActionSummary(), SceneThemes.mutedForeground(runtime));
                content.appendChild(section("qz_architect.placement.section.materials"));
                content.appendChild(materialActions());
                appendWrapped(content, layerOrderSignal, SceneThemes.foreground(runtime));
                SceneNode budget = boundText(budgetSignal, SceneThemes.foreground(runtime), 12, 0);
                content.appendChild(budget);
                BlueprintUi.bindWrapping(runtime, content, budget);
                runtime.show(content, hasMaterials, this::materialGrid);
                SceneNode material = boundText(materialDetailSignal, SceneThemes.mutedForeground(runtime), 12, 0);
                content.appendChild(material);
                BlueprintUi.bindWrapping(runtime, content, material);
                content.appendChild(section("qz_architect.placement.section.failure_context"));
                appendWrapped(content, observationSignal, SceneThemes.mutedForeground(runtime));
                appendWrapped(content, failureSignal, SceneThemes.warningText(runtime));
                content.appendChild(section("qz_architect.placement.section.position"));
                appendWrapped(content, moveTargetSignal, SceneThemes.foreground(runtime));
                content.appendChild(movementPad());
                content.appendChild(rule());
                content.appendChild(section("qz_architect.placement.section.console"));
                content.appendChild(actions());
                content.appendChild(BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime)));
                appendWrapped(content, localized("qz_architect.placement.detail.authority"),
                    SceneThemes.mutedForeground(runtime));


            });
            workspace.appendChild(detail);
            panel.appendChild(workspace);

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
            SceneNode host = SceneNode.column();
            runtime.mount(host, () -> {
                runtime.fontEpochSignal().get();
                int rowHeight = Math.max(CELL_HEIGHT, runtime.lineHeight(12) + 16);
                return SceneVirtualGrid.create(runtime, new SceneVirtualGrid.Props(
                    rows, 1, CELL_WIDTH, rowHeight, 0, 4, VISIBLE_ROWS, BlueprintUi.ALWAYS_ENABLED,
                    item -> {
                        if (item.key() instanceof Long) {
                            guarded(() -> controller.selectProjection(((Long) item.key()).longValue()));
                        }
                    }, highlight, null, null)).root();
            });
            return host;
        }

        /**
         * 位置拨动：三行按钮，每行一条玩家空间轴，外加步长档位。
         *
         * <p><b>为什么投影面板必须自带这一套</b>：偏移的唯一入口此前只有放置面板的 d-pad 与世界内模式，
         * 两者都要求存在放置会话。而"不要求会话"正是这个面板存在的理由——少了它，「移动」在这个场景里
         * 需要这组控件提交新的标记坐标。</p>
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
            steps.appendChild(boundText(localized("qz_architect.placement.step.move"),
                SceneThemes.foreground(runtime), 12, 0));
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
                    localized(move.labelKey),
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

        /** 三个独立意图：预算等待和另一种供料在途都不能关掉此处入口。 */
        private SceneNode materialActions() {
            SceneNode column = SceneNode.column(8);
            materialAction(column, "qz_architect.placement.projection.fill_button",
                "qz_architect.placement.supply.normal_hint",
                () -> controller.supplyProjection(SupplyMode.NORMAL), normalSupply.text);
            materialAction(column, "qz_architect.placement.projection.replenish_button",
                "qz_architect.placement.supply.replenish_hint",
                () -> controller.supplyProjection(SupplyMode.REPLENISH), replenishment.text);
            // 主运行失败留在建造区；供料失败只写各自槽，长诊断按当前宽度换行。
            appendWrapped(column, failureSignal, SceneThemes.warningText(runtime));
            return column;
        }

        private void materialAction(SceneNode parent, String key, String hint,
            Runnable action, ReadableSignal<String> progress) {
            SceneNode block = SceneNode.column(4);
            block.setFillParentWidth(true);
            MountHandle handle = runtime.mount(block, SceneButton.create(runtime, new SceneButton.Props(
                localized(key), operationsEnabled, () -> guarded(action), SceneButtonVariant.STANDARD)));
            // 高度交给控件自身的字体度量，避免换字体后被旧固定行高裁切。
            handle.getRoot().setFillParentWidth(true);
            appendWrapped(block, localized(hint), SceneThemes.mutedForeground(runtime));
            appendWrapped(block, progress, SceneThemes.foreground(runtime));
            parent.appendChild(block);
        }

        private SceneNode actions() {
            SceneNode column = SceneNode.column(6);
            column.appendChild(BuildProgressText.create(runtime, controller.getBuildProgressStage(),
                controller.getBuildProgressLine(), SceneThemes.mutedForeground(runtime), 12,
                controller::refreshBuildProgressLine));
            column.appendChild(buttonRow(
                new Button("qz_architect.placement.projection.build_button", 150, operationsEnabled,
                    controller::buildProjection)));
            column.appendChild(buttonRow(
                new Button("qz_architect.placement.projection.reedit_button", 150, operationsEnabled,
                    controller::reeditProjection)));
            column.appendChild(buttonRow(
                new Button("qz_architect.placement.projection.move_button", 150, operationsEnabled,
                    controller::beginMove),
                new Button("qz_architect.placement.projection.move_confirm_button", 150, movingSignal,
                    controller::submitMove)));
            column.appendChild(buttonRow(
                new Button("qz_architect.placement.projection.move_cancel_button", 150, movingSignal,
                    controller::cancelMove)));
            // 唯一终结按钮沿用 scene 通用控件与 Signal；服务端负责持久责任门禁。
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
                    localized(spec.translationKey),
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
                localized("qz_architect.placement.console.close"),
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
            this.statusKey = statusKey;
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

        private ReadableSignal<String> localized(String key) {
            Signal<String> signal = localizedLabels.get(key);
            if (signal == null) {
                signal = Signal.create(ClientFeedback.describe(key));
                localizedLabels.put(key, signal);
            }
            return signal;
        }

        private SceneNode section(String translationKey) {
            return boundText(localized(translationKey), SceneThemes.foreground(runtime), 12, 0);
        }

        private void appendWrapped(
            SceneNode parent, ReadableSignal<String> text, ReadableSignal<Integer> color) {
            SceneNode node = boundText(text, color, 12, 0);
            parent.appendChild(node);
            BlueprintUi.bindWrapping(runtime, parent, node);
        }

        private void updateReadouts(ClientBlueprintPlacementController controller) {
            View view = controller.getProjectionView();
            long revision = view == null ? -1L : view.getRevision();
            long resourceEpoch = runtime.environment().resources().resourceEpoch();
            long languageEpoch = runtime.environment().locale().nameEpoch();
            boolean environmentChanged = resourceEpoch != lastResourceEpoch || languageEpoch != lastLanguageEpoch;
            if (environmentChanged) {
                controller.refreshBuildProgressLine();
                for (Map.Entry<String, Signal<String>> entry : localizedLabels.entrySet()) {
                    setIfChanged(entry.getValue(), ClientFeedback.describe(entry.getKey()));
                }
                if (!statusKey.isEmpty()) {
                    setIfChanged(statusSignal, ClientFeedback.describe(statusKey));
                }
            }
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
            updateSupply(SupplyMode.NORMAL, normalSupply, environmentChanged);
            updateSupply(SupplyMode.REPLENISH, replenishment, environmentChanged);
            int index = ProjectionConsole.selectedIndex(view, controller.getCurrentProjectionId());
            ProjectionReadout selected = index < 0 ? null : readouts.get(index);
            if (selected != selectedReadout || environmentChanged) {
                setIfChanged(layerOrderSignal, selected == null ? ""
                    : ClientBlueprintPlacementController.describeLayerOrder(selected.getLayerOrder()));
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
            long observationRevision = controller.getHudContentRevision().get().longValue();
            long observationProjection = selected == null ? 0L : selected.getId();
            if (observationRevision != lastObservationRevision || observationProjection != lastObservationProjection
                || environmentChanged) {
                setIfChanged(observationSignal, selected == null ? ""
                    : PlacementFailureText.observation(controller.getObservationSummary(observationProjection)));
                lastObservationRevision = observationRevision;
                lastObservationProjection = observationProjection;
            }
            setIfChanged(failureSignal, PlacementFailureText.describe(controller.getLastFailureDetail()));
            boolean moving = controller.isMoving();
            boolean enabled = selected != null && selected.getState()
                != club.heiqi.qz_architect.blueprint.projection.ProjectionState.CLOSING && !moving;
            if (operationsEnabled.get().booleanValue() != enabled) operationsEnabled.set(Boolean.valueOf(enabled));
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
            // 高频细阶段只在独立的稳定区域显示，摘要不再重复它以免上方折行推动后续读数。
            return ClientFeedback.describe("qz_architect.placement.run.line.active",
                ClientFeedback.describe(PlacementStatusKeys.runPhaseKey(run.getPhase())), "")
                + (run.getLayerOrder() == null ? "" : " · "
                    + ClientFeedback.describe("qz_architect.placement.layer_order.progress",
                        Long.valueOf(run.getLayerIndex() + 1L)))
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
            setIfChanged(mainRunSignal, readout == null
                ? ClientFeedback.describe("qz_architect.placement.projection.none")
                : ClientFeedback.describe("qz_architect.placement.build.status_heading") + "\n" + runText(readout));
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
            // D 的可信度独立于完整预算 M；未知数不能用协议占位的零冒充。
            summary.append("\n").append(ClientFeedback.describe(demandStatusKey(readout.getDemandStatus())));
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
                Long.valueOf(line.getSuppliedTotal()), Long.valueOf(line.getBufferBalance()),
                selectedReadout.getDemandStatus() == DemandStatus.VALID
                    ? Long.toString(line.getRunDemand()) : unavailable,
                selectedReadout.getDemandStatus() == DemandStatus.VALID
                    ? Long.toString(line.getRunMissing()) : unavailable));
        }

        private static String materialName(ProjectionReadout.MaterialLine line) {
            return ClientFeedback.describe("qz_architect.placement.budget.material_name",
                line.getName(), Integer.valueOf(line.getDamage()), line.isNbtMatched()
                    ? ClientFeedback.describe("qz_architect.placement.budget.nbt_matched") : "");
        }

        private static String demandStatusKey(DemandStatus status) {
            switch (status) {
                case VALID:
                    return "qz_architect.placement.demand.valid";
                case PREPARING:
                    return "qz_architect.placement.demand.preparing";
                default:
                    return "qz_architect.placement.demand.unknown";
            }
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

        /** 两个槽各只保存最近读数的失效水位，不重建运行事实或材料账。 */
        private static final class SupplyReadout {
            private final Signal<String> text = Signal.create("");
            private long projectionId = -1L;
            private long requestId;
            private RunSnapshot run;
            private RunOutcome outcome;
            private Receipt receipt;
            private boolean pending;
        }

        private void updateSupply(SupplyMode mode, SupplyReadout display, boolean environmentChanged) {
            long projectionId = controller.getCurrentProjectionId();
            SupplySnapshot snapshot = controller.getSupplySnapshot(mode);
            Receipt receipt = controller.getSupplyReceipt(mode);
            boolean pending = controller.isSupplyRequestPending(mode);
            RunSnapshot run = snapshot == null ? null : snapshot.getRun();
            RunOutcome outcome = snapshot == null ? null : snapshot.getOutcome();
            long requestId = snapshot == null ? 0L : snapshot.getRequestId();
            // getter 可以每次建立轻量包装；比较里面的不可变事实，不能每帧重新本地化。
            if (!environmentChanged && display.projectionId == projectionId && display.requestId == requestId
                && display.run == run && display.outcome == outcome && display.receipt == receipt
                && display.pending == pending) {
                return;
            }
            display.projectionId = projectionId;
            display.requestId = requestId;
            display.run = run;
            display.outcome = outcome;
            display.receipt = receipt;
            display.pending = pending;
            String text;
            if (projectionId <= 0L) {
                text = ClientFeedback.describe("qz_architect.placement.projection.none");
            } else if (pending) {
                text = ClientFeedback.describe("qz_architect.placement.status.supplying");
            } else if (receipt != null && receipt.getRequestId() >= requestId
                && receipt.getStatus() != Status.SUCCESS && receipt.getOutcome() == null) {
                // 新请求被拒绝时，不能把上一次请求的实转数挂到这次拒绝上。
                text = ClientFeedback.describe(PlacementStatusKeys.keyOf(receipt.getStatus()));
                text += supplyFailureText(receipt);
            } else if (outcome != null) {
                text = ClientFeedback.describe("qz_architect.placement.supply.terminal",
                    ClientFeedback.describe(PlacementStatusKeys.runPhaseKey(outcome.getPhase())),
                    ClientFeedback.describe(PlacementStatusKeys.keyOf(outcome.getStatus())),
                    suppliedText(outcome.getCounters()));
                text += storageText(outcome.getWarnings());
                String detail = PlacementFailureText.describe(outcome.getDetail());
                if (!detail.isEmpty()) { text += "\n" + detail; }
            } else if (run != null) {
                text = ClientFeedback.describe("qz_architect.placement.supply.active",
                    ClientFeedback.describe(PlacementStatusKeys.runPhaseKey(run.getPhase())),
                    suppliedText(run.getCounters()));
                text += storageText(run.getWarnings());
            } else if (snapshot != null) {
                text = ClientFeedback.describe("qz_architect.placement.supply.accepted");
            } else {
                text = ClientFeedback.describe("qz_architect.placement.supply.none");
            }
            setIfChanged(display.text, text);
        }

        private static String suppliedText(RunCounters counters) {
            return counters.getSupplied() < 0L
                ? ClientFeedback.describe("qz_architect.placement.budget.unavailable")
                : Long.toString(counters.getSupplied());
        }

        private static String supplyFailureText(Receipt receipt) {
            String detail = PlacementFailureText.describe(receipt.getDetail());
            return detail.isEmpty() ? "" : "\n" + detail;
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
