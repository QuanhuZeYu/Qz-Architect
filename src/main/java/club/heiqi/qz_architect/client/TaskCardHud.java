package club.heiqi.qz_architect.client;

import java.util.Locale;

import club.heiqi.qz_architect.client.hud.ArchitectHudViews;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.hud.SceneHudPlacement;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 统一任务卡：只展示当前焦点/活动操作的业务事实，不持有宿主或输入。 */
public final class TaskCardHud {
    public static final String HUD_ID = "qz_architect:task_card";

    private TaskCardHud() {}

    public static SceneHudPlacement.Anchor defaultAnchor() { return SceneHudPlacement.Anchor.CENTER_RIGHT; }

    public static SceneNode create(ScenePageContext context, ReadableSignal<HudContentModel> content,
            ReadableSignal<HudFocus> focus, ReadableSignal<OperationFocus> activeOperation,
            ReadableSignal<Long> presentationRevision) {
        ArchitectHudViews view = new ArchitectHudViews(context);
        ReadableSignal<String> heading = view.text(content, presentationRevision, TaskCardHud::heading);
        ReadableSignal<String> title = view.text(content, presentationRevision, TaskCardHud::title);
        ReadableSignal<String> detail = view.text(content, presentationRevision, TaskCardHud::detail);
        ReadableSignal<String> progress = view.text(content, presentationRevision, value -> value == null ? "" : value.getProgressLabel());
        ReadableSignal<String> blocker = view.text(content, presentationRevision, TaskCardHud::blocker);
        SceneNode body = view.column()
                .add(view.label(heading, .82f, colors -> {
                    HudContentModel value = content.get();
                    return value != null && value.getState() == HudContentModel.State.FAILED ? colors.error : colors.accent;
                }))
                .add(view.label(title, 1.0f, false))
                .add(view.label(detail, .82f, true))
                .add(view.label(progress, .9f, false))
                .add(view.label(blocker, .82f, colors -> colors.error));
        return view.present(view.card(body), () -> isVisible(content, focus, activeOperation));
    }

    /** 进度本身没有焦点写权限；失败/待结算的保留读数沿同一可见性规则。 */
    public static boolean isVisible(ReadableSignal<HudContentModel> content, ReadableSignal<HudFocus> focus,
            ReadableSignal<OperationFocus> activeOperation) {
        HudContentModel value = content == null ? null : content.get();
        if (value == null || !value.isVisible()) return false;
        if (focus == null) return true;
        HudFocus selected = focus.get();
        OperationFocus operation = activeOperation == null ? null : activeOperation.get();
        long projectionId = value.getProjectionId();
        if (projectionId <= 0L) return activeOperation == null || operation != null;
        return selected != null && selected.getProjectionId() == projectionId
                || operation != null && operation.getProjectionId() == projectionId;
    }

    private static String heading(HudContentModel value) {
        return value == null ? "" : ClientFeedback.describe("qz_architect.hud.task.heading", label(value), state(value));
    }

    private static String title(HudContentModel value) {
        return value == null || value.getTitle().equals(label(value)) ? "" : value.getTitle();
    }

    /** 类别、阶段与目标各表达一次；保留真正不同的请求、阶段和失败信息。 */
    private static String detail(HudContentModel value) {
        if (value == null) return "";
        String detail = value.getDetail();
        return detail.equals(label(value)) || detail.equals(state(value)) || detail.equals(value.getTitle())
                || detail.equals(value.getProgressLabel()) ? "" : detail;
    }

    private static String label(HudContentModel value) {
        if (value == null) return "";
        switch (value.getKind()) {
            case CAPTURE: return ClientFeedback.describe("qz_architect.hud.task.capture");
            case MOVE: return ClientFeedback.describe("qz_architect.hud.task.move");
            default: return ClientFeedback.describe("qz_architect.hud.task.build");
        }
    }

    private static String state(HudContentModel value) {
        return value == null ? "" : ClientFeedback.describe(
                "qz_architect.hud.state." + value.getState().name().toLowerCase(Locale.ROOT));
    }

    private static String blocker(HudContentModel value) {
        return value == null || value.getBlocker().isEmpty() || value.getBlocker().equals(value.getProgressLabel()) ? ""
                : ClientFeedback.describe("qz_architect.hud.blocker", value.getBlocker());
    }
}
