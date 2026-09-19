package club.heiqi.qz_architect.integration;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;

/**
 * 多人服务器安全设计的服务器配置入口（多人服务器安全设计.md 第七节）。
 *
 * <p><b>限额的运行态真源是本类的 {@code static volatile} 字段</b>（不是 YAML）：YAML
 * （{@code config/qz_architect.yaml}，键声明见 {@link QzArchitectConfigSchema}）是持久化副本，由
 * {@code CommonProxy.preInit} 的 bootstrap 与 {@link #reload()} 读入运行态；运维写入口是原版指令
 * {@code /qz_architect config}，set/reload 成功后立即 {@link #reload()} 刷新运行态，因此**不存在
 * 「需重启才生效」的键**。</p>
 *
 * <p><b>读取契约</b>：所有 getter 都是「取当下的运行态值」，不缓存、不要求重启。任何长期存活的对象
 * 都<b>不得</b>把限额复制进自己的字段——那样会在指令改值后继续用旧值，把已经生效的运行态改动静默地
 * 变成「需重启」（用户 2026-09-17 裁定：配置的正确形态是运行内存为权威，指令 / 游戏内操作直接改运行态
 * 并即时生效）。需要「一次调用内一致」的场景，应在一次调用内取一次并向下传参，而不是存字段。</p>
 *
 * <p>读取语义：YAML 里 13 个键都是数值，取值须能精确解释为整数且落在
 * {@link QzArchitectConfigSchema#range(String)} 内才生效；读不到、为 null、非数值、带小数、非正、越界
 * （含两个 payload 键与 maxQzbpBytes 的 int 域上限）一律回落内置默认，非法值另留一条 WARN 日志。
 * 类初始化早于 {@link QzArchitectConfigBootstrap#bootstrap(java.io.File)} 时配置层为空，
 * 全部键回落内置默认——既不会抛异常，也不会把「读不到」当成 0。</p>
 *
 * <p>键清单：maxQzbpBytes（默认 16777216）、maxNbtDepth（默认 16）、cellsPerShard（默认 64，捕获传输的片上界）以及 decode policy 覆盖项
 * maxDimension/maxCellCount/maxTotalStates/maxTotalStringBytes/maxStringBytes/maxPropertiesPerState/
 * maxTotalProperties/maxDiscreteYawSteps/maxTileEntityPayloadBytes/maxDecompressedTileEntityPayloadBytes
 * （默认同 {@link BlueprintDecodePolicy#strictDefaults()}）。所有键均开放上调；
 * 调大即自觉放宽对应资源限制，风险由服务器运维承担。</p>
 *
 * <p>注意：maxQzbpBytes 调大至超过 UILib 16MB 逻辑消息上限时，需同步放宽 UILib 侧配置，
 * 否则 UILib 上限会先行拒绝（本次不修改 UILib 仓库）。</p>
 */
public final class ServerPlacementConfig {

    /** 运行态快照的读写单位：getter 每次直接读 volatile 字段（无缓存、无快照对象）。 */
    public static final int DEFAULT_MAX_QZBP_BYTES = 16 * 1024 * 1024;
    public static final int DEFAULT_MAX_NBT_DEPTH = 16;
    /** 捕获传输的片上界默认值：每片 64 个 cell（每个 cell = 16³ cube）。 */
    public static final int DEFAULT_CELLS_PER_SHARD = 64;

    private static volatile int maxQzbpBytes = DEFAULT_MAX_QZBP_BYTES;
    private static volatile int maxNbtDepth = DEFAULT_MAX_NBT_DEPTH;
    private static volatile int cellsPerShard = DEFAULT_CELLS_PER_SHARD;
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
        cellsPerShard = intOrDefault(QzArchitectConfigSchema.CELLS_PER_SHARD, DEFAULT_CELLS_PER_SHARD);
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

    /** 捕获传输的片上界：每片最多承载多少个 cell（每个 cell = 16³ cube），默认 64。 */
    public static int getCellsPerShard() {
        return cellsPerShard;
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

    /**
     * qzbp 字节总量是否超过服务器硬上限。
     *
     * <p><b>本判据当前没有 main 调用者</b>：受理期的真闸在 {@code ServerBlueprintLimitRegistry} 与
     * {@code ServerBlueprintPlacementManager:124} 的尺寸预检（回 {@code BLUEPRINT_TOO_LARGE(5)}）。
     * 保留它是为了让"读当下运行态值"这件事有一个可断言的入口（{@code ServerPlacementConfigTest} 压的
     * 就是它与运行态一致），因此<b>不要</b>据此认为它是防线。</p>
     */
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
