package club.heiqi.qz_architect.integration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import club.heiqi.config.schema.ConfigSchema;
import club.heiqi.config.schema.SectionSpec;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;

/**
 * Qz-Architect 服务端解码限额 Schema（server-safe，零 MC / LWJGL / UILib UI 依赖）。
 *
 * <p>12 个键同属 {@value #SECTION} 区块，全路径为 {@code server.<key>}；label 用键名本身、
 * helper 写人类可读说明与单位（UILib 配置层无 i18n 通道，label/helper 只能是字面量，这是已知缺口）。</p>
 *
 * <p><b>12 个键为什么是 NUMBER</b>：限额全是整数计数（字节 / 层 / 个 / 格），而 UILib 的 NUMBER 字段
 * 底层是 double，落盘会出现 {@code 16.0}、{@code 1.6777216E7} 这类形式（换算口径写在 README）。
 * 不选 STRING 的原因：UILib 的 disk 路径按字段类型做严格 NodeType 检查，手改 STRING 键时漏写引号
 * （{@code maxQzbpBytes: 16777216}）会被判为类型错误，进而触发整份文件的坏 YAML 恢复链、
 * 把运维其它手改值一起替换成默认值；NUMBER 键手写裸十进制整数能正常解析，代价只是文件里的浮点渲染，
 * 这个失败模式比「渲染难看」严重得多。整数与范围校验的真源是本类的 {@link #range(String)}
 * （UILib 侧不再声明 {@code range}，取舍见 {@link #create()}）：读值入口
 * {@link QzArchitectConfigBootstrap#longValue(String)} 越界即回落内置默认，
 * 指令写入口 {@link ServerConfigMutationService#set(String, String)} 越界即拒绝并给中文回执。</p>
 *
 * <p>默认值与 {@link ServerPlacementConfig} 的内置默认同源：maxQzbpBytes / maxNbtDepth 取该类的
 * {@code DEFAULT_*} 常量，九项 decode policy 取 {@link BlueprintDecodePolicy} 的 {@code STRICT_*}
 * 常量——两处都是编译期常量，引用不会触发对应类的初始化。</p>
 */
public final class QzArchitectConfigSchema {

    /** 配置区块名；全路径为 {@code server.<key>}。 */
    public static final String SECTION = "server";

    /** qzbp 字节硬上限键。 */
    public static final String MAX_QZBP_BYTES = "maxQzbpBytes";
    /** TileEntity NBT 嵌套深度上限键。 */
    public static final String MAX_NBT_DEPTH = "maxNbtDepth";
    /** 蓝图单轴尺寸上限键。 */
    public static final String MAX_DIMENSION = "maxDimension";
    /** 蓝图单元数量上限键。 */
    public static final String MAX_CELL_COUNT = "maxCellCount";
    /** 单字符串字节上限键。 */
    public static final String MAX_STRING_BYTES = "maxStringBytes";
    /** 字符串字节总量上限键。 */
    public static final String MAX_TOTAL_STRING_BYTES = "maxTotalStringBytes";
    /** 方块状态总数上限键。 */
    public static final String MAX_TOTAL_STATES = "maxTotalStates";
    /** 单状态属性数量上限键。 */
    public static final String MAX_PROPERTIES_PER_STATE = "maxPropertiesPerState";
    /** 属性总量上限键。 */
    public static final String MAX_TOTAL_PROPERTIES = "maxTotalProperties";
    /** 离散朝向步数上限键。 */
    public static final String MAX_DISCRETE_YAW_STEPS = "maxDiscreteYawSteps";
    /** 单个 TileEntity 压缩载荷字节上限键。 */
    public static final String MAX_TILE_ENTITY_PAYLOAD_BYTES = "maxTileEntityPayloadBytes";
    /** 单个 TileEntity 解压后载荷字节上限键。 */
    public static final String MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES = "maxDecompressedTileEntityPayloadBytes";

    /** 全部键共用的取值下限：限额是计数，必须为正。 */
    public static final long MIN_VALUE = 1L;

    /** maxNbtDepth 上限：1.7.10 原版 NBT 解析器硬深度 512，再深的结构原版先失败。 */
    public static final long NBT_DEPTH_MAX = 512L;

    /** 受 int 域限制的键上限：qzbp 总量与两个 payload 键最终都以 int 计数。 */
    public static final long INT_MAX = Integer.MAX_VALUE;

    /**
     * double 对 long 域的精确表示边界 2^63。
     *
     * <p>NUMBER 字段底层是 double，{@code (long)} 窄化对超过该边界或 NaN 的值会饱和/未定义，
     * 因此 {@link #exactInteger(Object)} 只接受 {@code [-2^63, 2^63)} 内的整数值。</p>
     */
    private static final double LONG_RANGE_LIMIT = 9.223372036854776E18D;

    /** 12 个键名（保序）；白名单与 {@code list} 输出顺序以此为准。 */
    private static final List<String> KEYS = Collections.unmodifiableList(Arrays.asList(
        MAX_QZBP_BYTES,
        MAX_NBT_DEPTH,
        MAX_DIMENSION,
        MAX_CELL_COUNT,
        MAX_STRING_BYTES,
        MAX_TOTAL_STRING_BYTES,
        MAX_TOTAL_STATES,
        MAX_PROPERTIES_PER_STATE,
        MAX_TOTAL_PROPERTIES,
        MAX_DISCRETE_YAW_STEPS,
        MAX_TILE_ENTITY_PAYLOAD_BYTES,
        MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES));

    /** 键名 → 整数取值域；与 {@link #KEYS} 同源，保序便于排错。 */
    private static final Map<String, Range> RANGES;

    static {
        Map<String, Range> ranges = new LinkedHashMap<String, Range>();
        ranges.put(MAX_QZBP_BYTES, new Range(MIN_VALUE, INT_MAX));
        ranges.put(MAX_NBT_DEPTH, new Range(MIN_VALUE, NBT_DEPTH_MAX));
        ranges.put(MAX_DIMENSION, new Range(MIN_VALUE, Long.MAX_VALUE));
        ranges.put(MAX_CELL_COUNT, new Range(MIN_VALUE, Long.MAX_VALUE));
        ranges.put(MAX_STRING_BYTES, new Range(MIN_VALUE, Long.MAX_VALUE));
        ranges.put(MAX_TOTAL_STRING_BYTES, new Range(MIN_VALUE, Long.MAX_VALUE));
        ranges.put(MAX_TOTAL_STATES, new Range(MIN_VALUE, Long.MAX_VALUE));
        ranges.put(MAX_PROPERTIES_PER_STATE, new Range(MIN_VALUE, Long.MAX_VALUE));
        ranges.put(MAX_TOTAL_PROPERTIES, new Range(MIN_VALUE, Long.MAX_VALUE));
        ranges.put(MAX_DISCRETE_YAW_STEPS, new Range(MIN_VALUE, Long.MAX_VALUE));
        ranges.put(MAX_TILE_ENTITY_PAYLOAD_BYTES, new Range(MIN_VALUE, INT_MAX));
        ranges.put(MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES, new Range(MIN_VALUE, INT_MAX));
        RANGES = Collections.unmodifiableMap(ranges);
    }

    private QzArchitectConfigSchema() {}

    /**
     * 构建不可变配置 Schema。
     *
     * <p><b>不声明 UILib 的 {@code range(min, max)}</b>：那是草稿/整表校验，
     * 运行中 {@code /qz_architect config reload} 会对磁盘全表跑内置校验，任一字段越界即整份拒绝并保留旧
     * Authority——与读值路径「越界只回落该键 + WARN、不牵连其它键」的语义直接冲突（同一份文件首启能起、
     * reload 却被拒）。首启 {@code ConfigManager.bootstrap} 本就不校验约束，声明 range 只会把两条路径
     * 劈成两种行为。取值范围真源因此仍是 {@link #range(String)}：读值入口回落、指令入口拒绝，
     * 两种语义各自明确。</p>
     *
     * @return ConfigSchema
     */
    public static ConfigSchema create() {
        return ConfigSchema.builder("qz_architect")
            .title("Qz Architect 服务器配置")
            .section(SECTION)
                .title("服务端")
                .number(MAX_QZBP_BYTES)
                    .defaultValue(Double.valueOf(ServerPlacementConfig.DEFAULT_MAX_QZBP_BYTES))
                    .label(MAX_QZBP_BYTES)
                    .helper("qzbp 字节硬上限：先于任何解码的快速失败闸，超限回 BLUEPRINT_TOO_LARGE；"
                            + "默认 16777216（16MiB）。调大到超过 UILib 16MiB 逻辑消息上限时需同步放宽 UILib 侧，"
                            + "否则 UILib 会先行拒绝")
                    .build()
                .number(MAX_NBT_DEPTH)
                    .defaultValue(Double.valueOf(ServerPlacementConfig.DEFAULT_MAX_NBT_DEPTH))
                    .label(MAX_NBT_DEPTH)
                    .helper("TileEntity NBT 嵌套深度解析层数上限，默认 16；上限 512 对齐 1.7.10 原版 NBT 解析器"
                            + "硬深度，再深的结构原版先失败")
                    .build()
                .number(MAX_DIMENSION)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_DIMENSION))
                    .label(MAX_DIMENSION)
                    .helper("蓝图单轴尺寸上限（格），默认 512")
                    .build()
                .number(MAX_CELL_COUNT)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_CELL_COUNT))
                    .label(MAX_CELL_COUNT)
                    .helper("蓝图非空单元数量上限（个），默认 4096")
                    .build()
                .number(MAX_STRING_BYTES)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_STRING_BYTES))
                    .label(MAX_STRING_BYTES)
                    .helper("单个字符串字段的 UTF-8 字节上限，默认 65536")
                    .build()
                .number(MAX_TOTAL_STRING_BYTES)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_TOTAL_STRING_BYTES))
                    .label(MAX_TOTAL_STRING_BYTES)
                    .helper("蓝图全部字符串字段的 UTF-8 字节总量上限，默认 4194304（4MiB）")
                    .build()
                .number(MAX_TOTAL_STATES)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_TOTAL_STATES))
                    .label(MAX_TOTAL_STATES)
                    .helper("蓝图方块状态总数上限（个），默认 65536")
                    .build()
                .number(MAX_PROPERTIES_PER_STATE)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_PROPERTIES_PER_STATE))
                    .label(MAX_PROPERTIES_PER_STATE)
                    .helper("单个方块状态的属性数量上限（个），默认 64")
                    .build()
                .number(MAX_TOTAL_PROPERTIES)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_TOTAL_PROPERTIES))
                    .label(MAX_TOTAL_PROPERTIES)
                    .helper("蓝图全部方块状态的属性总量上限（个），默认 262144")
                    .build()
                .number(MAX_DISCRETE_YAW_STEPS)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_DISCRETE_YAW_STEPS))
                    .label(MAX_DISCRETE_YAW_STEPS)
                    .helper("离散朝向（yaw）步数上限，默认 64")
                    .build()
                .number(MAX_TILE_ENTITY_PAYLOAD_BYTES)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_TILE_ENTITY_PAYLOAD_BYTES))
                    .label(MAX_TILE_ENTITY_PAYLOAD_BYTES)
                    .helper("单个 TileEntity NBT 压缩载荷字节上限，默认 1048576（1MiB）；"
                            + "取值受 int 域限制，超 2147483647 会被拒绝")
                    .build()
                .number(MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES)
                    .defaultValue(Double.valueOf(
                            BlueprintDecodePolicy.STRICT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES))
                    .label(MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES)
                    .helper("单个 TileEntity NBT 解压后字节上限，默认 4194304（4MiB）；"
                            + "取值受 int 域限制，超 2147483647 会被拒绝")
                    .build()
            .endSection()
            .build();
    }

    /**
     * 12 个键的全路径（保序，{@code server.<key>}）。
     *
     * @return 不可变全路径列表
     */
    public static List<String> paths() {
        List<String> paths = new ArrayList<String>(KEYS.size());
        for (String key : KEYS) {
            paths.add(SECTION + "." + key);
        }
        return Collections.unmodifiableList(paths);
    }

    /**
     * 键名转全路径。
     *
     * @param key 12 个键之一
     * @return {@code server.<key>}
     */
    public static String path(String key) {
        return SECTION + "." + key;
    }

    /**
     * 查一个键的整数取值域。
     *
     * @param key 键名（不含 {@code server.} 前缀）
     * @return 取值域；未知键返回 null
     */
    public static Range range(String key) {
        return key == null ? null : RANGES.get(key);
    }

    /**
     * 按全路径查一个键的整数取值域。
     *
     * @param path 全路径，例如 {@code server.maxQzbpBytes}
     * @return 取值域；不属于 12 个键时返回 null
     */
    public static Range rangeOfPath(String path) {
        if (path == null || !path.startsWith(SECTION + ".")) {
            return null;
        }
        return range(path.substring(SECTION.length() + 1));
    }

    /**
     * 把 NUMBER 字段读到的值收敛为精确整数。
     *
     * <p>NUMBER 底层是 double，而 12 个键都是整数计数：非 {@link Number}、NaN/Infinity、
     * 超出 long 精确表示域、以及带小数的值一律返回 {@code null}，由读值入口按「非法值」回落内置默认并留
     * WARN；不静默取整，也不把「读不到」当成 0。</p>
     *
     * @param value 配置层读到的值
     * @return 精确整数；无法精确表示时返回 null
     */
    public static Long exactInteger(Object value) {
        if (!(value instanceof Number)) {
            return null;
        }
        double raw = ((Number) value).doubleValue();
        if (Double.isNaN(raw) || raw < -LONG_RANGE_LIMIT || raw >= LONG_RANGE_LIMIT) {
            return null;
        }
        if (raw != Math.rint(raw)) {
            return null;
        }
        return Long.valueOf((long) raw);
    }

    /** 单键的整数取值域（闭区间），是 YAML 读值、指令写入的唯一范围真源。 */
    public static final class Range {

        private final long min;
        private final long max;

        private Range(long min, long max) {
            this.min = min;
            this.max = max;
        }

        /** @return 下限（含） */
        public long min() {
            return min;
        }

        /** @return 上限（含） */
        public long max() {
            return max;
        }

        /**
         * @param value 待判定整数
         * @return value 落在 {@code [min, max]} 内时为 true
         */
        public boolean contains(long value) {
            return value >= min && value <= max;
        }
    }
}
