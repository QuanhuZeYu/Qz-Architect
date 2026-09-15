package club.heiqi.qz_architect;

import club.heiqi.qz_architect.integration.QzArchitectCommand;
import club.heiqi.qz_architect.integration.QzArchitectConfigBootstrap;
import club.heiqi.qz_architect.integration.ServerConfigMutationService;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.item.ArchitectItems;
import club.heiqi.qz_architect.network.BlueprintCaptureNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager;
import club.heiqi.qz_architect.server.ServerBlueprintLimitRegistry;
import club.heiqi.qz_architect.server.ServerBlueprintPlacementManager;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.event.FMLServerStoppingEvent;

/** Common-side lifecycle boundary. */
public class CommonProxy {

    public void preInit(FMLPreInitializationEvent event) {
        // 服务端解码限额的唯一真源：config/qz_architect.yaml（UILib 配置层）；首启由 bootstrap 落默认值
        QzArchitectConfigBootstrap.bootstrap(event.getModConfigurationDirectory());
        ServerPlacementConfig.reload();
        ArchitectItems.register();
        BlueprintCaptureNetwork.register();
        BlueprintPlacementNetwork.register();
    }

    public void init(FMLInitializationEvent event) {
        ServerBlueprintCaptureManager.getInstance().register();
        ServerBlueprintPlacementManager.getInstance().register();
        ServerBlueprintLimitRegistry.getInstance().register();
    }

    public void postInit(FMLPostInitializationEvent event) {}

    /** 注册服务端限额运维指令；权限门槛由原版 getRequiredPermissionLevel() == 4 把关。 */
    public void serverStarting(FMLServerStartingEvent event) {
        event.registerServerCommand(new QzArchitectCommand(ServerConfigMutationService.fromBootstrap()));
    }

    public void serverStopping(FMLServerStoppingEvent event) {
        ServerBlueprintCaptureManager.getInstance().onServerStopping();
        ServerBlueprintPlacementManager.getInstance().onServerStopping();
        ServerBlueprintLimitRegistry.getInstance().clear();
    }

    public void onPlacementResult(long requestId, int statusCode, long changedBlocks) {}

    /**
     * 服务端下发本玩家的生效蓝图上限（S2C）。
     *
     * <p>common 侧是空实现：生效值的客户端缓存与界面刷新只在 {@code ClientProxy} 进入，
     * 保证 dedicated server 的类加载路径不触碰客户端初始化。</p>
     *
     * @param effectiveMaxBytes 服务端夹取后的生效上限（字节）
     */
    public void onBlueprintLimitResult(int effectiveMaxBytes) {}

    /**
     * 建筑师工具被使用（右键）。
     *
     * <p>common 侧是空实现：物品本体不依赖客户端类型，入口接线只从 {@code ClientProxy} 进入，
     * 保证 dedicated server 的类加载路径不触碰客户端初始化。</p>
     */
    public void onArchitectToolUsed() {}
}
