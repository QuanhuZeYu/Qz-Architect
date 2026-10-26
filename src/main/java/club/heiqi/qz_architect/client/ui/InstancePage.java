package club.heiqi.qz_architect.client.ui;

import java.util.UUID;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

/** 游戏入口保留点选身份与屏幕生命周期，呈现复用同一 InstancePanel。 */
final class InstancePage {
    private InstancePage() {}
    static void open(ClientRuntime client,UUID instance,String feedback){
        Minecraft mc=Minecraft.getMinecraft();if(mc.theWorld==null||mc.thePlayer==null)return;
        GuiScreen origin=mc.currentScreen;World world=mc.theWorld;EntityPlayer player=mc.thePlayer;
        int dimension=player.dimension;SingleplayerSession session=client.session();
        client.enqueueUi(()->{
            if(mc.currentScreen!=origin||mc.theWorld!=world||mc.thePlayer!=player||player.dimension!=dimension||client.session()!=session||session==null||!session.ready())return;
            mc.displayGuiScreen(null);mc.displayGuiScreen(new Screen(client,instance,feedback));
        });
    }
    static InstancePanel panel(ScenePageContext page,ClientRuntime client,UUID instance,Runnable leave){
        return new InstancePanel(page,new GamePort(client),instance,ToolText::trackedText,leave);
    }
    private static final class Screen extends MinecraftSceneScreen {
        private final ClientRuntime client;
        private final Surface[] surface;
        Screen(ClientRuntime client,UUID instance,String feedback){this(client,instance,feedback,new Surface[1]);}
        private Screen(ClientRuntime client,UUID instance,String feedback,Surface[] surface){
            super(client.uiDomain(),page->surface[0]=new Surface(page,client,instance,feedback));this.client=client;this.surface=surface;
        }
        @Override public void updateScreen(){super.updateScreen();client.post(()->{if(surface[0]!=null)surface[0].poll();});}
        @Override public void onGuiClosed(){if(surface[0]!=null)surface[0].close();super.onGuiClosed();}
        @Override public boolean doesGuiPauseGame(){return false;}
        @Override public void drawDefaultBackground(){if(Minecraft.getMinecraft().theWorld==null)super.drawDefaultBackground();}
    }
    private static final class Surface implements AutoCloseable {
        private final ClientRuntime client;
        private final InstancePanel panel;
        Surface(ScenePageContext page,ClientRuntime client,UUID instance,String feedback){
            this.client=client;panel=InstancePage.panel(page,client,instance,this::leave);
            page.mountOwned(panel.node());panel.poll();panel.feedback(feedback);
        }
        void poll(){panel.poll();}
        private void leave(){
            client.enqueueUi(()->{GuiScreen active=Minecraft.getMinecraft().currentScreen;
                if(active instanceof Screen&&((Screen)active).surface[0]==this)Minecraft.getMinecraft().displayGuiScreen(null);
            });
        }
        @Override public void close(){panel.close();}
    }
    /** 只捕获本次点选身份；返回原世界也不能把旧页面回执交给新会话。 */
    private static final class GamePort implements InstancePort {
        private final ClientRuntime client;
        private final SingleplayerSession session;
        private final World world;
        private final EntityPlayer player;
        private final int dimension;
        private final HorizontalFacing forward;
        GamePort(ClientRuntime client){
            this.client=client;Minecraft mc=Minecraft.getMinecraft();world=mc.theWorld;player=mc.thePlayer;
            dimension=player.dimension;session=client.session();forward=HorizontalFacing.fromYaw(player.rotationYaw);
        }
        @Override public SingleplayerSession session(){return session;}
        @Override public int dimension(){return dimension;}
        @Override public boolean current(){
            Minecraft mc=Minecraft.getMinecraft();
            return mc.theWorld==world&&mc.thePlayer==player&&player.dimension==dimension&&client.session()==session;
        }
        @Override public boolean creative(){return player.capabilities.isCreativeMode;}
        @Override public void post(Runnable action){client.post(action);}
        @Override public HorizontalFacing forward(){return forward;}
        @Override public boolean canGrab(){return current()&&client.toolController().canGrab();}
        @Override public void grab(UUID instance,java.util.function.Consumer<String> failure){
            Minecraft mc=Minecraft.getMinecraft();GuiScreen origin=mc.currentScreen;
            client.enqueueUi(()->{
                if(!current()||mc.currentScreen!=origin)return;
                try{client.toolController().beginMove(instance);mc.displayGuiScreen(null);}
                catch(IllegalArgumentException|IllegalStateException error){
                    client.post(()->{
                        if(current()&&mc.currentScreen==origin)failure.accept(error.getMessage());
                    });
                }
            });
        }
    }
}
