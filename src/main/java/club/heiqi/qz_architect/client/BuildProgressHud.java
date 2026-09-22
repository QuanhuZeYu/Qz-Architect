package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.uilib.ui.hud.api.ClientHudService;
import club.heiqi.uilib.ui.hud.api.HudAnchor;
import club.heiqi.uilib.ui.hud.api.HudRegistration;
import club.heiqi.uilib.ui.hud.api.HudSpec;
import club.heiqi.uilib.ui.hud.api.HudWindowFactory;
import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.paint.SceneChromeTokens;
import club.heiqi.uilib.ui.scene.runtime.SceneRuntime;

/** 建造阶段常驻 HUD：复用 UILib 场景与信号，关闭控制台后仍保留读数。 */
public final class BuildProgressHud implements HudWindowFactory {

    /** HUD 全局唯一 id（与捕获状态行区分）。 */
    public static final String HUD_ID = "qz_architect:build_progress";

    private static final int MARGIN_PX = 8;
    private static final int FONT_SIZE = 12;

    private final ReadableSignal<String> line;

    private final ReadableSignal<String> stage;
    private final Runnable refreshText;

    private BuildProgressHud(ReadableSignal<String> stage, ReadableSignal<String> line, Runnable refreshText) {
        this.stage = stage;
        this.line = line;
        this.refreshText = refreshText;
    }

    /**
     * 注册读数行。
     *
     * @param stage 当前运行相位与细阶段
     * @param line 当前投影计数读数（与控制台同源，终态或断线清空）
     * @param refreshText 资源或语言变化时重新派生读数
     * @return 常驻注册句柄，断线/换世界只清信号，不重注册
     */
    public static HudRegistration register(
        ReadableSignal<String> stage, ReadableSignal<String> line, Runnable refreshText) {
        return ClientHudService.getInstance().register(
            HudSpec.builder(HUD_ID)
                // 右上：避开捕获与世界内模式 HUD。
                .anchor(HudAnchor.TOP_RIGHT)
                .margin(MARGIN_PX)
                .build(),
            new BuildProgressHud(stage, line, refreshText));
    }

    @Override
    public SceneNode build(SceneRuntime rt) {
        SceneNode root = SceneNode.column().setFillParentWidth(true);
        root.setHitTestable(false);
        rt.show(
            root,
            Computed.create(
                Boolean.FALSE,
                () -> Boolean.valueOf(isVisible())),
            () -> BuildProgressText.create(rt, stage, line,
                club.heiqi.uilib.ui.reactive.Signal.create(SceneChromeTokens.HUD_TEXT_INFO), FONT_SIZE, refreshText));
        return root;
    }

    private boolean isVisible() {
        QzArchitectClientConfig.preferenceRevision().get();
        return QzArchitectClientConfig.showCaptureHud() && !line.get().isEmpty();
    }
}
