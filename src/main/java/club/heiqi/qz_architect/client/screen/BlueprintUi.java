package club.heiqi.qz_architect.client.screen;

import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;

import club.heiqi.uilib.ui.reactive.Effect;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneTooltip;
import club.heiqi.uilib.ui.scene.input.SceneEventType;
import club.heiqi.uilib.ui.scene.input.SceneInteractionState;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.MountHandle;
import club.heiqi.uilib.ui.scene.runtime.SceneRuntime;
import club.heiqi.uilib.ui.scene.theme.SceneSurfaceBinder;
import club.heiqi.uilib.ui.scene.theme.SceneTheme;
import club.heiqi.uilib.ui.scene.theme.SceneThemes;

/**
 * 蓝图三个界面（档案 / 命名 / 放置）共用的 UI 套件。
 *
 * <h3>颜色唯一来源 = UILib 主题</h3>
 * <p>本仓不自建色板常量类。<b>有角色语义的</b>颜色经 {@link SceneThemes} 的只读信号取用，因此「改一次主题，
 * 三处界面同步变化」，且主题切换（含 {@code general.backdropQuality} 档位切换）只重派生色值、
 * 不重建节点。静态取色（构造期读一次主题值）是动态化红线，故返回信号而非 {@code int}。</p>
 *
 * <p><b>例外是元素级轻量槽</b>（第 82 路 F82-9 指出「一律」与同文件的 {@code SCRIM} 常量冲突）：
 * 全屏压暗层这类装饰性元素按库内契约保持手写常量（见下方 {@code SCRIM} 的注释），它们不随主题角色变化。
 * 判据是「这个颜色有没有角色语义」——有角色就取主题信号，纯装饰才允许常量。</p>
 *
 * <h3>表面写入权</h3>
 * <p>有角色语义的表面（面板页、分组卡、读数卡、状态卡）整段交给 {@link SceneSurfaceBinder}——
 * 它是 background / border / borderWidth / cornerRadius / surfaceElevation / backdrop 的唯一
 * 写入者，绑定后调用方不得再写这些属性，故 {@link #bindSurface} 之后必须删掉对这些属性的静态赋值。
 * 装饰性元素级槽（全屏压暗层、1px 分隔线、强调条）按库内契约属「元素级轻量槽」，保持手写、
 * 仅由主题色信号驱动；两类节点各自只走一条路径，不混用。</p>
 *
 * <h3>为什么这里集中放文本与度量工厂</h3>
 * <p>三个界面原先各自抄了一份 {@code text()/rule()/abbreviate()}，改一处口径要改三处；
 * 收敛到本类后，「不可命中的文本叶」这一约定只有一处实现。</p>
 */
final class BlueprintUi {

    /** 恒启用信号：常量，不被任何写入方修改；用于无禁用态的静态表面与按钮。 */
    static final ReadableSignal<Boolean> ALWAYS_ENABLED = Signal.create(Boolean.TRUE);

    /**
     * 全屏压暗层色。
     *
     * <p>不交绑定器：{@code SceneSurfaceBinder} 的接管语义只覆盖控件级表面，库内文档把
     * scrim 明确列为元素级轻量槽。压暗程度属界面级观感常量，不随主题角色变化。</p>
     */
    static final int SCRIM = 0x6603070A;

    private BlueprintUi() {
    }

    /**
     * 把节点表面整段交给主题绑定器。
     *
     * <p><b>调用后该节点不得再写</b> {@code setBackgroundColor/setBorderColor/setBorderWidth/
     * setCornerRadius/setBackdrop/__setSurfaceElevation}——绑定器对这些属性行使独占写入，
     * 重复写会让主题切换被覆盖或交互态取值反复。</p>
     *
     * @param rt   场景运行时
     * @param node 承载表面的节点
     * @param role 材质角色（面板 / 分组 / 输入 / 浮层 …）
     */
    static void bindSurface(SceneRuntime rt, SceneNode node, SceneTheme.Role role) {
        SceneSurfaceBinder.bind(
            rt, node, SceneThemes.surface(rt, role), ALWAYS_ENABLED, interactionOf(rt, node));
    }

    /**
     * 取节点交互状态并<b>先声明后使用</b>。
     *
     * <p>{@code SceneInteractionState} 的 {@code hovered()/pressed()/focused()} 必须先在 Router
     * 写入之前登记，否则读取恒为 FALSE——这是库契约里最容易静默漂移的一条。</p>
     */
    static SceneInteractionState interactionOf(SceneRuntime rt, SceneNode node) {
        SceneInteractionState interaction = rt.interactionState(node);
        interaction.hovered();
        interaction.pressed();
        interaction.focused();
        return interaction;
    }

    /**
     * 行内次级交互单元：挂载后截断 CLICK 冒泡。
     *
     * <p>CLICK 由 Router 合成后沿祖先链冒泡，而承载「选中该行」的容器根（{@code SceneButtonPrimitive}）
     * 就在链上——行内控件不止冒泡的话，一次点击既触发自身动作、又选中整行，下游会在下一帧把「选中」
     * 消费成「进入放置界面」。库的 {@code SceneButton.Props#stopClickPropagation} 只覆盖按钮族，
     * 复选框等控件仍须显式注册，故把这条约定收敛在这里。本仓已在行内重命名/删除按钮（7ac79be）与
     * 行首批量勾选框上各踩一次，第三个行内控件不该再踩第三次。</p>
     *
     * @param node 行内交互单元的根节点（按钮根 / 复选框根 …）
     */
    static void stopRowClickBubble(SceneRuntime rt, SceneNode node) {
        rt.on(node, SceneEventType.CLICK, (event, context) -> context.stopPropagation());
    }

    /** 在构建作用域内挂载控件工厂产出的节点。 */
    static MountHandle mount(SceneRuntime rt, SceneNode parent, Supplier<SceneNode> factory) {
        return rt.mount(parent, factory);
    }

    /**
     * 挂载控件并挂 hover tooltip。
     *
     * <p>{@code SceneTooltip.attach} 要求当前 {@code Owner} 非空（必须在 mount/portal 的 builder
     * 作用域内），故控件实例的 {@code get()} 也要在这个 builder 里执行——否则浮层 effect 会挂到
     * 错误的 Owner 上，随界面卸载一起泄漏。</p>
     *
     * @param tooltip tooltip 文本信号；null 表示该控件不挂 tooltip
     */
    static MountHandle mountTooltipped(
        SceneRuntime rt, SceneNode parent, Supplier<SceneNode> factory, ReadableSignal<String> tooltip) {
        Objects.requireNonNull(factory, "factory");
        return rt.mount(parent, () -> {
            SceneNode node = factory.get();
            if (tooltip != null) {
                SceneTooltip.attach(rt, SceneTooltip.Props.of(node, tooltip));
            }
            return node;
        });
    }

    /** 不可命中的文本叶，前景色随主题信号重派生。 */
    static SceneNode text(SceneRuntime rt, String value, ReadableSignal<Integer> color) {
        SceneNode node = new SceneNode();
        node.setText(value == null ? "" : value);
        node.setHitTestable(false);
        rt.bind(color, node::setTextColor);
        return node;
    }

    /** 带字号与固定行高的不可命中文本叶（行高由调用方给，保证多行区块高度稳定）。 */
    static SceneNode text(
        SceneRuntime rt, String value, ReadableSignal<Integer> color, int fontSize, int preferredHeight) {
        SceneNode node = text(rt, value, color);
        node.setFontSize(fontSize);
        node.setPreferredHeight(preferredHeight);
        return node;
    }

    /** 文本内容与前景色都随信号重派生的不可命中文本叶。 */
    static SceneNode boundText(
        SceneRuntime rt,
        ReadableSignal<String> value,
        ReadableSignal<Integer> color,
        int fontSize,
        int preferredHeight) {
        SceneNode node = text(rt, "", color, fontSize, preferredHeight);
        rt.bind(value, node::setText);
        return node;
    }

    /** 1px 分隔线/强调条：元素级装饰槽，不交绑定器，颜色随主题信号。 */
    static SceneNode rule(SceneRuntime rt, ReadableSignal<Integer> color) {
        SceneNode node = new SceneNode();
        node.setPreferredHeight(1);
        node.setHitTestable(false);
        rt.bind(color, node::setBackgroundColor);
        return node;
    }

    /**
     * 单行省略绑定：按容器实测宽写 {@code maxTextWidth}。
     *
     * <p>不写死宽度或字号——宽度由布局纪元驱动重派生，字号变化经同一纪元跟进。容器必须是
     * 「宽由布局决定、不由内容反推」的节点（固定占比列、钉宽列），否则会形成度量回环。</p>
     *
     * @param container 提供可用宽的容器（其 cached layout 宽 = 子文本可用宽）
     * @param targets   需要单行省略的文本节点
     */
    static void bindEllipsis(SceneRuntime rt, SceneNode container, final SceneNode... targets) {
        for (SceneNode target : targets) {
            target.setMaxLines(1);
            target.setEllipsis(true);
        }
        rt.bind(rt.layoutDoneSignal(), epoch -> Effect.untrack(() -> {
            Object cached = container.getCachedLayout();
            if (!(cached instanceof LayoutBox)) {
                return;
            }
            int width = Math.max(1, ((LayoutBox) cached).getWidth());
            for (SceneNode target : targets) {
                target.setMaxTextWidth(width);
            }
        }));
    }

    /** 多行文本按布局确定的容器宽折行，高度由字体度量决定。 */
    static void bindWrapping(SceneRuntime rt, SceneNode container, SceneNode text) {
        rt.bind(rt.layoutDoneSignal(), epoch -> Effect.untrack(() -> {
            Object cached = container.getCachedLayout();
            if (cached instanceof LayoutBox) {
                text.setMaxTextWidth(Math.max(1, ((LayoutBox) cached).getWidth()));
            }
        }));
    }

    /**
     * 钉控件外宽：构建期先给定值（父 ROW 首帧即可先验），此后只随「生效字号」变化重派生。
     *
     * <p>同一字号下不做度量、不写属性——布局纪元变化零成本。</p>
     */
    static void bindPinnedWidth(SceneRuntime rt, SceneNode node, String label) {
        final int[] appliedFontSize = { -1 };
        final Runnable apply = () -> {
            int fontSize = node.effectiveFontSize();
            if (fontSize == appliedFontSize[0]) {
                return;
            }
            appliedFontSize[0] = fontSize;
            int textWidth = rt.measureTextWidth(label == null ? "" : label, fontSize);
            node.setPreferredWidth(Math.max(1, textWidth + node.getPaddingLeft() + node.getPaddingRight()));
        };
        apply.run();
        rt.bind(rt.layoutDoneSignal(), epoch -> Effect.untrack(apply));
    }

    /** 区间夹取。 */
    static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    /** 按码点数截断，超出时补省略号；中英文混排不会切坏代理对。 */
    static String abbreviate(String value, int maxCodePoints) {
        if (value == null || value.codePointCount(0, value.length()) <= maxCodePoints) {
            return value;
        }
        int end = value.offsetByCodePoints(0, maxCodePoints - 3);
        return value.substring(0, end) + "...";
    }

    /** 人类可读字节数（二进制单位）。 */
    static String formatBytes(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.2f MiB", Double.valueOf(bytes / (1024.0D * 1024.0D)));
        }
        if (bytes >= 1024L) {
            return String.format(Locale.ROOT, "%.1f KiB", Double.valueOf(bytes / 1024.0D));
        }
        return bytes + " B";
    }
}
