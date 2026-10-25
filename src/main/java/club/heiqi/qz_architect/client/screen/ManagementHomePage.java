package club.heiqi.qz_architect.client.screen;

import java.util.Objects;

import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneGrid;
import club.heiqi.uilib.ui.scene.control.SceneIconButton;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import net.minecraft.client.Minecraft;

/**
 * 管理台首页：四个入口只做导航，不复制各页的业务读数。
 *
 * <p>投影队列属于管理台；投影杖在世界里只与它命中的那一份投影交互，两者不互相替代。</p>
 */
final class ManagementHomePage implements ScenePage {

    private final ClientBlueprintCaptureController capture;
    private final ClientBlueprintPlacementController placement;
    private Runnable close = () -> { };

    ManagementHomePage(ClientBlueprintCaptureController capture, ClientBlueprintPlacementController placement) {
        this.capture = Objects.requireNonNull(capture, "capture");
        this.placement = Objects.requireNonNull(placement, "placement");
    }

    void closeWith(Runnable close) {
        this.close = Objects.requireNonNull(close, "close");
    }

    @Override
    public void build(ScenePageContext context) {
        SceneAppearance style = BlueprintUi.appearance(context);
        SceneNode actions = SceneLayouts.wrap(() -> style.colors.get().source.gap)
            .size(Size.natural(), Size.natural())
            .add(ArchitectPageLayout.themeToggle(style))
            .add(style.action(() -> BlueprintUi.tr("qz_architect.management.close"), SceneIconButton.Symbol.CLOSE,
                close, SceneAppearance.Role.GHOST));
        SceneNode title = ArchitectPageLayout.heading(context, style,
            () -> BlueprintUi.tr("qz_architect.management.title"),
            () -> BlueprintUi.tr("qz_architect.management.subtitle"), actions);
        // 列数与子盒由 UILib 按当批约束分配；极窄窗口的最小列宽不超过正文可用宽。
        SceneNode entries = SceneGrid.create(context, () -> new SceneGrid.Policy(
                Math.min(ArchitectPageLayout.em(style, 22), Math.max(1, ArchitectPageLayout.bodyWidth(context, style))),
                style.colors.get().source.gap, style.colors.get().source.gap))
            .add(entry(style, "blueprints", SceneIconButton.Symbol.ARCHIVE,
                placement::openBrowser, SceneAppearance.Role.PRIMARY))
            .add(entry(style, "tasks", SceneIconButton.Symbol.CHECK_BOX,
                this::openTasks, SceneAppearance.Role.OUTLINE))
            .add(entry(style, "projections", SceneIconButton.Symbol.MONITOR,
                placement::openProjectionConsole, SceneAppearance.Role.OUTLINE))
            .add(entry(style, "placement", SceneIconButton.Symbol.SLIDERS,
                placement::openPlacement, SceneAppearance.Role.OUTLINE));
        SceneNode body = SceneScrollArea.create(context, entries, SceneScrollArea.Options::new,
            () -> style.colors.get().source).node();
        SceneNode root = SceneLayouts.overlay()
            .add(ArchitectPageLayout.frame(context, style, title, body,
                style.label(() -> BlueprintUi.tr("qz_architect.management.hint"), .78f, true)))
            .onEscape(() -> {
                close.run();
                return true;
            });
        context.mountOwned(root);
    }

    // 屏幕替换走客户端域队列：不在输入回调的同一次派发里换屏，旧页面的输入批次先自然结束。
    private void openTasks() {
        ArchitectClientRuntime.post(() -> Minecraft.getMinecraft().displayGuiScreen(
            new ManagementTasksScreen(capture, this::reopenHome)));
    }

    private void reopenHome() {
        ArchitectClientRuntime.post(() -> Minecraft.getMinecraft().displayGuiScreen(
            new ManagementHomeScreen(capture, placement)));
    }

    /** 卡片只组合正式控件；动作保留独立的焦点、名称和键盘激活语义。 */
    private static SceneNode entry(SceneAppearance style, String key, SceneIconButton.Symbol icon,
                                   Runnable action, SceneAppearance.Role role) {
        SceneNode heading = BlueprintUi.row(0)
            .bind(NodeBinding.value(() -> style.colors.get().source.gap, SceneNode::gap))
            .add(style.icon(icon))
            .add(style.label(() -> BlueprintUi.tr("qz_architect.management." + key), 1.08f, false)
                .size(Size.fill(1), Size.natural()));
        SceneNode content = BlueprintUi.column(0)
            .bind(NodeBinding.value(() -> style.colors.get().source.gap, SceneNode::gap))
            .add(heading)
            .add(style.label(() -> BlueprintUi.tr("qz_architect.management." + key + ".detail"), .86f, true))
            .add(style.line())
            .add(style.action(() -> BlueprintUi.tr("qz_architect.management.open"), SceneIconButton.Symbol.CHEVRON_RIGHT,
                action, role));
        return style.card(content)
            .bind(NodeBinding.value(() -> ArchitectPageLayout.em(style, 1.2f), SceneNode::padding));
    }
}
