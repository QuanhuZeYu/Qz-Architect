package club.heiqi.qz_architect.integration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.uilib.ui.config.ConfigKey;
import club.heiqi.uilib.ui.config.ConfigSchema;

/**
 * 服务端限额唯一声明：固定 key 实例身份、精确 long 与逐键范围。
 * 磁盘/重载越界值仅使该键运行态回落默认；管理员写入越界直接拒绝。
 * 不能把范围放进全表 validator，否则单键越界会拒绝整份文档。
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
    /**
     * 单个 TileEntity 载荷的存储字节上限键（wire 上限）。
     *
     * <p>与 {@link #MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES} 作用在<b>同一份字节</b>上：当前 QZBP wire
     * 里的 TE payload 是<b>未压缩</b> NBT，因此两个键不是"压缩前 / 解压后"的关系；写出侧取两者较小者。</p>
     */
    public static final String MAX_COMPONENTS_PER_POSITION = "maxComponentsPerPosition";
    public static final String MAX_CELL_COMPONENT_PAYLOAD_BYTES = "maxCellComponentPayloadBytes";
    public static final String MAX_TILE_ENTITY_PAYLOAD_BYTES = "maxTileEntityPayloadBytes";
    /**
     * 单个 TileEntity 载荷的解码字节上限键。
     *
     * <p>键名里的 "decompressed" 是 wire 引入压缩前的历史命名；当前 payload 未压缩，它与
     * {@link #MAX_TILE_ENTITY_PAYLOAD_BYTES} 作用在同一份字节上。</p>
     */
    public static final String MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES = "maxDecompressedTileEntityPayloadBytes";
    /** 来源清单条目数量上限键。 */
    public static final String MAX_MANIFEST_ENTRIES = "maxManifestEntries";
    /**
     * 捕获传输的<b>片上界</b>键：每片最多承载多少个 cell（每个 cell = 16×16×16 cube）。
     *
     * <p>它是「往返开销 ↔ 单次重传代价」的权衡旋钮：片越小，单次重传越便宜、往返次数越多。默认 64；
     * 标定前只留入口、不固化量级（设计稿 七-10）。取值 1..{@link #INT_MAX}。</p>
     */
    public static final String CELLS_PER_SHARD = "cellsPerShard";
    /**
     * 区块供给层的<b>每 tick 发起数</b>键：每 server tick 最多新发起几次区块准备。
     *
     * <p>1.7.10 的 {@code ChunkProviderServer.loadChunk} 同步阻塞（未生成时当场生成并级联邻居），所以这个
     * 数字直接等于「服务端每 tick 愿意为蓝图作业顿多久」。用户 2026-09-19 裁定取「一批约 8 块」并开放
     * 运行态调整。取值 1..{@link #INT_MAX}。</p>
     */
    public static final String CHUNKS_PER_TICK = "chunksPerTick";
    /** 每 tick 共享协作预算（整数毫秒）；单格与有限组不可抢占，允许超时后让出。 */
    public static final String PLACEMENT_BUDGET_MILLIS = "placementBudgetMillis";
    /** 当前段是否在准备阶段冻结动作计划；0 保留为逐原子单元动态读取策略。 */
    public static final String SEGMENT_ACTION_PLANNING = "segmentActionPlanning";
    public static final String STAGE_TASKS = "stageTasks";
    public static final String STAGE_CELL_BYTES = "stageCellBytes";
    public static final String STAGE_RETAINED_BYTES = "stageRetainedBytes";
    /**
     * 区块供给层的<b>持有限额</b>键：一个蓝图作业最多同时持有多少个「自己加载的」区块。
     *
     * <p>按逻辑记账（释放即减），不含世界原本加载的区块，也不受 spawn 保护区影响——否则出生点附近的
     * 捕获会因为永远等不到配额而卡死。取值 1..{@link #INT_MAX}。</p>
     */
    public static final String MAX_RESIDENT_CHUNKS = "maxResidentChunks";
    /** 区块供给层的<b>超时</b>键：单条需求从提出到必须给出结论的毫秒上限。取值 1..{@link Long#MAX_VALUE}。 */
    public static final String CHUNK_LOAD_TIMEOUT_MILLIS = "chunkLoadTimeoutMillis";
    /** 区块供给层的<b>重试</b>键：单条需求加载不成后允许的自动重试次数（首次尝试之外）。取值 1..{@link #INT_MAX}。 */
    public static final String CHUNK_LOAD_RETRIES = "chunkLoadRetries";
    /**
     * 区块供给层的<b>生成限额</b>键：单次捕获允许新生成多少个区块。
     *
     * <p>这是用户 2026-09-19 裁定 ①「允许生成，带进度、限额、可中断」里那条「限额」的落点：默认取
     * {@link #INT_MAX}（不额外设卡，与「巨构不设尺寸上限」口径一致），服主若不希望捕获把世界生成推得太远
     * 就调小它。取值 1..{@link #INT_MAX}。</p>
     */
    public static final String MAX_GENERATED_CHUNKS = "maxGeneratedChunks";

    public static final String REFUND_FILE_BYTES = "refundObservationFileBytes";
    public static final String REFUND_QUEUE_RECORDS = "refundObservationQueueRecords";
    public static final String REFUND_QUEUE_BYTES = "refundObservationQueueBytes";

    /** 全部键共用的取值下限：限额是计数，必须为正。 */
    public static final long MIN_VALUE = 1L;

    /** maxNbtDepth 上限：1.7.10 原版 NBT 解析器硬深度 512，再深的结构原版先失败。 */
    public static final long NBT_DEPTH_MAX = 512L;

    /** 受 int 域限制的键上限：qzbp 总量与两个 payload 键最终都以 int 计数。 */
    public static final long INT_MAX = Integer.MAX_VALUE;

    /** 声明的键名（保序）；白名单与 {@code list} 输出顺序以此为准。 */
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
        MAX_COMPONENTS_PER_POSITION,
        MAX_CELL_COMPONENT_PAYLOAD_BYTES,
        MAX_TILE_ENTITY_PAYLOAD_BYTES,
        MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES,
        MAX_MANIFEST_ENTRIES,
        CELLS_PER_SHARD,
        CHUNKS_PER_TICK,
        PLACEMENT_BUDGET_MILLIS,
        SEGMENT_ACTION_PLANNING,
        STAGE_TASKS, STAGE_CELL_BYTES, STAGE_RETAINED_BYTES,
        MAX_RESIDENT_CHUNKS,
        CHUNK_LOAD_TIMEOUT_MILLIS,
        CHUNK_LOAD_RETRIES,
        MAX_GENERATED_CHUNKS,
        REFUND_FILE_BYTES,
        REFUND_QUEUE_RECORDS,
        REFUND_QUEUE_BYTES));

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
        ranges.put(MAX_COMPONENTS_PER_POSITION, new Range(MIN_VALUE, INT_MAX));
        ranges.put(MAX_CELL_COMPONENT_PAYLOAD_BYTES, new Range(MIN_VALUE, INT_MAX));
        ranges.put(MAX_TILE_ENTITY_PAYLOAD_BYTES, new Range(MIN_VALUE, INT_MAX));
        ranges.put(MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES, new Range(MIN_VALUE, INT_MAX));
        ranges.put(MAX_MANIFEST_ENTRIES, new Range(MIN_VALUE, Long.MAX_VALUE));
        ranges.put(CELLS_PER_SHARD, new Range(MIN_VALUE, INT_MAX));
        ranges.put(CHUNKS_PER_TICK, new Range(MIN_VALUE, INT_MAX));
        ranges.put(PLACEMENT_BUDGET_MILLIS, new Range(MIN_VALUE, INT_MAX));
        ranges.put(SEGMENT_ACTION_PLANNING, new Range(0L, 1L));
        ranges.put(STAGE_TASKS, new Range(3, 1024));
        ranges.put(STAGE_CELL_BYTES, new Range(262144, INT_MAX));
        ranges.put(STAGE_RETAINED_BYTES, new Range(2097152, Long.MAX_VALUE));
        ranges.put(MAX_RESIDENT_CHUNKS, new Range(MIN_VALUE, INT_MAX));
        ranges.put(CHUNK_LOAD_TIMEOUT_MILLIS, new Range(MIN_VALUE, Long.MAX_VALUE));
        ranges.put(CHUNK_LOAD_RETRIES, new Range(MIN_VALUE, INT_MAX));
        ranges.put(MAX_GENERATED_CHUNKS, new Range(MIN_VALUE, INT_MAX));
        ranges.put(REFUND_FILE_BYTES, new Range(4096, ServerPlacementConfig.MAX_REFUND_FILE_BYTES));
        ranges.put(REFUND_QUEUE_RECORDS, new Range(1, ServerPlacementConfig.MAX_REFUND_QUEUE_RECORDS));
        ranges.put(REFUND_QUEUE_BYTES, new Range(4096, ServerPlacementConfig.MAX_REFUND_QUEUE_BYTES));
        RANGES = Collections.unmodifiableMap(ranges);
    }

    private QzArchitectConfigSchema() {}

    public static final ConfigKey<Long> MAX_QZBP_BYTES_KEY = integer(MAX_QZBP_BYTES,
        ServerPlacementConfig.DEFAULT_MAX_QZBP_BYTES,
        "qzbp 字节硬上限：先于解码的快速失败闸，超限回 BLUEPRINT_TOO_LARGE；默认 int 域上限。传输片预算独立于本键");

    public static final ConfigKey<Long> MAX_NBT_DEPTH_KEY = integer(MAX_NBT_DEPTH,
        ServerPlacementConfig.DEFAULT_MAX_NBT_DEPTH,
        "TileEntity NBT 嵌套深度解析层数上限，默认 512（对齐 1.7.10 原版 NBT 解析器"
                            + "硬深度，再深的结构原版先失败");

    public static final ConfigKey<Long> MAX_DIMENSION_KEY = integer(MAX_DIMENSION,
        BlueprintDecodePolicy.DEFAULT_MAX_DIMENSION,
        "蓝图单轴尺寸上限（格），默认取上限（不额外设卡）");

    public static final ConfigKey<Long> MAX_CELL_COUNT_KEY = integer(MAX_CELL_COUNT,
        BlueprintDecodePolicy.DEFAULT_MAX_CELL_COUNT,
        "蓝图非空单元数量上限（个），默认取上限（不额外设卡）");

    public static final ConfigKey<Long> MAX_STRING_BYTES_KEY = integer(MAX_STRING_BYTES,
        BlueprintDecodePolicy.DEFAULT_MAX_STRING_BYTES,
        "单个字符串字段的 UTF-8 字节上限，默认取上限（不额外设卡）");

    public static final ConfigKey<Long> MAX_TOTAL_STRING_BYTES_KEY = integer(MAX_TOTAL_STRING_BYTES,
        BlueprintDecodePolicy.DEFAULT_MAX_TOTAL_STRING_BYTES,
        "蓝图全部字符串字段的 UTF-8 字节总量上限，默认取上限（不额外设卡）");

    public static final ConfigKey<Long> MAX_TOTAL_STATES_KEY = integer(MAX_TOTAL_STATES,
        BlueprintDecodePolicy.DEFAULT_MAX_TOTAL_STATES,
        "蓝图方块状态总数上限（个），默认取上限（不额外设卡）");

    public static final ConfigKey<Long> MAX_PROPERTIES_PER_STATE_KEY = integer(MAX_PROPERTIES_PER_STATE,
        BlueprintDecodePolicy.DEFAULT_MAX_PROPERTIES_PER_STATE,
        "单个方块状态的属性数量上限（个），默认取上限（不额外设卡）");

    public static final ConfigKey<Long> MAX_TOTAL_PROPERTIES_KEY = integer(MAX_TOTAL_PROPERTIES,
        BlueprintDecodePolicy.DEFAULT_MAX_TOTAL_PROPERTIES,
        "蓝图全部方块状态的属性总量上限（个），默认取上限（不额外设卡）");

    public static final ConfigKey<Long> MAX_DISCRETE_YAW_STEPS_KEY = integer(MAX_DISCRETE_YAW_STEPS,
        BlueprintDecodePolicy.DEFAULT_MAX_DISCRETE_YAW_STEPS,
        "离散朝向（yaw）步数上限，默认取上限（不额外设卡）");

    public static final ConfigKey<Long> MAX_COMPONENTS_PER_POSITION_KEY = integer(MAX_COMPONENTS_PER_POSITION,
        BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION,
        "每个位置的独立组件数上限；编码、解码与捕获接纳共同执行，默认 int 域上限");

    public static final ConfigKey<Long> MAX_CELL_COMPONENT_PAYLOAD_BYTES_KEY = integer(MAX_CELL_COMPONENT_PAYLOAD_BYTES,
        BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES,
        "一个 cell 中全部组件载荷的累计字节上限；复制或分配前检查，默认 int 域上限");

    public static final ConfigKey<Long> MAX_TILE_ENTITY_PAYLOAD_BYTES_KEY = integer(MAX_TILE_ENTITY_PAYLOAD_BYTES,
        BlueprintDecodePolicy.DEFAULT_MAX_TILE_ENTITY_PAYLOAD_BYTES,
        "单个 TileEntity 载荷的存储字节上限（未压缩 NBT），默认 int 域上限（不额外设卡）；"
                            + "与 maxDecompressedTileEntityPayloadBytes 作用在同一份字节上，两者取较小者生效；"
                            + "取值受 int 域限制，超 2147483647 会被拒绝");

    public static final ConfigKey<Long> MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES_KEY = integer(MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES,
        BlueprintDecodePolicy.DEFAULT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES,
        "单个 TileEntity 载荷的解码字节上限（当前 payload 未压缩，故与存储字节同量），"
                            + "默认 int 域上限（不额外设卡）；与 maxTileEntityPayloadBytes 取较小者生效；"
                            + "取值受 int 域限制，超 2147483647 会被拒绝");

    public static final ConfigKey<Long> MAX_MANIFEST_ENTRIES_KEY = integer(MAX_MANIFEST_ENTRIES,
        BlueprintDecodePolicy.DEFAULT_MAX_MANIFEST_ENTRIES,
        "来源清单条目数量上限；默认 long 域上限（不额外设卡）");

    public static final ConfigKey<Long> CELLS_PER_SHARD_KEY = integer(CELLS_PER_SHARD,
        ServerPlacementConfig.DEFAULT_CELLS_PER_SHARD,
        "捕获传输的片上界：每片最多承载多少个 cell（每个 cell = 16×16×16 cube），默认 64；"
                            + "片越小单次重传越便宜、往返次数越多，是运行态可调旋钮，改后立即生效；"
                            + "取值受 int 域限制，超 2147483647 会被拒绝");

    public static final ConfigKey<Long> CHUNKS_PER_TICK_KEY = integer(CHUNKS_PER_TICK,
        ServerPlacementConfig.DEFAULT_CHUNKS_PER_TICK,
        "每次服务端 tick 最多新发起几个区块的准备，默认 8；1.7.10 的区块加载是同步阻塞的"
                            + "（没生成过的还要当场生成，并连带加载邻居），所以这个键直接等于「服务端每 tick"
                            + "愿意为蓝图作业顿多久」——调小更稳但更慢，调大更快但整服都能感到顿卡，改后立即生效");

    public static final ConfigKey<Long> PLACEMENT_BUDGET_MILLIS_KEY = integer(PLACEMENT_BUDGET_MILLIS,
        ServerPlacementConfig.DEFAULT_PLACEMENT_BUDGET_MILLIS,
        "每 tick 放置相关任务共享时间预算，整数毫秒，默认 10；运行中修改从下一 tick 生效。"
                            + "不限制每 tick 格数；单格、有限组与提交不可抢占，实际耗时可能超过预算");

    public static final ConfigKey<Long> SEGMENT_ACTION_PLANNING_KEY = integer(SEGMENT_ACTION_PLANNING,
        ServerPlacementConfig.DEFAULT_SEGMENT_ACTION_PLANNING,
        "段准备后冻结动作计划；默认启用。设为 0 时切回逐原子单元动态读取策略，仅影响新开始的段或 run");

    public static final ConfigKey<Long> STAGE_TASKS_KEY = integer(STAGE_TASKS,
        ServerPlacementConfig.DEFAULT_STAGE_TASKS,
        "异步阶段全局任务及完成槽上限，3..1024；含清理专用槽，收紧不撤销在途责任");

    public static final ConfigKey<Long> STAGE_CELL_BYTES_KEY = integer(STAGE_CELL_BYTES,
        ServerPlacementConfig.DEFAULT_STAGE_CELL_BYTES,
        "单cell输入逻辑成本和编码结果的各自字节上限；超大cell明确失败，不永久背压；后续派发读取新值");

    public static final ConfigKey<Long> STAGE_RETAINED_BYTES_KEY = integer(STAGE_RETAINED_BYTES,
        ServerPlacementConfig.DEFAULT_STAGE_RETAINED_BYTES,
        "全局与每作业阶段保留字节预算，包含输入副本、编码扩容/结果及片索引；需能容纳8倍单cell预算及索引");

    public static final ConfigKey<Long> MAX_RESIDENT_CHUNKS_KEY = integer(MAX_RESIDENT_CHUNKS,
        ServerPlacementConfig.DEFAULT_MAX_RESIDENT_CHUNKS,
        "一次捕获作业最多同时持有多少个「为它自己加载的」区块，默认 256；按逻辑记账"
                            + "（读完一个立即释放一个），既不含世界原本就加载的区块，也不受出生点保护区影响，"
                            + "所以不会因为选区压在出生点附近就永远等不到配额；放置作业的工作集是投影足迹本身"
                            + "（同一列每个 Y 层都要再碰），按足迹整体驻留，该键在放置路径不生效，超额时留 WARN");

    public static final ConfigKey<Long> CHUNK_LOAD_TIMEOUT_MILLIS_KEY = integer(CHUNK_LOAD_TIMEOUT_MILLIS,
        ServerPlacementConfig.DEFAULT_CHUNK_LOAD_TIMEOUT_MILLIS,
        "单个区块从「这次作业需要它」到「必须给出结论」的毫秒上限，默认 30000；超时不再"
                            + "无限等下去，而是让整次作业失败并指出是哪一个区块——否则卡住的加载会让玩家"
                            + "只看到「正在读取」而永远没有结果");

    public static final ConfigKey<Long> CHUNK_LOAD_RETRIES_KEY = integer(CHUNK_LOAD_RETRIES,
        ServerPlacementConfig.DEFAULT_CHUNK_LOAD_RETRIES,
        "单个区块加载不成后自动重试几次，默认 3（首次尝试之外，即最多试 4 次）；覆盖"
                            + "「生成期抛异常」与「加载调用返回后区块仍不可读（空区块）」两种情形，耗尽后整次"
                            + "作业失败并指出该区块坐标");

    public static final ConfigKey<Long> MAX_GENERATED_CHUNKS_KEY = integer(MAX_GENERATED_CHUNKS,
        ServerPlacementConfig.DEFAULT_MAX_GENERATED_CHUNKS,
        "一次捕获最多允许新生成多少个区块，默认 2147483647（即默认不额外设卡）；生成过的"
                            + "地形会永久留在这个世界里，服主若不希望捕获把世界生成推得很远就调小它，"
                            + "超限的作业会失败并指出是哪一个区块，取值受 int 域限制");

    public static final ConfigKey<Long> REFUND_FILE_BYTES_KEY = integer(REFUND_FILE_BYTES,
        ServerPlacementConfig.MAX_REFUND_FILE_BYTES,
        "退款观测每槽字节上限，4096..262144；固定三槽，由独立日志工作器应用变更");

    public static final ConfigKey<Long> REFUND_QUEUE_RECORDS_KEY = integer(REFUND_QUEUE_RECORDS,
        ServerPlacementConfig.MAX_REFUND_QUEUE_RECORDS,
        "退款观测队列条数上限，1..128；过载只丢观测");

    public static final ConfigKey<Long> REFUND_QUEUE_BYTES_KEY = integer(REFUND_QUEUE_BYTES,
        ServerPlacementConfig.MAX_REFUND_QUEUE_BYTES,
        "退款观测队列编码载荷字节上限，4096..524288；与条数上限同时生效");

    public static final ConfigSchema SCHEMA = ConfigSchema.of(
        MAX_QZBP_BYTES_KEY,
        MAX_NBT_DEPTH_KEY,
        MAX_DIMENSION_KEY,
        MAX_CELL_COUNT_KEY,
        MAX_STRING_BYTES_KEY,
        MAX_TOTAL_STRING_BYTES_KEY,
        MAX_TOTAL_STATES_KEY,
        MAX_PROPERTIES_PER_STATE_KEY,
        MAX_TOTAL_PROPERTIES_KEY,
        MAX_DISCRETE_YAW_STEPS_KEY,
        MAX_COMPONENTS_PER_POSITION_KEY,
        MAX_CELL_COMPONENT_PAYLOAD_BYTES_KEY,
        MAX_TILE_ENTITY_PAYLOAD_BYTES_KEY,
        MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES_KEY,
        MAX_MANIFEST_ENTRIES_KEY,
        CELLS_PER_SHARD_KEY,
        CHUNKS_PER_TICK_KEY,
        PLACEMENT_BUDGET_MILLIS_KEY,
        SEGMENT_ACTION_PLANNING_KEY,
        STAGE_TASKS_KEY,
        STAGE_CELL_BYTES_KEY,
        STAGE_RETAINED_BYTES_KEY,
        MAX_RESIDENT_CHUNKS_KEY,
        CHUNK_LOAD_TIMEOUT_MILLIS_KEY,
        CHUNK_LOAD_RETRIES_KEY,
        MAX_GENERATED_CHUNKS_KEY,
        REFUND_FILE_BYTES_KEY,
        REFUND_QUEUE_RECORDS_KEY,
        REFUND_QUEUE_BYTES_KEY);

    private static final Map<String, ConfigKey<Long>> DECLARATIONS = declarations();

    /** 始终返回同一组 key；ConfigDocument 按实例身份读取，禁止每次 create 重建。 */
    public static ConfigSchema create() {
        return SCHEMA;
    }

    public static ConfigKey<Long> key(String key) {
        return key == null ? null : DECLARATIONS.get(path(key));
    }

    public static ConfigKey<Long> keyOfPath(String path) {
        return DECLARATIONS.get(path);
    }

    private static ConfigKey<Long> integer(String key, long value, String comment) {
        return new ConfigKey<Long>(path(key), ConfigDiskRepair.INTEGER, Long.valueOf(value)).withComment(comment);
    }

    private static Map<String, ConfigKey<Long>> declarations() {
        Map<String, ConfigKey<Long>> keys = new LinkedHashMap<String, ConfigKey<Long>>();
        for (ConfigKey<Long> key : Arrays.asList(
            MAX_QZBP_BYTES_KEY,
            MAX_NBT_DEPTH_KEY,
            MAX_DIMENSION_KEY,
            MAX_CELL_COUNT_KEY,
            MAX_STRING_BYTES_KEY,
            MAX_TOTAL_STRING_BYTES_KEY,
            MAX_TOTAL_STATES_KEY,
            MAX_PROPERTIES_PER_STATE_KEY,
            MAX_TOTAL_PROPERTIES_KEY,
            MAX_DISCRETE_YAW_STEPS_KEY,
            MAX_COMPONENTS_PER_POSITION_KEY,
            MAX_CELL_COMPONENT_PAYLOAD_BYTES_KEY,
            MAX_TILE_ENTITY_PAYLOAD_BYTES_KEY,
            MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES_KEY,
            MAX_MANIFEST_ENTRIES_KEY,
            CELLS_PER_SHARD_KEY,
            CHUNKS_PER_TICK_KEY,
            PLACEMENT_BUDGET_MILLIS_KEY,
            SEGMENT_ACTION_PLANNING_KEY,
            STAGE_TASKS_KEY,
            STAGE_CELL_BYTES_KEY,
            STAGE_RETAINED_BYTES_KEY,
            MAX_RESIDENT_CHUNKS_KEY,
            CHUNK_LOAD_TIMEOUT_MILLIS_KEY,
            CHUNK_LOAD_RETRIES_KEY,
            MAX_GENERATED_CHUNKS_KEY,
            REFUND_FILE_BYTES_KEY,
            REFUND_QUEUE_RECORDS_KEY,
            REFUND_QUEUE_BYTES_KEY)) {
            keys.put(key.name(), key);
        }
        return Collections.unmodifiableMap(keys);
    }

    /**
     * 声明的键的全路径（保序，{@code server.<key>}）。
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
     * @param key 声明的键之一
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
     * @return 取值域；不属于 声明的键时返回 null
     */
    public static Range rangeOfPath(String path) {
        if (path == null || !path.startsWith(SECTION + ".")) {
            return null;
        }
        return range(path.substring(SECTION.length() + 1));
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
