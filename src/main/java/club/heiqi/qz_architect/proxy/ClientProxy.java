package club.heiqi.qz_architect.proxy;

import java.io.IOException;

import net.minecraft.client.Minecraft;
import net.minecraftforge.client.ClientCommandHandler;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.PreviewDevCommand;
import cpw.mods.fml.common.event.FMLInitializationEvent;

/** 客户端装配输入与展示，公共侧的内置服务器会话负责世界操作。 */
public final class ClientProxy extends CommonProxy {

    private ClientRuntime client;

    public ClientRuntime clientRuntime() {
        if (client == null) throw new IllegalStateException("客户端尚未初始化");
        return client;
    }

    @Override
    public void useTool(club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind kind,
        net.minecraft.entity.player.EntityPlayer player) {
        if (client != null) client.toolController()
            .use(kind);
    }

    @Override
    protected boolean privateSingleplayer(net.minecraft.server.MinecraftServer server) {
        return server instanceof net.minecraft.server.integrated.IntegratedServer
            && !((net.minecraft.server.integrated.IntegratedServer) server).getPublic();
    }

    @Override
    protected java.nio.file.Path gameRoot() {
        return Minecraft.getMinecraft().mcDataDir.toPath()
            .toAbsolutePath()
            .normalize();
    }

    @Override
    public void initialize(FMLInitializationEvent event) {
        super.initialize(event);
        try {
            client = new ClientRuntime(gameRoot());
        } catch (IOException error) {
            throw new IllegalStateException("无法打开单人蓝图库", error);
        }
        ClientCommandHandler.instance.registerCommand(new PreviewDevCommand(client));
    }
}
