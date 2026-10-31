package club.heiqi.qz_architect.client.ui;

import java.util.List;

import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneControl;
import club.heiqi.uilib.ui.scene.control.SceneControlMetrics;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.ChildPlacements;
import club.heiqi.uilib.ui.scene.layout.Constraints;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.layout.MeasuredSize;
import club.heiqi.uilib.ui.scene.layout.SceneChildMeasurer;
import club.heiqi.uilib.ui.scene.layout.SceneFlowLayout;
import club.heiqi.uilib.ui.scene.layout.SceneGeometryView;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.motion.SceneMotion;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.paint.PaintPlanBuilder;
import club.heiqi.uilib.ui.scene.paint.ScenePaintShapes;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;

/** 建筑师共享的半透明装饰；布局、颜色过渡和圆角光栅均复用 UILib。 */
final class PanelSurface implements SceneControl {

    private final ReadableSignal<SceneControlMetrics> metrics;
    private final ReadableSignal<Integer> edge;
    private final List<ReadableSignal<?>> paintDependencies;

    private PanelSurface(ReadableSignal<SceneControlMetrics> metrics, ReadableSignal<Integer> edge) {
        this.metrics = metrics;
        this.edge = edge;
        paintDependencies = java.util.Arrays.asList(metrics, edge);
    }

    static SceneNode create(ScenePageContext page, SceneNode content, ReadableSignal<SceneAppearance.Palette> colors,
        SceneControlMetrics.Kind kind, int opacity) {
        Owner owner = page.scope()
            .child();
        ReadableSignal<SceneControlMetrics> metrics = page.domain()
            .computed(owner, () -> colors.get().source.metrics(kind));
        ReadableSignal<Integer> fill = page.domain()
            .computed(
                owner,
                () -> alpha(
                    kind == SceneControlMetrics.Kind.PANEL ? colors.get().background : colors.get().surface,
                    opacity));
        ReadableSignal<Integer> edge = page.domain()
            .computed(owner, () -> alpha(colors.get().border, 0xB0));
        return new SceneNode().size(Size.fill(1), Size.natural())
            .control(new PanelSurface(metrics, edge))
            .add(content)
            .own(owner)
            .bind(SceneMotion.background(fill, () -> colors.get().source.feedbackMotion));
    }

    private static int alpha(int color, int opacity) {
        return (color & 0x00FFFFFF) | (opacity << 24);
    }

    @Override
    public List<ReadableSignal<?>> paintDependencies(SceneNode node) {
        return paintDependencies;
    }

    @Override
    public MeasuredSize measure(SceneNode node, Constraints limits, SceneTextMeasurer text) {
        return new MeasuredSize(0, 0);
    }

    @Override
    public MeasuredSize measure(SceneNode node, Constraints limits, SceneTextMeasurer text,
        SceneChildMeasurer children) {
        return SceneFlowLayout.measure(node, limits, children);
    }

    @Override
    public ChildPlacements arrange(SceneNode node, LayoutBox box, SceneChildMeasurer children) {
        return SceneFlowLayout.arrange(node, box, children);
    }

    @Override
    public void paint(SceneNode node, SceneGeometryView geometry, PaintPlanBuilder paint) {
        SceneGeometryView.Entry entry = geometry.get(node);
        if (entry == null) return;
        int radius = metrics.get().radius;
        // 圆角填充与独立描边保留中心 alpha；整面实心边框铺底会覆盖中心透明度。
        // 装饰绘制归自身，正文沿用矩形裁剪；子树形状裁剪会增加逐条命令求交成本。
        ScenePaintShapes.rounded(paint, entry.box, entry.clip, node.background(), radius);
        ScenePaintShapes.roundedOutline(paint, entry.box, entry.clip, edge.get(), radius);
    }
}
