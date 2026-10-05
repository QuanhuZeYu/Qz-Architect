package club.heiqi.qz_architect.proxy;

import java.io.IOException;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.platform.forge.dev.CaptureDevCommand;
import club.heiqi.qz_architect.platform.forge.dev.CardInspectCommand;

public class CommonProxy {
    private ServerRuntime runtime;
    public void starting(FMLServerStartingEvent event) {
        try {
            runtime = new ServerRuntime(event.getServer().worldServers[0].getSaveHandler().getWorldDirectory()
                .toPath().resolve("qz-architect"));
        } catch (IOException e) { throw new IllegalStateException("无法打开蓝图库", e); }
        if (Boolean.getBoolean("qz.architect.dev")) {
            event.registerServerCommand(new CaptureDevCommand(runtime));
            event.registerServerCommand(new CardInspectCommand(runtime));
        }
    }
    public void stopping() { if (runtime != null) { runtime.close(); runtime = null; } }
}
