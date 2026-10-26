package club.heiqi.qz_architect.client.ui;

import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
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
            ui.label(identity,"instance",false,instance,modelDimension());
            ui.text(identity,()->{InstanceFacts f=model.facts.get();return f==null?"":ToolText.trackedText("anchor",f.transform.anchor(Axis.X),f.transform.anchor(Axis.Y),f.transform.anchor(Axis.Z));},false);
            ui.text(identity,()->{InstanceFacts f=model.facts.get();return f==null?"":ToolText.trackedText("size",f.sizeX,f.sizeY,f.sizeZ);},false);
            SceneNode creative=ui.card(body);ui.heading(creative,"restore_title");ui.label(creative,"restore_warning",false);
            ui.label(creative,"restore_close_hint",true);
            SceneNode survival=ui.card(body);ui.heading(survival,"survival_title");
            ui.label(survival,"survival_storage",false);ui.label(survival,"survival_build",true);
            SceneNode footer=ui.footer(panel);
            // 状态长文可滚动，开始和停止始终留在页脚，避免失败详情挤掉主操作。
            SceneNode feedback=PanelStyle.column().scrollable(true).clip(true);footer.add(feedback);
            feedback.bind(NodeBinding.value(()->Math.max(1,Math.min(PanelStyle.em(page)*9,page.viewportHeight().get()/3)),
                (node,height)->node.size(Size.fill(1),Size.natural().bounds(0,height))));
            ui.text(feedback,()->{String key=model.notice.get();return key.isEmpty()?"":ToolText.trackedText(key);},false);
            ui.text(feedback,()->{SingleplayerSession.RestoreStatus status=model.restore.get();return status==null?ToolText.trackedText("restore_idle"):ToolText.trackedText("state_"+status.state.toLowerCase(Locale.ROOT));},false);
            ui.text(feedback,()->{SingleplayerSession.RestoreStatus status=model.restore.get();return status==null?"":ToolText.trackedText("restore_progress",status.completed,status.total);},false);
            ui.text(feedback,()->{SingleplayerSession.RestoreStatus status=model.restore.get();return status==null?"":status.detail;},true);
            ui.text(feedback,model::feedback,false);
            SceneNode confirmation=PanelStyle.column();footer.add(confirmation);
            confirmation.bind(NodeBinding.value(model.confirm,SceneNode::visible));
            ui.label(confirmation,"restore_confirm_hint",false,instance);
            SceneNode confirmActions=PanelStyle.row(confirmation);
            button(PanelStyle.cell(confirmActions),"restore_confirm",PanelStyle.ActionStyle.DANGER,()->model.confirm.get()&&model.canStart(),model::start);
            button(PanelStyle.cell(confirmActions),"cancel",PanelStyle.ActionStyle.STANDARD,()->model.confirm.get()&&!model.operating.get(),model::cancelConfirm);
            SceneNode actions=PanelStyle.row(footer);
            button(PanelStyle.cell(actions),"restore_start",PanelStyle.ActionStyle.PRIMARY,()->!model.confirm.get()&&model.canStart(),model::askRestore);
            button(PanelStyle.cell(actions),"restore_stop",PanelStyle.ActionStyle.STANDARD,model::canStop,model::stop);
            page.mountOwned(PanelStyle.frame(page,panel,false,94,48));poll();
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
