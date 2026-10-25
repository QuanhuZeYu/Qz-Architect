package club.heiqi.qz_architect.client.hud;

import java.util.function.Function;

import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.screen.BlueprintUi;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneLabel;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.motion.PresenceOptions;
import club.heiqi.uilib.ui.scene.motion.SceneMotion;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** Architect 读数的视觉组合；度量、折行、卡片绘制和动效全部复用 UILib 正式控件。 */
public final class ArchitectHudViews {
    private final ScenePageContext context;
    private final Owner owner;
    private final SceneAppearance appearance;
    private final ReadableSignal<SceneTheme> theme;

    public ArchitectHudViews(ScenePageContext context) {
        this(context, context.scope());
    }

    /** 可重复创建的子内容传入节点持有的 Owner；主题与样式不延长到整个页面。 */
    public ArchitectHudViews(ScenePageContext context, Owner owner) {
        this.context = context;
        this.owner = owner;
        theme = BlueprintUi.theme(context, owner);
        appearance = new SceneAppearance(context, theme);
        appearance.scope.moveTo(owner);
    }

    /** 整份内容的派生与样式归返回节点，沿正式逻辑销毁释放；构造失败也结束子作用域。 */
    public static SceneNode owned(ScenePageContext context, Function<ArchitectHudViews, SceneNode> content) {
        Owner owner = context.scope().child();
        try {
            return content.apply(new ArchitectHudViews(context, owner)).own(owner);
        } catch (RuntimeException | Error failure) {
            try { owner.close(); }
            catch (RuntimeException | Error cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /** 派生缓存随声明所属 Owner 释放，业务或呈现代际不变时不重复本地化。 */
    public <T> ReadableSignal<String> text(ReadableSignal<T> source, ReadableSignal<Long> revision,
            Function<T, String> format) {
        return context.domain().computed(owner, () -> {
            if (revision != null) revision.get();
            String result = format.apply(source == null ? null : source.get());
            return result == null ? "" : result;
        });
    }

    public SceneNode column() {
        return new SceneNode().size(Size.fill(1), Size.natural()).focusable(false)
                .bind(NodeBinding.value(theme, (node, value) -> node.gap(Math.max(1, value.gap / 2))));
    }

    public SceneNode label(ReadableSignal<String> text, float scale, boolean muted) {
        return label(text, scale, colors -> muted ? colors.muted : colors.text);
    }

    public SceneNode label(ReadableSignal<String> text, float scale,
            Function<SceneAppearance.Palette, Integer> color) {
        ReadableSignal<SceneTheme> theme = context.domain().computed(owner, () -> {
            SceneAppearance.Palette colors = appearance.colors.get();
            return colors.theme(scale, color.apply(colors), 0);
        });
        return SceneLabel.create(context, text, theme).size(Size.fill(1), Size.natural()).focusable(false)
                .bind(NodeBinding.value(() -> !text.get().isEmpty(), SceneNode::visible));
    }

    public SceneNode card(SceneNode body) {
        return appearance.card(body).focusable(false)
                .bind(NodeBinding.value(theme, (node, value) -> node.padding(value.padding)))
                .bind(NodeBinding.value(() -> {
                    SceneTheme value = theme.get();
                    return Math.max(1, Math.min(context.viewportWidth().get(), Math.round(value.textStyle.logicalEm * 20)));
                }, (node, width) -> node.size(Size.fixed(width), Size.natural())));
    }

    public SceneNode present(SceneNode card, ReadableSignal<Boolean> visible) {
        ReadableSignal<PresenceOptions> motion = context.domain().computed(owner,
                () -> new PresenceOptions(theme.get().feedbackMotion).budget(1));
        return card.bind(SceneMotion.presence(visible, motion));
    }

    public static boolean enabled() {
        QzArchitectClientConfig.preferenceRevision().get();
        return QzArchitectClientConfig.showCaptureHud();
    }
}
