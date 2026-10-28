package club.heiqi.qz_architect.client.ui;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.space.SpatialTransform.Frame;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 页面只持有交互状态；建造作业归服务器，关闭页面不发送停止命令。 */
final class InstanceInteraction implements AutoCloseable {
    final UUID id;
    final HorizontalFacing forward;
    final PositionDraft position;
    final Signal<InstanceFacts> facts;
    final Signal<SingleplayerSession.RestoreStatus> restore;
    final Signal<Boolean> ready,creative,operating,confirm,removeConfirm;
    final Signal<String> problem,notice;
    final Signal<Frame> transformFrame;
    private final Signal<String> availability;
    private final InstancePort port;
    private final PanelText text;
    private final SingleplayerSession session;
    private final int dimension;
    private List<InstanceFacts> instanceSnapshot;
    private List<SingleplayerSession.RestoreStatus> restoreSnapshot;
    private boolean closed;

    InstanceInteraction(ScenePageContext page,InstancePort port,UUID id,PanelText text){
        this.port=port;this.text=text;this.id=id;forward=port.forward();
        dimension=port.dimension();session=port.session();
        facts=page.domain().signal(null);restore=page.domain().signal(null);
        ready=page.domain().signal(false);creative=page.domain().signal(false);operating=page.domain().signal(false);
        confirm=page.domain().signal(false);removeConfirm=page.domain().signal(false);
        problem=page.domain().signal("");notice=page.domain().signal("");availability=page.domain().signal("");
        transformFrame=page.domain().signal(Frame.WORLD);
        position=new PositionDraft(page,this,text);poll();
    }
    boolean current(){
        return !closed&&port.current()&&session!=null&&session.active();
    }
    void poll(){
        if(!current())return;
        boolean nextCreative=port.creative();
        if(creative.get()!=nextCreative)cancelConfirm();
        ready.set(session.ready());creative.set(nextCreative);availability.set(session.problem());
        List<InstanceFacts> instances=session.instances();
        if(instanceSnapshot!=instances){
            instanceSnapshot=instances;InstanceFacts next=null;
            for(InstanceFacts item:instances)if(item.id.equals(id)&&item.dimension==dimension){next=item;break;}
            InstanceFacts previous=facts.get();
            if(previous==null?next!=null:next==null||previous.revision!=next.revision){facts.set(next);position.synchronize();cancelConfirm();}
        }
        List<SingleplayerSession.RestoreStatus> statuses=session.restores();
        if(restoreSnapshot!=statuses){
            restoreSnapshot=statuses;SingleplayerSession.RestoreStatus next=null;
            for(SingleplayerSession.RestoreStatus item:statuses)if(item.instance.equals(id)){next=item;break;}
            if(!same(restore.get(),next)){restore.set(next);cancelConfirm();}
        }
        if(!canStart())confirm.set(false);
        if(!canRemove())removeConfirm.set(false);
    }
    private static boolean same(SingleplayerSession.RestoreStatus a,SingleplayerSession.RestoreStatus b){
        return a==b||a!=null&&b!=null&&a.instance.equals(b.instance)&&a.state.equals(b.state)&&Objects.equals(a.detail,b.detail)&&a.completed==b.completed&&a.total==b.total;
    }
    boolean running(){SingleplayerSession.RestoreStatus status=restore.get();return status!=null&&"RUNNING".equals(status.state);}
    boolean stopping(){SingleplayerSession.RestoreStatus status=restore.get();return status!=null&&"STOPPING".equals(status.state);}
    boolean constructionBusy(){
        InstanceFacts item=facts.get();
        return stopping()||item!=null&&item.constructionBusy();
    }
    boolean actionable(){return current()&&ready.get()&&facts.get()!=null&&!operating.get();}
    boolean originalOrientation(){InstanceFacts item=facts.get();return item!=null&&item.transform.isTranslation();}
    boolean canStart(){InstanceFacts item=facts.get();return actionable()&&!running()&&!constructionBusy()&&item.contentAvailable();}
    boolean canStop(){return actionable()&&running();}
    boolean canConfigure(){return actionable()&&!running()&&!constructionBusy()&&!confirming();}
    boolean canRemove(){return actionable()&&!running()&&!constructionBusy();}
    boolean confirming(){return confirm.get()||removeConfirm.get();}
    boolean direction(Axis axis,boolean reverse){InstanceFacts item=facts.get();return item!=null&&item.construction.axis==axis&&item.construction.reverse==reverse;}
    String feedback(){
        String unavailable=availability.get();
        if(!ready.get())return !unavailable.isEmpty()?unavailable:text.text(session==null||!session.active()?"disabled":"preparing");
        if(facts.get()==null)return text.text("interaction_removed");
        if(!problem.get().isEmpty())return problem.get();
        if(!facts.get().contentAvailable())return facts.get().contentProblem;
        return "";
    }
    void askRestore(){poll();if(canStart()){cancelConfirm();problem.set("");notice.set("");confirm.set(true);}}
    void askRemove(){poll();if(canRemove()){cancelConfirm();problem.set("");notice.set("");removeConfirm.set(true);}}
    void cancelConfirm(){confirm.set(false);removeConfirm.set(false);}
    void start(){
        poll();if(!confirm.get()||!canStart())return;
        if(creative.get())submit("restore_submitting","",reply->session.restore(id,reply));
        else submit("survival_submitting","",reply->session.build(id,reply));
    }
    void stop(){poll();if(canStop())submit("restore_stopping","",reply->session.stopRestore(id,reply));}
    void remove(){poll();if(removeConfirm.get()&&canRemove())submit("interaction_removing","interaction_remove_done",reply->session.remove(id,reply));}
    boolean canMove(){return canConfigure();}
    boolean canGrab(){return canMove()&&port.canGrab()&&facts.get().contentAvailable();}
    void move(long[] anchor,Consumer<SingleplayerSession.Outcome<UUID>> completed){
        InstanceFacts expected=facts.get();
        poll();if(!canMove()||expected==null){completed.accept(SingleplayerSession.Outcome.failed(text.text("position_locked")));return;}
        submit("position_saving","position_saved",reply->session.transform(id,expected.revision,expected.transform.move(anchor[0],anchor[1],anchor[2]),reply),completed);
    }
    void rotate(Axis axis,int turns){orient(transform->transform.rotate(axis,turns,transformFrame.get()));}
    void mirror(Axis axis){orient(transform->transform.mirror(axis,transformFrame.get()));}
    void resetOrientation(){orient(SpatialTransform::resetOrientation);}
    private void orient(java.util.function.UnaryOperator<SpatialTransform> change){
        poll();if(!canMove())return;
        InstanceFacts expected=facts.get();
        submit("transform_saving","transform_saved",reply->session.transform(id,expected.revision,change.apply(expected.transform),reply));
    }
    void grab(){
        poll();if(!canGrab())return;
        try{port.grab(id,this::current,message->{if(current())problem.set(message);});}
        catch(IllegalArgumentException|IllegalStateException error){problem.set(error.getMessage());}
    }
    void configure(Axis axis,boolean reverse){
        poll();if(!canConfigure()||direction(axis,reverse))return;
        // 方向使用世界轴；其余配置始终从最新服务器事实保留，不以页面默认值覆盖。
        ConstructionConfig previous=facts.get().construction;
        ConstructionConfig next=new ConstructionConfig(axis,reverse,previous.chunkSlices,previous.force,previous.retainConnections);
        submit("order_saving","order_saved",reply->session.configureConstruction(id,next,reply));
    }
    private void submit(String pending,String success,Consumer<Consumer<SingleplayerSession.Outcome<UUID>>> action){
        submit(pending,success,action,result->{});
    }
    private void submit(String pending,String success,Consumer<Consumer<SingleplayerSession.Outcome<UUID>>> action,
            Consumer<SingleplayerSession.Outcome<UUID>> completed){
        cancelConfirm();operating.set(true);problem.set("");notice.set(pending);
        Consumer<SingleplayerSession.Outcome<UUID>> reply=result->port.post(()->{
            if(!current())return;
            // 只以服务端快照刷新事实，失败不保留乐观选择；页面或世界失效后丢弃回执。
            operating.set(false);poll();notice.set(result.success()?success:"");
            if(!result.success())problem.set(result.error);
            completed.accept(result);
        });
        try{action.accept(reply);}
        catch(IllegalArgumentException|IllegalStateException error){operating.set(false);notice.set("");problem.set(error.getMessage());completed.accept(SingleplayerSession.Outcome.failed(error.getMessage()));}
    }
    @Override public void close(){closed=true;}
}
