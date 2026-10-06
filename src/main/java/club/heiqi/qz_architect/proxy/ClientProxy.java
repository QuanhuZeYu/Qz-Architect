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
    @Override public void useTool(club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind kind,net.minecraft.entity.player.EntityPlayer player){
        if(client!=null)client.toolController().use(kind);
    }
    @Override public boolean selectionProgress(){return client!=null&&client.toolController()!=null&&client.toolController().progressMode();}
    @Override protected java.nio.file.Path gameRoot(){return Minecraft.getMinecraft().mcDataDir.toPath().toAbsolutePath().normalize();}
    @Override protected club.heiqi.qz_architect.core.library.BlueprintLibrary singleplayerLibrary(){
        if(client==null||client.contents()==null)throw new IllegalStateException("单人捕获本地蓝图库尚未初始化");
        return client.contents().library();
    }
    public void initialize(FMLInitializationEvent event){
        super.initialize(event);
        try{client=new ClientRuntime(Minecraft.getMinecraft().mcDataDir.toPath().resolve("qz-architect-client"));}
        catch(IOException e){throw new IllegalStateException("无法打开客户端蓝图库",e);}
        client.attachNetwork(instanceNetwork);
        try { client.attachContentNetwork(contentNetwork); }
        catch(IOException e) { throw new IllegalStateException("无法打开客户端内容库", e); }
        client.attachToolNetwork(toolNetwork);
        if(Boolean.getBoolean("qz.architect.dev"))ClientCommandHandler.instance.registerCommand(new PreviewDevCommand(client));
    }
}
