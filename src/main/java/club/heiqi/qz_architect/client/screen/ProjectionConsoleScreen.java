package club.heiqi.qz_architect.client.screen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.qz_architect.client.placement.PlacementStatusKeys;
import club.heiqi.qz_architect.client.placement.ProjectionConsole;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Progress;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneButtonVariant;
import club.heiqi.uilib.ui.scene.control.SceneScrollContainer;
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
 * <p><b>移动三键按状态收敛</b>：{@code 移动 / 确认移动 / 取消移动} 是同一个状态机的三个互斥态，
 * 同时可见可点会让玩家点了才知道当前在哪一态。这里按 {@code controller.isMoving()} 分别放行。</p>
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
        // 读数每帧从控制器拉：投影表是服务端权威，客户端不自行推断，界面只做镜像
        surface.updateReadouts(controller);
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
        private final Signal<String> progressSignal = Signal.create("");
        private final Signal<String> failureSignal = Signal.create("");
        /** 移动模式下「确认/取消」才可用，非移动模式下「移动」才可用。 */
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
                content.appendChild(boundText(moveTargetSignal, SceneThemes.foreground(runtime), 12, 18));
                content.appendChild(actions());
                content.appendChild(BlueprintUi.rule(runtime, SceneThemes.borderDefault(runtime)));
                content.appendChild(BlueprintUi.text(
                    runtime,
                    ClientFeedback.describe("qz_architect.placement.detail.authority"),
                    SceneThemes.mutedForeground(runtime),
                    11,
                    16));
                content.appendChild(boundText(progressSignal, SceneThemes.mutedForeground(runtime), 12, 18));
                content.appendChild(boundText(failureSignal, SceneThemes.warningText(runtime), 12, 18));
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
                () -> Minecraft.getMinecraft().displayGuiScreen(null),
                SceneButtonVariant.STANDARD)));
            handle.getRoot().setPreferredWidth(110);
            handle.getRoot().setPreferredHeight(30);
            return row;
        }

        private void updateReadouts(ClientBlueprintPlacementController controller) {
            View view = controller.getProjectionView();
            List<SceneVirtualGrid.Item> next = new ArrayList<SceneVirtualGrid.Item>();
            if (view != null) {
                for (ProjectionReadout readout : view.getProjections()) {
                    next.add(new SceneVirtualGrid.Item(
                        Long.valueOf(readout.getId()),
                        null,
                        rowText(readout)));
                }
            }
            // 内容不变就不写信号：SceneVirtualGrid 按 key 做最小重建，每帧写新列表会让它每帧比对
            if (!next.equals(rows.get())) {
                rows.set(next);
            }
            int index = ProjectionConsole.selectedIndex(view, controller.getCurrentProjectionId());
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
            setIfChanged(progressSignal, describeProgress(controller.getPlacementProgress()));
            setIfChanged(failureSignal, describeFailure(controller.getLastFailureDetail()));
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
         * 与放置面板的 {@code handleAction} 同口径；{@code AssertionError} 与 {@code LinkageError}
         * 有意不接：那是代码错与依赖版本错，应该吵出来。</p>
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
            Signal<String> value, ReadableSignal<Integer> color, int fontSize, int height) {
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
                Long.valueOf(readout.getDone()),
                Long.valueOf(readout.getTotal()),
                materialsText(readout));
        }

        /** 材料读数：未统计 / 已备齐 / 还缺几种。缺料要在按下「填充建造」之前就看得见。 */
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
