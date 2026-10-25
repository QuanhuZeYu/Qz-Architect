package club.heiqi.qz_architect;

import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.integration.QzArchitectCommand;
import club.heiqi.qz_architect.integration.QzArchitectConfigBootstrap;
import club.heiqi.qz_architect.integration.ServerConfigMutationService;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters;
import club.heiqi.qz_architect.integration.minecraft.material.MaterialSources;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodecs;
import club.heiqi.qz_architect.item.ArchitectItems;
import club.heiqi.qz_architect.item.ArchitectToolKind;
import club.heiqi.qz_architect.network.ArchitectTransport;
import club.heiqi.qz_architect.network.BlueprintCaptureNetwork;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import net.minecraft.entity.player.EntityPlayerMP;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol;
import club.heiqi.qz_architect.network.BlueprintLibraryNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager;
import club.heiqi.qz_architect.server.ServerBlueprintLimitRegistry;
import club.heiqi.qz_architect.server.ServerProjectionRegistry;
import club.heiqi.qz_architect.server.ServerSessionRegistry;
import club.heiqi.qz_architect.server.ObservationInvalidation;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLLoadCompleteEvent;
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
        MinecraftContributions.registerVanilla();
        ArchitectTransport.bootstrap();
        FMLCommonHandler.instance().bus().register(new NetworkLifecycle());
        BlueprintCaptureNetwork.register();
        BlueprintLibraryNetwork.register();
        BlueprintPlacementNetwork.register();
        // 扩展点的内置贡献者在这里注册（preInit = 第三方仍有机会注册之前）。
        // 容器门控尤其重要：它决定"模组容器的物品栏内容是否会被克隆进世界"，
        // 漏掉内置清单会让原版容器也开始复制物品——这是数据安全边界，不是体验问题。
        club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters.register(
            club.heiqi.qz_architect.integration.minecraft.gate.VanillaContainerGate.INSTANCE);
    }

    public void init(FMLInitializationEvent event) {
        ServerBlueprintCaptureManager.getInstance().register();
        ServerProjectionRegistry.getInstance().register();
        ServerBlueprintLimitRegistry.getInstance().register();
        ServerSessionRegistry.getInstance().register();
    }

    public void postInit(FMLPostInitializationEvent event) {}

    /** 网络解码完成后只向所属主线程推进业务，不在 Netty 回调内访问世界。 */
    public static final class NetworkLifecycle {
        @SubscribeEvent public void tick(TickEvent.ServerTickEvent event) {
            if (event.phase == TickEvent.Phase.END) ArchitectTransport.serverTick();
        }
        @SubscribeEvent public void disconnected(PlayerEvent.PlayerLoggedOutEvent event) {
            if (event.player instanceof EntityPlayerMP) ArchitectTransport.playerDisconnected((EntityPlayerMP) event.player);
        }
    }

    /**
     * 加载完成：关闭全部扩展点的注册窗口（设计稿 §3.3 的锚点 ③）。
     *
     * <p><b>为什么是这个事件</b>：Forge 的顺序是 preInit → init → <b>IMC 消息处理</b> → postInit →
     * {@code FMLLoadCompleteEvent} → {@code GameData.freezeData()}（{@code Loader.java:733-746}，
     * 注意 IMC 在 postInit <b>之前</b>，早期版本的本注释把两者写反了）。锚在这里 = 第三方仍能通过
     * ①三个初始化阶段 与 ②{@code FMLInterModComms} 注册，而<b>加载期之后的注册一律 fail-fast</b>；
     * 锚在 {@code init} 会把 IMC 整条通道关掉，锚在更晚则等于没有窗口边界——"什么时候还能注册"
     * 必须是代码里看得见的一行，而不是靠加载顺序恰好没到。</p>
     *
     * <p><b>②目前是预留通道</b>：本仓<b>没有</b> {@code FMLInterModComms.IMCEvent} 处理器，第三方走
     * IMC 只是"窗口开着"而没有接收方；要真正开放这条通道需另加处理器（设计稿 §3.3 同样把它列为
     * 可用时机之一）。</p>
     *
     * <p><b>为什么必须冻结</b>：不冻结时，同一内容 ID 上"后注册者"会随加载顺序带来不同结果（同一份
     * 蓝图在不同整合包里行为不同），且完全没有线索指向冲突双方——这正是扩展点要消灭的"时好时坏"。
     * 冻结把"我还想接管"变成加载期就暴露的显式冲突。</p>
     *
     * <p>客户端幽灵模型扩展点<b>不在此列</b>：它刻意保留一个更宽松的窗口（首次查询时冻结），
     * 原因是客户端模型 / 资源相关的注册可能发生在加载完成之后；它不以 fail-fast 为目标，
     * 详见 {@code ClientGhostModels} 的类注释。</p>
     */
    public void loadComplete(FMLLoadCompleteEvent event) {
        ContainerGateAdapters.freeze();
        TileEntityCodecs.freeze();
        MaterialSources.freeze();
        MinecraftContributions.freeze();
        QzArchitect.LOG.info("扩展点注册窗口已关闭：状态适配 / 材料成本 / 容器门控 / TE 编解码 / 蓝图创建");
    }

    /** 注册服务端限额运维指令；权限门槛由原版 getRequiredPermissionLevel() == 4 把关。 */
    public void serverStarting(FMLServerStartingEvent event) {
        ArchitectTransport.serverStarted();
        event.registerServerCommand(new QzArchitectCommand(ServerConfigMutationService.fromBootstrap()));
        // 清扫上一次运行崩溃 / 强杀留下的溢出账本临时件：它们只在正常终结时删除，
        // 体积与作用域同阶（现上限下约 600 MB 级），留着就是纯垃圾
        ServerProjectionRegistry.getInstance().onServerStarted(event.getServer());
    }

    public void serverStopping(FMLServerStoppingEvent event) {
        ServerBlueprintCaptureManager.getInstance().onServerStopping();
        ServerProjectionRegistry.getInstance().onServerStopping();
        ServerBlueprintLimitRegistry.getInstance().clear();
        ServerSessionRegistry.getInstance().clear();
        ArchitectTransport.serverStopped();
    }

    /**
     * 投影回执（S2C，指令域）：创建与五个操作的唯一答复。
     *
     * <p><b>为什么创建与操作共用一条回执</b>：客户端需要把答复对上是"哪一次的什么请求"，
     * 而创建时还没有投影 id。回执里同时带操作码、结果码、投影 id 与创建请求 id，一张表就能对上。</p>
     *
     * @param receipt 回执
     */
    public void onProjectionReceipt(BlueprintPlacementProtocol.Receipt receipt) {}

    /**
     * 投影视图同步（S2C，观测域）。
     *
     * <p>读数一律以它为准（蓝图 §5：投影是唯一真源，客户端不自行推断）。</p>
     *
     * @param view 投影视图
     */
    public void onProjectionView(BlueprintPlacementProtocol.View view) {}

    public void onProjectionInvalidation(ObservationInvalidation invalidation) {}

    /**
     * 一次蓝图上传的答复（S2C，传输控制域）。
     *
     * <p>它只说两件事：还缺哪些片，或者别再发了。上传失败走的是创建回执（{@link #onProjectionReceipt}），
     * 玩家因此只看到一种失败说法。</p>
     *
     * @param status 上传答复
     */
    public void onBlueprintUploadStatus(BlueprintPlacementProtocol.UploadStatus status) {}

    /**
     * 建造进度（S2C，realtime，可丢弃）。
     *
     * @param progress 当前阶段读数
     */
    public void onProjectionProgress(BlueprintPlacementProtocol.RunSnapshot snapshot, int sequence) {}

    /**
     * 区块供给进度（S2C，realtime，可丢弃）。
     *
     * <p>读数语义见 {@code BlueprintCaptureProtocol.SupplyProgress}：这是<b>单调进度</b>（读过的列不退数），
     * 与作业「这一列现在能不能读」的可用性判定是两回事——第 77 路 F1 的教训，设计稿 §九.6。</p>
     *
     * <p>common 侧是空实现：供给读数的消费方（HUD 信号）只在 {@code ClientProxy} 进入，
     * 保证 dedicated server 的类加载路径不触碰客户端初始化（与 {@link
     * #onBlueprintLimitResult(int)}、{@link #onArchitectToolUsed(ArchitectToolKind)} 同一口径）。</p>
     *
     * @param progress 供给进度
     */
    public void onCaptureSupplyProgress(BlueprintCaptureProtocol.SupplyProgress progress) {}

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
    public void onArchitectToolUsed(ArchitectToolKind kind) {}

    /**
     * 建筑师工具右键命中方块；common 侧同样只保留入口，避免 dedicated server 触碰客户端类。
     *
     * @return 是否消费这次右键（false 表示放行原版方块交互）
     */
    public boolean onArchitectToolUsedOnBlock(ArchitectToolKind kind) { return false; }
}
