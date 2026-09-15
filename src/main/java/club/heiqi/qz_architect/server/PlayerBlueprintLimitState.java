package club.heiqi.qz_architect.server;

import java.util.UUID;

/**
 * 单个玩家的蓝图字节上限运行态（纯 JDK）。
 *
 * <p>只活在进程内：不落盘、不回写任何一侧的配置文件，玩家离线即由
 * {@link ServerBlueprintLimitRegistry} 丢弃，下一个会话重新由客户端提交建立。
 * 两个字段的语义差是全部要点：{@code requestedMaxBytes} 是客户端最近一次提交的意愿值
 * （{@code <= 0} = 尚未提交），{@code effectiveMaxBytes} 是经 {@link BlueprintLimitClamp}
 * 夹取后的生效值——受理点只认后者。</p>
 *
 * <p>服务端上限经指令改动后由 {@link #revalidate(int)} 用<b>同一个</b>意愿值重夹：
 * 下调立即收紧在线玩家的生效值，上调也不会超过客户端自己的意愿。</p>
 */
public final class PlayerBlueprintLimitState {

    private final UUID playerId;
    private volatile int requestedMaxBytes;
    private volatile int effectiveMaxBytes;

    /**
     * @param playerId 玩家 UUID
     */
    public PlayerBlueprintLimitState(UUID playerId) {
        if (playerId == null) {
            throw new IllegalArgumentException("playerId must not be null");
        }
        this.playerId = playerId;
    }

    /**
     * 受理一次 C2S 请求：记录意愿值并按服务端上限夹取。
     *
     * @param requestedMaxBytes 客户端请求的蓝图字节上限
     * @param serverLimitBytes  服务端 YAML 上限
     */
    public void acceptRequest(int requestedMaxBytes, int serverLimitBytes) {
        this.requestedMaxBytes = requestedMaxBytes;
        this.effectiveMaxBytes = BlueprintLimitClamp.clamp(requestedMaxBytes, serverLimitBytes);
    }

    /**
     * 服务端上限变更后的重夹：意愿值不变，只重算生效值。
     *
     * @param serverLimitBytes 新的服务端 YAML 上限
     * @return 重夹后的生效值
     */
    public int revalidate(int serverLimitBytes) {
        int next = BlueprintLimitClamp.clamp(requestedMaxBytes, serverLimitBytes);
        this.effectiveMaxBytes = next;
        return next;
    }

    /** @return 玩家 UUID */
    public UUID getPlayerId() {
        return playerId;
    }

    /** @return 客户端最近一次提交的意愿值；{@code <= 0} 表示尚未提交 */
    public int getRequestedMaxBytes() {
        return requestedMaxBytes;
    }

    /** @return 受理点消费的生效上限 */
    public int getEffectiveMaxBytes() {
        return effectiveMaxBytes;
    }
}
