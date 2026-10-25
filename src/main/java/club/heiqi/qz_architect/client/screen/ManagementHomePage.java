package club.heiqi.qz_architect.client.screen;

import java.util.Objects;

import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import net.minecraft.client.Minecraft;

/**
 * 管理台首页：三个入口只做导航，不复制各页的业务读数。
 *
 * <p>首页不承载状态，是因为"蓝图档案 / 任务 / 投影 / 放置"各自已经有权威页面；
 * 在这里再画一份读数会立刻产生第二份真相。</p>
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
        ReadableSignal<SceneTheme> theme = BlueprintUi.theme(context);
        SceneNode title = BlueprintUi.row(8)
            .add(style.label(() -> BlueprintUi.tr("qz_architect.management.title"), 1.3f, false)
                .size(Size.fill(1), Size.natural()))
            .add(SceneButton.create(context, () -> BlueprintUi.tr("qz_architect.management.close"), theme, close));
        SceneNode body = BlueprintUi.column(6)
            .add(entry(context, style, "blueprints", placement::openBrowser))
            .add(entry(context, style, "tasks", this::openTasks))
            .add(entry(context, style, "projections", placement::openProjectionConsole))
            .add(entry(context, style, "placement", placement::openPlacement));
        SceneNode root = SceneLayouts.overlay()
            .add(SceneLayouts.frame(title, body,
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

    /**
     * 一个入口是"标题 + 说明"两行的动作，不再是两个语言键拼成的一行文本。
     *
     * <p>层级由 {@link SceneAppearance#action} 表达，换行、字号和点击范围都跟着主题与字体走。</p>
     */
    private static SceneNode entry(ScenePageContext context, SceneAppearance style,
                                   String key, Runnable action) {
        SceneNode content = BlueprintUi.column(2)
            .add(style.label(() -> BlueprintUi.tr("qz_architect.management." + key), 1f, false))
            .add(style.label(() -> BlueprintUi.tr("qz_architect.management." + key + ".detail"), .82f, true));
        return style.action(() -> BlueprintUi.tr("qz_architect.management." + key), content,
            SceneCommand.of(() -> true, action), SceneAppearance.Role.GHOST, () -> Boolean.FALSE);
    }
}
