package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneSwitch;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

/** 配置草稿归页面，保存交给宿主文件工作者；关闭页面不会取消已提交的保存。 */
final class DiagnosticsPage {
    private DiagnosticsPage() {}
    static void open(ClientRuntime client) {
        Minecraft mc=Minecraft.getMinecraft();GuiScreen origin=mc.currentScreen;
        World world=mc.theWorld;EntityPlayer player=mc.thePlayer;SingleplayerSession session=client.session();
        if(world==null||player==null||session==null||!session.ready())return;
        client.enqueueUi(() -> {
            if(mc.currentScreen!=origin||mc.theWorld!=world||mc.thePlayer!=player||client.session()!=session||!session.ready())return;
            mc.displayGuiScreen(null);mc.displayGuiScreen(new Screen(client,session,world,player));
        });
    }
    private static final class Screen extends MinecraftSceneScreen {
        private final ClientRuntime client;
        private final Surface[] surface;
        Screen(ClientRuntime client,SingleplayerSession session,World world,EntityPlayer player){this(client,session,world,player,new Surface[1]);}
        private Screen(ClientRuntime client,SingleplayerSession session,World world,EntityPlayer player,Surface[] surface){
            super(client.uiDomain(),page -> surface[0]=new Surface(page,client,session,world,player));this.client=client;this.surface=surface;
        }
        @Override public void updateScreen(){super.updateScreen();client.post(() -> {if(surface[0]!=null&&!surface[0].current())surface[0].leave();});}
        @Override public boolean doesGuiPauseGame(){return false;}
        @Override public void drawDefaultBackground(){if(Minecraft.getMinecraft().theWorld==null)super.drawDefaultBackground();}
    }
    private static final class Surface implements AutoCloseable {
        private final ClientRuntime client;
        private final SingleplayerSession session;
        private final World world;
        private final EntityPlayer player;
        private final int dimension;
        private final Signal<Boolean> debug,efficiency,busy;
        private final Signal<String> message;
        private boolean closed,leaving;
        Surface(ScenePageContext page,ClientRuntime client,SingleplayerSession session,World world,EntityPlayer player) {
            this.client=client;this.session=session;this.world=world;this.player=player;dimension=player.dimension;page.own(this);
            debug=page.domain().signal(ArchitectDiagnostics.debugEnabled());efficiency=page.domain().signal(ArchitectDiagnostics.efficiencyEnabled());
            busy=page.domain().signal(false);message=page.domain().signal("");
            PanelStyle ui=new PanelStyle(page);SceneNode panel=PanelStyle.full(PanelStyle.column());ui.surface(panel);
            ui.header(panel,"settings","settings_hint",this::leave);
            SceneNode body=ui.scroll(panel),diagnostics=ui.card(body);ui.heading(diagnostics,"settings_diagnostics");
            toggle(page,diagnostics,debug,"settings_debug");ui.label(diagnostics,"settings_debug_hint",true);
            toggle(page,diagnostics,efficiency,"settings_efficiency");ui.label(diagnostics,"settings_efficiency_hint",true);
            ui.label(body,"settings_persistence",true);
            SceneNode footer=ui.footer(panel);ui.text(footer,() -> "settings_saved".equals(message.get())?ToolText.trackedText("settings_saved"):message.get(),false);
            ui.button(footer,() -> ToolText.trackedText(busy.get()?"settings_saving":"settings_save"),PanelStyle.ActionStyle.PRIMARY,this::save)
                .bind(NodeBinding.value(() -> current()&&!busy.get(),SceneNode::enabled));
            page.mountOwned(PanelStyle.frame(page,panel,true,94,48));
        }
        private void toggle(ScenePageContext page,SceneNode parent,Signal<Boolean> value,String key) {
            parent.add(SceneSwitch.create(page,value,() -> ToolText.trackedText(key),next -> {
                if(current()&&!busy.get())value.set(next);
            }).bind(NodeBinding.value(() -> current()&&!busy.get(),SceneNode::enabled)));
        }
        boolean current(){Minecraft mc=Minecraft.getMinecraft();return !closed&&!leaving&&mc.theWorld==world&&mc.thePlayer==player&&player.dimension==dimension&&client.session()==session&&session.ready();}
        private void save() {
            if(!current()||busy.get())return;busy.set(true);message.set("");
            try {session.configureDiagnostics(debug.get(),efficiency.get(),result -> client.post(() -> {
                if(!current())return;busy.set(false);message.set(result.success()?"settings_saved":result.error);
            }));}catch(IllegalArgumentException|IllegalStateException error){busy.set(false);message.set(error.getMessage());}
        }
        void leave(){if(closed||leaving)return;leaving=true;client.enqueueUi(() -> {
            GuiScreen active=Minecraft.getMinecraft().currentScreen;
            if(active instanceof Screen&&((Screen)active).surface[0]==this)Minecraft.getMinecraft().displayGuiScreen(null);
        });}
        @Override public void close(){closed=true;}
    }
}
