package club.heiqi.qz_architect.client.ui;

import java.util.UUID;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.host.client.image.MinecraftItemSource;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneImage;
import club.heiqi.uilib.ui.scene.image.ImageSource;
import club.heiqi.uilib.ui.scene.image.ImageOptions;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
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
        @Override public boolean doesGuiPauseGame(){return false;}
        @Override public void drawDefaultBackground(){if(Minecraft.getMinecraft().theWorld==null)super.drawDefaultBackground();}
    }
    private static final class Surface implements AutoCloseable {
        private final ClientRuntime client;
        private final InstancePanel panel;
        Surface(ScenePageContext page,ClientRuntime client,UUID instance,String feedback){
            this.client=client;panel=InstancePage.panel(page,client,instance,this::leave);
            // 关屏由 scene scope 在状态域内释放；GuiScreen 回调中直接清理会在 Signal 写入时中断关屏。
            page.own(this);page.mountOwned(panel.node());panel.poll();panel.feedback(feedback);
        }
        void poll(){panel.poll();}
        private void leave(){
            client.enqueueUi(()->{GuiScreen active=Minecraft.getMinecraft().currentScreen;
                if(active instanceof Screen&&((Screen)active).surface[0]==this)Minecraft.getMinecraft().displayGuiScreen(null);
            });
        }
        @Override public void close(){panel.close();}
    }
    /** 固定本次点选的世界、玩家、维度与会话身份，旧页面回执在身份失效后丢弃。 */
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
        @Override public String materialName(MaterialDemand.Row material){
            ToolText.track();ItemStack stack=materialStack(material);
            return stack==null?material.identity:stack.getDisplayName();
        }
        private ItemStack materialStack(MaterialDemand.Row material){
            Object item=Item.itemRegistry.getObject(material.identity);
            return item instanceof Item&&material.identity.equals(Item.itemRegistry.getNameForObject(item))
                ?new ItemStack((Item)item,1,material.damage):null;
        }
        @Override public SceneNode materialIcon(ScenePageContext page,
                ReadableSignal<MaterialDemand.Row> material){
            Owner owner=page.scope().child();
            ReadableSignal<ImageSource> source=page.domain().computed(owner,()->{
                ToolText.track();ItemStack stack=materialStack(material.get());
                return stack==null?ImageSource.parse("item:"+material.get().identity,null)
                    :new MinecraftItemSource(stack);
            });
            // 外层由材料视图决定尺寸；图片选项随名称或语言更新时只填满外层，避免覆盖槽位尺寸。
            return SceneLayouts.overlay().add(SceneImage.create(page,
                MinecraftImageServices.shared().images(),source,
                ()->ImageOptions.defaults().size(Size.fill(1),Size.fill(1)).tooltip(true).alt(materialName(material.get())))).own(owner);
        }
        @Override public HorizontalFacing forward(){return forward;}
        @Override public boolean canGrab(){return current()&&client.toolController().canGrab();}
        @Override public void grab(UUID instance,java.util.function.BooleanSupplier active,java.util.function.Consumer<String> failure){
            Minecraft mc=Minecraft.getMinecraft();GuiScreen origin=mc.currentScreen;
            client.enqueueUi(()->{
                if(!active.getAsBoolean()||!current()||mc.currentScreen!=origin)return;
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
