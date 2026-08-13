package club.heiqi.qz_architect.integration;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;

/**
 * 多人服务器安全设计的服务器配置入口（多人服务器安全设计.md 第七节）。
 *
 * <p>项目无 Forge Configuration 体系，采用轻量 static 配置类：默认值在类初始化时
 * 由 JVM 系统属性 {@code -Dqz_architect.<key>=<value>} 覆盖一次，随后经
 * {@link #reload()}（含 static initializer 与 CommonProxy.preInit 的显式调用）固化。
 * 所有键均开放上调；调大即自觉放宽对应资源限制，风险由服务器运维承担。</p>
 *
 * <p>键清单：maxQzbpBytes（默认 16777216）、maxNbtDepth（默认 16）以及 decode policy
 * 覆盖项 maxDimension/maxCellCount/maxTotalStates/maxTotalStringBytes/maxStringBytes/
 * maxPropertiesPerState/maxTotalProperties/maxDiscreteYawSteps/maxTileEntityPayloadBytes/
 * maxDecompressedTileEntityPayloadBytes（默认同 {@link BlueprintDecodePolicy#strictDefaults()}）。</p>
 *
 * <p>注意：maxQzbpBytes 调大至超过 UILib 16MB 逻辑消息上限时，需同步放宽 UILib 侧
 * 配置，否则 UILib 上限会先行拒绝（本次不修改 UILib 仓库）。</p>
 */
public final class ServerPlacementConfig {

    public static final String PROPERTY_PREFIX = "qz_architect.";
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

    /** 重新从系统属性读取全部配置项；非法或非正值回落默认。 */
    public static void reload() {
        maxQzbpBytes = positiveInt("maxQzbpBytes", DEFAULT_MAX_QZBP_BYTES);
        maxNbtDepth = positiveInt("maxNbtDepth", DEFAULT_MAX_NBT_DEPTH);
        maxDimension = positiveLong("maxDimension", BlueprintDecodePolicy.STRICT_MAX_DIMENSION);
        maxCellCount = positiveLong("maxCellCount", BlueprintDecodePolicy.STRICT_MAX_CELL_COUNT);
        maxStringBytes = positiveLong("maxStringBytes", BlueprintDecodePolicy.STRICT_MAX_STRING_BYTES);
        maxTotalStringBytes = positiveLong("maxTotalStringBytes", BlueprintDecodePolicy.STRICT_MAX_TOTAL_STRING_BYTES);
        maxTotalStates = positiveLong("maxTotalStates", BlueprintDecodePolicy.STRICT_MAX_TOTAL_STATES);
        maxPropertiesPerState =
            positiveLong("maxPropertiesPerState", BlueprintDecodePolicy.STRICT_MAX_PROPERTIES_PER_STATE);
        maxTotalProperties = positiveLong("maxTotalProperties", BlueprintDecodePolicy.STRICT_MAX_TOTAL_PROPERTIES);
        maxDiscreteYawSteps =
            positiveLong("maxDiscreteYawSteps", BlueprintDecodePolicy.STRICT_MAX_DISCRETE_YAW_STEPS);
        maxTileEntityPayloadBytes =
            positiveLong("maxTileEntityPayloadBytes", BlueprintDecodePolicy.STRICT_MAX_TILE_ENTITY_PAYLOAD_BYTES);
        maxDecompressedTileEntityPayloadBytes = positiveLong(
            "maxDecompressedTileEntityPayloadBytes",
            BlueprintDecodePolicy.STRICT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES);
    }

    /** qzbp 字节硬上限：先于任何解码的快速失败闸，默认 16MB，可调大。 */
    public static int getMaxQzbpBytes() {
        return maxQzbpBytes;
    }

    /** NBT 嵌套深度解析层数上限：默认 16，可调大以应对深层嵌套的奇怪模组结构。 */
    public static int getMaxNbtDepth() {
        return maxNbtDepth;
    }

    public static int getMaxTileEntityPayloadBytes() {
        return (int) maxTileEntityPayloadBytes;
    }

    public static int getMaxDecompressedTileEntityPayloadBytes() {
        return (int) maxDecompressedTileEntityPayloadBytes;
    }

    /** 服务器放置请求使用的收紧 decode policy（九项，全部可由系统属性覆盖）。 */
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
        long value = positiveLong(key, fallback);
        return value > Integer.MAX_VALUE ? fallback : (int) value;
    }

    private static long positiveLong(String key, long fallback) {
        String raw = System.getProperty(PROPERTY_PREFIX + key);
        if (raw == null) {
            return fallback;
        }
        try {
            long value = Long.parseLong(raw.trim());
            return value > 0 ? value : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
