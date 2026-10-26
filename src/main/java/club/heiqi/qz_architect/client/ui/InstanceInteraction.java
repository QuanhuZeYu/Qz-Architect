package club.heiqi.qz_architect.client.ui;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ToolController;
import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

/** 页面只持有交互状态；复原作业归服务器，关闭页面不发送停止命令。 */
final class InstanceInteraction implements AutoCloseable {
    final UUID id;
    final Signal<InstanceFacts> facts;
    final Signal<SingleplayerSession.RestoreStatus> restore;
    final Signal<Boolean> ready,creative,operating,confirm,removeConfirm;
    final Signal<String> problem,notice;
    private final Signal<String> availability;
    private final ClientRuntime client;
    private final SingleplayerSession session;
    private final World world;
    private final EntityPlayer player;
    private final int dimension;
    private List<InstanceFacts> instanceSnapshot;
    private List<SingleplayerSession.RestoreStatus> restoreSnapshot;
    private boolean closed;

    InstanceInteraction(ScenePageContext page,ClientRuntime client,UUID id){
        this.client=client;this.id=id;
        Minecraft mc=Minecraft.getMinecraft();world=mc.theWorld;player=mc.thePlayer;dimension=player.dimension;session=client.session();
        facts=page.domain().signal(null);restore=page.domain().signal(null);
        ready=page.domain().signal(false);creative=page.domain().signal(false);operating=page.domain().signal(false);
        confirm=page.domain().signal(false);removeConfirm=page.domain().signal(false);
        problem=page.domain().signal("");notice=page.domain().signal("");availability=page.domain().signal("");page.own(this);poll();
    }
    boolean current(){
        Minecraft mc=Minecraft.getMinecraft();
        return !closed&&mc.theWorld==world&&mc.thePlayer==player&&player.dimension==dimension&&client.session()==session&&session!=null&&session.active();
    }
    private static <T> void update(Signal<T> signal,T next){if(!Objects.equals(signal.get(),next))signal.set(next);}
    void poll(){
        if(!current())return;
        boolean nextCreative=player.capabilities.isCreativeMode;
        if(creative.get()!=nextCreative)cancelConfirm();
        update(ready,session.ready());update(creative,nextCreative);update(availability,session.problem());
        List<InstanceFacts> instances=session.instances();
        if(instanceSnapshot!=instances){
            instanceSnapshot=instances;InstanceFacts next=null;
            for(InstanceFacts item:instances)if(item.id.equals(id)&&item.dimension==dimension){next=item;break;}
            InstanceFacts previous=facts.get();
            if(previous==null?next!=null:next==null||previous.revision!=next.revision){facts.set(next);cancelConfirm();}
        }
        List<SingleplayerSession.RestoreStatus> statuses=session.restores();
        if(restoreSnapshot!=statuses){
            restoreSnapshot=statuses;SingleplayerSession.RestoreStatus next=null;
            for(SingleplayerSession.RestoreStatus item:statuses)if(item.instance.equals(id)){next=item;break;}
            if(!same(restore.get(),next)){restore.set(next);cancelConfirm();}
        }
        if(!canStart())update(confirm,false);
        if(!canRemove())update(removeConfirm,false);
    }
    private static boolean same(SingleplayerSession.RestoreStatus a,SingleplayerSession.RestoreStatus b){
        return a==b||a!=null&&b!=null&&a.instance.equals(b.instance)&&a.state.equals(b.state)&&Objects.equals(a.detail,b.detail)&&a.completed==b.completed&&a.total==b.total;
    }
    boolean running(){SingleplayerSession.RestoreStatus status=restore.get();return status!=null&&"RUNNING".equals(status.state);}
    boolean constructionBusy(){
        InstanceFacts item=facts.get();
        return item!=null&&(item.buildOn||item.buildStopping||item.containerLocked||item.scan==InstanceFacts.Scan.RUNNING||item.scan==InstanceFacts.Scan.STOPPING);
    }
    boolean actionable(){return current()&&ready.get()&&facts.get()!=null&&!operating.get();}
    boolean canStart(){InstanceFacts item=facts.get();return actionable()&&creative.get()&&!running()&&!constructionBusy()&&item.contentAvailable();}
    boolean canStop(){return actionable()&&running();}
    boolean canConfigure(){return actionable()&&!running()&&!constructionBusy()&&!confirming();}
    boolean canRemove(){return actionable()&&!running()&&!constructionBusy();}
    boolean confirming(){return confirm.get()||removeConfirm.get();}
    boolean direction(Axis axis,boolean reverse){InstanceFacts item=facts.get();return item!=null&&item.construction.axis==axis&&item.construction.reverse==reverse;}
    String feedback(){
        ToolText.track();availability.get();
        if(!ready.get())return ToolController.sessionProblem(session);
        if(facts.get()==null)return ToolText.text("interaction_removed");
        if(!problem.get().isEmpty())return problem.get();
        if(!facts.get().contentAvailable())return facts.get().contentProblem;
        return creative.get()?"":ToolText.text("restore_creative_required");
    }
    void askRestore(){poll();if(canStart()){cancelConfirm();problem.set("");notice.set("");confirm.set(true);}}
    void askRemove(){poll();if(canRemove()){cancelConfirm();problem.set("");notice.set("");removeConfirm.set(true);}}
    void cancelConfirm(){update(confirm,false);update(removeConfirm,false);}
    void start(){poll();if(confirm.get()&&canStart())submit("restore_submitting","",reply->session.restore(id,reply));}
    void stop(){poll();if(canStop())submit("restore_stopping","",reply->session.stopRestore(id,reply));}
    void remove(){poll();if(removeConfirm.get()&&canRemove())submit("interaction_removing","interaction_remove_done",reply->session.remove(id,reply));}
    void configure(Axis axis,boolean reverse){
        poll();if(!canConfigure()||direction(axis,reverse))return;
        // 方向使用世界轴；其余配置始终从最新服务器事实保留，不以页面默认值覆盖。
        ConstructionConfig previous=facts.get().construction;
        ConstructionConfig next=new ConstructionConfig(axis,reverse,previous.chunkSlices,previous.force,previous.retainConnections);
        submit("order_saving","order_saved",reply->session.configureConstruction(id,next,reply));
    }
    private void submit(String pending,String success,Consumer<Consumer<SingleplayerSession.Outcome<UUID>>> action){
        cancelConfirm();operating.set(true);problem.set("");notice.set(pending);
        Consumer<SingleplayerSession.Outcome<UUID>> reply=result->client.post(()->{
            if(!current())return;
            // 只以服务端快照刷新事实，失败不保留乐观选择；页面或世界失效后丢弃回执。
            operating.set(false);poll();notice.set(result.success()?success:"");
            if(!result.success())problem.set(result.error);
        });
        try{action.accept(reply);}
        catch(IllegalArgumentException|IllegalStateException error){operating.set(false);notice.set("");problem.set(error.getMessage());}
    }
    @Override public void close(){closed=true;}
}
