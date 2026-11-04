package club.heiqi.qz_architect.client.ui;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneControlMetrics;
import club.heiqi.uilib.ui.scene.control.SceneDensity;
import club.heiqi.uilib.ui.scene.control.SceneField;
import club.heiqi.uilib.ui.scene.control.SceneIconButton;
import club.heiqi.uilib.ui.scene.control.SceneLabel;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneTabs;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.motion.EntranceOptions;
import club.heiqi.uilib.ui.scene.motion.SceneMotion;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 页面共用的视觉层级与空间规则；输入、绘制和动效仍由 UILib 标准控件负责。 */
final class PanelStyle {

    enum ActionStyle {
        STANDARD,
        PRIMARY,
        DANGER,
        QUIET
    }

    private final ScenePageContext page;
    private final SceneAppearance appearance;
    private final PanelText text;

    PanelStyle(ScenePageContext page, PanelText text) {
        this.page = page;
        this.text = java.util.Objects.requireNonNull(text);
        page.density(() -> SceneDensity.COMPACT);
        appearance = new SceneAppearance(page, page.theme());
    }

    static SceneNode column() {
        return new SceneNode().size(Size.fill(1), Size.natural())
            .gap(6);
    }

    // 普通行通过节点 axis 动态换轴，复用同一组子节点。
    static SceneNode row(int gap) {
        return column().axis(SceneNode.Axis.ROW)
            .gap(gap);
    }

    static SceneNode row(SceneNode parent) {
        SceneNode node = row(8);
        parent.add(node);
        return node;
    }

    static SceneNode cell(SceneNode parent) {
        return cell(parent, 1);
    }

    static SceneNode cell(SceneNode parent, int weight) {
        SceneNode node = column().size(
            Size.fill(weight)
                .bounds(1, Integer.MAX_VALUE),
            Size.natural());
        parent.add(node);
        return node;
    }

    static SceneNode full(SceneNode node) {
        return node.size(node.width(), Size.fill(1));
    }

    static int em(ScenePageContext page) {
        return Math.max(
            1,
            Math.round(
                page.theme()
                    .get().textStyle.logicalEm));
    }

    // 宿主尺寸为 framebuffer 像素；安全边距同时跟随窗口和字号，所有页面共用同一内容宽度。
    private static int inset(ScenePageContext page, int available, int percent) {
        return Math.min(available / 4, Math.max(Math.max(8, em(page) * 3 / 4), available * percent / 100));
    }

    static boolean shortViewport(ScenePageContext page) {
        return page.viewportHeight()
            .get() < em(page) * 48;
    }

    static int panelWidth(ScenePageContext page) {
        int width = page.viewportWidth()
            .get();
        return Math.max(1, width - 2 * inset(page, width, 2));
    }

    private static int panelHeight(ScenePageContext page) {
        int height = page.viewportHeight()
            .get();
        return Math.max(1, height - 2 * inset(page, height, 3));
    }

    private SceneNode pane(SceneNode content) {
        return PanelSurface.create(page, content, appearance.colors, SceneControlMetrics.Kind.CARD, 0xC0);
    }

    SceneNode workspace(SceneNode content) {
        return full(pane(content));
    }

    <K> SceneNode pages(ReadableSignal<List<SceneTabs.Tab<K>>> tabs, ReadableSignal<K> selected, Consumer<K> change) {
        return SceneTabs
            .create(page, tabs, selected, change, new SceneTabs.Options().variant(SceneTabs.Variant.SEGMENTED))
            .node();
    }

    /** 正常窗口固定操作栏；极短窗口保留可工作的正文高度，整页滚动保证所有操作可达。 */
    static SceneNode frame(ScenePageContext page, SceneNode content) {
        return frame(page, content, () -> false);
    }

    static SceneNode frame(ScenePageContext page, SceneNode content, ReadableSignal<Boolean> naturalHeight) {
        content.bind(
            NodeBinding.value(
                () -> {
                    int height = Math.max(em(page) * 26, panelHeight(page) - 2);
                    // 材料区的工具栏与最小表格预算共同参与自然测量，超出窗口时交给既有整页滚动。
                    return naturalHeight.get() ? Size.natural().bounds(height, Integer.MAX_VALUE) : Size.fixed(height);
                },
                (node, height) -> node.size(Size.fill(1), height)));
        SceneAppearance appearance = new SceneAppearance(page, page.theme());
        // 透明度由表面颜色表达，文字、图标和控件反馈沿用各自的绘制语义。
        SceneNode surface = PanelSurface.create(page, content, appearance.colors, SceneControlMetrics.Kind.PANEL, 0xF8)
            .padding(1)
            .own(appearance.scope);
        SceneNode viewport = SceneScrollArea.create(page, surface)
            .node();
        viewport.bind(
            NodeBinding.value(() -> panelWidth(page), (node, width) -> node.size(Size.fixed(width), node.height())));
        viewport.bind(
            NodeBinding.value(() -> panelHeight(page), (node, height) -> node.size(node.width(), Size.fixed(height))));
        viewport.bind(
            SceneMotion.enter(
                () -> new EntranceOptions(
                    page.theme()
                        .get().spatialMotion,
                    page.theme()
                        .get().feedbackMotion,
                    0,
                    em(page))));
        return full(column()).gap(0)
            .add(SceneLayouts.center(viewport));
    }

    static String shortId(UUID id) {
        String value = id.toString();
        return value.substring(0, 8) + "…" + value.substring(value.length() - 4);
    }

    // 主背景统一由 frame 负责；内部 pane 在同一表面上叠加轻量分区。
    void surface(SceneNode node) {
        own(node).gap(0);
    }

    SceneNode own(SceneNode node) {
        return node.own(appearance.scope);
    }

    private SceneNode attach(SceneNode parent, SceneNode node) {
        parent.add(node);
        return node;
    }

    private SceneNode nonempty(SceneNode node, ReadableSignal<String> text) {
        return node.bind(
            NodeBinding.value(
                () -> !text.get()
                    .isEmpty(),
                SceneNode::visible));
    }

    SceneNode text(SceneNode parent, ReadableSignal<String> text, boolean muted) {
        return attach(parent, nonempty(appearance.label(text, muted ? .9f : 1, muted), text));
    }

    SceneNode text(SceneNode parent, String text, boolean muted) {
        return text(parent, () -> text, muted);
    }

    SceneNode ellipsis(SceneNode parent, ReadableSignal<String> text, boolean muted) {
        return attach(parent, nonempty(appearance.ellipsis(text, muted ? .9f : 1, muted), text));
    }

    SceneNode label(SceneNode parent, String key, boolean muted, Object... args) {
        return text(parent, () -> text.text(key, args), muted);
    }

    SceneNode heading(SceneNode parent, String key) {
        return attach(parent, appearance.label(() -> text.text(key), 1.1f, false));
    }

    SceneNode card(SceneNode parent) {
        SceneNode content = column()
            .bind(NodeBinding.value(() -> Math.max(6, em(page) * 3 / 4), SceneNode::padding))
            .bind(NodeBinding.value(() -> Math.max(6, em(page) / 2), SceneNode::gap));
        attach(parent, pane(content));
        return content;
    }

    SceneNode button(SceneNode parent, ReadableSignal<String> text, ActionStyle style, SceneCommand command) {
        SceneNode node;
        if (style == ActionStyle.DANGER) {
            SceneNode content = SceneLabel.create(
                page,
                text,
                () -> appearance.colors.get()
                    .theme(1, appearance.colors.get().error, 0));
            node = appearance.action(text, content, command, SceneAppearance.Role.OUTLINE, () -> false);
        } else node = appearance.action(
            text,
            (SceneIconButton.Symbol) null,
            command,
            style == ActionStyle.PRIMARY ? SceneAppearance.Role.PRIMARY
                : style == ActionStyle.QUIET ? SceneAppearance.Role.GHOST : SceneAppearance.Role.OUTLINE);
        return attach(parent, node);
    }

    SceneNode retainedButton(SceneNode parent, ReadableSignal<String> label, ActionStyle style,
        ReadableSignal<Boolean> present, SceneCommand command) {
        return attach(
            parent,
            appearance
                .action(
                    label,
                    (SceneIconButton.Symbol) null,
                    command::tryExecute,
                    style == ActionStyle.PRIMARY ? SceneAppearance.Role.PRIMARY : SceneAppearance.Role.OUTLINE)
                .bind(NodeBinding.value(present, SceneNode::enabled)));
    }

    SceneNode choice(SceneNode parent, ReadableSignal<String> label, ReadableSignal<Boolean> selected,
        SceneCommand command) {
        return entry(parent, label, appearance.label(label, 1, false), selected, command);
    }

    SceneNode entry(SceneNode parent, ReadableSignal<String> name, SceneNode content, ReadableSignal<Boolean> selected,
        SceneCommand command) {
        return attach(parent, appearance.action(name, content, command, SceneAppearance.Role.ENTRY, selected));
    }

    /** 连续操作保持条目焦点；临时忙碌只影响命令资格，条目消失才结束节点交互资格。 */
    SceneNode retainedAction(SceneNode parent, ReadableSignal<String> name, SceneNode content,
        ReadableSignal<Boolean> present, SceneCommand command) {
        return retainedAction(parent, name, content, present, command, SceneAppearance.Role.ENTRY);
    }

    SceneNode retainedAction(SceneNode parent, ReadableSignal<String> name, SceneNode content,
        ReadableSignal<Boolean> present, SceneCommand command, SceneAppearance.Role role) {
        return attach(
            parent,
            appearance.action(name, content, command::tryExecute, role, () -> false)
                .bind(NodeBinding.value(present, SceneNode::enabled)));
    }

    SceneNode tabs(SceneNode parent) {
        SceneNode tabs = SceneLayouts.wrap(4)
            .size(Size.natural(), Size.natural())
            .padding(4);
        attach(parent, pane(tabs).size(Size.natural(), Size.natural()));
        return tabs;
    }

    /** 操作按实际文字宽度换行，随翻译、字号与可用空间调整。 */
    SceneNode actions(SceneNode parent) {
        return attach(parent, SceneLayouts.wrap(8));
    }

    SceneNode section(SceneNode parent, String title, String description) {
        SceneNode section = column().bind(NodeBinding.value(() -> Math.max(8, em(page) * 3 / 4), SceneNode::gap));
        parent.add(section);
        heading(section, title);
        if (description != null) label(section, description, true);
        return section;
    }

    void header(SceneNode panel, String titleKey, String hintKey, Runnable close) {
        SceneNode header = column().gap(4)
            .bind(NodeBinding.value(() -> shortViewport(page) ? 6 : Math.max(6, em(page) * 3 / 4), SceneNode::padding));
        panel.add(header);
        SceneNode top = row(header), titles = cell(top);
        attach(titles, appearance.label(() -> text.text(titleKey), 1.35f, false));
        SceneNode closeButton = appearance.action(
            () -> text.text("close"),
            appearance.icon(SceneIconButton.Symbol.CLOSE),
            close,
            SceneAppearance.Role.GHOST,
            () -> false);
        closeButton
            .bind(NodeBinding.value(() -> em(page) * 2, (node, size) -> node.size(Size.fixed(size), Size.fixed(size))));
        top.add(closeButton);
        text(header, () -> text.text(hintKey), true)
            .bind(NodeBinding.value(() -> !shortViewport(page), SceneNode::visible));
        panel.add(appearance.line());
    }

    SceneNode scroll(SceneNode parent) {
        SceneNode content = column().bind(NodeBinding.value(() -> Math.max(6, em(page) * 3 / 4), SceneNode::padding));
        attach(
            parent,
            SceneScrollArea.create(page, content)
                .node());
        return content;
    }

    SceneNode footer(SceneNode parent) {
        SceneNode footer = column().bind(NodeBinding.value(() -> Math.max(6, em(page) * 3 / 4), SceneNode::padding));
        footer.add(appearance.line());
        return attach(parent, footer);
    }

    static String error(SceneEditState state) {
        String error = state.snapshot()
            .get().error;
        return error == null ? "" : error;
    }

    SceneNode field(SceneEditState state, ReadableSignal<SceneField.Labels> labels, ReadableSignal<Boolean> readonly,
        Consumer<SceneEditState.Submission> submit) {
        SceneNode editor = SceneTextField.create(
            page,
            state,
            () -> appearance.colors.get()
                .editorTheme(),
            readonly,
            submit,
            SceneTextField.SubmitPolicy.INPUT)
            .size(Size.fill(1), Size.natural());
        return SceneField
            .create(page, page.theme(), labels, new SceneField.Content(appearance.field(editor), editor, null))
            .size(Size.fill(1), Size.natural());
    }
}
