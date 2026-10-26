package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;

/** 精确草稿与方向移动共用一次提交；服务端成功后才接受坐标，失败保留可修正的输入。 */
final class PositionEditor {
    private final InstanceInteraction model;
    private final PanelText text;
    private final SceneEditState[] coordinates=new SceneEditState[3];
    private final Signal<Long> step;
    private boolean closed;
    final SceneNode node;

    PositionEditor(ScenePageContext page,PanelStyle ui,InstanceInteraction model,PanelText text){
        this.model=model;this.text=text;step=page.domain().signal(1L);
        SceneAppearance appearance=new SceneAppearance(page,page.theme());
        node=PanelStyle.column().gap(12).own(appearance.scope).own(()->closed=true);
        for(Axis axis:Axis.values())coordinates[axis.ordinal()]=new SceneEditState(page.domain(),coordinate(axis));
        SceneNode toolbar=ui.actions(node);ui.label(toolbar,"position_step",true);
        for(long amount:new long[]{1,4,16}){
            SceneNode option=appearance.action(()->text.text("position_step_amount",amount),
                appearance.label(()->text.text("position_step_amount",amount),1,false),()->step.set(amount),
                SceneAppearance.Role.ENTRY,()->step.get()==amount).padding(6)
                .bind(NodeBinding.semantics(()->SceneSemantics.builder(SceneSemantics.Role.BUTTON)
                    .name(text.text("position_step_amount",amount)).selected(step.get()==amount).build()));
            toolbar.add(option);
        }
        SceneNode columns=PanelStyle.row(20);node.add(columns);
        columns.bind(NodeBinding.value(()->PanelStyle.panelWidth(page,94,60)<PanelStyle.em(page)*48?SceneNode.Axis.COLUMN:SceneNode.Axis.ROW,SceneNode::axis));
        SceneNode exact=PanelStyle.cell(columns);ui.heading(exact,"position_exact");
        for(Axis axis:Axis.values()){
            SceneEditState state=coordinates[axis.ordinal()];SceneNode row=PanelStyle.row(4);exact.add(row);
            SceneNode label=appearance.label(axis::name,1,false).size(Size.natural(),Size.natural());
            row.add(SceneLayouts.center(label).bind(NodeBinding.value(()->PanelStyle.em(page)*2,
                (item,size)->item.size(Size.fixed(size),Size.fill(1)))));
            for(int sign:new int[]{-1,1}){
                if(sign>0){
                    SceneNode editor=SceneTextField.create(page,state,()->{
                        SceneAppearance.Palette colors=appearance.colors.get();
                        return colors.editorTheme().withColors(colors.surface,colors.border,colors.hover,colors.selected,colors.muted,
                            colors.surface,colors.muted,colors.primary,colors.onPrimary);
                    },()->!canEdit(),
                        submission->commit(null,0,axis,submission),SceneTextField.SubmitPolicy.CONFIRM)
                        .size(Size.fill(1),Size.natural()).bind(NodeBinding.semantics(()->SceneSemantics.builder().name(text.text("position_coordinate",axis.name())).build()));
                    row.add(appearance.field(editor).size(Size.fill(1),Size.natural()));
                }
                SceneNode symbol=SceneLayouts.center(appearance.label(()->sign>0?"+":"−",1.1f,false)).size(Size.fill(1),Size.fill(1));
                row.add(appearance.action(()->sign>0?"+":"−",symbol,
                    ()->commit(axis,step.get()*sign,null,null),SceneAppearance.Role.OUTLINE,()->false).padding(0)
                    .bind(NodeBinding.semantics(()->SceneSemantics.builder().name(text.text("position_axis_action",axis.name(),sign>0?"+":"−",step.get())).build()))
                    .bind(NodeBinding.value(()->PanelStyle.em(page)*5/2,(item,size)->item.size(Size.fixed(size),Size.fixed(size))))
                    .bind(NodeBinding.value(this::canAdjust,SceneNode::enabled)));
            }
        }
        ui.text(exact,this::problem,true);
        ui.label(exact,"position_exact_hint",true);
        SceneNode actions=ui.actions(exact);
        ui.button(actions,()->text.text("position_apply"),PanelStyle.ActionStyle.PRIMARY,()->commit(null,0,null,null))
            .bind(NodeBinding.value(()->canAdjust()&&dirty(),SceneNode::enabled));
        ui.button(actions,()->text.text("position_discard"),PanelStyle.ActionStyle.QUIET,this::reset)
            .bind(NodeBinding.value(()->canEdit()&&dirty(),SceneNode::enabled));
        SceneNode movement=PanelStyle.cell(columns);ui.heading(movement,"position_planar");
        ui.text(movement,()->text.text("position_reference",text.text("position_"+model.forward.key),model.forward.coordinate()),true);
        ReadableSignal<Boolean> adjustable=this::canAdjust;
        movement.add(PositionPad.create(page,text,model.forward,step,adjustable,(axis,amount)->commit(axis,amount,null,null)));
        ui.label(node,"position_nudge_hint",true);
        ui.text(node,()->model.running()||model.constructionBusy()?text.text("position_locked"):"",true);
        node.bind(NodeBinding.value(model.facts,(item,facts)->{
            if(facts!=null)for(Axis axis:Axis.values())coordinates[axis.ordinal()].synchronizeExternal(Long.toString(facts.transform.anchor(axis)));
        }));
    }
    private boolean canEdit(){return !closed&&model.canMove();}
    private boolean canAdjust(){return canEdit()&&!composing()&&problem().isEmpty();}
    private boolean composing(){for(SceneEditState state:coordinates)if(state.snapshot().get().composing)return true;return false;}
    private String coordinate(Axis axis){InstanceFacts facts=model.facts.get();return facts==null?"":Long.toString(facts.transform.anchor(axis));}
    private boolean dirty(){for(Axis axis:Axis.values())if(!coordinates[axis.ordinal()].text().get().equals(coordinate(axis)))return true;return false;}
    private String problem(){
        for(Axis axis:Axis.values()){
            SceneEditState.Snapshot value=coordinates[axis.ordinal()].snapshot().get();
            if(value.composing)return text.text("composing");
            try{Long.parseLong(value.text.trim());}
            catch(NumberFormatException error){return text.text("position_invalid",axis.name());}
        }
        return "";
    }
    private void reset(){if(!canEdit())return;for(Axis axis:Axis.values())coordinates[axis.ordinal()].reset(coordinate(axis));}
    private void commit(Axis changed,long amount,Axis submittedAxis,SceneEditState.Submission submitted){
        if(!canEdit())return;
        if(composing()||!problem().isEmpty()){
            if(submitted!=null)coordinates[submittedAxis.ordinal()].reject(submitted,problem());
            return;
        }
        long[] target=new long[3];SceneEditState.Submission[] submissions=new SceneEditState.Submission[3];
        for(Axis axis:Axis.values()){
            SceneEditState state=coordinates[axis.ordinal()];target[axis.ordinal()]=Long.parseLong(state.text().get().trim());
            // 非活动的干净坐标由事实同步；编辑后即使改回原值也保持提交回执，否则 active 会挡住外部同步。
            submissions[axis.ordinal()]=axis==submittedAxis?submitted:
                !state.snapshot().get().active&&state.text().get().equals(coordinate(axis))?null:state.request(true);
        }
        try{if(changed!=null)target[changed.ordinal()]=Math.addExact(target[changed.ordinal()],amount);}
        catch(ArithmeticException error){
            SceneEditState.Submission pending=submissions[changed.ordinal()];
            if(pending!=null)coordinates[changed.ordinal()].reject(pending,text.text("overflow"));
            model.problem.set(text.text("overflow"));return;
        }
        model.move(target,result->{
            if(closed)return;
            for(Axis axis:Axis.values()){
                SceneEditState state=coordinates[axis.ordinal()];
                SceneEditState.Submission pending=submissions[axis.ordinal()];
                if(pending==null){if(result.success())state.synchronizeExternal(coordinate(axis));}
                else if(result.success())state.accept(pending,coordinate(axis));
                else state.reject(pending,result.error);
            }
        });
    }
}
