package club.heiqi.qz_architect.client;

import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;

/**
 * 客户端蓝图大小偏好的提交与生效值缓存。
 *
 * <h3>提交时机（对齐 Qz-Miner 的客户端顺从形态）</h3>
 * <p>偏好保存后提交，且每个连接至少提交一次：判据是「连接可用 且（换了连接 或 本地值变了）」。
 * 新连接以客户端玩家实例身份变化为标志，因此进入世界、换服务器与重连都落在同一条判据上，
 * 不需要额外的连接事件接线。提交失败不消费记账，下一个 tick 自动重试——重试是判据的必然结果，
 * 不是额外状态；日志另按 {@link #FAILURE_LOG_INTERVAL_MS} 节流。</p>
 *
 * <h3>生效值只认服务端</h3>
 * <p>{@link #effectiveMaxBytes()} 只由服务端下发的 S2C 结果写入，客户端本地值不冒充它；
 * 换了连接立即失效（新连接的上限可能不同）。提交前预检与界面展示都用
 * {@link #preflightMaxBytes()}：本地意愿与服务端生效值取更严的一侧；未确认时只用本地意愿，
 * 服务端始终是权威判定方。</p>
 *
 * <h3>能力声明随连接提交</h3>
 * <p>新连接上先发本端内容能力声明（{@link BlueprintPlacementNetwork#sendCapabilityDeclaration()}），
 * 再发上限请求；服务端未收到可用声明时拒绝创建投影。两者共用同一条「换了连接」判据，不另建连接事件接线，
 * 但各自记账、各自重试：声明失败不连带上限同步失效，反之亦然。</p>
 */
public final class ClientBlueprintLimitSync {

    /** 生效值未确认的哨兵：服务端尚未回复本连接的请求。 */
    public static final int UNCONFIRMED = 0;

    /** 提交失败重试的日志节流窗口（毫秒）；重试本身每 tick 进行。 */
    private static final long FAILURE_LOG_INTERVAL_MS = 10000L;

    private static volatile int effectiveMaxBytes = UNCONFIRMED;
    private static volatile long lastFailureLogMillis;

    private final Minecraft minecraft;
    private boolean registered;

    /** 上次提交成功的客户端玩家实例（连接世代判据）。 */
    private Object submittedEndpoint;
    private int submittedMaxBytes = -1;
    /** 上次成功发出能力声明的客户端玩家实例。 */
    private Object declaredEndpoint;

    /**
     * @param minecraft 客户端实例
     */
    public ClientBlueprintLimitSync(Minecraft minecraft) {
        this.minecraft = Objects.requireNonNull(minecraft, "minecraft");
    }

    /** 注册客户端 tick（{@code ClientProxy.init} 调用，幂等）。 */
    public synchronized void register() {
        if (registered) {
            return;
        }
        FMLCommonHandler.instance().bus().register(this);
        registered = true;
    }

    public synchronized void unregister() {
        if (!registered) return;
        FMLCommonHandler.instance().bus().unregister(this);
        registered = false;
    }

    /**
     * 记录服务端下发的生效值（客户端主线程调用）。
     *
     * @param effectiveBytes 服务端夹取后的生效上限；非正视为未确认
     */
    public static void acceptEffectiveLimit(int effectiveBytes) {
        effectiveMaxBytes = effectiveBytes > 0 ? effectiveBytes : UNCONFIRMED;
    }

    /** @return 服务端确认过的生效上限；未确认时为 {@link #UNCONFIRMED} */
    public static int effectiveMaxBytes() {
        return effectiveMaxBytes;
    }

    /**
     * 客户端预检与展示的上限：本地意愿与服务端生效值取更严的一侧。
     *
     * @return 预检上限（字节）
     */
    public static int preflightMaxBytes() {
        int local = QzArchitectClientConfig.maxBlueprintBytes();
        int confirmed = effectiveMaxBytes;
        return confirmed > 0 && confirmed < local ? confirmed : local;
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Object endpoint = minecraft.thePlayer;
        if (endpoint == null || minecraft.getNetHandler() == null) {
            forgetConnection();
            return;
        }
        if (endpoint != declaredEndpoint) {
            try {
                // 可靠通道保序：声明一定先于玩家之后发起的创建到达服务端
                BlueprintPlacementNetwork.sendCapabilityDeclaration();
                declaredEndpoint = endpoint;
            } catch (RuntimeException failure) {
                logFailureThrottled("capability declaration", failure);
            }
        }
        int requested = QzArchitectClientConfig.maxBlueprintBytes();
        if (endpoint == submittedEndpoint && requested == submittedMaxBytes) {
            return;
        }
        if (endpoint != submittedEndpoint) {
            // 新连接：上一个连接的生效值可能来自另一台上限不同的服务器
            effectiveMaxBytes = UNCONFIRMED;
        }
        try {
            BlueprintPlacementNetwork.sendLimitRequest(requested);
            submittedEndpoint = endpoint;
            submittedMaxBytes = requested;
        } catch (RuntimeException failure) {
            logFailureThrottled("blueprint size preference", failure);
        }
    }

    /** 连接消失：生效值与提交记账都属于上一个连接，一并作废。 */
    private void forgetConnection() {
        declaredEndpoint = null;
        if (submittedEndpoint == null) {
            return;
        }
        submittedEndpoint = null;
        submittedMaxBytes = -1;
        effectiveMaxBytes = UNCONFIRMED;
    }

    private static void logFailureThrottled(String what, RuntimeException failure) {
        long now = System.currentTimeMillis();
        if (now - lastFailureLogMillis < FAILURE_LOG_INTERVAL_MS) {
            return;
        }
        lastFailureLogMillis = now;
        QzArchitect.LOG.warn("Could not submit the client {}; will retry", what, failure);
    }
}
