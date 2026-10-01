package club.heiqi.qz_architect.integration;

import club.heiqi.qz_architect.QzArchitect;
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
 * <p><b>读取契约</b>：普通执行限额 getter 读取当下运行态，不要求重启。长期对象不能复制后永久持有旧值；
 * 一次调用内需要一致时，取一次并向下传参。退款观测是明确的异步例外：{@link #refundLimits()} 发布
 * 不可变变更快照并通知订阅者，只有日志工作器应用磁盘与队列调整；业务线程不应用日志限额，不每帧轮询。
 * 该快照始终有变更信号与会话释放路径，不把运行态改动变成「需重启」。</p>
 *
 * <p>读取语义：YAML 里声明的限额键都是数值，取值须能精确解释为整数且落在
 * {@link QzArchitectConfigSchema#range(String)} 内才生效；读不到、为 null、非数值、带小数、非正、越界
 * （含两个 payload 键与 maxQzbpBytes 的 int 域上限）一律回落内置默认，非法值另留一条 WARN 日志。
 * 类初始化早于 {@link QzArchitectConfigBootstrap#bootstrap(java.io.File)} 时配置层为空，
 * 全部键回落内置默认——既不会抛异常，也不会把「读不到」当成 0。</p>
 *
 * <p>键清单：maxQzbpBytes（默认 int 域上限，即不设卡）、maxNbtDepth（默认 512，原版解析器硬深度）、cellsPerShard（默认 64，捕获传输的片上界）以及 decode policy 覆盖项
 * maxDimension/maxCellCount/maxTotalStates/maxTotalStringBytes/maxStringBytes/maxPropertiesPerState/
 * maxTotalProperties/maxDiscreteYawSteps/maxTileEntityPayloadBytes/maxDecompressedTileEntityPayloadBytes
 * （默认同 {@link BlueprintDecodePolicy#defaultPolicy()}，即各项取值域上限、<b>默认不设卡</b>——用户
 * 2026-09-19 裁定「默认下可创建大小 == 可放置大小，且都是几乎无上限水平」）；以及区块供给层的五个键
 * chunksPerTick（默认 8，每 tick 最多新发起的区块准备次数）、maxResidentChunks（默认 256，**捕获**作业同时
 * 持有的自加载区块上限；放置作业的工作集是投影足迹，该键在放置路径不生效）、chunkLoadTimeoutMillis（默认 30000，
 * 单条需求超时）、chunkLoadRetries（默认 3，加载失败后的重试次数）、maxGeneratedChunks
 * （默认 Integer.MAX_VALUE，单次捕获允许新生成的区块数上限）。
 * 上述键可在声明值域内调整；退款观测另有不可放宽的磁盘/队列硬上限，使用 {@link RefundLimits}
 * 与订阅信号将变更交给独立日志工作器应用，不参与放置预算。</p>
 *
 * <p><b>maxQzbpBytes 与传输层是两回事</b>：UILib 的普通逻辑消息上限（16MiB）与 stream 大内容上限
 * （GTNH 默认 256MiB、硬上限 1GiB）都不由本仓配置驱动。本键只决定「本仓解码前是否先拒」；超大的
 * qzbp 能不能真的送到，取决于走哪条通道（见 {@code BlueprintLibraryNetwork} 的 stream 用法）。</p>
 */
public final class ServerPlacementConfig {

    /** 普通执行限额直接读 volatile 字段；退款观测通过下方独立变更快照交日志工作器应用。 */

    /**
     * qzbp 字节硬上限的默认值：int 域上限，即<b>默认不设卡</b>（用户 2026-09-19 裁定「默认下可创建大小
     * == 可放置大小」）。它同时是与客户端协商的基准——客户端意愿会被夹到本值以内
     * （{@code ServerBlueprintLimitRegistry}）。
     */
    public static final int DEFAULT_MAX_QZBP_BYTES = Integer.MAX_VALUE;
    /** NBT 嵌套深度默认值：取原版解析器硬深度 512（再深原版自己先失败），即默认不额外设卡。 */
    public static final int DEFAULT_MAX_NBT_DEPTH = 512;
    /** 捕获传输的片上界默认值：每片 64 个 cell（每个 cell = 16³ cube）。 */
    public static final int DEFAULT_CELLS_PER_SHARD = 64;
    /**
     * 每 tick 最多新发起的区块准备次数默认值。
     *
     * <p>1.7.10 的 {@code ChunkProviderServer.loadChunk} 是同步阻塞的（未生成时还要现生成并级联邻居），
     * 所以这个数字直接等于「服务端每 tick 愿意为蓝图作业顿多久」。用户 2026-09-19 裁定取「一批约 8 块」
     * 并开放运行态调整：8192 像素宽的巨构要碰 512×512 个区块列，8/tick 是「不卡服」与「不等到天亮」的起点。</p>
     */
    public static final int DEFAULT_CHUNKS_PER_TICK = 8;
    /** 每 tick 全部放置相关任务共用的协作时间预算（毫秒），不是硬抢占时限。 */
    public static final int DEFAULT_PLACEMENT_BUDGET_MILLIS = 10;
    /** 默认启用段准备阶段动作预规划；0 切回动态策略。 */
    public static final int DEFAULT_SEGMENT_ACTION_PLANNING = 1;
    public static final int DEFAULT_STAGE_TASKS = 8;
    public static final int DEFAULT_STAGE_CELL_BYTES = 16 * 1024 * 1024;
    public static final long DEFAULT_STAGE_RETAINED_BYTES = 256L * 1024L * 1024L;
    /** 本作业同时持有的「自己加载的」区块上限默认值（逻辑记账，不含世界原本加载的）。 */
    public static final int DEFAULT_MAX_RESIDENT_CHUNKS = 256;
    /** 单条区块需求从提出到必须给出结论的上限默认值（毫秒）。 */
    public static final long DEFAULT_CHUNK_LOAD_TIMEOUT_MILLIS = 30_000L;
    /** 单条区块需求在加载不成后允许的重试次数默认值（首次尝试之外；用户 2026-09-19 裁定「自动重试 2~3 次」）。 */
    public static final int DEFAULT_CHUNK_LOAD_RETRIES = 3;
    /**
     * 单次捕获允许新生成的区块数上限默认值。
     *
     * <p>用户 2026-09-19 裁定 ①「允许生成，带进度、限额、可中断」——这个键就是那条「限额」。
     * 默认取 int 域上限，即<b>默认不额外设卡</b>（与「巨构不设尺寸上限」的口径一致）；服主若不希望
     * 捕获把世界生成推得很远，调小它即可，超限的需求会以 {@code CHUNK_BUDGET_EXCEEDED} 报出具体位置。</p>
     */
    public static final long DEFAULT_MAX_GENERATED_CHUNKS = Integer.MAX_VALUE;
    /**
     * maxResidentChunks 的<b>下界</b>（Q15）：一个有限装配组（门 / 双层植物 / 床）的成员最多跨 2 个
     * 区块列，因此窗口至少要能同时驻留 2 列，否则段内准备会锁死在"等配额"上——那不是限流，是死等。
     */
    public static final int MIN_RESIDENT_CHUNKS = 2;

    public static final int MAX_REFUND_FILE_BYTES = 262144;
    public static final int MAX_REFUND_QUEUE_RECORDS = 128;
    public static final int MAX_REFUND_QUEUE_BYTES = 524288;

    /** 观测限额的不可变变更信号；只有日志工作器应用新快照，不参与 BUILD 调度。 */
    public static final class RefundLimits {
        public final int fileBytes, queueRecords, queueBytes;

        public RefundLimits(int fileBytes, int queueRecords, int queueBytes) {
            if (fileBytes < 4096 || fileBytes > MAX_REFUND_FILE_BYTES
                || queueRecords < 1 || queueRecords > MAX_REFUND_QUEUE_RECORDS
                || queueBytes < 4096 || queueBytes > MAX_REFUND_QUEUE_BYTES) {
                throw new IllegalArgumentException("Invalid refund observation limits");
            }
            this.fileBytes = fileBytes;
            this.queueRecords = queueRecords;
            this.queueBytes = queueBytes;
        }
    }

    private static final java.util.concurrent.CopyOnWriteArrayList<Runnable> refundListeners =
        new java.util.concurrent.CopyOnWriteArrayList<Runnable>();
    private static volatile RefundLimits refundLimits =
        new RefundLimits(MAX_REFUND_FILE_BYTES, MAX_REFUND_QUEUE_RECORDS, MAX_REFUND_QUEUE_BYTES);

    public static RefundLimits refundLimits() { return refundLimits; }
    public static void addRefundListener(Runnable listener) { refundListeners.addIfAbsent(listener); }
    public static void removeRefundListener(Runnable listener) { refundListeners.remove(listener); }

    private static volatile int maxQzbpBytes = DEFAULT_MAX_QZBP_BYTES;
    private static volatile int maxNbtDepth = DEFAULT_MAX_NBT_DEPTH;
    private static volatile int cellsPerShard = DEFAULT_CELLS_PER_SHARD;
    private static volatile int chunksPerTick = DEFAULT_CHUNKS_PER_TICK;
    private static volatile int placementBudgetMillis = DEFAULT_PLACEMENT_BUDGET_MILLIS;
    private static volatile int segmentActionPlanning = DEFAULT_SEGMENT_ACTION_PLANNING;
    private static volatile int stageTasks = DEFAULT_STAGE_TASKS;
    private static volatile int stageCellBytes = DEFAULT_STAGE_CELL_BYTES;
    private static volatile long stageRetainedBytes = DEFAULT_STAGE_RETAINED_BYTES;
    public static int getStageTasks() { return stageTasks; }
    public static int getStageCellBytes() { return stageCellBytes; }
    public static long getStageRetainedBytes() { return stageRetainedBytes; }
    private static volatile int maxResidentChunks = DEFAULT_MAX_RESIDENT_CHUNKS;
    private static volatile long chunkLoadTimeoutMillis = DEFAULT_CHUNK_LOAD_TIMEOUT_MILLIS;
    private static volatile int chunkLoadRetries = DEFAULT_CHUNK_LOAD_RETRIES;
    private static volatile long maxGeneratedChunks = DEFAULT_MAX_GENERATED_CHUNKS;
    private static volatile long maxDimension = BlueprintDecodePolicy.DEFAULT_MAX_DIMENSION;
    private static volatile long maxCellCount = BlueprintDecodePolicy.DEFAULT_MAX_CELL_COUNT;
    private static volatile long maxStringBytes = BlueprintDecodePolicy.DEFAULT_MAX_STRING_BYTES;
    private static volatile long maxTotalStringBytes = BlueprintDecodePolicy.DEFAULT_MAX_TOTAL_STRING_BYTES;
    private static volatile long maxTotalStates = BlueprintDecodePolicy.DEFAULT_MAX_TOTAL_STATES;
    private static volatile long maxPropertiesPerState = BlueprintDecodePolicy.DEFAULT_MAX_PROPERTIES_PER_STATE;
    private static volatile long maxTotalProperties = BlueprintDecodePolicy.DEFAULT_MAX_TOTAL_PROPERTIES;
    private static volatile long maxDiscreteYawSteps = BlueprintDecodePolicy.DEFAULT_MAX_DISCRETE_YAW_STEPS;
    private static volatile long maxComponentsPerPosition = BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION;
    private static volatile long maxCellComponentPayloadBytes = BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES;
    private static volatile long maxTileEntityPayloadBytes =
        BlueprintDecodePolicy.DEFAULT_MAX_TILE_ENTITY_PAYLOAD_BYTES;
    private static volatile long maxDecompressedTileEntityPayloadBytes =
        BlueprintDecodePolicy.DEFAULT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES;
    private static volatile long maxManifestEntries = BlueprintDecodePolicy.DEFAULT_MAX_MANIFEST_ENTRIES;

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
        stageTasks = intOrDefault(QzArchitectConfigSchema.STAGE_TASKS, DEFAULT_STAGE_TASKS);
        stageCellBytes = intOrDefault(QzArchitectConfigSchema.STAGE_CELL_BYTES, DEFAULT_STAGE_CELL_BYTES);
        stageRetainedBytes = longOrDefault(QzArchitectConfigSchema.STAGE_RETAINED_BYTES, DEFAULT_STAGE_RETAINED_BYTES);
        maxQzbpBytes = intOrDefault(QzArchitectConfigSchema.MAX_QZBP_BYTES, DEFAULT_MAX_QZBP_BYTES);
        maxNbtDepth = intOrDefault(QzArchitectConfigSchema.MAX_NBT_DEPTH, DEFAULT_MAX_NBT_DEPTH);
        cellsPerShard = intOrDefault(QzArchitectConfigSchema.CELLS_PER_SHARD, DEFAULT_CELLS_PER_SHARD);
        chunksPerTick = intOrDefault(QzArchitectConfigSchema.CHUNKS_PER_TICK, DEFAULT_CHUNKS_PER_TICK);
        placementBudgetMillis =
            intOrDefault(QzArchitectConfigSchema.PLACEMENT_BUDGET_MILLIS, DEFAULT_PLACEMENT_BUDGET_MILLIS);
        segmentActionPlanning =
            intOrDefault(QzArchitectConfigSchema.SEGMENT_ACTION_PLANNING, DEFAULT_SEGMENT_ACTION_PLANNING);
        // Q15：低于下界的配置**拒绝**（回落内置默认）并明确报出下界，不默默夹大。
        int configuredResident =
            intOrDefault(QzArchitectConfigSchema.MAX_RESIDENT_CHUNKS, DEFAULT_MAX_RESIDENT_CHUNKS);
        if (configuredResident < MIN_RESIDENT_CHUNKS) {
            QzArchitect.LOG.warn(
                "Config key {} = {} is below the lower bound {} required by the streaming BUILD path"
                    + " (a finite assembly group can span {} chunk columns); the built-in default {}"
                    + " is used instead",
                QzArchitectConfigSchema.MAX_RESIDENT_CHUNKS,
                Integer.valueOf(configuredResident),
                Integer.valueOf(MIN_RESIDENT_CHUNKS),
                Integer.valueOf(2),
                Integer.valueOf(DEFAULT_MAX_RESIDENT_CHUNKS));
            maxResidentChunks = DEFAULT_MAX_RESIDENT_CHUNKS;
        } else {
            maxResidentChunks = configuredResident;
        }
        chunkLoadTimeoutMillis =
            longOrDefault(QzArchitectConfigSchema.CHUNK_LOAD_TIMEOUT_MILLIS, DEFAULT_CHUNK_LOAD_TIMEOUT_MILLIS);
        chunkLoadRetries = intOrDefault(QzArchitectConfigSchema.CHUNK_LOAD_RETRIES, DEFAULT_CHUNK_LOAD_RETRIES);
        maxGeneratedChunks =
            longOrDefault(QzArchitectConfigSchema.MAX_GENERATED_CHUNKS, DEFAULT_MAX_GENERATED_CHUNKS);
        maxDimension = longOrDefault(QzArchitectConfigSchema.MAX_DIMENSION, BlueprintDecodePolicy.DEFAULT_MAX_DIMENSION);
        maxCellCount = longOrDefault(QzArchitectConfigSchema.MAX_CELL_COUNT, BlueprintDecodePolicy.DEFAULT_MAX_CELL_COUNT);
        maxStringBytes =
            longOrDefault(QzArchitectConfigSchema.MAX_STRING_BYTES, BlueprintDecodePolicy.DEFAULT_MAX_STRING_BYTES);
        maxTotalStringBytes = longOrDefault(
            QzArchitectConfigSchema.MAX_TOTAL_STRING_BYTES, BlueprintDecodePolicy.DEFAULT_MAX_TOTAL_STRING_BYTES);
        maxTotalStates =
            longOrDefault(QzArchitectConfigSchema.MAX_TOTAL_STATES, BlueprintDecodePolicy.DEFAULT_MAX_TOTAL_STATES);
        maxPropertiesPerState = longOrDefault(
            QzArchitectConfigSchema.MAX_PROPERTIES_PER_STATE, BlueprintDecodePolicy.DEFAULT_MAX_PROPERTIES_PER_STATE);
        maxTotalProperties = longOrDefault(
            QzArchitectConfigSchema.MAX_TOTAL_PROPERTIES, BlueprintDecodePolicy.DEFAULT_MAX_TOTAL_PROPERTIES);
        maxDiscreteYawSteps = longOrDefault(
            QzArchitectConfigSchema.MAX_DISCRETE_YAW_STEPS, BlueprintDecodePolicy.DEFAULT_MAX_DISCRETE_YAW_STEPS);
        maxComponentsPerPosition = longOrDefault(QzArchitectConfigSchema.MAX_COMPONENTS_PER_POSITION,
            BlueprintDecodePolicy.DEFAULT_MAX_COMPONENTS_PER_POSITION);
        maxCellComponentPayloadBytes = longOrDefault(QzArchitectConfigSchema.MAX_CELL_COMPONENT_PAYLOAD_BYTES,
            BlueprintDecodePolicy.DEFAULT_MAX_CELL_COMPONENT_PAYLOAD_BYTES);
        maxTileEntityPayloadBytes = longOrDefault(
            QzArchitectConfigSchema.MAX_TILE_ENTITY_PAYLOAD_BYTES,
            BlueprintDecodePolicy.DEFAULT_MAX_TILE_ENTITY_PAYLOAD_BYTES);
        maxDecompressedTileEntityPayloadBytes = longOrDefault(
            QzArchitectConfigSchema.MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES,
            BlueprintDecodePolicy.DEFAULT_MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES);
        maxManifestEntries = longOrDefault(QzArchitectConfigSchema.MAX_MANIFEST_ENTRIES,
            BlueprintDecodePolicy.DEFAULT_MAX_MANIFEST_ENTRIES);
        RefundLimits next = new RefundLimits(
            intOrDefault(QzArchitectConfigSchema.REFUND_FILE_BYTES, MAX_REFUND_FILE_BYTES),
            intOrDefault(QzArchitectConfigSchema.REFUND_QUEUE_RECORDS, MAX_REFUND_QUEUE_RECORDS),
            intOrDefault(QzArchitectConfigSchema.REFUND_QUEUE_BYTES, MAX_REFUND_QUEUE_BYTES));
        RefundLimits old = refundLimits;
        if (old.fileBytes != next.fileBytes || old.queueRecords != next.queueRecords || old.queueBytes != next.queueBytes) {
            refundLimits = next;
            for (Runnable listener : refundListeners) {
                try { listener.run(); }
                catch (RuntimeException | LinkageError failure) {
                    QzArchitect.LOG.warn("Could not signal refund observation limits", failure);
                }
            }
        }
    }

    /** qzbp 字节硬上限：先于任何解码的快速失败闸，默认 int 域上限（不额外设卡），可调小以收紧。 */
    public static int getMaxQzbpBytes() {
        return maxQzbpBytes;
    }

    /** NBT 嵌套深度解析层数上限：默认 512（1.7.10 原版解析器硬深度，即已到顶）。 */
    public static int getMaxNbtDepth() {
        return maxNbtDepth;
    }

    /** 捕获传输的片上界：每片最多承载多少个 cell（每个 cell = 16³ cube），默认 64。 */
    public static int getCellsPerShard() {
        return cellsPerShard;
    }

    /** 当前段是否使用段准备阶段冻结动作计划；配置只在新段准备时读取。 */
    public static boolean isSegmentActionPlanningEnabled() {
        return segmentActionPlanning != 0;
    }

    /** 每 tick 开始时读取一次；运行中配置变更从下一 tick 生效。毫秒转纳秒使用 long，整个合法域不溢出。 */
    public static long getPlacementBudgetNanos() {
        return placementBudgetMillis * 1_000_000L;
    }

    /** 每 tick 最多新发起的区块准备次数：默认 8（同步阻塞，所以这是服务端顿卡的直接旋钮）。 */
    public static int getChunksPerTick() {
        return chunksPerTick;
    }

    /** 本作业同时持有的「自己加载的」区块上限：默认 256（逻辑记账，不含世界原本加载的）。 */
    public static int getMaxResidentChunks() {
        return maxResidentChunks;
    }

    /** 单条区块需求从提出到必须给出结论的上限：默认 30000 毫秒。 */
    public static long getChunkLoadTimeoutMillis() {
        return chunkLoadTimeoutMillis;
    }

    /** 单条区块需求加载不成后的重试次数：默认 3（首次尝试之外）。 */
    public static int getChunkLoadRetries() {
        return chunkLoadRetries;
    }

    /** 单次捕获允许新生成的区块数上限：默认 int 域上限（即默认不额外设卡）。 */
    public static long getMaxGeneratedChunks() {
        return maxGeneratedChunks;
    }

    public static int getMaxTileEntityPayloadBytes() {
        return (int) maxTileEntityPayloadBytes;
    }

    public static int getMaxDecompressedTileEntityPayloadBytes() {
        return (int) maxDecompressedTileEntityPayloadBytes;
    }

    /** 来源清单条目数量上限：默认 long 域上限，运行态由服务端配置驱动。 */
    public static long getMaxManifestEntries() {
        return maxManifestEntries;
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
            .maxComponentsPerPosition(maxComponentsPerPosition)
            .maxCellComponentPayloadBytes(maxCellComponentPayloadBytes)
            .maxTileEntityPayloadBytes(maxTileEntityPayloadBytes)
            .maxDecompressedTileEntityPayloadBytes(maxDecompressedTileEntityPayloadBytes)
            .maxManifestEntries(maxManifestEntries)
            .build();
    }

    /**
     * qzbp 字节总量是否超过服务器硬上限。
     *
     * <p><b>本判据当前没有 main 调用者</b>：受理期的真闸在 {@code ServerBlueprintLimitRegistry} 与
     * {@code ServerProjectionRegistry} 受理期的尺寸预检（回 {@code BLUEPRINT_TOO_LARGE(7)}）。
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
