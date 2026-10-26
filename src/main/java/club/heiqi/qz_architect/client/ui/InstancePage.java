package club.heiqi.qz_architect.client.ui;

import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

/** 明确绑定一次点选的实例身份；所有内容和动作使用 UILib 通用控件。 */
final class InstancePage {
    private InstancePage() {}
    static void open(ClientRuntime client,UUID instance){
        Minecraft mc=Minecraft.getMinecraft();if(mc.theWorld==null||mc.thePlayer==null)return;
        GuiScreen origin=mc.currentScreen;World world=mc.theWorld;EntityPlayer player=mc.thePlayer;
        int dimension=player.dimension;SingleplayerSession session=client.session();
        client.enqueueUi(()->{
            if(mc.currentScreen!=origin||mc.theWorld!=world||mc.thePlayer!=player||player.dimension!=dimension||client.session()!=session||session==null||!session.ready())return;
            mc.displayGuiScreen(null);mc.displayGuiScreen(new Screen(client,instance));
        });
    }
    private static final class Screen extends MinecraftSceneScreen {
        private final ClientRuntime client;
        private final Surface[] surface;
        Screen(ClientRuntime client,UUID instance){this(client,instance,new Surface[1]);}
        private Screen(ClientRuntime client,UUID instance,Surface[] surface){
            super(client.uiDomain(),page->surface[0]=new Surface(page,client,instance));this.client=client;this.surface=surface;
        }
        @Override public void updateScreen(){super.updateScreen();client.post(()->{if(surface[0]!=null)surface[0].poll();});}
        @Override public void onGuiClosed(){if(surface[0]!=null)surface[0].close();super.onGuiClosed();}
        @Override public boolean doesGuiPauseGame(){return false;}
        @Override public void drawDefaultBackground(){if(Minecraft.getMinecraft().theWorld==null)super.drawDefaultBackground();}
    }
    private static final class Surface implements AutoCloseable {
        private final ClientRuntime client;
        private final PanelStyle ui;
        private final InstanceInteraction model;
        private boolean closed,closing;
        Surface(ScenePageContext page,ClientRuntime client,UUID instance){
            this.client=client;ui=new PanelStyle(page);model=new InstanceInteraction(page,client,instance);page.own(this);
            SceneNode panel=PanelStyle.full(PanelStyle.column());ui.surface(panel);
            ui.header(panel,"interaction","interaction_hint",this::leave);
            SceneNode body=ui.scroll(panel);
            SceneNode identity=ui.card(body);ui.heading(identity,"instance_detail");
            ui.label(identity,"instance",false,PanelStyle.shortId(instance),modelDimension());
            ui.text(identity,()->{InstanceFacts f=model.facts.get();return f==null?"":ToolText.trackedText("anchor",f.transform.anchor(Axis.X),f.transform.anchor(Axis.Y),f.transform.anchor(Axis.Z));},true);
            ui.text(identity,()->{InstanceFacts f=model.facts.get();return f==null?"":ToolText.trackedText("size",f.sizeX,f.sizeY,f.sizeZ);},true);
            SceneNode order=ui.card(body);ui.heading(order,"order_title");ui.label(order,"order_world_hint",true);
            for(Axis axis:Axis.values()){
                SceneNode axisGroup=PanelStyle.column();order.add(axisGroup);ui.text(axisGroup,axis.name(),false);
                SceneNode options=ui.actions(axisGroup);
                direction(options,axis,false);
                direction(options,axis,true);
            }
            ui.text(order,()->model.running()||model.constructionBusy()?ToolText.trackedText("order_locked"):"",true);
            SceneNode creative=ui.card(body);ui.heading(creative,"restore_title");ui.label(creative,"restore_warning",false);
            ui.label(creative,"restore_close_hint",true);
            SceneNode survival=ui.card(body);ui.heading(survival,"survival_title");ui.label(survival,"survival_unavailable",false);
            ui.label(survival,"survival_storage",true);ui.label(survival,"survival_build",true);
            SceneNode removal=ui.card(body);ui.heading(removal,"interaction_danger");ui.label(removal,"interaction_remove_title",false);
            ui.label(removal,"interaction_remove_hint",true);
            ui.text(removal,()->model.running()||model.constructionBusy()?ToolText.trackedText("interaction_remove_stop_first"):"",false);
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
            ui.text(status,()->{String key=model.notice.get();return key.isEmpty()?"":ToolText.trackedText(key);},false);
            ui.text(status,()->{SingleplayerSession.RestoreStatus restore=model.restore.get();return restore==null?ToolText.trackedText("restore_idle"):ToolText.trackedText("state_"+restore.state.toLowerCase(Locale.ROOT));},false);
            ui.text(status,()->{SingleplayerSession.RestoreStatus restore=model.restore.get();return restore==null?"":ToolText.trackedText("restore_progress",restore.completed,restore.total);},false);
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
            page.mountOwned(PanelStyle.frame(page,panel,true,94,48));poll();
        }
        private void direction(SceneNode parent,Axis axis,boolean reverse){
            String key="order_"+axis.name().toLowerCase(Locale.ROOT)+(reverse?"_negative":"_positive");
            SceneNode content=PanelStyle.column().size(Size.natural(),Size.natural());ui.label(content,key,false);
            SceneNode option=ui.entry(parent,()->ToolText.trackedText(key),content,()->model.direction(axis,reverse),()->{
                if(!closed&&!closing&&model.canConfigure())model.configure(axis,reverse);
            });
            option.size(Size.natural(),Size.natural());
            option.bind(NodeBinding.value(()->!closed&&!closing&&model.canConfigure(),SceneNode::enabled));
        }
        private int modelDimension(){return Minecraft.getMinecraft().thePlayer.dimension;}
        private void button(SceneNode parent,String key,PanelStyle.ActionStyle style,BooleanSupplier enabled,Runnable action){
            SceneNode node=ui.button(parent,()->ToolText.trackedText(key),style,()->{
                if(closed||closing||!model.current())return;
                if(enabled.getAsBoolean())action.run();
            });
            node.bind(NodeBinding.value(()->!closed&&!closing&&enabled.getAsBoolean(),SceneNode::enabled));
        }
        void poll(){if(closed||closing)return;if(!model.current()){leave();return;}model.poll();}
        private void leave(){
            if(closed||closing)return;closing=true;model.close();
            client.enqueueUi(()->{GuiScreen active=Minecraft.getMinecraft().currentScreen;
                if(active instanceof Screen&&((Screen)active).surface[0]==this)Minecraft.getMinecraft().displayGuiScreen(null);
            });
        }
        @Override public void close(){closed=true;model.close();}
    }
}
