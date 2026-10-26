package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ToolController;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

/** 捕获页只编辑工具草稿并展示当前作业；关闭释放订阅，草稿与作业继续由工具持有。 */
final class CapturePage {
    private CapturePage() {}
    static void open(ClientRuntime client,ToolController controller){
        Minecraft mc=Minecraft.getMinecraft();if(mc.theWorld==null||mc.thePlayer==null)return;
        GuiScreen origin=mc.currentScreen;World world=mc.theWorld;EntityPlayer player=mc.thePlayer;int dimension=player.dimension;
        SingleplayerSession session=client.session();UUID draft=controller.draftId();
        client.enqueueUi(()->{
            if(mc.currentScreen!=origin||mc.theWorld!=world||mc.thePlayer!=player||player.dimension!=dimension||client.session()!=session||!controller.draftCurrent(draft))return;
            mc.displayGuiScreen(null);mc.displayGuiScreen(new Screen(client,controller));
        });
    }
    private static final class Screen extends MinecraftSceneScreen {
        private final ClientRuntime client;
        private final Surface[] surface;
        Screen(ClientRuntime client,ToolController controller){this(client,controller,new Surface[1]);}
        private Screen(ClientRuntime client,ToolController controller,Surface[] surface){
            super(client.uiDomain(),page->surface[0]=new Surface(page,client,controller));this.client=client;this.surface=surface;
        }
        @Override public void updateScreen(){super.updateScreen();client.post(()->{if(surface[0]!=null)surface[0].poll();});}
        @Override public boolean doesGuiPauseGame(){return false;}
        @Override public void drawDefaultBackground(){if(Minecraft.getMinecraft().theWorld==null)super.drawDefaultBackground();}
    }
    private static final class Surface implements AutoCloseable {
        private final ScenePageContext page;
        private final ClientRuntime client;
        private final ToolController controller;
        private final SingleplayerSession session;
        private final UUID draft;
        private final Signal<Integer> revision;
        private final Signal<String> problem;
        private SingleplayerSession.CaptureStatus capture;
        private boolean ready,closed,closing;
        private String sessionProblem="";
        Surface(ScenePageContext page,ClientRuntime client,ToolController controller){
            this.page=page;this.client=client;this.controller=controller;session=client.session();draft=controller.draftId();
            revision=page.domain().signal(0);problem=page.domain().signal("");ready=session!=null&&session.ready();page.own(this);
            SceneNode panel=PanelStyle.full(PanelStyle.column());PanelStyle.surface(page,panel,PanelStyle.Surface.PANEL);
            ToolText.header(page,panel,"capture","capture_hint",this::leave);
            SceneNode body=PanelStyle.scroll(page,panel);
            CaptureDraftEditor editor=new CaptureDraftEditor(page,controller,()->{revision.get();return current()&&!closing&&ready;},this::leave);body.add(editor.node);
            SceneNode footer=PanelStyle.footer(page,panel);
            // 名称与失败详情长度由输入决定，必须限制结果区，给主操作保留空间。
            SceneNode progress=PanelStyle.column().scrollable(true).clip(true);footer.add(progress);
            progress.bind(NodeBinding.value(()->Math.max(1,Math.min(PanelStyle.em(page)*8,page.viewportHeight().get()/3)),
                (node,height)->node.size(Size.fill(1),Size.natural().bounds(0,height))));
            progress.bind(NodeBinding.repeat(()->Collections.singletonList(revision.get()),key->key,ignored->{SceneNode node=PanelStyle.column();progress(node);return node;}));
            // 主动作留在固定页脚，长进度文本不会把开始与重新捕获推到滚动区之外。
            SceneNode actions=PanelStyle.row(footer);
            button(PanelStyle.cell(actions),"capture_start",PanelStyle.ActionStyle.PRIMARY,()->ready&&editor.ready(),()->{editor.requireReady();problem.set("");controller.captureSelection();});
            button(PanelStyle.cell(actions),"restart",PanelStyle.ActionStyle.STANDARD,this::canRestart,()->{controller.restart();leave();});
            PanelStyle.text(page,footer,"",true).bind(NodeBinding.value(()->{revision.get();ToolText.track();return ready?problem.get():ToolController.sessionProblem(session);},SceneNode::text));
            page.own(controller.observeCapture(()->{if(current())changed();}));
            page.mountOwned(PanelStyle.frame(page,panel,false,55,42));poll();
        }
        private boolean current(){return !closed&&controller.draftCurrent(draft)&&client.session()==session&&(session==null||session.active());}
        private void changed(){if(!closed)revision.set(revision.get()+1);}
        private void leave(){
            if(closing||closed)return;closing=true;changed();
            client.enqueueUi(()->{
                Minecraft mc=Minecraft.getMinecraft();GuiScreen active=mc.currentScreen;
                if(active instanceof Screen&&((Screen)active).surface[0]==this)mc.displayGuiScreen(null);
            });
        }
        private void button(SceneNode parent,String key,PanelStyle.ActionStyle style,BooleanSupplier enabled,Runnable action){
            SceneNode node=SceneButton.create(page,()->ToolText.trackedText(key),()->PanelStyle.theme(page,style,false),()->{
                if(!current()||closing||!enabled.getAsBoolean())return;
                try{action.run();}catch(IllegalArgumentException|IllegalStateException error){problem.set(error.getMessage());changed();}
            });
            node.bind(NodeBinding.value(()->{revision.get();return current()&&!closing&&enabled.getAsBoolean();},SceneNode::enabled));parent.add(node);
        }
        private boolean canRestart(){
            if(controller.captureState()==ToolController.CaptureState.EDITING)return true;
            // 接受回执与首份作业快照之间同样属于运行中，不能遗失当前作业的结果入口。
            return controller.captureState()==ToolController.CaptureState.ACCEPTED&&capture!=null&&(capture.state==CaptureJob.State.COMPLETE||capture.state==CaptureJob.State.CANCELLED||capture.state==CaptureJob.State.FAILED);
        }
        private void progress(SceneNode parent){
            if(capture==null&&controller.captureStatus().isEmpty())return;
            SceneNode card=PanelStyle.card(page,parent);
            if(capture==null){PanelStyle.text(page,card,controller.captureStatus(),false);return;}
            PanelStyle.heading(page,card,capture.name);
            ToolText.label(page,card,"state_"+capture.state.name().toLowerCase(Locale.ROOT),false);
            if(!capture.detail.isEmpty())PanelStyle.text(page,card,capture.detail,true);
            if(capture.state==CaptureJob.State.COMPLETE)ToolText.label(page,card,"capture_saved",false);
        }
        void poll(){
            if(closed)return;if(!current()){leave();return;}
            boolean nextReady=session!=null&&session.ready(),refresh=ready!=nextReady;ready=nextReady;
            String nextProblem=session==null?"":session.problem();if(!sessionProblem.equals(nextProblem)){sessionProblem=nextProblem;refresh=true;}
            SingleplayerSession.CaptureStatus next=null;
            if(session!=null)for(SingleplayerSession.CaptureStatus status:session.captures())if(status.id.equals(controller.captureId())){next=status;break;}
            if(capture!=next){capture=next;refresh=true;}
            if(refresh)changed();
        }
        @Override public void close(){closed=true;}
    }
}
