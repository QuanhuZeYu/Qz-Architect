package club.heiqi.qz_architect.integration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import club.heiqi.config.schema.ConfigSchema;
import club.heiqi.config.schema.SectionSpec;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;

/**
 * Qz-Architect 服务端解码限额 Schema（server-safe，零 MC / LWJGL / UILib UI 依赖）。
 *
 * <p>12 个键同属 {@value #SECTION} 区块，全路径为 {@code server.<key>}；label 用键名本身、
 * helper 写人类可读说明与单位、{@code range(min, max)} 是命令层与 YAML 校验的唯一范围真源
 * （UILib 配置层无 i18n 通道，label/helper 只能是字面量，这是已知缺口）。</p>
 *
 * <p>默认值与 {@link ServerPlacementConfig} 的内置默认同源：maxQzbpBytes / maxNbtDepth 取该类的
 * {@code DEFAULT_*} 常量，九项 decode policy 取 {@link BlueprintDecodePolicy} 的 {@code STRICT_*}
 * 常量——两处都是编译期常量，引用不会触发对应类的初始化。</p>
 *
 * <p>12 个限额都是整数计数（字节 / 层 / 个 / 格）：命令层拒绝非整数输入，
 * {@link ServerPlacementConfig} 读到非整数或越界值时回落内置默认。</p>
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

    /** maxNbtDepth 上限：1.7.10 原版 NBT 解析器硬深度 512，再深的结构原版先失败。 */
    public static final double NBT_DEPTH_MAX = 512.0D;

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

    private QzArchitectConfigSchema() {}

    /**
     * 构建不可变配置 Schema。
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
                    .range(1, Integer.MAX_VALUE)
                    .label(MAX_QZBP_BYTES)
                    .helper("qzbp 字节硬上限：先于任何解码的快速失败闸，超限回 BLUEPRINT_TOO_LARGE；"
                            + "默认 16777216（16MiB）。调大到超过 UILib 16MiB 逻辑消息上限时需同步放宽 UILib 侧，"
                            + "否则 UILib 会先行拒绝")
                    .build()
                .number(MAX_NBT_DEPTH)
                    .defaultValue(Double.valueOf(ServerPlacementConfig.DEFAULT_MAX_NBT_DEPTH))
                    .range(1, NBT_DEPTH_MAX)
                    .label(MAX_NBT_DEPTH)
                    .helper("TileEntity NBT 嵌套深度解析层数上限，默认 16；上限 512 对齐 1.7.10 原版 NBT 解析器"
                            + "硬深度，再深的结构原版先失败")
                    .build()
                .number(MAX_DIMENSION)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_DIMENSION))
                    .range(1, Double.MAX_VALUE)
                    .label(MAX_DIMENSION)
                    .helper("蓝图单轴尺寸上限（格），默认 512")
                    .build()
                .number(MAX_CELL_COUNT)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_CELL_COUNT))
                    .range(1, Double.MAX_VALUE)
                    .label(MAX_CELL_COUNT)
                    .helper("蓝图非空单元数量上限（个），默认 4096")
                    .build()
                .number(MAX_STRING_BYTES)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_STRING_BYTES))
                    .range(1, Double.MAX_VALUE)
                    .label(MAX_STRING_BYTES)
                    .helper("单个字符串字段的 UTF-8 字节上限，默认 65536")
                    .build()
                .number(MAX_TOTAL_STRING_BYTES)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_TOTAL_STRING_BYTES))
                    .range(1, Double.MAX_VALUE)
                    .label(MAX_TOTAL_STRING_BYTES)
                    .helper("蓝图全部字符串字段的 UTF-8 字节总量上限，默认 4194304（4MiB）")
                    .build()
                .number(MAX_TOTAL_STATES)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_TOTAL_STATES))
                    .range(1, Double.MAX_VALUE)
                    .label(MAX_TOTAL_STATES)
                    .helper("蓝图方块状态总数上限（个），默认 65536")
                    .build()
                .number(MAX_PROPERTIES_PER_STATE)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_PROPERTIES_PER_STATE))
                    .range(1, Double.MAX_VALUE)
                    .label(MAX_PROPERTIES_PER_STATE)
                    .helper("单个方块状态的属性数量上限（个），默认 64")
                    .build()
                .number(MAX_TOTAL_PROPERTIES)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_TOTAL_PROPERTIES))
                    .range(1, Double.MAX_VALUE)
                    .label(MAX_TOTAL_PROPERTIES)
                    .helper("蓝图全部方块状态的属性总量上限（个），默认 262144")
                    .build()
                .number(MAX_DISCRETE_YAW_STEPS)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_DISCRETE_YAW_STEPS))
                    .range(1, Double.MAX_VALUE)
                    .label(MAX_DISCRETE_YAW_STEPS)
                    .helper("离散朝向（yaw）步数上限，默认 64")
                    .build()
                .number(MAX_TILE_ENTITY_PAYLOAD_BYTES)
                    .defaultValue(Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_TILE_ENTITY_PAYLOAD_BYTES))
                    .range(1, Integer.MAX_VALUE)
                    .label(MAX_TILE_ENTITY_PAYLOAD_BYTES)
                    .helper("单个 TileEntity NBT 压缩载荷字节上限，默认 1048576（1MiB）；"
                            + "取值受 int 域限制，超 2147483647 会被拒绝")
                    .build()
                .number(MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES)
                    .defaultValue(
                            Double.valueOf(BlueprintDecodePolicy.STRICT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES))
                    .range(1, Integer.MAX_VALUE)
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
}
