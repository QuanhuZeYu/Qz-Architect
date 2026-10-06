package club.heiqi.qz_architect.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import org.lwjgl.input.Keyboard;
import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;
import club.heiqi.qz_architect.client.ui.ArchitectPanel;

/** 默认未绑定，玩家在控制设置选择打开键；只在客户端正式初始化注册一次。 */
public final class ArchitectKeyBindings {
    private static ArchitectKeyBindings registered;
    private final KeyBinding open=new KeyBinding("打开 Architect 实例面板",Keyboard.KEY_NONE,"Qz Architect");
    private final ClientRuntime client;
    private ArchitectKeyBindings(ClientRuntime client){this.client=client;}
    public static void initialize(ClientRuntime client){
        if(registered!=null)return;registered=new ArchitectKeyBindings(client);
        ClientRegistry.registerKeyBinding(registered.open);FMLCommonHandler.instance().bus().register(registered);
    }
    @SubscribeEvent public void key(InputEvent.KeyInputEvent event){
        Minecraft mc=Minecraft.getMinecraft();
        if(open.isPressed()&&mc.currentScreen==null&&mc.theWorld!=null&&mc.thePlayer!=null)ArchitectPanel.open(client);
    }
}
