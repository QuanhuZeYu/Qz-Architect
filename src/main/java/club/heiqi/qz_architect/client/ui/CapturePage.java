package club.heiqi.qz_architect.client.ui;

import java.util.Locale;
import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ToolController;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 捕获页编辑工具草稿并展示当前作业；关闭释放订阅，草稿与作业继续由工具持有。 */
final class CapturePage {

    private CapturePage() {}

    static void open(ClientRuntime client, ToolController controller) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) return;
        GuiScreen origin = mc.currentScreen;
        World world = mc.theWorld;
        EntityPlayer player = mc.thePlayer;
        int dimension = player.dimension;
        SingleplayerSession session = client.session();
        UUID draft = controller.draftId();
        client.enqueueUi(() -> {
            if (mc.currentScreen != origin || mc.theWorld != world
                || mc.thePlayer != player
                || player.dimension != dimension
                || client.session() != session
                || !controller.draftCurrent(draft)) return;
            mc.displayGuiScreen(null);
            mc.displayGuiScreen(new Screen(client, controller));
        });
    }

    private static final class Screen extends MinecraftSceneScreen {

        private final ClientRuntime client;
        private final Surface[] surface;

        Screen(ClientRuntime client, ToolController controller) {
            this(client, controller, new Surface[1]);
        }

        private Screen(ClientRuntime client, ToolController controller, Surface[] surface) {
            super(client.uiDomain(), page -> surface[0] = new Surface(page, client, controller));
            this.client = client;
            this.surface = surface;
        }

        @Override
        public void updateScreen() {
            super.updateScreen();
            client.post(() -> { if (surface[0] != null) surface[0].poll(); });
        }

        @Override
        public boolean doesGuiPauseGame() {
            return false;
        }

        @Override
        public void drawDefaultBackground() {
            if (Minecraft.getMinecraft().theWorld == null) super.drawDefaultBackground();
        }
    }

    private static final class Surface implements AutoCloseable {

        private final PanelStyle ui;
        private final ClientRuntime client;
        private final ToolController controller;
        private final SingleplayerSession session;
        private final UUID draft;
        private final Signal<Integer> revision;
        private final Signal<String> problem;
        private SingleplayerSession.CaptureStatus capture;
        private boolean ready, closed, closing;
        private String sessionProblem = "";

        Surface(ScenePageContext page, ClientRuntime client, ToolController controller) {
            ui = new PanelStyle(page, ToolText::trackedText);
            this.client = client;
            this.controller = controller;
            session = client.session();
            draft = controller.draftId();
            revision = page.domain()
                .signal(0);
            problem = page.domain()
                .signal("");
            ready = session != null && session.ready();
            page.own(this);
            SceneNode panel = PanelStyle.full(PanelStyle.column());
            ui.surface(panel);
            ui.header(panel, "capture", "capture_hint", this::leave);
            SceneNode body = ui.scroll(panel);
            CaptureDraftEditor editor = new CaptureDraftEditor(page, ui, controller, () -> {
                revision.get();
                return current() && !closing && ready;
            }, this::leave);
            body.add(editor.node);
            SceneNode legend = ui.section(body, "capture_legend", "capture_grid_hint");
            ui.label(legend, "capture_legend_pending", false);
            ui.label(legend, "capture_legend_started", false);
            ui.label(legend, "capture_legend_completed", false);
            ui.label(legend, "capture_processing_not_saved", true);
            SceneNode footer = ui.footer(panel);
            // 结果区限制高度，容纳可变长度的名称与失败详情，为主操作保留空间。
            SceneNode progress = PanelStyle.column();
            SceneNode progressViewport = SceneScrollArea.create(page, progress)
                .node();
            footer.add(progressViewport);
            progressViewport.bind(
                NodeBinding.value(
                    () -> Math.max(
                        1,
                        Math.min(
                            PanelStyle.em(page) * 8,
                            page.viewportHeight()
                                .get() / 3)),
                    (node, height) -> node.size(
                        Size.fill(1),
                        Size.natural()
                            .bounds(0, height))));
            progress(progress);
            ui.text(progress, this::feedback, true);
            progressViewport.bind(NodeBinding.value(() -> {
                revision.get();
                return capture != null || !controller.captureStatus()
                    .isEmpty() || !feedback().isEmpty();
            }, SceneNode::visible));
            // 主动作固定在页脚，长进度文本在结果区内滚动。
            SceneNode actions = ui.actions(footer);
            button(actions, "capture_start", PanelStyle.ActionStyle.PRIMARY, () -> ready && editor.ready(), () -> {
                editor.requireReady();
                problem.set("");
                controller.captureSelection();
            });
            button(actions, "restart", PanelStyle.ActionStyle.QUIET, this::canRestart, () -> {
                controller.restart();
                leave();
            });
            page.own(controller.observeCapture(() -> { if (current()) changed(); }));
            page.mountOwned(
                PanelStyle.frame(page, panel)
                    .onEscape(() -> {
                        leave();
                        return true;
                    }));
            poll();
        }

        private boolean current() {
            return !closed && controller.draftCurrent(draft)
                && client.session() == session
                && (session == null || session.active());
        }

        private void changed() {
            if (!closed) revision.set(revision.get() + 1);
        }

        private void leave() {
            if (closing || closed) return;
            closing = true;
            changed();
            client.enqueueUi(() -> {
                Minecraft mc = Minecraft.getMinecraft();
                GuiScreen active = mc.currentScreen;
                if (active instanceof Screen && ((Screen) active).surface[0] == this) mc.displayGuiScreen(null);
            });
        }

        private void button(SceneNode parent, String key, PanelStyle.ActionStyle style, ReadableSignal<Boolean> enabled,
            Runnable action) {
            ui.button(parent, () -> ToolText.trackedText(key), style, SceneCommand.of(() -> {
                revision.get();
                return current() && !closing && enabled.get();
            }, () -> {
                try {
                    action.run();
                } catch (IllegalArgumentException | IllegalStateException error) {
                    problem.set(error.getMessage());
                    changed();
                }
            }));
        }

        private boolean canRestart() {
            if (controller.captureState() == ToolController.CaptureState.EDITING) return true;
            // 接受回执到首份作业快照之间仍按运行中处理，保留当前作业的结果入口。
            return controller.captureState() == ToolController.CaptureState.ACCEPTED && capture != null
                && (capture.state == CaptureJob.State.COMPLETE || capture.state == CaptureJob.State.CANCELLED
                    || capture.state == CaptureJob.State.FAILED);
        }

        private String feedback() {
            revision.get();
            ToolText.track();
            return ready ? problem.get() : ToolController.sessionProblem(session);
        }

        private void progress(SceneNode parent) {
            SceneNode card = PanelStyle.column();
            parent.add(card);
            ui.heading(card, "capture_progress");
            card.bind(NodeBinding.value(() -> {
                revision.get();
                return capture != null || !controller.captureStatus()
                    .isEmpty();
            }, SceneNode::visible));
            ui.text(card, () -> {
                revision.get();
                return capture == null ? controller.captureStatus() : capture.name;
            }, false);
            ui.text(card, this::capturePhase, false);
            ui.text(card, () -> {
                revision.get();
                return capture == null ? ""
                    : ToolText.trackedText(
                        "capture_counts",
                        capture.completedCells,
                        capture.totalCells,
                        capture.capturedEntities);
            }, true);
            ui.text(card, () -> {
                revision.get();
                return capture == null || capture.progress == null ? ""
                    : ToolText.trackedText(
                        "capture_unit_counts",
                        capture.progress.completedUnits,
                        capture.progress.totalUnits,
                        capture.progress.startedUnits);
            }, false);
            ui.text(card, () -> {
                revision.get();
                return capture == null ? "" : capture.detail;
            }, true);
            ui.text(card, () -> {
                revision.get();
                return capture != null && capture.state == CaptureJob.State.COMPLETE
                    ? ToolText.trackedText("capture_saved")
                    : "";
            }, false);
        }

        private String capturePhase() {
            revision.get();
            if (capture == null) return "";
            if (capture.state == CaptureJob.State.COMPLETE || capture.state == CaptureJob.State.CANCELLED
                || capture.state == CaptureJob.State.FAILED
                || capture.state == CaptureJob.State.PUBLISHING
                || capture.waiting == CaptureJob.Waiting.NONE)
                return ToolText.trackedText(
                    "state_" + capture.state.name()
                        .toLowerCase(Locale.ROOT));
            return ToolText.trackedText(
                "capture_phase_" + capture.waiting.name()
                    .toLowerCase(Locale.ROOT));
        }

        void poll() {
            if (closed) return;
            if (!current()) {
                leave();
                return;
            }
            boolean nextReady = session != null && session.ready(), refresh = ready != nextReady;
            ready = nextReady;
            String nextProblem = session == null ? "" : session.problem();
            if (!sessionProblem.equals(nextProblem)) {
                sessionProblem = nextProblem;
                refresh = true;
            }
            SingleplayerSession.CaptureStatus next = null;
            if (session != null) for (SingleplayerSession.CaptureStatus status : session.captures())
                if (status.id.equals(controller.captureId())) {
                    next = status;
                    break;
                }
            if (capture != next) {
                capture = next;
                refresh = true;
            }
            if (refresh) changed();
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
