package club.heiqi.qz_architect.integration;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;

/**
 * 多人服务器安全设计的服务器配置入口（多人服务器安全设计.md 第七节）。
 *
 * <p>限额的唯一真源是服务端 config 目录下的 UILib 配置层 YAML（{@code config/qz_architect.yaml}，
 * 键声明见 {@link QzArchitectConfigSchema}，运维写入口是原版指令 {@code /qz_architect config}）；
 * 本类只持有从配置层读出的 static 快照，由 {@link #reload()} 全量重读刷新。</p>
 *
 * <p>读取语义：正值且为整数才生效；非法、非正、非整数、超 int 域（两个 payload 键）一律回落内置默认。
 * 类初始化早于 {@link QzArchitectConfigBootstrap#bootstrap(java.io.File)} 时配置层为空，
 * 全部键回落内置默认——既不会抛异常，也不会把「读不到」当成 0。</p>
 *
 * <p>键清单：maxQzbpBytes（默认 16777216）、maxNbtDepth（默认 16）以及 decode policy 覆盖项
 * maxDimension/maxCellCount/maxTotalStates/maxTotalStringBytes/maxStringBytes/maxPropertiesPerState/
 * maxTotalProperties/maxDiscreteYawSteps/maxTileEntityPayloadBytes/maxDecompressedTileEntityPayloadBytes
 * （默认同 {@link BlueprintDecodePolicy#strictDefaults()}）。所有键均开放上调；
 * 调大即自觉放宽对应资源限制，风险由服务器运维承担。</p>
 *
 * <p>注意：maxQzbpBytes 调大至超过 UILib 16MB 逻辑消息上限时，需同步放宽 UILib 侧配置，
 * 否则 UILib 上限会先行拒绝（本次不修改 UILib 仓库）。</p>
 */
public final class ServerPlacementConfig {

    public static final int DEFAULT_MAX_QZBP_BYTES = 16 * 1024 * 1024;
    public static final int DEFAULT_MAX_NBT_DEPTH = 16;

    private static volatile int maxQzbpBytes = DEFAULT_MAX_QZBP_BYTES;
    private static volatile int maxNbtDepth = DEFAULT_MAX_NBT_DEPTH;
    private static volatile long maxDimension = BlueprintDecodePolicy.STRICT_MAX_DIMENSION;
    private static volatile long maxCellCount = BlueprintDecodePolicy.STRICT_MAX_CELL_COUNT;
    private static volatile long maxStringBytes = BlueprintDecodePolicy.STRICT_MAX_STRING_BYTES;
    private static volatile long maxTotalStringBytes = BlueprintDecodePolicy.STRICT_MAX_TOTAL_STRING_BYTES;
    private static volatile long maxTotalStates = BlueprintDecodePolicy.STRICT_MAX_TOTAL_STATES;
    private static volatile long maxPropertiesPerState = BlueprintDecodePolicy.STRICT_MAX_PROPERTIES_PER_STATE;
    private static volatile long maxTotalProperties = BlueprintDecodePolicy.STRICT_MAX_TOTAL_PROPERTIES;
    private static volatile long maxDiscreteYawSteps = BlueprintDecodePolicy.STRICT_MAX_DISCRETE_YAW_STEPS;
    private static volatile long maxTileEntityPayloadBytes =
        BlueprintDecodePolicy.STRICT_MAX_TILE_ENTITY_PAYLOAD_BYTES;
    private static volatile long maxDecompressedTileEntityPayloadBytes =
        BlueprintDecodePolicy.STRICT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES;

    static {
        reload();
    }

    private ServerPlacementConfig() {}

    /**
     * 从配置层全量重读并刷新 static 快照；非法或非正值回落内置默认。
     *
     * <p>调用点：类初始化、{@code CommonProxy.preInit}（bootstrap 之后）与
     * {@code ServerConfigMutationService} 的 set/reload 成功路径。</p>
     */
    public static void reload() {
        maxQzbpBytes = positiveInt(QzArchitectConfigSchema.MAX_QZBP_BYTES, DEFAULT_MAX_QZBP_BYTES);
        // 深度上限与 schema 的 range 同源：手改 YAML 超 512 也回落内置默认
        maxNbtDepth = positiveInt(QzArchitectConfigSchema.MAX_NBT_DEPTH, DEFAULT_MAX_NBT_DEPTH,
            (int) QzArchitectConfigSchema.NBT_DEPTH_MAX);
        maxDimension = positiveLong(QzArchitectConfigSchema.MAX_DIMENSION, BlueprintDecodePolicy.STRICT_MAX_DIMENSION);
        maxCellCount = positiveLong(QzArchitectConfigSchema.MAX_CELL_COUNT, BlueprintDecodePolicy.STRICT_MAX_CELL_COUNT);
        maxStringBytes =
            positiveLong(QzArchitectConfigSchema.MAX_STRING_BYTES, BlueprintDecodePolicy.STRICT_MAX_STRING_BYTES);
        maxTotalStringBytes = positiveLong(
            QzArchitectConfigSchema.MAX_TOTAL_STRING_BYTES, BlueprintDecodePolicy.STRICT_MAX_TOTAL_STRING_BYTES);
        maxTotalStates =
            positiveLong(QzArchitectConfigSchema.MAX_TOTAL_STATES, BlueprintDecodePolicy.STRICT_MAX_TOTAL_STATES);
        maxPropertiesPerState = positiveLong(
            QzArchitectConfigSchema.MAX_PROPERTIES_PER_STATE, BlueprintDecodePolicy.STRICT_MAX_PROPERTIES_PER_STATE);
        maxTotalProperties = positiveLong(
            QzArchitectConfigSchema.MAX_TOTAL_PROPERTIES, BlueprintDecodePolicy.STRICT_MAX_TOTAL_PROPERTIES);
        maxDiscreteYawSteps = positiveLong(
            QzArchitectConfigSchema.MAX_DISCRETE_YAW_STEPS, BlueprintDecodePolicy.STRICT_MAX_DISCRETE_YAW_STEPS);
        maxTileEntityPayloadBytes = positiveLong(
            QzArchitectConfigSchema.MAX_TILE_ENTITY_PAYLOAD_BYTES,
            BlueprintDecodePolicy.STRICT_MAX_TILE_ENTITY_PAYLOAD_BYTES, Integer.MAX_VALUE);
        maxDecompressedTileEntityPayloadBytes = positiveLong(
            QzArchitectConfigSchema.MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES,
            BlueprintDecodePolicy.STRICT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES, Integer.MAX_VALUE);
    }

    /** qzbp 字节硬上限：先于任何解码的快速失败闸，默认 16MB，可调大。 */
    public static int getMaxQzbpBytes() {
        return maxQzbpBytes;
    }

    /** NBT 嵌套深度解析层数上限：默认 16，可调大以应对深层嵌套的奇怪模组结构（上限 512）。 */
    public static int getMaxNbtDepth() {
        return maxNbtDepth;
    }

    public static int getMaxTileEntityPayloadBytes() {
        return (int) maxTileEntityPayloadBytes;
    }

    public static int getMaxDecompressedTileEntityPayloadBytes() {
        return (int) maxDecompressedTileEntityPayloadBytes;
    }

    /** 服务器放置请求使用的收紧 decode policy（十项，全部由配置层 12 键驱动）。 */
    public static BlueprintDecodePolicy decodePolicy() {
        return BlueprintDecodePolicy.builder()
            .maxDimension(maxDimension)
            .maxCellCount(maxCellCount)
            .maxStringBytes(maxStringBytes)
            .maxTotalStringBytes(maxTotalStringBytes)
            .maxTotalStates(maxTotalStates)
            .maxPropertiesPerState(maxPropertiesPerState)
            .maxTotalProperties(maxTotalProperties)
            .maxDiscreteYawSteps(maxDiscreteYawSteps)
            .maxTileEntityPayloadBytes(maxTileEntityPayloadBytes)
            .maxDecompressedTileEntityPayloadBytes(maxDecompressedTileEntityPayloadBytes)
            .build();
    }

    /** qzbp 字节总量是否超过服务器硬上限（对应 BLUEPRINT_TOO_LARGE）。 */
    public static boolean exceedsMaxQzbpBytes(int qzbpLength) {
        return qzbpLength > maxQzbpBytes;
    }

    private static int positiveInt(String key, int fallback) {
        return positiveInt(key, fallback, Integer.MAX_VALUE);
    }

    private static int positiveInt(String key, int fallback, int max) {
        return (int) positiveLong(key, fallback, max);
    }

    private static long positiveLong(String key, long fallback) {
        return positiveLong(key, fallback, Long.MAX_VALUE);
    }

    /**
     * 读配置层的一个正整数键。
     *
     * @param key schema 键名（不含区块前缀）
     * @param fallback 缺失/非法时的内置默认
     * @param max 可接受上限（含）；越界即视为非法
     * @return 生效值或 fallback
     */
    private static long positiveLong(String key, long fallback, long max) {
        Double configured = QzArchitectConfigBootstrap.numberValue(QzArchitectConfigSchema.path(key));
        if (configured == null) {
            return fallback;
        }
        double value = configured.doubleValue();
        if (!(value > 0) || value != Math.rint(value) || value > max) {
            return fallback;
        }
        return (long) value;
    }
}
