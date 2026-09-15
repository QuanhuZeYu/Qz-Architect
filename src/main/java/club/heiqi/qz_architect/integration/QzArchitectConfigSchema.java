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
 * <p><b>12 个键为什么是 STRING</b>：限额全是整数计数（字节 / 层 / 个 / 格），而 UILib 的 NUMBER 字段
 * 底层是 double，落盘会出现 {@code 16.0}、{@code 1.6777216E7} 这类形式；本期主工作流是服主手改 YAML，
 * 因此 12 个键统一声明为 STRING，在 YAML 中呈现为带引号的十进制整数字面量
 * （{@code maxQzbpBytes: '16777216'}）。UILib 侧只用 {@code maxLength} 挡超长垃圾文本，
 * 真正的整数与范围校验的真源是本类的 {@link #range(String)}：读值入口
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

    /** STRING 字段位数上限：十进制 long 最多 19 位，留余量给符号/前导零，并挡住超长垃圾文本。 */
    public static final int MAX_TEXT_LENGTH = 32;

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
     * <p>STRING 字段只声明 {@link #MAX_TEXT_LENGTH} 位数上限；整数与范围校验不在 UILib，
     * 由 {@link #range(String)} 供读值入口与指令入口使用。</p>
     *
     * @return ConfigSchema
     */
    public static ConfigSchema create() {
        return ConfigSchema.builder("qz_architect")
            .title("Qz Architect 服务器配置")
            .section(SECTION)
                .title("服务端")
                .string(MAX_QZBP_BYTES)
                    .defaultValue(Integer.toString(ServerPlacementConfig.DEFAULT_MAX_QZBP_BYTES))
                    .maxLength(MAX_TEXT_LENGTH)
                    .label(MAX_QZBP_BYTES)
                    .helper("qzbp 字节硬上限：先于任何解码的快速失败闸，超限回 BLUEPRINT_TOO_LARGE；"
                            + "默认 16777216（16MiB）。调大到超过 UILib 16MiB 逻辑消息上限时需同步放宽 UILib 侧，"
                            + "否则 UILib 会先行拒绝")
                    .build()
                .string(MAX_NBT_DEPTH)
                    .defaultValue(Integer.toString(ServerPlacementConfig.DEFAULT_MAX_NBT_DEPTH))
                    .maxLength(MAX_TEXT_LENGTH)
                    .label(MAX_NBT_DEPTH)
                    .helper("TileEntity NBT 嵌套深度解析层数上限，默认 16；上限 512 对齐 1.7.10 原版 NBT 解析器"
                            + "硬深度，再深的结构原版先失败")
                    .build()
                .string(MAX_DIMENSION)
                    .defaultValue(Long.toString(BlueprintDecodePolicy.STRICT_MAX_DIMENSION))
                    .maxLength(MAX_TEXT_LENGTH)
                    .label(MAX_DIMENSION)
                    .helper("蓝图单轴尺寸上限（格），默认 512")
                    .build()
                .string(MAX_CELL_COUNT)
                    .defaultValue(Long.toString(BlueprintDecodePolicy.STRICT_MAX_CELL_COUNT))
                    .maxLength(MAX_TEXT_LENGTH)
                    .label(MAX_CELL_COUNT)
                    .helper("蓝图非空单元数量上限（个），默认 4096")
                    .build()
                .string(MAX_STRING_BYTES)
                    .defaultValue(Long.toString(BlueprintDecodePolicy.STRICT_MAX_STRING_BYTES))
                    .maxLength(MAX_TEXT_LENGTH)
                    .label(MAX_STRING_BYTES)
                    .helper("单个字符串字段的 UTF-8 字节上限，默认 65536")
                    .build()
                .string(MAX_TOTAL_STRING_BYTES)
                    .defaultValue(Long.toString(BlueprintDecodePolicy.STRICT_MAX_TOTAL_STRING_BYTES))
                    .maxLength(MAX_TEXT_LENGTH)
                    .label(MAX_TOTAL_STRING_BYTES)
                    .helper("蓝图全部字符串字段的 UTF-8 字节总量上限，默认 4194304（4MiB）")
                    .build()
                .string(MAX_TOTAL_STATES)
                    .defaultValue(Long.toString(BlueprintDecodePolicy.STRICT_MAX_TOTAL_STATES))
                    .maxLength(MAX_TEXT_LENGTH)
                    .label(MAX_TOTAL_STATES)
                    .helper("蓝图方块状态总数上限（个），默认 65536")
                    .build()
                .string(MAX_PROPERTIES_PER_STATE)
                    .defaultValue(Long.toString(BlueprintDecodePolicy.STRICT_MAX_PROPERTIES_PER_STATE))
                    .maxLength(MAX_TEXT_LENGTH)
                    .label(MAX_PROPERTIES_PER_STATE)
                    .helper("单个方块状态的属性数量上限（个），默认 64")
                    .build()
                .string(MAX_TOTAL_PROPERTIES)
                    .defaultValue(Long.toString(BlueprintDecodePolicy.STRICT_MAX_TOTAL_PROPERTIES))
                    .maxLength(MAX_TEXT_LENGTH)
                    .label(MAX_TOTAL_PROPERTIES)
                    .helper("蓝图全部方块状态的属性总量上限（个），默认 262144")
                    .build()
                .string(MAX_DISCRETE_YAW_STEPS)
                    .defaultValue(Long.toString(BlueprintDecodePolicy.STRICT_MAX_DISCRETE_YAW_STEPS))
                    .maxLength(MAX_TEXT_LENGTH)
                    .label(MAX_DISCRETE_YAW_STEPS)
                    .helper("离散朝向（yaw）步数上限，默认 64")
                    .build()
                .string(MAX_TILE_ENTITY_PAYLOAD_BYTES)
                    .defaultValue(Long.toString(BlueprintDecodePolicy.STRICT_MAX_TILE_ENTITY_PAYLOAD_BYTES))
                    .maxLength(MAX_TEXT_LENGTH)
                    .label(MAX_TILE_ENTITY_PAYLOAD_BYTES)
                    .helper("单个 TileEntity NBT 压缩载荷字节上限，默认 1048576（1MiB）；"
                            + "取值受 int 域限制，超 2147483647 会被拒绝")
                    .build()
                .string(MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES)
                    .defaultValue(Long.toString(
                            BlueprintDecodePolicy.STRICT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES))
                    .maxLength(MAX_TEXT_LENGTH)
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
     * 文本是否为十进制整数字面量：可选 {@code +} / {@code -} 符号 + 至少一位十进制数字，
     * 允许首尾空白；不接受小数点、科学计数法、进制前缀与数字分隔符。
     *
     * <p>带符号的负值在这里算字面量，交给 {@link Range#contains(long)} 按「越界」拒绝，
     * 回执才能准确说明是超出下限而不是写错了格式。</p>
     *
     * @param text 原始文本，可为 null
     * @return 形如十进制整数字面量时为 true
     */
    public static boolean isIntegerLiteral(String text) {
        if (text == null) {
            return false;
        }
        String value = text.trim();
        if (value.isEmpty()) {
            return false;
        }
        int start = value.charAt(0) == '+' || value.charAt(0) == '-' ? 1 : 0;
        if (start == value.length()) {
            return false;
        }
        for (int index = start; index < value.length(); index++) {
            char c = value.charAt(index);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    /**
     * 解析十进制整数字面量为 long。
     *
     * @param text 原始文本
     * @return 解析结果；不是整数字面量或超出 long 域时返回 null
     */
    public static Long parseInteger(String text) {
        if (!isIntegerLiteral(text)) {
            return null;
        }
        try {
            return Long.valueOf(text.trim());
        } catch (NumberFormatException e) {
            // 形如整数字面量但超出 long 域（例如 30 位数字）
            return null;
        }
    }

    /** 单键的整数取值域（闭区间），是 YAML 读值、指令写入与 schema 声明的唯一范围真源。 */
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
