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
 *
 * <h3>两段内容：主状态行与服务端供给读数</h3>
 * <p>主状态行由客户端控制器在状态迁移点写入（角点 / 预览 / 下载）；供给读数是<b>服务端每秒推送</b>的
 * 观测帧（{@code capture-progress-v1}）。两者各自独立挂载：捕获提交后选区已清、下载还没开始，主状态行
 * 是空的，而供给阶段恰恰是整次捕获里最长的一段——把读数并进主状态行就会在这段时间整段消失。</p>
 *
 * <p>为什么读数不由客户端自己推：区块在服务端加载，客户端看不到「未加载 / 正在加载」；
 * 而且 1.7.10 的 {@code loadChunk} 是同步阻塞的，只有服务端自己知道它卡在哪一列上。</p>
 *
 * <h3>可见性由客户端偏好驱动</h3>
 * <p>玩家可在 Mods 列表的配置页关掉这条 HUD（{@code client.showCaptureHud}）。偏好的运行时载体是
 * {@link QzArchitectClientConfig} 的静态快照，其 {@code preferenceRevision()} 是失效通道：派生体里读一次
 * 即建立依赖边，配置页保存后由信号驱动重派生——不是每帧重算，也不是只在注册时判一次的静态开关。</p>
 */
public final class CaptureStatusHud implements HudWindowFactory {

    /** HUD 全局唯一 id。 */
    public static final String HUD_ID = "qz_architect:capture_status";

    private static final int MARGIN_PX = 8;
    private static final int FONT_SIZE = 12;

    private final ReadableSignal<String> statusLine;
    private final ReadableSignal<String> supplyLine;

    private CaptureStatusHud(ReadableSignal<String> statusLine, ReadableSignal<String> supplyLine) {
        this.statusLine = statusLine;
        this.supplyLine = supplyLine;
    }

    /**
     * 注册状态行 HUD。
     *
     * <p>返回句柄必须常驻静态字段：断线、换世界、切维度都不重新注册也不 close，
     * 只在退出时释放。</p>
     *
     * @param statusLine 主状态行（选区阶段 / 下载阶段）
     * @param supplyLine 服务端供给读数行（捕获提交后由服务端每秒推送；空串表示没有读数）
     */
    public static HudRegistration register(
        ReadableSignal<String> statusLine,
        ReadableSignal<String> supplyLine) {
        return ClientHudService.getInstance().register(
            HudSpec.builder(HUD_ID)
                .anchor(HudAnchor.TOP_LEFT)
                .margin(MARGIN_PX)
                .build(),
            new CaptureStatusHud(statusLine, supplyLine));
    }

    @Override
    public SceneNode build(SceneRuntime rt) {
        // gap=2 而不是默认的 0：两段同行高、同字号，零间距会让它们看起来像一段连续文本
        //（第 79 路实测：SceneNode.column() 的 gap 默认值就是 0）
        SceneNode root = SceneNode.column(2);
        root.setHitTestable(false);
        // 主状态行在上、供给读数在下：前者是「我现在在做什么」（选区 / 下载），后者是它的明细。
        // 挂载顺序即视觉顺序（第 79 路用真实 runtime dump children 实测：先 show 的在上）。
        rt.show(
            root,
            Computed.create(
                Boolean.FALSE,
                () -> Boolean.valueOf(hasStatusLine())),
            () -> {
                SceneNode line = new SceneNode();
                line.setHitTestable(false);
                line.setFontSize(FONT_SIZE);
                line.setTextColor(SceneChromeTokens.HUD_TEXT_INFO);
                rt.bindText(line, statusLine);
                return line;
            });
        // 服务端供给读数单独一段：主状态行在捕获提交后是空的（选区已清、下载还没开始），
        // 而供给阶段恰恰是整次捕获里最长的一段，读数必须能独立存在
        rt.show(
            root,
            Computed.create(
                Boolean.FALSE,
                () -> Boolean.valueOf(hasSupplyLine())),
            () -> {
                SceneNode supply = new SceneNode();
                supply.setHitTestable(false);
                supply.setFontSize(FONT_SIZE);
                supply.setTextColor(SceneChromeTokens.HUD_TEXT_INFO);
                rt.bindText(supply, supplyLine);
                return supply;
            });
        return root;
    }

    /** @return 主状态行是否要显示（偏好开启且有文本） */
    private boolean hasStatusLine() {
        return isEnabled() && !statusLine.get().isEmpty();
    }

    /** @return 供给读数段是否要显示（偏好开启且有读数） */
    private boolean hasSupplyLine() {
        return isEnabled() && !supplyLine.get().isEmpty();
    }

    /**
     * 偏好开关。
     *
     * <p>先读一次偏好变更信号：派生体因此订阅「偏好变过」，开关翻转后重派生；快照值本身取自
     * {@link QzArchitectClientConfig}，不由信号承载，避免调度器尚未 flush 时读到旧值。</p>
     */
    private boolean isEnabled() {
        QzArchitectClientConfig.preferenceRevision().get();
        return QzArchitectClientConfig.showCaptureHud();
    }
}
