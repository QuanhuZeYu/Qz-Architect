package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.function.BiConsumer;

import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneControl;
import club.heiqi.uilib.ui.scene.control.SceneVector;
import club.heiqi.uilib.ui.scene.geometry.ScenePath;
import club.heiqi.uilib.ui.scene.geometry.SceneStroke;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.ChildPlacements;
import club.heiqi.uilib.ui.scene.layout.Constraints;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.layout.MeasuredSize;
import club.heiqi.uilib.ui.scene.layout.SceneChildMeasurer;
import club.heiqi.uilib.ui.scene.layout.SceneGeometryView;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.paint.PaintPlanBuilder;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;

/**
 * 扇区复用 UILib 矢量动作的命中、主题与动效反馈。
 * 圆盘独立绘制；子树形状裁剪会逐条求交文字与圆角命令，增加帧开销。
 */
final class PositionPad {

    static SceneNode create(ScenePageContext page, PanelText text, HorizontalFacing forward, ReadableSignal<Long> step,
        ReadableSignal<Boolean> enabled, BiConsumer<Axis, Long> move) {
        SceneAppearance appearance = new SceneAppearance(page, page.theme());
        SceneNode root = PanelStyle.row(14)
            .size(Size.natural(), Size.natural())
            .own(appearance.scope);
        ReadableSignal<Integer> diameter = page.domain()
            .computed(
                appearance.scope,
                () -> Math.max(
                    PanelStyle.em(page) * 10,
                    Math.min(PanelStyle.em(page) * 13, PanelStyle.panelWidth(page) - PanelStyle.em(page) * 10)));
        SceneNode disc = SceneLayouts.overlay()
            .bind(NodeBinding.value(diameter, (node, size) -> node.size(Size.fixed(size), Size.fixed(size))));
        ScenePath circle = ScenePath.ellipse(50, 50, 49, 49);
        disc.add(
            SceneVector.create(
                page,
                page.domain()
                    .computed(
                        appearance.scope,
                        () -> new SceneVector.Model(
                            circle,
                            100,
                            100,
                            appearance.colors.get().surface,
                            appearance.colors.get().border,
                            new SceneStroke(.65))))
                .size(Size.fill(1), Size.fill(1)));
        root.add(disc);
        String[] keys = { "front", "right", "back", "left" }, arrows = { "↑", "→", "↓", "←" };
        HorizontalFacing[] directions = { forward, forward.right(), forward.opposite(), forward.right()
            .opposite() };
        double[][] anchors = { { .5, .15 }, { .85, .5 }, { .5, .85 }, { .15, .5 } };
        for (int index = 0; index < keys.length; index++) {
            String key = keys[index], arrow = arrows[index];
            HorizontalFacing direction = directions[index];
            SceneNode labels = SceneLayouts.centeredColumn(() -> 0);
            if (index == 0) {
                labels.add(appearance.label(() -> text.text("position_" + key) + " " + arrow, .9f, false))
                    .add(appearance.label(direction::coordinate, .8f, true));
            } else if (index == 2) {
                labels.add(appearance.label(direction::coordinate, .8f, true))
                    .add(appearance.label(() -> text.text("position_" + key) + " " + arrow, .9f, false));
            } else labels.add(appearance.label(() -> arrow, 1.15f, false))
                .add(appearance.label(() -> text.text("position_" + key), .9f, false))
                .add(appearance.label(direction::coordinate, .8f, true));
            SceneNode slot = new SceneNode().size(Size.fill(1), Size.fill(1))
                .control(new Slot(anchors[index][0], anchors[index][1]))
                .add(labels);
            ScenePath sector = sector(index);
            ReadableSignal<SceneVector.Model> vector = page.domain()
                .computed(
                    appearance.scope,
                    () -> new SceneVector.Model(
                        sector,
                        100,
                        100,
                        appearance.colors.get().background,
                        appearance.colors.get().border,
                        new SceneStroke(.6)));
            disc.add(
                appearance
                    .vectorAction(
                        () -> text.text(
                            "position_direction_action",
                            text.text("position_" + key),
                            text.text("position_" + direction.key),
                            direction.coordinate(),
                            step.get()),
                        vector,
                        SceneCommand.of(enabled, () -> move.accept(direction.axis, step.get() * direction.sign)))
                    .size(Size.fill(1), Size.fill(1)));
            disc.add(slot);
        }
        SceneNode center = SceneLayouts.centeredColumn(() -> 0)
            .add(appearance.label(() -> Long.toString(step.get()), 1.3f, false))
            .add(appearance.label(() -> text.text("position_blocks"), .8f, true));
        disc.add(
            new SceneNode().size(Size.fill(1), Size.fill(1))
                .control(new Slot(.5, .5))
                .add(center));
        SceneNode vertical = PanelStyle.column()
            .gap(8)
            .bind(
                NodeBinding.value(
                    () -> PanelStyle.em(page) * 5,
                    (item, width) -> item.size(Size.fixed(width), Size.natural())));
        root.add(vertical);
        vertical.add(appearance.label(() -> text.text("position_vertical"), .9f, true));
        for (int sign : new int[] { 1, -1 }) {
            String key = sign > 0 ? "up" : "down";
            SceneNode content = SceneLayouts.centeredColumn(() -> 2)
                .size(Size.fill(1), Size.natural())
                .add(appearance.label(() -> sign > 0 ? "↑" : "↓", 1.15f, false))
                .add(appearance.label(() -> text.text("position_" + key), 1, false))
                .add(appearance.label(() -> sign > 0 ? "Y+" : "Y−", .8f, true));
            vertical.add(
                appearance
                    .action(
                        () -> text.text("position_vertical_action", text.text("position_" + key), step.get()),
                        content,
                        () -> { if (enabled.get()) move.accept(Axis.Y, step.get() * sign); },
                        SceneAppearance.Role.OUTLINE,
                        () -> false)
                    .size(Size.fill(1), Size.natural())
                    .bind(NodeBinding.value(enabled, SceneNode::enabled)));
        }
        return root;
    }

    private static ScenePath sector(int index) {
        double start = -Math.PI * 3 / 4 + index * Math.PI / 2 + .012, sweep = Math.PI / 2 - .024, end = start + sweep;
        ScenePath path = ScenePath.builder()
            .arc(50, 50, 49, start, sweep)
            .lineTo(50 + 22 * Math.cos(end), 50 + 22 * Math.sin(end))
            .arc(50, 50, 22, end, -sweep)
            .close()
            .build();
        return path;
    }

    /** 标签与按钮共用分配盒，局部位置由 arrange 返回的子布局表达。 */
    private static final class Slot implements SceneControl {

        private final double x, y;

        Slot(double x, double y) {
            this.x = x;
            this.y = y;
        }

        @Override
        public MeasuredSize measure(SceneNode node, Constraints limits, SceneTextMeasurer text) {
            return new MeasuredSize(0, 0);
        }

        @Override
        public MeasuredSize measure(SceneNode node, Constraints limits, SceneTextMeasurer text,
            SceneChildMeasurer children) {
            return children.measureChild(
                node.children()
                    .get(0),
                limits);
        }

        @Override
        public ChildPlacements arrange(SceneNode node, LayoutBox box, SceneChildMeasurer children) {
            SceneNode child = node.children()
                .get(0);
            MeasuredSize size = children.measureChild(child, new Constraints(box.width, box.height));
            return new ChildPlacements(
                Collections.singletonList(
                    new ChildPlacements.Entry(
                        child,
                        new LayoutBox(
                            (int) Math.round(box.width * x - size.width / 2.0),
                            (int) Math.round(box.height * y - size.height / 2.0),
                            size.width,
                            size.height))));
        }

        @Override
        public void paint(SceneNode node, SceneGeometryView geometry, PaintPlanBuilder paint) {}
    }

    private PositionPad() {}
}
