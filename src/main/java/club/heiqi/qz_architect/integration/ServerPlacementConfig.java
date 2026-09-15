package club.heiqi.qz_architect.integration;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;

/**
 * 多人服务器安全设计的服务器配置入口（多人服务器安全设计.md 第七节）。
 *
 * <p>限额的唯一真源是服务端 config 目录下的 UILib 配置层 YAML（{@code config/qz_architect.yaml}，
 * 键声明见 {@link QzArchitectConfigSchema}，运维写入口是原版指令 {@code /qz_architect config}）；
 * 本类只持有从配置层读出的 static 快照，由 {@link #reload()} 全量重读刷新。</p>
 *
 * <p>读取语义：YAML 里 12 个键都是带引号的十进制整数字面量，文本能解析为整数且落在
 * {@link QzArchitectConfigSchema#range(String)} 内才生效；读不到、为 null、非整数、非正、越界
 * （含两个 payload 键与 maxQzbpBytes 的 int 域上限）一律回落内置默认，越界值另留一条 WARN 日志。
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
     * 从配置层全量重读并刷新 static 快照；读不到或非法值回落内置默认。
     *
     * <p>整数解析与取值域校验都在 {@link QzArchitectConfigBootstrap#longValue(String)} 内完成
     * （真源是 {@link QzArchitectConfigSchema#range(String)}），这里只负责「没有合法值就用内置默认」。</p>
     *
     * <p>调用点：类初始化、{@code CommonProxy.preInit}（bootstrap 之后）与
     * {@code ServerConfigMutationService} 的 set/reload 成功路径。</p>
     */
    public static void reload() {
        maxQzbpBytes = intOrDefault(QzArchitectConfigSchema.MAX_QZBP_BYTES, DEFAULT_MAX_QZBP_BYTES);
        maxNbtDepth = intOrDefault(QzArchitectConfigSchema.MAX_NBT_DEPTH, DEFAULT_MAX_NBT_DEPTH);
        maxDimension = longOrDefault(QzArchitectConfigSchema.MAX_DIMENSION, BlueprintDecodePolicy.STRICT_MAX_DIMENSION);
        maxCellCount = longOrDefault(QzArchitectConfigSchema.MAX_CELL_COUNT, BlueprintDecodePolicy.STRICT_MAX_CELL_COUNT);
        maxStringBytes =
            longOrDefault(QzArchitectConfigSchema.MAX_STRING_BYTES, BlueprintDecodePolicy.STRICT_MAX_STRING_BYTES);
        maxTotalStringBytes = longOrDefault(
            QzArchitectConfigSchema.MAX_TOTAL_STRING_BYTES, BlueprintDecodePolicy.STRICT_MAX_TOTAL_STRING_BYTES);
        maxTotalStates =
            longOrDefault(QzArchitectConfigSchema.MAX_TOTAL_STATES, BlueprintDecodePolicy.STRICT_MAX_TOTAL_STATES);
        maxPropertiesPerState = longOrDefault(
            QzArchitectConfigSchema.MAX_PROPERTIES_PER_STATE, BlueprintDecodePolicy.STRICT_MAX_PROPERTIES_PER_STATE);
        maxTotalProperties = longOrDefault(
            QzArchitectConfigSchema.MAX_TOTAL_PROPERTIES, BlueprintDecodePolicy.STRICT_MAX_TOTAL_PROPERTIES);
        maxDiscreteYawSteps = longOrDefault(
            QzArchitectConfigSchema.MAX_DISCRETE_YAW_STEPS, BlueprintDecodePolicy.STRICT_MAX_DISCRETE_YAW_STEPS);
        maxTileEntityPayloadBytes = longOrDefault(
            QzArchitectConfigSchema.MAX_TILE_ENTITY_PAYLOAD_BYTES,
            BlueprintDecodePolicy.STRICT_MAX_TILE_ENTITY_PAYLOAD_BYTES);
        maxDecompressedTileEntityPayloadBytes = longOrDefault(
            QzArchitectConfigSchema.MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES,
            BlueprintDecodePolicy.STRICT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES);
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

    /**
     * 读取一个 int 域键。
     *
     * @param key schema 键名
     * @param fallback 读不到/非法时的内置默认
     * @return 生效值或 fallback
     */
    private static int intOrDefault(String key, int fallback) {
        Long configured = QzArchitectConfigBootstrap.longValue(key);
        // 这些键的 schema Range 上限就是 Integer.MAX_VALUE，窄化不会截断
        return configured == null ? fallback : configured.intValue();
    }

    /**
     * 读取一个 long 域键。
     *
     * @param key schema 键名
     * @param fallback 读不到/非法时的内置默认
     * @return 生效值或 fallback
     */
    private static long longOrDefault(String key, long fallback) {
        Long configured = QzArchitectConfigBootstrap.longValue(key);
        return configured == null ? fallback : configured.longValue();
    }
}
