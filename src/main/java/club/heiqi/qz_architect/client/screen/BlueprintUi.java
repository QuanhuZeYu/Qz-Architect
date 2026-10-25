package club.heiqi.qz_architect.client.screen;

import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.qz_architect.client.ui.ClientState;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.util.StatCollector;

/** 页面共用的呈现词汇；布局、控件、字体与动效仍由 UILib 的正式能力负责。 */
public final class BlueprintUi {
    private static final ClientState<Boolean> DARK = ClientState.create(Boolean.TRUE);
    private static final ClientState<Long> LANGUAGE = ClientState.create(Long.valueOf(0L));
    private static long revision;

    private BlueprintUi() { }

    public static ReadableSignal<SceneTheme> theme(ScenePageContext page) { return theme(page, page.scope()); }

    /** 动态子内容使用自己的 Owner，卸载时同步释放主题缓存与来源订阅。 */
    public static ReadableSignal<SceneTheme> theme(ScenePageContext page, Owner owner) {
        return page.domain().computed(owner, () -> {
            SceneTheme host = page.theme().get();
            SceneTheme colors = SceneAppearance.theme(DARK.get().booleanValue());
            return host.withColors(colors.panel, colors.button, colors.hover, colors.pressed, colors.focus,
                colors.disabled, colors.disabledText, colors.tooltip, colors.tooltipText)
                .withTextStyle(host.textStyle.withColor(colors.textStyle.color));
        });
    }

    public static SceneAppearance appearance(ScenePageContext page) { return new SceneAppearance(page, theme(page)); }
    public static SceneNode row(int gap) { return SceneAppearance.row(gap); }
    public static SceneNode column(int gap) { return SceneAppearance.column(gap); }

    public static String tr(String key, Object... arguments) {
        LANGUAGE.get();
        return arguments.length == 0 ? StatCollector.translateToLocal(key)
            : StatCollector.translateToLocalFormatted(key, arguments);
    }

    public static void toggleTheme() { DARK.set(Boolean.valueOf(!DARK.get().booleanValue())); }
    public static boolean dark() { return DARK.get().booleanValue(); }

    /** 资源包/语言变化由客户端生命周期边界通知；不逐帧遍历或重建树。 */
    public static void presentationChanged() { LANGUAGE.set(Long.valueOf(++revision)); }

    public static void show(GuiScreen screen) { Minecraft.getMinecraft().displayGuiScreen(screen); }
    public static void close(GuiScreen parent) { show(parent); }
}
