package club.heiqi.qz_architect.server;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.network.CapabilityManifest;
import club.heiqi.qz_architect.network.CapabilityNegotiation;
import club.heiqi.qz_architect.network.ConnectionEpoch;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import net.minecraft.entity.player.EntityPlayerMP;

/**
 * 服务端每玩家会话态：连接代与该连接上的能力协商结果。
 *
 * <p><b>连接代</b>：上游 {@code NetReceiveContext} 不提供会话标识，入站帧在网络线程捕获
 * {@link #epochOf}，进入主线程后先比对 {@link #isCurrent} 再执行。代号取自进程内单调计数器，
 * 因此玩家登出后重新登录拿到的一定是新值——若按玩家从 0 重新计数，登出前排队的任务会在新会话里被误认为当前代。</p>
 *
 * <p><b>会话绑定玩家实例</b>：同一 UUID 的新旧连接是两个不同的玩家实例。登录事件为新实例开会话
 * （{@link #begin}）并替换旧实例的残留；网络线程只为<b>会话所属实例</b>给出代号，旧实例的迟到帧拿不到新会话的代号。
 * 登出（{@link #end}）只结束所属实例自己的会话：顶号时旧实例的登出事件可能晚于新实例登录，不能把新会话作废。
 * 首帧先于登录事件到达时按发送实例懒建会话，登录事件随后沿用它，已收到的声明不被冲掉。</p>
 *
 * <p><b>能力协商</b>：客户端每个连接声明一次本端能力清单，服务端以本进程冻结的规则快照协商并按会话保存结果。
 * 创建投影前由 {@link #refusal} 判定：未声明、或协商被拒，都返回带原因的诊断，调用方据此拒绝并记日志；
 * 拒绝不得降级成放行。</p>
 *
 * <p>运行态有界：键是玩家 UUID，登出与服务端停止时清空。唯一的例外是旧实例在登出之后才被读到的迟到帧
 * 懒建的会话，它按 UUID 占一项，在该玩家下次登录或服务端停止时被替换 / 清空。</p>
 */
public final class ServerSessionRegistry {

    private static final ServerSessionRegistry INSTANCE = new ServerSessionRegistry();

    /** 进程内连接代计数器：所有玩家共用，保证登出重登后的代号不与旧会话相等。 */
    private static final AtomicLong EPOCHS = new AtomicLong();

    private final Map<UUID, Session> sessions = new ConcurrentHashMap<UUID, Session>();
    private volatile boolean registered;

    private ServerSessionRegistry() {}

    /** @return 进程内唯一实例 */
    public static ServerSessionRegistry getInstance() {
        return INSTANCE;
    }

    /** 注册登录 / 登出钩子（{@code CommonProxy.init} 调用，幂等）。 */
    public synchronized void register() {
        if (registered) {
            return;
        }
        FMLCommonHandler.instance().bus().register(this);
        registered = true;
    }

    /**
     * 登录：为该玩家实例开会话。已有会话属于同一实例（首帧先到懒建的）时沿用，否则换成新代号。
     *
     * @param player 玩家 UUID
     * @param owner  登录的玩家实例
     */
    public void begin(UUID player, Object owner) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(owner, "owner");
        Session existing = sessions.get(player);
        if (existing != null && existing.owner == owner) {
            return;
        }
        sessions.put(player, new Session(owner, ConnectionEpoch.of(EPOCHS.incrementAndGet())));
    }

    /**
     * 当前连接代（网络线程可调用）。
     *
     * @param player 玩家 UUID
     * @param owner  发送该帧的玩家实例
     * @return 该实例所属会话的连接代；会话已属于另一个实例时为 null（旧连接的迟到帧，调用方应丢弃）
     */
    public ConnectionEpoch epochOf(UUID player, Object owner) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(owner, "owner");
        Session session = sessions.get(player);
        if (session == null) {
            // 首帧先于登录事件：按发送实例懒建，登录事件随后沿用
            Session created = new Session(owner, ConnectionEpoch.of(EPOCHS.incrementAndGet()));
            Session raced = sessions.putIfAbsent(player, created);
            session = raced == null ? created : raced;
        }
        return session.owner == owner ? session.epoch : null;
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
     * 受理一次能力声明（服务端主线程，调用方已按连接代确认帧属于当前会话）：
     * 与本进程冻结的规则快照协商并保存到当前会话，拒绝原因写日志。
     *
     * <p>声明帧解码失败时不会走到这里，会话保留上一次的协商结果：那只是沿用该连接自己先前的声明，不越权。</p>
     *
     * @param player   玩家 UUID
     * @param declared 客户端声明
     * @return 协商结果
     */
    public CapabilityNegotiation.Result declare(UUID player, CapabilityManifest declared) {
        // 两端都以本进程已冻结的规则快照声明能力；环境事实当前没有运行期来源，如实声明为未知
        CapabilityNegotiation.Result result = CapabilityNegotiation.negotiate(declared,
            CapabilityManifest.serverCapabilities(EnvironmentManifest.unknown(), MinecraftContributions.snapshot()));
        Session session = player == null ? null : sessions.get(player);
        if (session != null) {
            session.capabilities = result;
        }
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
     * 会话结束：只丢弃属于该实例的会话，登出前排队的任务随之作废。
     *
     * @param player 玩家 UUID
     * @param owner  登出的玩家实例
     */
    public void end(UUID player, Object owner) {
        if (player == null) {
            return;
        }
        Session session = sessions.get(player);
        if (session != null && session.owner == owner) {
            sessions.remove(player, session);
        }
    }

    /**
     * 玩家登录：为新实例开会话。
     *
     * @param event 登录事件
     */
    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event == null || event.player == null || event.player.getUniqueID() == null) {
            return;
        }
        begin(event.player.getUniqueID(), event.player);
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
        end(event.player.getUniqueID(), event.player);
    }

    /**
     * 重生只更换玩家对象，不更换网络连接。保留该连接的协商结果与代号；
     * 旧对象的排队帧仍由传输 Peer 的 handler.playerEntity 身份门禁拒绝。
     */
    @SubscribeEvent
    public void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (!(event.player instanceof EntityPlayerMP)) return;
        EntityPlayerMP current = (EntityPlayerMP) event.player;
        UUID id = current.getUniqueID();
        sessions.computeIfPresent(id, (key, previous) -> {
            if (previous.owner == current) return previous;
            if (!(previous.owner instanceof EntityPlayerMP)) return previous;
            EntityPlayerMP old = (EntityPlayerMP) previous.owner;
            if (old.playerNetServerHandler != current.playerNetServerHandler) return previous;
            Session next = new Session(current, previous.epoch);
            next.capabilities = previous.capabilities;
            return next;
        });
    }

    /** 服务端停止：清空全部会话。 */
    public void clear() {
        sessions.clear();
    }

    /** 一个连接的会话态：所属实例与连接代不可变，协商结果随声明更新。 */
    private static final class Session {

        private final Object owner;
        private final ConnectionEpoch epoch;
        private volatile CapabilityNegotiation.Result capabilities;

        private Session(Object owner, ConnectionEpoch epoch) {
            this.owner = owner;
            this.epoch = epoch;
        }
    }
}
