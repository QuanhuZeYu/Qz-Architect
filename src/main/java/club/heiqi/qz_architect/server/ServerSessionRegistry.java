package club.heiqi.qz_architect.server;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.network.CapabilityManifest;
import club.heiqi.qz_architect.network.CapabilityNegotiation;
import club.heiqi.qz_architect.network.ConnectionEpoch;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;

/**
 * 服务端每玩家会话态：连接代与该连接上的能力协商结果。
 *
 * <p><b>连接代</b>：上游 {@code NetReceiveContext} 不提供会话标识，入站帧在网络线程捕获
 * {@link #epochOf}，进入主线程后先比对 {@link #isCurrent} 再执行。代号取自进程内单调计数器，
 * 因此玩家登出（{@link #end}）后重新登录拿到的一定是新值——若按玩家从 0 重新计数，登出前排队的任务
 * 会在新会话里被误认为当前代。会话在首次需要时建立（登录事件与首帧的先后不作假设），登出即丢弃。</p>
 *
 * <p><b>能力协商</b>：客户端每个连接声明一次本端能力清单，服务端以自身清单协商并按会话保存结果。
 * 创建投影前由 {@link #refusal} 判定：未声明、或协商被拒，都返回带原因的诊断，调用方据此拒绝并记日志；
 * 拒绝不得降级成放行。</p>
 *
 * <p>运行态有界：键是在线玩家 UUID，登出与服务端停止时清空；不跨会话保留。</p>
 */
public final class ServerSessionRegistry {

    private static final ServerSessionRegistry INSTANCE = new ServerSessionRegistry(
        // 两端都以本进程已冻结的规则快照声明能力；环境事实当前没有运行期来源，如实声明为未知
        () -> CapabilityManifest.serverCapabilities(EnvironmentManifest.unknown(), MinecraftContributions.snapshot()));

    /** 进程内连接代计数器：所有玩家共用，保证登出重登后的代号不与旧会话相等。 */
    private static final AtomicLong EPOCHS = new AtomicLong();

    private final Supplier<CapabilityManifest> serverCapabilities;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<UUID, Session>();
    private volatile boolean registered;

    ServerSessionRegistry(Supplier<CapabilityManifest> serverCapabilities) {
        this.serverCapabilities = Objects.requireNonNull(serverCapabilities, "serverCapabilities");
    }

    /** @return 进程内唯一实例 */
    public static ServerSessionRegistry getInstance() {
        return INSTANCE;
    }

    /** 注册登出回收钩子（{@code CommonProxy.init} 调用，幂等）。 */
    public synchronized void register() {
        if (registered) {
            return;
        }
        FMLCommonHandler.instance().bus().register(this);
        registered = true;
    }

    /**
     * 当前连接代（网络线程可调用）；该玩家尚无会话时建立一个。
     *
     * @param player 玩家 UUID
     * @return 当前连接代
     */
    public ConnectionEpoch epochOf(UUID player) {
        return sessionOf(player).epoch;
    }

    /**
     * @param player 玩家 UUID
     * @param epoch  入站时捕获的连接代
     * @return 该代号仍是该玩家的当前会话
     */
    public boolean isCurrent(UUID player, ConnectionEpoch epoch) {
        Session session = player == null ? null : sessions.get(player);
        return session != null && epoch != null && session.epoch.equals(epoch);
    }

    /**
     * 受理一次能力声明（服务端主线程）：与服务端清单协商并保存到当前会话，拒绝原因写日志。
     *
     * @param player   玩家 UUID
     * @param declared 客户端声明
     * @return 协商结果
     */
    public CapabilityNegotiation.Result declare(UUID player, CapabilityManifest declared) {
        CapabilityNegotiation.Result result = CapabilityNegotiation.negotiate(declared, serverCapabilities.get());
        sessionOf(player).capabilities = result;
        if (!result.rejections().isEmpty()) {
            QzArchitect.LOG.warn("Capability negotiation with {} is {}: {}", player, result.kind(), result.rejections());
        }
        return result;
    }

    /**
     * 创建投影前的能力门禁。
     *
     * @param player 玩家 UUID
     * @return 放行时为 null；否则为拒绝诊断
     */
    public String refusal(UUID player) {
        Session session = player == null ? null : sessions.get(player);
        CapabilityNegotiation.Result result = session == null ? null : session.capabilities;
        if (result == null) {
            return "能力声明缺失：本连接尚未声明内容能力";
        }
        if (!result.isUsable()) {
            return "能力协商被拒绝：" + result.rejections();
        }
        return null;
    }

    /**
     * 会话结束：丢弃连接代与声明，登出前排队的任务随之作废。
     *
     * @param player 玩家 UUID
     */
    public void end(UUID player) {
        if (player != null) {
            sessions.remove(player);
        }
    }

    /**
     * 玩家离场：结束其会话。
     *
     * @param event 离场事件
     */
    @SubscribeEvent
    public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event == null || event.player == null) {
            return;
        }
        end(event.player.getUniqueID());
    }

    /** 服务端停止：清空全部会话。 */
    public void clear() {
        sessions.clear();
    }

    private Session sessionOf(UUID player) {
        Objects.requireNonNull(player, "player");
        Session existing = sessions.get(player);
        if (existing != null) {
            return existing;
        }
        Session created = new Session(ConnectionEpoch.of(EPOCHS.incrementAndGet()));
        Session raced = sessions.putIfAbsent(player, created);
        return raced == null ? created : raced;
    }

    /** 一个连接的会话态：连接代不可变，协商结果随声明更新。 */
    private static final class Session {

        private final ConnectionEpoch epoch;
        private volatile CapabilityNegotiation.Result capabilities;

        private Session(ConnectionEpoch epoch) {
            this.epoch = epoch;
        }
    }
}
