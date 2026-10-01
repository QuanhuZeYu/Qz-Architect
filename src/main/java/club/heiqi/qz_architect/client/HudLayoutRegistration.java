package club.heiqi.qz_architect.client;

import club.heiqi.uilib.ui.hud.api.HudAnchor;
import club.heiqi.uilib.ui.hud.api.HudEditService;
import club.heiqi.uilib.ui.hud.api.HudEditTarget;
import club.heiqi.uilib.ui.hud.api.HudLayoutService;
import club.heiqi.uilib.ui.hud.api.HudPlacement;
import club.heiqi.uilib.ui.hud.api.HudRegistration;
import club.heiqi.uilib.ui.hud.api.HudToolbarService;
import club.heiqi.uilib.ui.reactive.Signal;

/** 把两个运行态 HUD 暴露给 UILib 编辑宿主；不保存第二份布局。 */
public final class HudLayoutRegistration {
    private HudLayoutRegistration() {}

    public static HudEditTarget taskCardTarget() {
        HudToolbarService.getInstance().scale(TaskCardHud.HUD_ID);
        return HudEditTarget.builder(TaskCardHud.HUD_ID)
            .previewFactory(rt -> new TaskCardHud(exampleContent(rt, HudContentModel::example),
                Signal.create(HudFocus.projection(1L)), () -> {}).build(rt))
            .defaultPlacement(HudPlacement.defaultOf(HudAnchor.TOP_RIGHT, 8))
            .build();
    }

    public static HudEditTarget operationHintTarget() {
        HudToolbarService.getInstance().scale(OperationHintHud.HUD_ID);
        return HudEditTarget.builder(OperationHintHud.HUD_ID)
            .previewFactory(rt -> new OperationHintHud(exampleContent(rt, () -> OperationHintModel.builder()
                .kind(OperationHintModel.Kind.MOVE).label("MOVE")
                .controls(ClientFeedback.describe("qz_architect.hud.move_origin", 0, 64, 0))
                .hint(ClientFeedback.describe("qz_architect.hud.condition.unobserved")).blocked(true).build()),
                () -> {}).build(rt))
            .defaultPlacement(HudPlacement.defaultOf(HudAnchor.BOTTOM_LEFT, 8))
            .build();
    }

    private static <T> club.heiqi.uilib.ui.reactive.ReadableSignal<T> exampleContent(
        club.heiqi.uilib.ui.scene.runtime.SceneRuntime rt, java.util.function.Supplier<T> factory) {
        Signal<T> content = Signal.create(factory.get());
        long[] epochs = { rt.environment().locale().nameEpoch(), rt.environment().resources().resourceEpoch() };
        rt.bind(rt.layoutDoneSignal(), ignored -> {
            long language = rt.environment().locale().nameEpoch();
            long resources = rt.environment().resources().resourceEpoch();
            if (language == epochs[0] && resources == epochs[1]) return;
            epochs[0] = language; epochs[1] = resources;
            content.set(factory.get());
        });
        return content;
    }

    /** 注册与运行态相同的稳定 id；布局真值和持久化仍由 UILib 持有。 */
    public static HudRegistration registerAll() {
        HudEditService service = HudEditService.getInstance();
        HudRegistration task = service.register(taskCardTarget());
        try {
            HudRegistration hint = service.register(operationHintTarget());
            return new CompositeRegistration(task, hint);
        } catch (RuntimeException failure) {
            try { task.close(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /** 强制引用布局服务，明确本 Mod 不拥有布局状态。 */
    public static HudLayoutService layoutService() { return HudLayoutService.getInstance(); }

    private static final class CompositeRegistration implements HudRegistration {
        private final HudRegistration first;
        private final HudRegistration second;
        private boolean closed;

        CompositeRegistration(HudRegistration first, HudRegistration second) {
            this.first = first;
            this.second = second;
        }

        @Override public synchronized void close() {
            if (closed) return;
            closed = true;
            try {
                second.close();
            } finally {
                first.close();
            }
        }

        @Override public synchronized boolean isClosed() { return closed; }
    }
}
