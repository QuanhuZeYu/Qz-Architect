package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.uilib.ui.hud.api.ClientHudService;
import club.heiqi.uilib.ui.hud.api.HudAnchor;
import club.heiqi.uilib.ui.hud.api.HudRegistration;
import club.heiqi.uilib.ui.hud.api.HudSpec;
import club.heiqi.uilib.ui.hud.api.HudWindowFactory;
import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.Effect;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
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

    private BuildProgressHud(ReadableSignal<String> line) {
        this.line = line;
    }

    /**
     * 注册读数行。
     *
     * @param line 当前投影阶段读数（与控制台同源，终态或断线清空）
     * @return 常驻注册句柄，断线/换世界只清信号，不重注册
     */
    public static HudRegistration register(ReadableSignal<String> line) {
        return ClientHudService.getInstance().register(
            HudSpec.builder(HUD_ID)
                // 右上：避开捕获与世界内模式 HUD。
                .anchor(HudAnchor.TOP_RIGHT)
                .margin(MARGIN_PX)
                .build(),
            new BuildProgressHud(line));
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
            () -> {
                SceneNode text = new SceneNode();
                text.setHitTestable(false);
                text.setFontSize(FONT_SIZE);
                text.setTextColor(SceneChromeTokens.HUD_TEXT_INFO);
                rt.bindText(text, line);
                // 当前 HUD 宿主尚不发布 logicalBox；用布局确定的内容宽（已扣外壳内边距）。
                // 根填满宿主可用宽，宽度不由文本反推，避免折行宽与收缩外框互相锁住。
                rt.bind(rt.layoutDoneSignal(), epoch -> Effect.untrack(() -> {
                    Object cached = root.getCachedLayout();
                    if (cached instanceof LayoutBox) {
                        text.setMaxTextWidth(Math.max(1, ((LayoutBox) cached).getWidth()));
                    }
                }));
                return text;
            });
        return root;
    }

    private boolean isVisible() {
        QzArchitectClientConfig.preferenceRevision().get();
        return QzArchitectClientConfig.showCaptureHud() && !line.get().isEmpty();
    }
}
