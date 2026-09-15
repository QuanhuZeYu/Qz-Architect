package club.heiqi.qz_architect.server;

/**
 * C2S 蓝图大小偏好的服务端夹取规则（纯算术，零 MC / UILib 依赖）。
 *
 * <p>三段式的落点是「配置文件 → 指令 → 网络运行态」：两侧 YAML 各自是自己的权威，
 * 指令 {@code /qz_architect config} 只写服务端上限，本类与 {@link PlayerBlueprintLimitState}
 * 只维护进程内的每玩家运行态。夹取规则只有一条：{@code Math.min(客户端请求, 服务端上限)}，
 * <b>绝不因客户端请求放大上限</b>；请求缺失或非正（尚未提交、或线上畸形帧解出的非正数）
 * 一律回落服务端上限，等价于引入本通道前的既有行为。</p>
 *
 * <p>限额的唯一真源仍是服务端 {@code config/qz_architect.yaml} 的 {@code server.maxQzbpBytes}
 * （见 {@code ServerPlacementConfig}）；夹取结果不写回任何一侧的配置文件。</p>
 */
public final class BlueprintLimitClamp {

    /** 生效上限不可用的哨兵：服务端上限非正时受理点据此拒绝一切蓝图，而不是放行。 */
    public static final int UNAVAILABLE = 0;

    private BlueprintLimitClamp() {}

    /**
     * 夹取一份客户端请求。
     *
     * @param requestedMaxBytes 客户端请求的蓝图字节上限；{@code <= 0} 视为未请求
     * @param serverLimitBytes  服务端 YAML 上限
     * @return 生效上限；服务端上限不可用时为 {@link #UNAVAILABLE}
     */
    public static int clamp(int requestedMaxBytes, int serverLimitBytes) {
        if (serverLimitBytes <= 0) {
            // 服务端读取语义保证非法 YAML 值回落正的内置默认，此处只防「真源不可用」时被请求放大
            return UNAVAILABLE;
        }
        return requestedMaxBytes > 0 ? Math.min(requestedMaxBytes, serverLimitBytes) : serverLimitBytes;
    }
}
