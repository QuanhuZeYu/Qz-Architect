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

/**
 * 世界内放置模式的常驻读数行。
 *
 * <p><b>为什么需要它</b>：世界内模式<b>不打开面板</b>（该模式的定义就是"不占屏"），于是面板上那些
 * 读数——锚点坐标、蓝图尺寸、当前层——全部看不见。玩家会处在"能把蓝图移来移去、却不知道移到了哪"
 * 的状态。本 HUD 把这三项常驻显示，补上这个洞。</p>
 *
 * <p><b>为什么是 HUD 而不是世界文字</b>：设计稿要求"世界内读数走 UILib 字体层的世界文字能力"，
 * 但<b>UILib 当前没有世界文字出口</b>（对发布件 jar 逐类核对：1775 个类里与 world 相关的只有
 * 一个不相干的 mixin）。世界文字要在 UILib 侧新增能力，属跨仓改动、需用户确认，因此本批先落在
 * HUD（UILib 已验证的成熟能力）；世界文字版本留待 UILib 提供出口后再换。</p>
 *
 * <p><b>只读、空态即隐藏</b>：与 {@link CaptureStatusHud} 同款——不承载可点控件；未进入世界内模式时
 * 不显示（内容不挂载，窗口尺寸为零即不绘制），避免给不用的玩家留噪声。</p>
 *
 * <p><b>可见性由偏好驱动</b>：复用 {@code client.showCaptureHud} 这一个 HUD 开关——两条状态行同属
 * "放置/捕获的过程读数"，为它们各加一个开关只会让配置页更长。偏好变更经
 * {@link QzArchitectClientConfig#preferenceRevision()} 触发重派生。</p>
 */
public final class WorldModeHud implements HudWindowFactory {

    /** HUD 全局唯一 id（与捕获状态行区分）。 */
    public static final String HUD_ID = "qz_architect:world_mode";

    private static final int MARGIN_PX = 8;
    private static final int FONT_SIZE = 12;

    private final ReadableSignal<String> line;

    private WorldModeHud(ReadableSignal<String> line) {
        this.line = line;
    }

    /**
     * 注册读数行。
     *
     * @param line 读数文本信号（进入模式时由控制器写入，退出时清空）
     * @return 注册句柄；须常驻静态字段，断线/换世界不重注册
     */
    public static HudRegistration register(ReadableSignal<String> line) {
        return ClientHudService.getInstance().register(
            HudSpec.builder(HUD_ID)
                // 左下：与左上角的捕获状态行错开，两者可能同时存在（捕获预览与放置会话是不同流程）
                .anchor(HudAnchor.BOTTOM_LEFT)
                .margin(MARGIN_PX)
                .build(),
            new WorldModeHud(line));
    }

    @Override
    public SceneNode build(SceneRuntime rt) {
        SceneNode root = SceneNode.column();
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
                return text;
            });
        return root;
    }

    private boolean isVisible() {
        QzArchitectClientConfig.preferenceRevision().get();
        return QzArchitectClientConfig.showCaptureHud() && !line.get().isEmpty();
    }
}
