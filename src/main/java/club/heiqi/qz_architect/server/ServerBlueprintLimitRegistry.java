package club.heiqi.qz_architect.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;

/**
 * 每玩家蓝图字节上限运行态注册表（三段式的第三段）。
 *
 * <p>三条入口都是纯运行态：<b>受理</b>（{@link #acceptRequest}：C2S 请求 → 夹取 → 写运行态 →
 * 下发生效值）、<b>消费</b>（{@link #effectiveLimitFor}：放置受理点取生效值，从未提交过请求的玩家
 * 回落服务端上限，即引入本通道前的行为）、<b>重夹</b>（{@link #revalidateOnline}：服务端上限经
 * 指令改动后，对在线且提交过的玩家用同一份意愿值重算并重新下发）。三处都不写配置文件。</p>
 *
 * <p>运行态有界且可释放：键是玩家 UUID，值只有两个 int；玩家离线（
 * {@link PlayerEvent.PlayerLoggedOutEvent}）与服务端停止时清空。不跨会话保留——客户端偏好是
 * 会话内的协商，不是持久授权。</p>
 *
 * <p>受理与重夹都必须在服务端主线程：受理点的调用者已经位于 UILib 的
 * {@code NetReceiveContext.runOnMainThread} 队列内，因此同一玩家的连续请求按到达顺序处理，
 * 不需要额外的 keyed 泳道（对比 Qz-Miner 走原版 SimpleNetworkWrapper 时必须在 netty 线程外
 * 自建 latest-wins 泳道）。</p>
 */
public final class ServerBlueprintLimitRegistry {

    private static final ServerBlueprintLimitRegistry INSTANCE = new ServerBlueprintLimitRegistry();

    private final Map<UUID, PlayerBlueprintLimitState> states =
        new ConcurrentHashMap<UUID, PlayerBlueprintLimitState>();

    private volatile boolean registered;

    private ServerBlueprintLimitRegistry() {}

    /** @return 进程内唯一实例 */
    public static ServerBlueprintLimitRegistry getInstance() {
        return INSTANCE;
    }

    /** 注册离场回收钩子（{@code CommonProxy.init} 调用，幂等）。 */
    public synchronized void register() {
        if (registered) {
            return;
        }
        FMLCommonHandler.instance().bus().register(this);
        registered = true;
    }

    /**
     * 受理一次 C2S 请求并回发生效值。
     *
     * @param player            服务端玩家
     * @param requestedMaxBytes 客户端请求的蓝图字节上限
     */
    public void acceptRequest(EntityPlayerMP player, int requestedMaxBytes) {
        if (player == null) {
            return;
        }
        PlayerBlueprintLimitState state = stateOf(player);
        state.acceptRequest(requestedMaxBytes, ServerPlacementConfig.getMaxQzbpBytes());
        BlueprintPlacementNetwork.sendLimitResult(player, state.getEffectiveMaxBytes());
    }

    /**
     * 放置受理点消费的生效上限。
     *
     * @param player 服务端玩家
     * @return 该玩家的生效上限；从未提交过请求时为服务端上限
     */
    public int effectiveLimitFor(EntityPlayerMP player) {
        if (player == null) {
            return ServerPlacementConfig.getMaxQzbpBytes();
        }
        PlayerBlueprintLimitState state = states.get(player.getUniqueID());
        return state == null ? ServerPlacementConfig.getMaxQzbpBytes() : state.getEffectiveMaxBytes();
    }

    /** 服务端上限变更后的第三次夹取：对每个在线且提交过的玩家重夹并重新下发生效值。 */
    public void revalidateOnline() {
        if (states.isEmpty()) {
            return;
        }
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || server.getConfigurationManager() == null) {
            return;
        }
        int serverLimit = ServerPlacementConfig.getMaxQzbpBytes();
        // 先快照再遍历：原版 playerEntityList 是非并发 ArrayList，而 /qz_architect config 可由 RCON
        // 线程执行（控制台才排在主线程），遍历中玩家上下线会让迭代器抛异常并从命令层冒出、吞掉回执。
        // 快照的代价只是"极少数刚上线的玩家这一轮不重夹"，下一次受理仍读运行态上限。
        List<Object> online = new ArrayList<Object>(server.getConfigurationManager().playerEntityList);
        for (Object candidate : online) {
            if (!(candidate instanceof EntityPlayerMP)) {
                continue;
            }
            EntityPlayerMP player = (EntityPlayerMP) candidate;
            PlayerBlueprintLimitState state = states.get(player.getUniqueID());
            if (state == null) {
                continue;
            }
            BlueprintPlacementNetwork.sendLimitResult(player, state.revalidate(serverLimit));
        }
    }

    /**
     * 玩家离场：丢弃其运行态。
     *
     * @param event 离场事件
     */
    @SubscribeEvent
    public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event == null || event.player == null) {
            return;
        }
        states.remove(event.player.getUniqueID());
    }

    /** 服务端停止：清空全部运行态。 */
    public void clear() {
        states.clear();
    }

    /** @return 当前运行态条数（诊断用） */
    public int size() {
        return states.size();
    }

    private PlayerBlueprintLimitState stateOf(EntityPlayerMP player) {
        UUID playerId = player.getUniqueID();
        PlayerBlueprintLimitState existing = states.get(playerId);
        if (existing != null) {
            return existing;
        }
        PlayerBlueprintLimitState created = new PlayerBlueprintLimitState(playerId);
        PlayerBlueprintLimitState raced = states.putIfAbsent(playerId, created);
        return raced == null ? created : raced;
    }
}
