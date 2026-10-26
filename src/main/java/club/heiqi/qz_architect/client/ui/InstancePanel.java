package club.heiqi.qz_architect.client.ui;

import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.scene.control.SceneGrid;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.BindingActivation;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 游戏和桌面共用的实例页面声明；宿主只提供身份、权限、调度与离开动作。 */
final class InstancePanel implements AutoCloseable {
    private final PanelStyle ui;
    private final InstanceInteraction model;
    private final PanelText text;
    private final Runnable onLeave;
    private final SceneNode root;
    private boolean closed,closing;

    InstancePanel(ScenePageContext page,InstancePort port,UUID instance,PanelText text,Runnable onLeave){
        this.text=text;this.onLeave=onLeave;ui=new PanelStyle(page,text);model=new InstanceInteraction(page,port,instance,text);
        Owner owner=page.scope().child();
        SceneNode panel=PanelStyle.full(PanelStyle.column());ui.surface(panel);
        ui.header(panel,"interaction","interaction_hint",this::leave);
        SceneNode body=ui.scroll(panel);
        SceneNode identity=ui.card(body);ui.heading(identity,"instance_detail");
        ui.label(identity,"instance",false,PanelStyle.shortId(instance),port.dimension());
        ui.text(identity,()->{InstanceFacts f=model.facts.get();return f==null?"":text.text("anchor",f.transform.anchor(Axis.X),f.transform.anchor(Axis.Y),f.transform.anchor(Axis.Z));},true);
        ui.text(identity,()->{InstanceFacts f=model.facts.get();return f==null?"":text.text("size",f.sizeX,f.sizeY,f.sizeZ);},true);
        SceneNode position=ui.card(body);ui.heading(position,"position_title");ui.label(position,"position_hint",true);
        SceneNode coordinates=SceneGrid.create(page,page.domain().computed(owner,()->new SceneGrid.Policy(PanelStyle.em(page)*15,3,6)));position.add(coordinates);
        for(Axis axis:Axis.values()){
            SceneNode group=PanelStyle.column();coordinates.add(group);
            ui.text(group,axis.name(),true);
            SceneNode steps=PanelStyle.row(group);
            button(steps,"position_minus",PanelStyle.ActionStyle.STANDARD,model::canMove,()->model.nudge(axis,-1));
            SceneNode value=PanelStyle.cell(steps);
            ui.text(value,()->{InstanceFacts f=model.facts.get();return f==null?"—":Long.toString(f.transform.anchor(axis));},false);
            button(steps,"position_plus",PanelStyle.ActionStyle.STANDARD,model::canMove,()->model.nudge(axis,1));
        }
        button(ui.actions(position),"position_grab",PanelStyle.ActionStyle.STANDARD,model::canGrab,model::grab);
        ui.text(position,()->model.running()||model.constructionBusy()?text.text("position_locked"):"",true);
        SceneNode order=ui.card(body);ui.heading(order,"order_title");ui.label(order,"order_world_hint",true);
        SceneNode directions=SceneGrid.create(page,page.domain().computed(owner,()->new SceneGrid.Policy(PanelStyle.em(page)*7,6,4)));order.add(directions);
        for(Axis axis:Axis.values()){
            direction(directions,axis,false);
            direction(directions,axis,true);
        }
        ui.text(order,()->model.running()||model.constructionBusy()?text.text("order_locked"):"",true);
        SceneNode creative=ui.card(body);ui.heading(creative,"restore_title");ui.label(creative,"restore_warning",false);
        ui.label(creative,"restore_close_hint",true);
        SceneNode survival=ui.card(body);ui.heading(survival,"survival_title");ui.label(survival,"survival_unavailable",false);
        ui.label(survival,"survival_storage",true);ui.label(survival,"survival_build",true);
        SceneNode removal=ui.card(body);ui.heading(removal,"interaction_danger");ui.label(removal,"interaction_remove_title",false);
        ui.label(removal,"interaction_remove_hint",true);
        ui.text(removal,()->model.running()||model.constructionBusy()?text.text("interaction_remove_stop_first"):"",false);
        // 移除入口留在独立危险区；确认与取消仍在固定页脚完成。
        SceneNode removalEntry=ui.actions(removal);
        removalEntry.bind(NodeBinding.value(()->!model.confirming(),SceneNode::visible));
        button(removalEntry,"interaction_remove",PanelStyle.ActionStyle.DANGER,model::canRemove,model::askRemove);
        SceneNode footer=ui.footer(panel);
        // 状态与确认说明共同限高；主操作与确认操作留在固定页脚，长错误不会挤掉按钮。
        SceneNode feedback=PanelStyle.column();
        SceneNode feedbackViewport=SceneScrollArea.create(page,feedback).node();footer.add(feedbackViewport);
        feedbackViewport.bind(NodeBinding.value(()->Math.max(1,Math.min(PanelStyle.em(page)*8,page.viewportHeight().get()/3)),
            (node,height)->node.size(Size.fill(1),Size.natural().bounds(0,height))));
        SceneNode status=PanelStyle.column();feedback.add(status);
        status.bind(NodeBinding.value(()->!model.confirming(),SceneNode::visible));
        ui.text(status,()->{String key=model.notice.get();return key.isEmpty()?"":text.text(key);},false);
        ui.text(status,()->{SingleplayerSession.RestoreStatus restore=model.restore.get();return restore==null?text.text("restore_idle"):text.text("state_"+restore.state.toLowerCase(Locale.ROOT));},false);
        ui.text(status,()->{SingleplayerSession.RestoreStatus restore=model.restore.get();return restore==null?"":text.text("restore_progress",restore.completed,restore.total);},false);
        ui.text(status,()->{SingleplayerSession.RestoreStatus restore=model.restore.get();return restore==null?"":restore.detail;},true);
        ui.text(status,model::feedback,false);
        SceneNode restoreExplanation=PanelStyle.column();feedback.add(restoreExplanation);
        restoreExplanation.bind(NodeBinding.value(model.confirm,SceneNode::visible));
        ui.label(restoreExplanation,"restore_confirm_hint",false,PanelStyle.shortId(instance));
        SceneNode removeExplanation=PanelStyle.column();feedback.add(removeExplanation);
        removeExplanation.bind(NodeBinding.value(model.removeConfirm,SceneNode::visible));
        ui.heading(removeExplanation,"interaction_remove_confirm_title");
        ui.label(removeExplanation,"interaction_remove_confirm_hint",false,PanelStyle.shortId(instance));
        SceneNode restoreActions=ui.actions(footer);
        restoreActions.bind(NodeBinding.value(model.confirm,SceneNode::visible));
        button(restoreActions,"cancel",PanelStyle.ActionStyle.STANDARD,()->model.confirm.get()&&!model.operating.get(),model::cancelConfirm);
        button(restoreActions,"restore_confirm",PanelStyle.ActionStyle.DANGER,()->model.confirm.get()&&model.canStart(),model::start);
        SceneNode removeActions=ui.actions(footer);
        removeActions.bind(NodeBinding.value(model.removeConfirm,SceneNode::visible));
        button(removeActions,"cancel",PanelStyle.ActionStyle.STANDARD,()->model.removeConfirm.get()&&!model.operating.get(),model::cancelConfirm);
        button(removeActions,"interaction_remove_confirm",PanelStyle.ActionStyle.DANGER,()->model.removeConfirm.get()&&model.canRemove(),model::remove);
        SceneNode actions=ui.actions(footer);
        actions.bind(NodeBinding.value(()->!model.confirming(),SceneNode::visible));
        button(actions,"restore_start",PanelStyle.ActionStyle.PRIMARY,model::canStart,model::askRestore);
        button(actions,"restore_stop",PanelStyle.ActionStyle.STANDARD,model::canStop,model::stop);
        root=PanelStyle.frame(page,panel,true,94,48).own(owner);
        // 逻辑内容撤下即结束本次交互；不关闭业务会话，也不停止服务端作业。
        root.bind((runtime,node,bindingOwner)->new BindingActivation(){
            @Override public void refresh(){}
            @Override public void close(){InstancePanel.this.close();}
        });
    }
    SceneNode node(){return root;}
    void feedback(String message){model.problem.set(message);}
    private void direction(SceneNode parent,Axis axis,boolean reverse){
        String key="order_"+axis.name().toLowerCase(Locale.ROOT)+(reverse?"_negative":"_positive");
        SceneNode content=PanelStyle.column().size(Size.natural(),Size.natural());ui.label(content,key,false);
        SceneNode option=ui.entry(parent,()->text.text(key),content,()->model.direction(axis,reverse),()->{
            if(!closed&&!closing&&model.canConfigure())model.configure(axis,reverse);
        });
        option.size(Size.natural(),Size.natural());
        option.bind(NodeBinding.value(()->!closed&&!closing&&model.canConfigure(),SceneNode::enabled));
    }
    private void button(SceneNode parent,String key,PanelStyle.ActionStyle style,BooleanSupplier enabled,Runnable action){
        SceneNode node=ui.button(parent,()->text.text(key),style,()->{
            if(closed||closing||!model.current())return;
            if(enabled.getAsBoolean())action.run();
        });
        node.bind(NodeBinding.value(()->!closed&&!closing&&enabled.getAsBoolean(),SceneNode::enabled));
    }
    void poll(){if(closed||closing)return;if(!model.current()){leave();return;}model.poll();}
    private void leave(){
        if(closed||closing)return;closing=true;model.close();onLeave.run();
    }
    @Override public void close(){if(closed)return;closed=true;model.close();}
}
