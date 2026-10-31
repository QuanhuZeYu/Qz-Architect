package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.space.SpatialTransform.Frame;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneRadioGroup;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 旋转与镜像共用紧凑工作面；标准动作负责焦点与反馈，服务端成功后更新朝向。 */
final class OrientationEditor {

    final SceneNode node;

    OrientationEditor(ScenePageContext page, PanelStyle ui, InstanceInteraction model, PanelText text) {
        SceneAppearance appearance = new SceneAppearance(page, page.theme());
        node = PanelStyle.column()
            .own(appearance.scope);
        SceneNode body = ui.card(node);
        body.bind(NodeBinding.value(() -> Math.max(8, PanelStyle.em(page)), SceneNode::padding));
        body.bind(NodeBinding.value(() -> Math.max(8, PanelStyle.em(page)), SceneNode::gap));
        SceneNode heading = SceneLayouts.wrap(8);
        body.add(heading);
        ui.heading(heading, "transform_title");
        ui.button(
            heading,
            () -> text.text("transform_reset"),
            PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(() -> model.canMove() && !model.originalOrientation(), model::resetOrientation));

        List<SceneRadioGroup.Option<Frame>> frames = Arrays.asList(
            new SceneRadioGroup.Option<>(Frame.WORLD, () -> text.text("transform_frame_world"), model::canMove),
            new SceneRadioGroup.Option<>(Frame.LOCAL, () -> text.text("transform_frame_local"), model::canMove));
        SceneNode choices = SceneRadioGroup
            .create(
                page,
                () -> frames,
                model.transformFrame,
                next -> { if (model.canMove()) model.transformFrame.set(next); },
                new SceneRadioGroup.Options().variant(SceneRadioGroup.Variant.SEGMENTED))
            .node()
            .axis(SceneNode.Axis.ROW)
            .size(Size.natural(), Size.natural());
        body.add(choices);
        ui.text(
            body,
            () -> text.text(
                "transform_frame_" + model.transformFrame.get()
                    .name()
                    .toLowerCase(Locale.ROOT) + "_hint"),
            true);

        SceneNode rotation = PanelStyle.column();
        body.add(rotation);
        ui.heading(rotation, "transform_rotation");
        for (Axis axis : Axis.values()) {
            SceneNode row = PanelStyle.row(6);
            rotation.add(row);
            row.add(
                SceneLayouts.center(appearance.label(axis::name, 1, false))
                    .bind(
                        NodeBinding.value(
                            () -> PanelStyle.em(page) * 2,
                            (item, width) -> item.size(Size.fixed(width), Size.fill(1)))));
            for (int turns : new int[] { -1, 1, 2 }) {
                String angle = turns < 0 ? "−90" : turns == 1 ? "+90" : "180";
                SceneNode label = SceneLayouts.center(appearance.label(() -> angle + "°", 1, false));
                row.add(
                    appearance
                        .action(
                            () -> text.text(
                                "transform_rotate",
                                text.text(
                                    "transform_axis",
                                    text.text(
                                        "transform_frame_" + model.transformFrame.get()
                                            .name()
                                            .toLowerCase(Locale.ROOT)),
                                    axis.name()),
                                angle),
                            label,
                            SceneCommand.of(model::canMove, () -> model.rotate(axis, turns)),
                            SceneAppearance.Role.OUTLINE,
                            () -> false)
                        .size(Size.fill(1), Size.natural()));
            }
        }
        ui.label(rotation, "transform_rotation_hint", true);
        body.add(appearance.line());

        SceneNode reflection = PanelStyle.column();
        body.add(reflection);
        ui.heading(reflection, "transform_mirroring");
        SceneNode mirrors = PanelStyle.row(6);
        reflection.add(mirrors);
        for (Axis axis : Axis.values()) ui
            .button(
                mirrors,
                () -> text.text("transform_mirror", axis.name()),
                PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(model::canMove, () -> model.mirror(axis)))
            .size(Size.fill(1), Size.natural());
        ui.label(reflection, "transform_mirror_hint", true);
        body.add(appearance.line());

        SceneNode orientation = SceneLayouts.wrap(12);
        body.add(orientation);
        ui.label(orientation, "transform_orientation", true);
        for (Axis axis : Axis.values()) ui.text(orientation, () -> mapping(model.facts.get(), axis, text), true);
        ui.label(body, "transform_hint", true);
    }

    private static String mapping(InstanceFacts facts, Axis local, PanelText text) {
        if (facts == null) return "";
        int[] basis = facts.transform.basis();
        for (Axis world : Axis.values()) if (Math.abs(basis[world.ordinal()]) == local.ordinal() + 1) return text
            .text("transform_axis_mapping", local.name(), world.name(), basis[world.ordinal()] > 0 ? "+" : "−");
        throw new IllegalStateException("实例轴映射缺少局部轴：" + local);
    }
}
