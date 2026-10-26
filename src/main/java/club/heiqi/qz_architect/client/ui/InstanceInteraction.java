package club.heiqi.qz_architect.client.ui;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ToolController;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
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
    final Signal<Boolean> ready,creative,operating,confirm;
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
        ready=page.domain().signal(false);creative=page.domain().signal(false);operating=page.domain().signal(false);confirm=page.domain().signal(false);
        problem=page.domain().signal("");notice=page.domain().signal("");availability=page.domain().signal("");page.own(this);poll();
    }
    boolean current(){
        Minecraft mc=Minecraft.getMinecraft();
        return !closed&&mc.theWorld==world&&mc.thePlayer==player&&player.dimension==dimension&&client.session()==session&&session!=null&&session.active();
    }
    private static <T> void update(Signal<T> signal,T next){if(!Objects.equals(signal.get(),next))signal.set(next);}
    void poll(){
        if(!current())return;
        update(ready,session.ready());update(creative,player.capabilities.isCreativeMode);update(availability,session.problem());
        List<InstanceFacts> instances=session.instances();
        if(instanceSnapshot!=instances){
            instanceSnapshot=instances;InstanceFacts next=null;
            for(InstanceFacts item:instances)if(item.id.equals(id)&&item.dimension==dimension){next=item;break;}
            InstanceFacts previous=facts.get();
            if(previous==null?next!=null:next==null||previous.revision!=next.revision){facts.set(next);update(confirm,false);}
        }
        List<SingleplayerSession.RestoreStatus> statuses=session.restores();
        if(restoreSnapshot!=statuses){
            restoreSnapshot=statuses;SingleplayerSession.RestoreStatus next=null;
            for(SingleplayerSession.RestoreStatus item:statuses)if(item.instance.equals(id)){next=item;break;}
            if(!same(restore.get(),next)){restore.set(next);update(confirm,false);}
        }
        if(!creative.get()||!ready.get()||running())update(confirm,false);
    }
    private static boolean same(SingleplayerSession.RestoreStatus a,SingleplayerSession.RestoreStatus b){
        return a==b||a!=null&&b!=null&&a.instance.equals(b.instance)&&a.state.equals(b.state)&&Objects.equals(a.detail,b.detail)&&a.completed==b.completed&&a.total==b.total;
    }
    boolean running(){SingleplayerSession.RestoreStatus status=restore.get();return status!=null&&"RUNNING".equals(status.state);}
    boolean actionable(){return current()&&ready.get()&&facts.get()!=null&&!operating.get();}
    boolean canStart(){InstanceFacts item=facts.get();return actionable()&&creative.get()&&!running()&&item.contentAvailable();}
    boolean canStop(){return actionable()&&creative.get()&&running();}
    String feedback(){
        ToolText.track();availability.get();
        if(!ready.get())return ToolController.sessionProblem(session);
        if(facts.get()==null)return ToolText.text("interaction_removed");
        if(!problem.get().isEmpty())return problem.get();
        if(!facts.get().contentAvailable())return facts.get().contentProblem;
        return creative.get()?"":ToolText.text("restore_creative_required");
    }
    void askRestore(){poll();if(canStart()){problem.set("");notice.set("");confirm.set(true);}}
    void cancelConfirm(){update(confirm,false);}
    void start(){poll();if(!confirm.get()||!canStart())return;submit(false);}
    void stop(){poll();if(canStop())submit(true);}
    private void submit(boolean stop){
        confirm.set(false);operating.set(true);problem.set("");notice.set(stop?"restore_stopping":"restore_submitting");
        Consumer<SingleplayerSession.Outcome<UUID>> reply=result->client.post(()->{
            if(!current())return;
            // 成功回执之前服务端已发布作业事实；回执本身不推断完成或取消。
            poll();operating.set(false);notice.set("");
            if(!result.success())problem.set(result.error);
        });
        try{if(stop)session.stopRestore(id,reply);else session.restore(id,reply);}
        catch(IllegalArgumentException|IllegalStateException error){operating.set(false);notice.set("");problem.set(error.getMessage());}
    }
    @Override public void close(){closed=true;}
}
