package club.heiqi.qz_architect.client.ui;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.space.SpatialTransform.Frame;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneRadioGroup;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 旋转与镜像复用实例提交边界；坐标草稿独立，始终围绕已保存的锚点操作。 */
final class OrientationEditor {
    final SceneNode node;

    OrientationEditor(ScenePageContext page,PanelStyle ui,InstanceInteraction model,PanelText text){
        node=PanelStyle.column().gap(12);ui.heading(node,"transform_title");
        ui.label(node,"transform_hint",true);
        List<SceneRadioGroup.Option<Frame>> frames=Arrays.asList(
            new SceneRadioGroup.Option<>(Frame.WORLD,()->text.text("transform_frame_world"),model::canMove),
            new SceneRadioGroup.Option<>(Frame.LOCAL,()->text.text("transform_frame_local"),model::canMove));
        SceneNode choices=SceneRadioGroup.create(page,()->frames,model.transformFrame,
            next->{if(model.canMove())model.transformFrame.set(next);}).node();
        choices.bind(NodeBinding.value(()->PanelStyle.panelWidth(page,94,60)<PanelStyle.em(page)*32?SceneNode.Axis.COLUMN:SceneNode.Axis.ROW,SceneNode::axis));
        node.add(choices);
        ui.text(node,()->text.text("transform_frame_"+model.transformFrame.get().name().toLowerCase(Locale.ROOT)+"_hint"),true);
        ui.label(node,"transform_rotation_hint",true);
        for(Axis axis:Axis.values()){
            SceneNode group=ui.card(node);
            ui.text(group,()->text.text("transform_axis",text.text("transform_frame_"+model.transformFrame.get().name().toLowerCase(Locale.ROOT)),axis.name()),false);
            SceneNode actions=ui.actions(group);
            for(int turns:new int[]{-1,1,2})
                ui.button(actions,()->text.text("transform_rotate",axis.name(),turns>0?"+"+turns*90:Integer.toString(turns*90)),
                    PanelStyle.ActionStyle.STANDARD,SceneCommand.of(model::canMove,()->model.rotate(axis,turns)));
            ui.button(actions,()->text.text("transform_mirror",axis.name()),PanelStyle.ActionStyle.STANDARD,
                SceneCommand.of(model::canMove,()->model.mirror(axis)));
        }
        SceneNode orientation=ui.section(node,"transform_orientation",null);
        for(Axis axis:Axis.values())ui.text(orientation,()->mapping(model.facts.get(),axis,text),true);
        ui.button(ui.actions(orientation),()->text.text("transform_reset"),PanelStyle.ActionStyle.QUIET,
            SceneCommand.of(()->model.canMove()&&!model.originalOrientation(),model::resetOrientation));
    }

    private static String mapping(InstanceFacts facts,Axis local,PanelText text){
        if(facts==null)return "";
        int[] basis=facts.transform.basis();
        for(Axis world:Axis.values())if(Math.abs(basis[world.ordinal()])==local.ordinal()+1)
            return text.text("transform_axis_mapping",local.name(),world.name(),basis[world.ordinal()]>0?"+":"−");
        throw new IllegalStateException("实例轴映射缺少局部轴："+local);
    }
}
