package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.client.hud.ArchitectHudViews;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/**
 * 可复用的捕获只读场景；当前装配使用统一任务卡，不额外注册。
 * 主状态与服务端供给独立显示，选区清空而供给仍在途时不得丢失供给读数。
 */
public final class CaptureStatusHud {
    public static final String HUD_ID = "qz_architect:capture_status";

    private CaptureStatusHud() {}

    public static SceneNode create(ScenePageContext context, ReadableSignal<String> statusLine,
            ReadableSignal<String> supplyLine) {
        ArchitectHudViews view = new ArchitectHudViews(context);
        SceneNode body = view.column().add(view.label(statusLine, .86f, false)).add(view.label(supplyLine, .82f, true));
        return view.present(view.card(body), () -> ArchitectHudViews.enabled()
                && (!statusLine.get().isEmpty() || !supplyLine.get().isEmpty()));
    }
}
