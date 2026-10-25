package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.client.hud.ArchitectHudViews;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.hud.SceneHudPlacement;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 独立操作提示：键位正文与当前阻碍分行，只读呈现当前活动操作。 */
public final class OperationHintHud {
    public static final String HUD_ID = "qz_architect:operation_hint";

    private OperationHintHud() {}

    public static SceneHudPlacement.Anchor defaultAnchor() { return SceneHudPlacement.Anchor.BOTTOM_LEFT; }

    public static SceneNode create(ScenePageContext context, ReadableSignal<OperationHintModel> content,
            ReadableSignal<Long> presentationRevision) {
        ArchitectHudViews view = new ArchitectHudViews(context);
        SceneNode body = view.column()
                .add(view.label(view.text(content, presentationRevision, OperationHintHud::label), .78f, true))
                .add(view.label(view.text(content, presentationRevision, value -> value == null ? "" : value.getControls()), .86f, false))
                .add(view.label(view.text(content, presentationRevision, value -> value == null ? "" : value.getHint()),
                        .82f, colors -> colors.error));
        return view.present(view.card(body), () -> isVisible(content));
    }

    public static boolean isVisible(ReadableSignal<OperationHintModel> content) {
        OperationHintModel value = content == null ? null : content.get();
        return value != null && value.isVisible();
    }

    private static String label(OperationHintModel value) {
        if (value == null) return "";
        switch (value.getKind()) {
            case CAPTURE: return ClientFeedback.describe("qz_architect.hud.operation.capture");
            case BUILD: return ClientFeedback.describe("qz_architect.hud.operation.build");
            case MOVE: return ClientFeedback.describe("qz_architect.hud.operation.move");
            default: return value.getLabel();
        }
    }
}
