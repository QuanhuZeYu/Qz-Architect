package club.heiqi.qz_architect.client;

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

/**
 * 捕获过程 HUD 常驻状态行。
 *
 * <h3>为什么是 HUD 而不是聊天栏/界面</h3>
 * <p>捕获全程原本只有聊天栏反馈，且同键多义，玩家无法确认「现在处在哪一步」。HUD 层是 UILib 里
 * 已验证的成熟能力（四角锚定、缩放置信、位置持久化、tooltip），本仓直接复用，不自造屏内浮层。</p>
 *
 * <h3>能力边界：只读</h3>
 * <p>HUD 关闭态<b>没有输入源</b>——看得见、点不动。所以这条状态行只承担只读展示，
 * 不承载任何可点控件；放置面板这类需要交互的面板仍必须由 {@code GuiScreen} 承载。</p>
 *
 * <h3>空态即隐藏</h3>
 * <p>没有进行中的选区时不显示这条 HUD（{@code statusLine} 为空 → 内容不挂载 → 窗口尺寸为零
 * 即不绘制）。常驻一行「未开始」对不捕获的玩家是纯噪声；可发现性由首次进入世界的一次性提示承担。</p>
 */
public final class CaptureStatusHud implements HudWindowFactory {

    /** HUD 全局唯一 id。 */
    public static final String HUD_ID = "qz_architect:capture_status";

    private static final int MARGIN_PX = 8;
    private static final int FONT_SIZE = 12;

    private final ReadableSignal<String> statusLine;

    private CaptureStatusHud(ReadableSignal<String> statusLine) {
        this.statusLine = statusLine;
    }

    /**
     * 注册状态行 HUD。
     *
     * <p>返回句柄必须常驻静态字段：断线、换世界、切维度都不重新注册也不 close，
     * 只在退出时释放。</p>
     */
    public static HudRegistration register(ReadableSignal<String> statusLine) {
        return ClientHudService.getInstance().register(
            HudSpec.builder(HUD_ID)
                .anchor(HudAnchor.TOP_LEFT)
                .margin(MARGIN_PX)
                .build(),
            new CaptureStatusHud(statusLine));
    }

    @Override
    public SceneNode build(SceneRuntime rt) {
        SceneNode root = SceneNode.column();
        root.setHitTestable(false);
        rt.show(
            root,
            Computed.create(
                Boolean.FALSE,
                () -> Boolean.valueOf(!statusLine.get().isEmpty())),
            () -> {
                SceneNode line = new SceneNode();
                line.setHitTestable(false);
                line.setFontSize(FONT_SIZE);
                line.setTextColor(SceneChromeTokens.HUD_TEXT_INFO);
                rt.bindText(line, statusLine);
                return line;
            });
        return root;
    }
}
