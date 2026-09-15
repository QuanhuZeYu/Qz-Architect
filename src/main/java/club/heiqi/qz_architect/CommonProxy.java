package club.heiqi.qz_architect;

import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.item.ArchitectItems;
import club.heiqi.qz_architect.network.BlueprintCaptureNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager;
import club.heiqi.qz_architect.server.ServerBlueprintPlacementManager;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.event.FMLServerStoppingEvent;

/** Common-side lifecycle boundary. */
public class CommonProxy {

    public void preInit(FMLPreInitializationEvent event) {
        ServerPlacementConfig.reload();
        ArchitectItems.register();
        BlueprintCaptureNetwork.register();
        BlueprintPlacementNetwork.register();
    }

    public void init(FMLInitializationEvent event) {
        ServerBlueprintCaptureManager.getInstance().register();
        ServerBlueprintPlacementManager.getInstance().register();
    }

    public void postInit(FMLPostInitializationEvent event) {}

    public void serverStarting(FMLServerStartingEvent event) {}

    public void serverStopping(FMLServerStoppingEvent event) {
        ServerBlueprintCaptureManager.getInstance().onServerStopping();
        ServerBlueprintPlacementManager.getInstance().onServerStopping();
    }

    public void onPlacementResult(long requestId, int statusCode, long changedBlocks) {}

    /**
     * 建筑师工具被使用（右键）。
     *
     * <p>common 侧是空实现：物品本体不依赖客户端类型，入口接线只从 {@code ClientProxy} 进入，
     * 保证 dedicated server 的类加载路径不触碰客户端初始化。</p>
     */
    public void onArchitectToolUsed() {}
}
