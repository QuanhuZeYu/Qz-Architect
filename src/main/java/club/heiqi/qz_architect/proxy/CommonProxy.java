package club.heiqi.qz_architect.proxy;

import java.io.IOException;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.platform.forge.dev.CaptureDevCommand;
import club.heiqi.qz_architect.platform.forge.dev.CardInspectCommand;

public class CommonProxy {
    private volatile ServerRuntime runtime;
    protected club.heiqi.qz_architect.platform.forge.network.InstanceNetwork instanceNetwork;
    protected club.heiqi.qz_architect.platform.forge.network.ContentNetwork contentNetwork;
    protected club.heiqi.qz_architect.platform.forge.network.ToolNetwork toolNetwork;
    public void useTool(club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind kind,net.minecraft.entity.player.EntityPlayer player) {}
    public boolean selectionProgress(){return false;}
    public void initialize(FMLInitializationEvent event) {
        club.heiqi.qz_architect.platform.forge.ArchitectTools.register();
        instanceNetwork = new club.heiqi.qz_architect.platform.forge.network.InstanceNetwork(request -> {
            ServerRuntime current = runtime; if (current != null) current.postNetwork(request);
        }, () -> { ServerRuntime current = runtime; return current == null ? null : current.instances(); });
        contentNetwork = new club.heiqi.qz_architect.platform.forge.network.ContentNetwork(request -> {
            ServerRuntime current = runtime; if (current != null) current.postNetwork(request);
        }, () -> { ServerRuntime current = runtime; return current == null ? null : current.contents(); },
            player -> {
                ServerRuntime current=runtime;
                return current==null||!current.instances().ready()?null:current.instances().actor(player).connection;
            });
        toolNetwork = new club.heiqi.qz_architect.platform.forge.network.ToolNetwork(request -> {
            ServerRuntime current=runtime;if(current!=null)current.postNetwork(request);
        },()->{ServerRuntime current=runtime;return current==null?null:current.tools();},player->{
            ServerRuntime current=runtime;
            return current==null||!current.instances().ready()?null:current.instances().actor(player).connection;
        });
    }
    /** Forge配置目录的父目录是服务端游戏根，公共侧不加载客户端类型。 */
    protected java.nio.file.Path gameRoot(){return cpw.mods.fml.common.Loader.instance().getConfigDir().toPath().toAbsolutePath().normalize().getParent();}
    protected club.heiqi.qz_architect.core.library.BlueprintLibrary singleplayerLibrary(){return null;}
    public void starting(FMLServerStartingEvent event) {
        try {
            runtime = new ServerRuntime(event.getServer().worldServers[0].getSaveHandler().getWorldDirectory()
                .toPath().resolve("qz-architect"),gameRoot().resolve("qz-architect/cards"),event.getServer().isSinglePlayer()?singleplayerLibrary():null);
        } catch (IOException e) { throw new IllegalStateException("无法打开蓝图库", e); }
        runtime.attachNetwork(instanceNetwork);
        runtime.attachContentNetwork(contentNetwork);
        runtime.attachToolNetwork(toolNetwork);
        if (Boolean.getBoolean("qz.architect.dev")) {
            event.registerServerCommand(new CaptureDevCommand(runtime));
            event.registerServerCommand(new CardInspectCommand(runtime));
            event.registerServerCommand(new club.heiqi.qz_architect.platform.forge.dev.InstanceDevCommand(runtime.instances()));
        }
    }
    public void stopping() { ServerRuntime previous = runtime; runtime = null; if (previous != null) previous.close(); }
}
