package club.heiqi.qz_architect.client.screen;

import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneIconButton;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 建筑师页面的呈现组合；业务资格和状态仍由各页面拥有，布局与交互交给 UILib。 */
final class ArchitectPageLayout {
    private ArchitectPageLayout() { }

    static int em(SceneAppearance style, float units) {
        return Math.max(1, Math.round(style.colors.get().source.textStyle.logicalEm * units));
    }

    private static int pagePadding(ScenePageContext page, SceneAppearance style) {
        return Math.min(em(style, 1.4f), Math.max(0, page.viewportWidth().get() / 24));
    }

    static int bodyWidth(ScenePageContext page, SceneAppearance style) {
        return Math.max(0, page.viewportWidth().get() - 2 * pagePadding(page, style)
            - 2 * style.colors.get().source.gap);
    }

    static SceneNode themeToggle(SceneAppearance style) {
        return style.action(() -> BlueprintUi.tr("qz_architect.ui.theme"), SceneIconButton.Symbol.THEME,
            BlueprintUi::toggleTheme, SceneAppearance.Role.GHOST);
    }

    static SceneNode heading(ScenePageContext page, SceneAppearance style, ReadableSignal<String> title,
                             ReadableSignal<String> subtitle, SceneNode actions) {
        SceneNode text = BlueprintUi.column(4)
            .add(style.label(() -> BlueprintUi.tr("itemGroup.qz_architect"), .78f, true))
            .add(style.label(title, 1.45f, false))
            .add(style.label(subtitle, .86f, true));
        return SceneLayouts.split(text, actions,
            () -> new SceneLayouts.SplitOptions(em(style, 22), style.colors.get().source.gap));
    }

    /** 自然高内容分组；调用方决定业务内容，卡片沿当前字体与主题度量排列。 */
    static SceneNode section(SceneAppearance style, ReadableSignal<String> title,
                             ReadableSignal<String> description, SceneNode content) {
        SceneNode heading = BlueprintUi.column(4)
            .add(style.label(title, 1f, false))
            .add(style.label(description, .82f, true)
                .bind(NodeBinding.value(() -> !description.get().isEmpty(), SceneNode::visible)));
        SceneNode body = BlueprintUi.column(0).add(heading).add(content)
            .bind(NodeBinding.value(() -> style.colors.get().source.gap, SceneNode::gap));
        return style.card(body)
            .bind(NodeBinding.value(() -> style.colors.get().source.padding, SceneNode::padding));
    }

    static SceneNode frame(ScenePageContext page, SceneAppearance style, SceneNode header,
                           SceneNode body, SceneNode footer) {
        ReadableSignal<club.heiqi.uilib.ui.scene.control.SceneTheme> theme = () -> style.colors.get().source;
        // 小窗口中标题、操作栏独立滚动，正文仍保有视口；不读取布局结果反推尺寸。
        SceneNode top = SceneScrollArea.create(page, header, SceneScrollArea.Options::new, theme).node()
            .bind(NodeBinding.value(() -> Math.max(0, Math.round(page.viewportHeight().get() * .30f)),
                (node, height) -> node.size(Size.fill(1), Size.natural().bounds(0, height))));
        SceneNode bottom = SceneScrollArea.create(page, footer, SceneScrollArea.Options::new, theme).node()
            .bind(NodeBinding.value(() -> Math.max(0, Math.round(page.viewportHeight().get() * .22f)),
                (node, height) -> node.size(Size.fill(1), Size.natural().bounds(0, height))));
        SceneNode framedHeader = BlueprintUi.column(0).add(top).add(style.line())
            .bind(NodeBinding.value(() -> style.colors.get().source.gap, SceneNode::gap));
        SceneNode framedFooter = BlueprintUi.column(0).add(style.line()).add(bottom)
            .bind(NodeBinding.value(() -> style.colors.get().source.gap, SceneNode::gap));
        body.bind(NodeBinding.value(() -> style.colors.get().source.gap, SceneNode::padding));
        return SceneLayouts.frame(framedHeader, body, framedFooter)
            .bind(NodeBinding.value(() -> pagePadding(page, style), SceneNode::padding))
            .bind(NodeBinding.value(style.colors, (node, colors) -> node.background(colors.canvas)));
    }
}
