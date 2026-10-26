package club.heiqi.qz_architect.proxy;

import java.io.IOException;
import net.minecraft.server.MinecraftServer;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.platform.forge.dev.CaptureDevCommand;
import club.heiqi.qz_architect.platform.forge.dev.CardInspectCommand;

/** 公共侧仅装配单人宿主通路；专用服不建立工具业务或注册网络。 */
public class CommonProxy {
    private volatile ServerRuntime runtime;
    public void useTool(club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind kind,
                        net.minecraft.entity.player.EntityPlayer player) {}
    public void initialize(FMLInitializationEvent event) {
        try { club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics.initialize(gameRoot().resolve("config/qz-architect.properties")); }
        catch (IOException error) { throw new IllegalStateException("无法加载建筑师诊断配置",error); }
        club.heiqi.qz_architect.platform.forge.ArchitectTools.register();
    }
    protected java.nio.file.Path gameRoot() {
        return cpw.mods.fml.common.Loader.instance().getConfigDir().toPath().toAbsolutePath().normalize().getParent();
    }
    /** 客户端代理负责解释内置服务器发布状态，公共侧不加载其专用类。 */
    protected boolean privateSingleplayer(MinecraftServer server) { return false; }
    public SingleplayerSession session() {
        ServerRuntime current = runtime; return current == null ? null : current.session();
    }
    public void starting(FMLServerStartingEvent event) {
        MinecraftServer server = event.getServer();
        if (!server.isSinglePlayer() || !privateSingleplayer(server)) return;
        try {
            runtime = new ServerRuntime(server.worldServers[0].getSaveHandler().getWorldDirectory()
                .toPath().resolve("qz-architect"), gameRoot().resolve("qz-architect/cards"),
                () -> privateSingleplayer(server));
        } catch (IOException e) { throw new IllegalStateException("无法建立单人蓝图会话", e); }
        event.registerServerCommand(new CaptureDevCommand(runtime));
        event.registerServerCommand(new CardInspectCommand(runtime));
    }
    public void stopping() {
        ServerRuntime previous = runtime; runtime = null;
        if (previous != null) previous.close();
    }
}
