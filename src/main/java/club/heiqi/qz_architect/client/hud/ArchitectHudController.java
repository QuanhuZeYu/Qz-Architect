package club.heiqi.qz_architect.client.hud;

import java.util.Objects;

import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.qz_architect.client.ClientKeyNames;
import club.heiqi.qz_architect.client.HudContentModel;
import club.heiqi.qz_architect.client.HudFocus;
import club.heiqi.qz_architect.client.HudLayoutRegistration;
import club.heiqi.qz_architect.client.OperationFocus;
import club.heiqi.qz_architect.client.OperationHintHud;
import club.heiqi.qz_architect.client.OperationHintModel;
import club.heiqi.qz_architect.client.TaskCardHud;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneHud;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.hud.SceneHud;
import club.heiqi.uilib.ui.scene.hud.SceneHudPlacement;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.settings.KeyBinding;

/**
 * 两个被动业务 HUD 的唯一装配入口。构造、tick、结束及编辑开屏均归所属客户端线程。
 * 业务派生归显式 Owner；页面资源及世界/连接换代归正式 MinecraftSceneHud。
 */
public final class ArchitectHudController implements AutoCloseable {
    private final Thread clientThread = Thread.currentThread();
    private final Runnable updatePresentation = this::updatePresentation;
    private final ClientBlueprintCaptureController capture;
    private final ClientBlueprintPlacementController placement;
    private final ReadableSignal<Long> presentationRevision;
    private final Model model;
    private final MinecraftSceneHud hud;
    private boolean closed;
    private boolean presentationSeen;
    private long lastPresentation;

    public ArchitectHudController(ClientBlueprintCaptureController capture, ClientBlueprintPlacementController placement,
            ReadableSignal<Long> presentationRevision) {
        this.capture = Objects.requireNonNull(capture, "capture");
        this.placement = Objects.requireNonNull(placement, "placement");
        this.presentationRevision = Objects.requireNonNull(presentationRevision, "presentationRevision");
        model = ArchitectClientRuntime.create(() -> new Model(ArchitectClientRuntime.domain()));
        try {
            hud = new MinecraftSceneHud(ArchitectClientRuntime.domain(), this::build, this::visible).register();
        } catch (RuntimeException | Error failure) {
            try { ArchitectClientRuntime.execute(model.owner::close); }
            catch (RuntimeException | Error cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /** 父侧 END tick 先推进键位/语言/资源 revision；仅变更时刷新业务文案。 */
    public void tick() {
        checkThread();
        if (closed) return;
        ArchitectClientRuntime.execute(updatePresentation);
    }

    private void updatePresentation() {
        if (closed) return;
        long next = presentationRevision.get().longValue();
        if (presentationSeen && next == lastPresentation) return;
        capture.refreshHudText();
        placement.refreshHudText();
        lastPresentation = next;
        presentationSeen = true;
    }

    public GuiScreen layoutScreen(GuiScreen parent) {
        checkThread();
        if (closed) throw new IllegalStateException("HUD 已结束");
        return HudLayoutRegistration.screen(parent, presentationRevision, () -> !closed);
    }

    private void build(ScenePageContext context) {
        SceneNode root = SceneLayouts.overlay()
                .add(SceneHud.create(context, TaskCardHud.create(context, model.task, model.focus, model.operation, presentationRevision),
                        model.taskPlacement, SceneHud.Fit.CONTAIN))
                .add(SceneHud.create(context, OperationHintHud.create(context, model.hint, presentationRevision),
                        model.hintPlacement, SceneHud.Fit.CONTAIN));
        context.mountOwned(root);
    }

    private boolean visible() {
        return !closed && ArchitectHudViews.enabled()
                && (TaskCardHud.isVisible(model.task, model.focus, model.operation) || OperationHintHud.isVisible(model.hint));
    }

    @Override
    public void close() {
        checkThread();
        if (closed) return;
        closed = true;
        Throwable failure = null;
        try { hud.close(); } catch (RuntimeException | Error next) { failure = next; }
        try { ArchitectClientRuntime.execute(model.owner::close); }
        catch (RuntimeException | Error next) {
            if (failure == null) failure = next; else if (next != failure) failure.addSuppressed(next);
        }
        if (failure instanceof Error) throw (Error) failure;
        if (failure instanceof RuntimeException) throw (RuntimeException) failure;
    }

    private void checkThread() {
        if (Thread.currentThread() != clientThread) throw new IllegalStateException("HUD 必须在所属客户端线程执行");
    }

    private final class Model {
        final Owner owner;
        final ReadableSignal<HudFocus> focus = placement.getHudFocus();
        final ReadableSignal<OperationFocus> operation = placement.getHudFocusController().activeOperationSignal();
        final ReadableSignal<HudContentModel> build;
        final ReadableSignal<HudContentModel> task;
        final ReadableSignal<OperationHintModel> hint;
        final ReadableSignal<SceneHudPlacement> taskPlacement;
        final ReadableSignal<SceneHudPlacement> hintPlacement;

        Model(ReactiveDomain domain) {
            owner = domain.owner();
            try {
                ReadableSignal<HudContentModel> captured = domain.computed(owner, () -> {
                    presentationRevision.get();
                    return capture.buildHudContentSnapshot();
                });
                build = domain.computed(owner, () -> {
                    presentationRevision.get();
                    placement.getHudContentRevision().get();
                    focus.get();
                    return placement.buildHudContentSnapshot();
                });
                ReadableSignal<HudContentModel> selected = HudContentModel.combine(captured, build,
                        placement.getWorldModeLine(), focus, operation);
                task = domain.computed(owner, selected::get);
                hint = domain.computed(owner, this::hint);
                taskPlacement = domain.computed(owner, HudLayoutRegistration::taskCardPlacement);
                hintPlacement = domain.computed(owner, HudLayoutRegistration::operationHintPlacement);
            } catch (RuntimeException | Error failure) {
                try { owner.close(); } catch (RuntimeException | Error cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
                throw failure;
            }
        }

        private OperationHintModel hint() {
            presentationRevision.get();
            OperationFocus active = operation.get();
            String status = capture.getStatusLine().get();
            if (active != null && active.getKind() == OperationFocus.Kind.CAPTURE && !blank(status)) {
                return OperationHintModel.builder().kind(OperationHintModel.Kind.CAPTURE).label("CAPTURE")
                        .controls(ClientFeedback.describe("qz_architect.hud.operation.capture_hint", capture.getAdvanceKeyName(), status)).build();
            }
            String move = placement.getWorldModeLine().get();
            if (active != null && active.getKind() == OperationFocus.Kind.MOVE && !blank(move)) {
                if (!placement.isWorldModeActive()) {
                    return OperationHintModel.builder().kind(OperationHintModel.Kind.MOVE).label("MOVE").controls(move).build();
                }
                Minecraft minecraft = Minecraft.getMinecraft();
                return OperationHintModel.builder().kind(OperationHintModel.Kind.MOVE).label("MOVE")
                        .controls(ClientFeedback.describe("qz_architect.hud.operation.move_hint",
                                keyName(minecraft.gameSettings.keyBindForward), keyName(minecraft.gameSettings.keyBindLeft),
                                keyName(minecraft.gameSettings.keyBindBack), keyName(minecraft.gameSettings.keyBindRight),
                                keyName(minecraft.gameSettings.keyBindJump), keyName(minecraft.gameSettings.keyBindSneak),
                                ClientFeedback.describe("qz_architect.hud.mouse_wheel"),
                                ClientFeedback.describe("qz_architect.hud.architect_tool"), move)).build();
            }
            HudContentModel value = build.get();
            return value != null && value.isVisible()
                    ? OperationHintModel.builder().kind(OperationHintModel.Kind.BUILD).label("BUILD")
                            .controls(ClientFeedback.describe("qz_architect.hud.operation.build_hint",
                                    keyName(Minecraft.getMinecraft().gameSettings.keyBindUseItem), value.getTitle())).build()
                    : OperationHintModel.empty();
        }
    }

    private static boolean blank(String value) { return value == null || value.trim().isEmpty(); }
    private static String keyName(KeyBinding binding) { return ClientKeyNames.name(binding); }
}
