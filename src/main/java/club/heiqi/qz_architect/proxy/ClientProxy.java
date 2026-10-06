package club.heiqi.qz_architect.proxy;

import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.ClientCommandHandler;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.PreviewDevCommand;

/** 客户端装配只加载客户端类型，独立服务器仍使用公共proxy。 */
public final class ClientProxy extends CommonProxy {
    private ClientRuntime client;
    public void initialize(FMLInitializationEvent event){
        super.initialize(event);
        try{client=new ClientRuntime(Minecraft.getMinecraft().mcDataDir.toPath().resolve("qz-architect-client"));}
        catch(IOException e){throw new IllegalStateException("无法打开客户端蓝图库",e);}
        client.attachNetwork(instanceNetwork);
        try { client.attachContentNetwork(contentNetwork); }
        catch(IOException e) { throw new IllegalStateException("无法打开客户端内容库", e); }
        club.heiqi.qz_architect.client.ArchitectKeyBindings.initialize(client);
        if(Boolean.getBoolean("qz.architect.dev"))ClientCommandHandler.instance.registerCommand(new PreviewDevCommand(client));
    }
}
