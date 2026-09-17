package club.heiqi.qz_architect;

import club.heiqi.qz_architect.integration.QzArchitectCommand;
import club.heiqi.qz_architect.integration.QzArchitectConfigBootstrap;
import club.heiqi.qz_architect.integration.ServerConfigMutationService;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.item.ArchitectItems;
import club.heiqi.qz_architect.network.BlueprintCaptureNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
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
        // 限额运行态真源是 ServerPlacementConfig 的 static 字段；此处把 config/qz_architect.yaml（持久化副本）读进运行态
        QzArchitectConfigBootstrap.bootstrap(event.getModConfigurationDirectory());
        ServerPlacementConfig.reload();
        ArchitectItems.register();
        BlueprintCaptureNetwork.register();
        BlueprintPlacementNetwork.register();
        // 扩展点的内置贡献者在这里注册（preInit = 第三方仍有机会注册之前）。
        // 容器门控尤其重要：它决定"模组容器的物品栏内容是否会被克隆进世界"，
        // 漏掉内置清单会让原版容器也开始复制物品——这是数据安全边界，不是体验问题。
        club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters.register(
            club.heiqi.qz_architect.integration.minecraft.gate.VanillaContainerGate.INSTANCE);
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
        // 清扫上一次运行崩溃 / 强杀留下的溢出账本临时件：它们只在正常终结时删除，
        // 体积与作用域同阶（现上限下约 600 MB 级），留着就是纯垃圾
        ServerBlueprintPlacementManager.getInstance().cleanOrphanedLedgers(event.getServer());
    }

    public void serverStopping(FMLServerStoppingEvent event) {
        ServerBlueprintCaptureManager.getInstance().onServerStopping();
        ServerBlueprintPlacementManager.getInstance().onServerStopping();
        ServerBlueprintLimitRegistry.getInstance().clear();
    }

    /**
     * 服务端受理确认（S2C）：受理与终态分离，收到它只表示作业已建立。
     *
     * @param requestId 请求 id
     */
    public void onPlacementAccepted(long requestId) {}

    /**
     * 服务端唯一终态（S2C）。
     *
     * @param result 终态（含定位载荷）
     */
    public void onPlacementResult(BlueprintPlacementProtocol.Result result) {}

    /**
     * 服务端预检明细快照（S2C，观测域）。
     *
     * @param detail 明细
     */
    public void onPlacementDetail(BlueprintPlacementProtocol.PreflightDetail detail) {}

    /**
     * 服务端阶段内进度（S2C，观测域，可丢弃）。
     *
     * @param requestId 请求 id
     * @param stage     阶段序号
     * @param done      已完成步数
     * @param total     总步数
     */
    public void onPlacementProgress(long requestId, int stage, long done, long total) {}

    /**
     * 中止被拒（S2C，控制域）：作业仍在继续。
     *
     * @param requestId 请求 id
     * @param reason    拒绝原因
     */
    public void onPlacementCancelRejected(long requestId, int reason) {}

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
