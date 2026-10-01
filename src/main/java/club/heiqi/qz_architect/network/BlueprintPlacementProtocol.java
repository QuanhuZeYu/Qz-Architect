package club.heiqi.qz_architect.network;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.projection.SupplyMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;
import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;
import club.heiqi.qz_architect.blueprint.transfer.ShardPlan;

/**
 * 投影操作协议（承载于单条 Qz-UILib 消息内的严格二进制帧格式）。
 *
 * <p><b>整族替换（用户 2026-09-18 裁定）</b>：旧的一次性 Request / Accepted / Result / Cancel /
 * CancelRejected / PreflightDetail / Progress 定义被<b>整族推翻</b>——不保留兼容分支、不写迁移说明、
 * 不做双版本分派。原因是业务语义变了：蓝图放下不再是一次"作业"，而是创建一份<b>跨会话持久的投影</b>，
 * 之后由投影级操作（供料 / 建造 / 终结 / 再编辑 / 移动）驱动它。</p>
 *
 * <p><b>{@link #VERSION} 保持 0</b>：本仓尚未发布，未发布期间版本常量不递增（见 AGENTS.md
 * "协议版本号与发布绑定"）。用户拍板执行发布后才置 1。</p>
 *
 * <p><b>帧头</b> {@code [int32 MAGIC][uint8 VERSION][uint8 kind]} 固定 6 字节；四道校验（魔数、版本、
 * kind 白名单、尾随字节拒绝）逐条保持。kind 按语义域分段：{@code 1x} 投影指令与回执、{@code 2x} 观测、
 * {@code 4x} 协商、{@code 6x} 字节上传。</p>
 *
 * <p>FILL 仅负责供料，BUILD 独立启动建造；两个供料模式与建造各自持有请求及运行身份。
 * CANCEL 负责取消并结算容器，REMOVE 负责清理仍匹配蓝图的世界内容后再结算，MOVE 只传锚点。</p>
 *
 * <p><b>进度走 realtime 通道</b>，载荷<b>不含帧头</b>（见 {@link #encodeProgressPayload}）。</p>
 */
public final class BlueprintPlacementProtocol {

    private static final int MAGIC = 0x515A504C; // 魔数 QZPL
    /** 发布前恒为 0（未发布 ⇒ 直接推翻旧定义，不递增）。 */
    private static final int VERSION = 0;

    /**
     * 包内读取协议版本。
     *
     * <p>能力清单与协议实现同包：清单需要知道"现在说的是哪个协议版本"，但版本常量不应为此开放成公共契约，
     * 也不应在清单里硬编码一份副本。</p>
     */
    static int protocolVersion() { return VERSION; }

    /** C2S：创建投影（提交蓝图 → 服务端持久化标记）。 */
    public static final int KIND_PROJECTION_CREATE = 10;
    /** C2S：投影操作（供料 / 建造 / 终结 / 再编辑 / 移动）。 */
    public static final int KIND_PROJECTION_OPERATION = 11;
    /** S2C：创建或操作的唯一回执（不与观测帧混用）。 */
    public static final int KIND_PROJECTION_RECEIPT = 12;

    /** S2C：投影视图同步（列表 + 每项读数）。 */
    public static final int KIND_PROJECTION_VIEW = 21;
    /** S2C：投影事实局部失效；与 View 共用 placement-v1 可靠通道。 */
    public static final int KIND_PROJECTION_INVALIDATION = 22;

    /** C2S：客户端愿意发送的蓝图字节上限（帧体 = 一个有符号 int）。 */
    public static final int KIND_LIMIT_REQUEST = 41;
    /** S2C：服务端回发夹取后的生效上限（帧体 = 一个有符号 int）。 */
    public static final int KIND_LIMIT_RESULT = 42;
    /** C2S：客户端内容能力声明（协议版本、契约版本、规则代、内容 → 能力种类）。 */
    public static final int KIND_CAPABILITY_DECLARE = 43;

    /** 能力声明里内容条目数上限（限制单帧条目数，不信任声明计数）。 */
    public static final int CAPABILITY_MAX_CONTENTS = 16384;
    /** 能力声明里单条内容的能力种类数上限。 */
    public static final int CAPABILITY_MAX_KINDS = 64;
    /** 能力声明里每段文本（标识、版本）的 UTF-8 字节上限。 */
    public static final int CAPABILITY_TEXT_MAX_BYTES = 256;

    /** C2S：上传一片蓝图（帧体 = 摘要 + 片号 + 完整片帧，即 ShardHeader 帧）。 */
    public static final int KIND_UPLOAD_SHARD = 61;
    /** S2C：一次上传的答复——"还缺这些片"或"别发了"（帧体 = 请求 id + 状态 + 已收位图）。 */
    public static final int KIND_UPLOAD_STATUS = 62;

    /** 蓝图内容摘要字节数（SHA-256）。{@link CreateIntent} 与 {@link ShardFrame} 都按它钉住。 */
    public static final int DIGEST_BYTES = 32;

    /**
     * 单片通道载荷硬上限：{@value} 字节（512 KiB）。
     *
     * <p>沿用原「字节切片」时代的片大小数值，语义改为<b>通道上限</b>：统一 cell 分片（§8.1）的运行态
     * {@code cellsPerShard} 计划在其内自适应——完整片帧的载荷与单 cell 都不得超过它，发送侧超限
     * 明确拒绝（{@code UploadShards}），接收侧的声明长度在分配前按同一口径检查（{@link #decodeShard}）。</p>
     */
    public static final int MAX_UPLOAD_SHARD_BYTES = 512 * 1024;

    /**
     * 上传片数上限：按单片至少 1 字节折算值域上限，真实片数远在其下。
     *
     * <p>它只用来挡住"用荒谬片数让接收侧预分配位图"的帧，<b>不是</b>业务限额——业务限额是
     * {@code maxQzbpBytes}。写 {@code + 1} 是因为整份字节数取到 {@code Integer.MAX_VALUE} 时有余数，
     * 那种长度恰好多出一片，按整除写会把自己声明的最大值挡在门外。</p>
     *
     * <p>片数完全由客户端声明决定（{@code cellCount / cellsPerShard}），接收侧却要按它分配位图与
     * 三个 per-shard 数组，因此受理期（{@code ServerUploadInbox.begin}）也按同一常量夹取计划片数，
     * 与 {@link #decodeUploadStatus} 的值域同源。</p>
     */
    public static final int MAX_UPLOAD_SHARDS = Integer.MAX_VALUE / MAX_UPLOAD_SHARD_BYTES + 1;

    /**
     * 创建帧头部字节上限（服务端可信；2026-09-23 审查 P1-3）。
     *
     * <p>创建帧只随 QZBP 头部元数据伸缩——ContentId、名称（≤ 64 UTF-8 字节）、尺寸与原点，诚实创建帧
     * 在百字节量级；取值与单通道容量同阶。声明长度不得作为分配依据：{@link #decodeCreate} 先用本帧
     * 实际剩余字节、再用本上限夹取。</p>
     */
    public static final int MAX_CREATE_HEADER_BYTES = MAX_UPLOAD_SHARD_BYTES;

    /** 视图里单份投影的材料条目上限；超出即截断并置 truncated。 */
    public static final int VIEW_MAX_MATERIAL_ENTRIES = 512;
    /** 视图里单份投影的条目上限（防一次同步把客户端撑爆）。 */
    public static final int VIEW_MAX_PROJECTIONS = 256;
    /** 明细条目名的 UTF-8 字节上限。 */
    public static final int MATERIAL_NAME_MAX_BYTES = 128;
    /** 归属者显示名的 UTF-8 字节上限。 */
    public static final int OWNER_NAME_MAX_BYTES = 64;

    /**
     * realtime 进度载荷的字节上界（不含帧头）。
     *
     * <p>取代原来的<b>定长承诺</b>：定长把"字段多了少了"变成两端必须同时发版，而上界只需要保证
     * 畸形帧进不来。<b>尾随字节仍被拒绝</b>（解码末尾 {@code requireEof}），所以"≤ 上界"不等于接受垃圾。</p>
     *
     * <p>上界覆盖修订号、身份、阶段、计数及警告聚合；新增退款读数也受同一上界约束。</p>
     */
    public static final int PROGRESS_PAYLOAD_MAX_BYTES = 256;
    /**
     * 每条 readout 尾部的观察摘要 presence flag：0 = 无摘要，1 = 紧跟一份
     * {@link ProjectionReadout.ObservationSummary}。
     *
     * <p><b>为什么是显式 presence flag 而不是 marker + available()</b>：readout 在视图里连续排列，
     * 前一条的 available() 永远大于 0（后面还有下一条），用 available() 判断会把下一条的 id 首字节
     * 误当成扩展起始。显式 flag 让"本条有没有摘要"与"后面还有没有条目"解耦，尾随字节仍由
     * {@code requireEof} 拒绝。</p>
     */
    private static final int READOUT_OBSERVATION_PRESENT = 1;

    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private BlueprintPlacementProtocol() {}

    /**
     * 投影操作码。
     *
     * <p>{@link #CREATE} 不是"对已有投影的操作"（那时还没有投影 id），它的存在只是为了让<b>回执自描述</b>：
     * 回执必须能回答"这是对哪条请求的答复"，否则创建与操作要拆成两种回执帧。</p>
     */
    public enum Operation {
        /** 创建投影（仅回执使用；C2S 方向由 {@link #KIND_PROJECTION_CREATE} 承载）。 */
        CREATE(0),
        /** 仅供料：模式显式选择正常供料或动态补料，不启动建造。 */
        FILL(1),
        /** 终结投影：向取消者交付最终 B，全部交付后删档，不拆世界。 */
        CANCEL(2),
        /** 移除投影仍匹配蓝图的世界内容，再向所有者结算容器材料。 */
        REMOVE(3),
        /** 再编辑：将可重编辑状态归一为 MARKED，不重开定义编辑会话。 */
        REEDIT(4),
        /** 移动：只提交锚点与边界，零世界写。 */
        MOVE(5),
        /** 独立启动建造，不等待完整预算。 */
        BUILD(6);

        private final int code;

        Operation(int code) {
            this.code = code;
        }

        public int getCode() {
            return code;
        }

        /**
         * @param code wire 码
         * @return 操作码
         * @throws IOException 未知码
         */
        public static Operation fromCode(int code) throws IOException {
            for (Operation operation : values()) {
                if (operation.code == code) {
                    return operation;
                }
            }
            throw new IOException("Unknown projection operation code: " + code);
        }
    }

    /**
     * 回执码表：成功，或<b>带原因</b>的拒绝（蓝图 §3.3：拒绝不得静默丢弃）。
     *
     * <p>码值在未发布期间可以重排（协议被整族推翻），但<b>每个取值都必须有产生点</b>：
     * 没有产生点的码一律不保留。</p>
     */
    public enum Status {
        SUCCESS(0),
        /** 投影不存在（id 未知，或已被取消/移除）。 */
        PROJECTION_NOT_FOUND(1),
        /** 该操作仅限归属者（权限默认开放，但归属者永远能编辑自己的投影）。 */
        OWNER_ONLY(2),
        /** 当前状态不允许该操作（例：建造中的投影不能再次填充）。 */
        STATE_NOT_ALLOWED(3),
        /** 填充批次号不递增：重复投递的旧批次，不产生第二次材料搬运。 */
        STALE_BATCH(4),
        /**
         * 能力声明缺失或协商被拒：两端对内容语义没有共同约定，服务端不受理创建。
         *
         * <p>诊断（缺失 / 协议版本 / 契约版本 / 内容与能力种类）留在服务端日志；客户端文案只说明原因类别。</p>
         */
        CAPABILITY_REJECTED(5),
        BLUEPRINT_INVALID(6),
        BLUEPRINT_TOO_LARGE(7),
        MALFORMED_BLUEPRINT(8),
        /** 完整蓝图超出世界边界（尺寸由服务端按自己的变换结果解析）。 */
        OUT_OF_BOUNDS(9),
        /** 区块提供者不可用（契约防御分支，经仓内唯一实现不可达）。 */
        CHUNK_UNLOADED(10),
        /** 目标位置已有非 air 方块且未开启强制覆盖。 */
        CONFLICT(11),
        UNSUPPORTED_TRANSFORM(12),
        /** 冒险模式的原版 canPlayerEdit 规则拒绝。 */
        ADVENTURE_DENIED(13),
        /** 材料不足（填充后虚拟容器仍不满足需求）。 */
        NOT_ENOUGH_ITEMS(14),
        NOTHING_PLACEABLE(15),
        PLACEMENT_FAILED(16),
        /** 玩家换了维度（跨维度接管同一份投影不受支持）。 */
        WORLD_CHANGED(18),
        /**
         * 服务端存储不可用：投影落盘失败 / 存档目录不可写。
         *
         * <p><b>为什么与 {@link #BLUEPRINT_INVALID} 分开</b>：真因在服务端（磁盘满、目录只读），
         * 玩家看到的文案若说是"蓝图无效"，就会反复缩小蓝图重试——错误提示即操作指南。</p>
         */
        SERVER_STORAGE_UNAVAILABLE(19),
        /**
         * 目标区块反复准备不成（读取或生成失败）。
         *
         * <p><b>为什么细分</b>：放置侧与创建侧共用同一份区块可用性语义（用户 2026-09-19 裁定 ②），而原来
         * 那一个 {@code CHUNK_UNLOADED} 同时兼任「没加载」「读不出来」「等超时」「超生成限额」四种语义——
         * 玩家只能翻日志才知道是哪一种（裁定 ③「需要报告失败和原因，追踪它」）。下面三个码与捕获侧同名同义，
         * 映射表由 {@code PlacementChunkGate} 与 {@code CaptureJob} 各自持有：两个协议各有自己的枚举类型，
         * 共用的是语义而不是代码。</p>
         */
        CHUNK_READ_FAILED(21),
        /** 目标区块在 {@code chunkLoadTimeoutMillis} 内没能准备好。 */
        CHUNK_LOAD_TIMEOUT(22),
        /** 放置需要新生成的地形超出 {@code maxGeneratedChunks}。 */
        CHUNK_BUDGET_EXCEEDED(23),
        /**
         * 该投影已经受理过 BUILD：不再允许再编辑或移动，只能终结后新建投影。
         *
         * <p>服务端不追踪哪些世界块由投影放置，以持久的 buildAccepted 为冻结判据；
         * 即使预检失败、零世界写也保持冻结。供料不算建造，不触发此门禁。</p>
         */
        ALREADY_BUILT(24);

        private final int code;

        Status(int code) {
            this.code = code;
        }

        public int getCode() {
            return code;
        }

        /**
         * @param code wire 码
         * @return 对应状态
         * @throws IOException 未知码
         */
        public static Status fromCode(int code) throws IOException {
            for (Status status : values()) {
                if (status.code == code) {
                    return status;
                }
            }
            throw new IOException("Unknown projection receipt status: " + code);
        }
    }

    /** 创建投影的一次请求。 */
    public static final class CreateRequest {

        private final long requestId;
        private final int dimension;
        private final int originX;
        private final int originY;
        private final int originZ;
        private final boolean force;
        private final PlacementMode mode;
        private final OrthogonalTransform transform;
        private final LayerOrder layerOrder;
        private final byte[] qzbp;

        /**
         * @param requestId 客户端生成的请求 id（正数，只用于把回执对上是哪次创建）
         * @param dimension 目标维度
         * @param originX   完整变换后蓝图 AABB 的 min X
         * @param originY   完整变换后蓝图 AABB 的 min Y
         * @param originZ   完整变换后蓝图 AABB 的 min Z
         * @param force     是否强制覆盖非 air 位置
         * @param mode      不可表达槽的处理模式
         * @param transform 正交变换
         * @param qzbp      蓝图字节
         */
        public CreateRequest(
            long requestId,
            int dimension,
            int originX,
            int originY,
            int originZ,
            boolean force,
            PlacementMode mode,
            OrthogonalTransform transform,
            byte[] qzbp) {
            this(requestId, dimension, originX, originY, originZ, force, mode, transform, qzbp, LayerOrder.DEFAULT);
        }

        public CreateRequest(
            long requestId,
            int dimension,
            int originX,
            int originY,
            int originZ,
            boolean force,
            PlacementMode mode,
            OrthogonalTransform transform,
            byte[] qzbp, LayerOrder layerOrder) {
            if (requestId <= 0L) {
                throw new IllegalArgumentException("Create request id must be positive: " + requestId);
            }
            this.requestId = requestId;
            this.dimension = dimension;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.force = force;
            this.mode = Objects.requireNonNull(mode, "mode");
            this.transform = Objects.requireNonNull(transform, "transform");
            this.layerOrder = Objects.requireNonNull(layerOrder, "layerOrder");
            this.qzbp = Objects.requireNonNull(qzbp, "qzbp").clone();
        }

        public LayerOrder getLayerOrder() { return layerOrder; }

        public long getRequestId() {
            return requestId;
        }

        public int getDimension() {
            return dimension;
        }

        public int getOriginX() {
            return originX;
        }

        public int getOriginY() {
            return originY;
        }

        public int getOriginZ() {
            return originZ;
        }

        public boolean isForce() {
            return force;
        }

        public PlacementMode getMode() {
            return mode;
        }

        public OrthogonalTransform getTransform() {
            return transform;
        }

        public byte[] getQzbp() {
            return qzbp.clone();
        }
    }

    /**
     * 创建投影的<b>意图</b>：放置参数齐全，但<b>不含 cell 字节</b>；cell 字节走统一 cell 分片通道。
     *
     * <p><b>为什么把这两件事拆开</b>：2026-09-20 实机日志实证——整包发送 27,047,028 字节撞上 UILib 普通
     * 逻辑消息的 16 MiB 上限，提交当场失败（用户反馈"我要求的分片传输呢？怎么会一次性传这么大？"）。
     * 整包发送被推翻后，线上创建帧只随 QZBP 头部元数据（{@code headerBytes}）伸缩，与 cell 数据量无关；
     * cell 字节按统一 cell 计划（{@link #plan()}，片边界落在完整 cell 边界）分次送达。</p>
     *
     * <p><b>会话身份绑定内容、计划及完整性元数据</b>（设计 §8.2）：{@code digest} 是整份 QZBP
     * （header + cell 字节）的 SHA-256，服务端据此判断"这份字节我已经有了"（命中则整份免传，直接进
     * 创建），并在收齐后校验收到的字节确实就是声明的这一份（不符即拒，见 {@code ServerUploadInbox}）；
     * {@code cellCount}/{@code cellsPerShard} 是统一 cell 计划；{@code totalBytes}/{@code headerBytes}
     * 是完整性元数据（整体摘要与重组口径）。同一摘要换了一种计划或长度声明就是另一次会话身份，
     * 不得沿用旧进度。</p>
     */
    public static final class CreateIntent {

        private final long requestId;
        private final int dimension;
        private final int originX;
        private final int originY;
        private final int originZ;
        private final boolean force;
        private final PlacementMode mode;
        private final OrthogonalTransform transform;
        private final LayerOrder layerOrder;
        private final byte[] digest;
        private final long totalBytes;
        /** 统一 cell 计划：整份 QZBP 的完整 cell 数（每个 cell 是一个 16³ cube）。 */
        private final long cellCount;
        /** 统一 cell 计划：每片最多包含的 cell 数（运行态可调；变化只作用于新会话）。 */
        private final int cellsPerShard;
        /** QZBP 头部字节（cell 流之前的部分）；重组时它排在所有片载荷之前。 */
        private final byte[] headerBytes;

        /**
         * @param requestId   客户端生成的请求 id（正数，只用于把回执对上是哪次创建）
         * @param dimension   目标维度
         * @param originX     完整变换后蓝图 AABB 的 min X
         * @param originY     完整变换后蓝图 AABB 的 min Y
         * @param originZ     完整变换后蓝图 AABB 的 min Z
         * @param force       是否强制覆盖非 air 位置
         * @param mode        不可表达槽的处理模式
         * @param transform   正交变换
         * @param digest      整份蓝图的 SHA-256（恰 {@value #DIGEST_BYTES} 字节）
         * @param totalBytes  待送达的蓝图字节数（正数）
         * @param cellCount   整份 QZBP 的完整 cell 数（非负）
         * @param cellsPerShard 每片 cell 上限（正数）
         * @param headerBytes QZBP 头部字节（长度非负且小于 totalBytes）
         */
        public CreateIntent(
            long requestId,
            int dimension,
            int originX,
            int originY,
            int originZ,
            boolean force,
            PlacementMode mode,
            OrthogonalTransform transform,
            byte[] digest,
            long totalBytes,
            long cellCount,
            int cellsPerShard,
            byte[] headerBytes) {
            this(requestId, dimension, originX, originY, originZ, force, mode, transform, digest, totalBytes,
                cellCount, cellsPerShard, headerBytes, LayerOrder.DEFAULT);
        }

        public CreateIntent(
            long requestId,
            int dimension,
            int originX,
            int originY,
            int originZ,
            boolean force,
            PlacementMode mode,
            OrthogonalTransform transform,
            byte[] digest,
            long totalBytes,
            long cellCount,
            int cellsPerShard,
            byte[] headerBytes,
            LayerOrder layerOrder) {
            if (requestId <= 0L) {
                throw new IllegalArgumentException("Create request id must be positive: " + requestId);
            }
            if (totalBytes <= 0L) {
                throw new IllegalArgumentException("Create intent byte count must be positive: " + totalBytes);
            }
            if (cellCount < 0L) {
                throw new IllegalArgumentException("Create intent cell count must not be negative: " + cellCount);
            }
            if (cellsPerShard <= 0) {
                throw new IllegalArgumentException("Create intent cells per shard must be positive: " + cellsPerShard);
            }
            byte[] header = Objects.requireNonNull(headerBytes, "headerBytes").clone();
            // 头部是档案的真前缀，长度必须落在 [0, totalBytes)；wire 解码对声明长度按同一值域在分配前检查
            if (header.length < 0 || header.length >= totalBytes) {
                throw new IllegalArgumentException("Create intent header bytes must be shorter than the archive: "
                    + header.length + " >= " + totalBytes);
            }
            this.requestId = requestId;
            this.dimension = dimension;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.force = force;
            this.mode = Objects.requireNonNull(mode, "mode");
            this.transform = Objects.requireNonNull(transform, "transform");
            this.layerOrder = Objects.requireNonNull(layerOrder, "layerOrder");
            this.digest = requireDigest(digest);
            this.totalBytes = totalBytes;
            this.cellCount = cellCount;
            this.cellsPerShard = cellsPerShard;
            this.headerBytes = header;
        }

        public LayerOrder getLayerOrder() { return layerOrder; }

        public long getRequestId() {
            return requestId;
        }

        public int getDimension() {
            return dimension;
        }

        public int getOriginX() {
            return originX;
        }

        public int getOriginY() {
            return originY;
        }

        public int getOriginZ() {
            return originZ;
        }

        public boolean isForce() {
            return force;
        }

        public PlacementMode getMode() {
            return mode;
        }

        public OrthogonalTransform getTransform() {
            return transform;
        }

        /** @return 整份蓝图的 SHA-256 副本 */
        public byte[] getDigest() {
            return digest.clone();
        }

        /** @return 待送达的蓝图字节数 */
        public long getTotalBytes() {
            return totalBytes;
        }

        /** @return 整份 QZBP 的完整 cell 数 */
        public long getCellCount() {
            return cellCount;
        }

        /** @return 每片 cell 上限（运行态可调项，会话内不可变） */
        public int getCellsPerShard() {
            return cellsPerShard;
        }

        /** @return QZBP 头部字节副本（重组时排在所有片载荷之前） */
        public byte[] getHeaderBytes() {
            return headerBytes.clone();
        }

        /** @return 统一 cell 分片计划；片边界落在完整 cell 边界（§8.1） */
        public ShardPlan plan() {
            return ShardPlan.of(cellCount, cellsPerShard);
        }

        /**
         * 配上已经校验过的字节，得到业务层要的创建请求。
         *
         * @param qzbp 蓝图字节；长度必须等于本意图声明的字节数
         * @return 创建请求
         */
        public CreateRequest toCreateRequest(byte[] qzbp) {
            if (qzbp == null || qzbp.length != totalBytes) {
                throw new IllegalArgumentException("Blueprint bytes do not match the create intent: "
                    + (qzbp == null ? "null" : Integer.valueOf(qzbp.length)) + " != " + totalBytes);
            }
            return new CreateRequest(
                requestId, dimension, originX, originY, originZ, force, mode, transform, qzbp, layerOrder);
        }
    }

    /**
     * 一片蓝图（C2S）：payload 是<b>完整片帧</b>——{@link ShardHeader} 帧（片头＋完整 cell 边界载荷），
     * 即 {@code UploadShards.frame(i)} 的产物。片边界落在完整 cell 边界，不拆坏 cell（§8.1/§8.2）。
     *
     * <p><b>片里为什么带摘要</b>：服务端按玩家存一份进行中的上传，片里没有摘要时，玩家在中途改了
     * 蓝图重新提交，两批片会混进同一个重组会话——那正是"错误数据混进蓝图"的入口。带上摘要后，
     * 片自己就说明了它属于哪次上传。</p>
     */
    public static final class ShardFrame {

        private final byte[] digest;
        private final int shardIndex;
        private final byte[] payload;

        /**
         * @param digest     所属上传的整份摘要（恰 {@value #DIGEST_BYTES} 字节）
         * @param shardIndex 片号（非负；上界由统一 cell 计划定，不在这里）
         * @param payload    完整片帧（{@link ShardHeader} 帧：片头＋完整 cell 边界载荷）
         */
        public ShardFrame(byte[] digest, int shardIndex, byte[] payload) {
            if (shardIndex < 0) {
                throw new IllegalArgumentException("Upload shard index must not be negative: " + shardIndex);
            }
            this.digest = requireDigest(digest);
            this.shardIndex = shardIndex;
            this.payload = Objects.requireNonNull(payload, "payload").clone();
        }

        public byte[] getDigest() {
            return digest.clone();
        }

        public int getShardIndex() {
            return shardIndex;
        }

        public byte[] getPayload() {
            return payload.clone();
        }
    }

    /**
     * 一次上传的答复（S2C）。
     *
     * <p><b>只有两种结论</b>，因为客户端只可能做出两种反应：补片，或停手。上传失败<b>不走这里</b>——
     * 那时代服务端回的是创建回执（{@link Receipt}），客户端那条路径已经有完整的降级文案；
     * 再开一套上传专用失败码只会让同一件事有两种说法。</p>
     */
    public static final class UploadStatus {

        /** 还缺片：{@link #received()} 里为 0 的片号就是服务端要的。 */
        public static final int STATE_NEED_SHARDS = 0;
        /** 停手：字节已齐（或本来就命中），创建已进入业务层，客户端不要再发片。 */
        public static final int STATE_DONE = 1;

        private final long requestId;
        private final int state;
        private final int shardCount;
        private final BitSet received;

        /**
         * @param requestId 对应的创建请求 id
         * @param state     {@link #STATE_NEED_SHARDS} 或 {@link #STATE_DONE}
         * @param shardCount 上传总片数
         * @param received  服务端已收到的片号
         */
        public UploadStatus(long requestId, int state, int shardCount, BitSet received) {
            if (requestId <= 0L) {
                throw new IllegalArgumentException("Upload status request id must be positive: " + requestId);
            }
            if (state != STATE_NEED_SHARDS && state != STATE_DONE) {
                throw new IllegalArgumentException("Unknown upload status state: " + state);
            }
            if (shardCount <= 0) {
                throw new IllegalArgumentException("Upload status shard count must be positive: " + shardCount);
            }
            this.requestId = requestId;
            this.state = state;
            this.shardCount = shardCount;
            this.received = (BitSet) Objects.requireNonNull(received, "received").clone();
        }

        public long getRequestId() {
            return requestId;
        }

        public int getState() {
            return state;
        }

        public int getShardCount() {
            return shardCount;
        }

        /** @return 服务端已收到的片号副本 */
        public BitSet received() {
            return (BitSet) received.clone();
        }

        /**
         * @param shardIndex 片号
         * @return 该片服务端是否已收到
         */
        public boolean has(int shardIndex) {
            return received.get(shardIndex);
        }
    }

    private static byte[] requireDigest(byte[] digest) {
        if (digest == null || digest.length != DIGEST_BYTES) {
            throw new IllegalArgumentException("Blueprint digest must be " + DIGEST_BYTES + " bytes");
        }
        return digest.clone();
    }

    /**
     * 一次投影操作。
     *
     * <p>参数按操作码取用：{@link Operation#FILL} 带批次号；{@link Operation#MOVE} 带新锚点；
     * 其余无参数。<b>不用"万能参数块"</b>：每个操作该带什么由业务定，多带的字段只会让"服务端是否该读它"
     * 变成没人能回答的问题。</p>
     *
     * <p>FILL、BUILD、CANCEL 带各自请求号；MOVE 仅携新锚点，姿态与层序取投影本身。</p>
     */
    public static final class OperationRequest {

        private final long projectionId;
        private final Operation operation;
        private final long requestId;
        private final SupplyMode supplyMode;
        private final int originX;
        private final int originY;
        private final int originZ;

        /**
         * @param projectionId 投影 id
         * @param operation    操作码（不得为 {@link Operation#CREATE}）
         * @param requestId      供料或建造请求号（FILL / BUILD 使用，按意图区分）
         * @param originX      新锚点 X（仅 MOVE 使用）
         * @param originY      新锚点 Y（仅 MOVE 使用）
         * @param originZ      新锚点 Z（仅 MOVE 使用）
         */
        public OperationRequest(
            long projectionId,
            Operation operation,
            long requestId,
            int originX,
            int originY,
            int originZ) {
            this(projectionId, operation, requestId, originX, originY, originZ, null);
        }

        public OperationRequest(long projectionId, Operation operation, long requestId,
            int originX, int originY, int originZ, SupplyMode supplyMode) {
            if ((operation == Operation.FILL) != (supplyMode != null)) {
                throw new IllegalArgumentException("Only supply requests require a supply mode");
            }
            this.supplyMode = supplyMode;
            if (projectionId <= 0L) {
                throw new IllegalArgumentException("Projection id must be positive: " + projectionId);
            }
            this.projectionId = projectionId;
            this.operation = Objects.requireNonNull(operation, "operation");
            if (operation == Operation.CREATE) {
                throw new IllegalArgumentException("CREATE is not a projection operation");
            }
            if ((operation == Operation.FILL || operation == Operation.BUILD
                || operation == Operation.CANCEL || operation == Operation.REMOVE) && requestId <= 0L) {
                throw new IllegalArgumentException("Operation request id must be positive: " + requestId);
            }
            this.requestId = requestId;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
        }

        /** 无参操作的便捷构造。 */
        public static OperationRequest of(long projectionId, Operation operation) {
            return new OperationRequest(
                projectionId, operation, 0L, 0, 0, 0);
        }

        /**
         * 供料操作的便捷构造，模式必须显式给出。
         *
         * @param requestId 批次号（同一投影内严格递增）
         */
        public static OperationRequest supply(long projectionId, long requestId, SupplyMode mode) {
            return new OperationRequest(
                projectionId, Operation.FILL, requestId, 0, 0, 0, Objects.requireNonNull(mode, "mode"));
        }

        /** 建造与供料分别持有请求号。 */
        public static OperationRequest build(long projectionId, long requestId) {
            return new OperationRequest(projectionId, Operation.BUILD, requestId, 0, 0, 0);
        }

        public SupplyMode getSupplyMode() { return supplyMode; }
        public long getRequestId() { return requestId; }

        /** 终结请求持有明确请求号；重试保留服务端已锁定的责任身份。 */
        public static OperationRequest cancel(long projectionId, long requestId) {
            return new OperationRequest(projectionId, Operation.CANCEL, requestId, 0, 0, 0);
        }

        /** 移除请求持有明确请求号，用于服务端幂等收敛。 */
        public static OperationRequest remove(long projectionId, long requestId) {
            return new OperationRequest(projectionId, Operation.REMOVE, requestId, 0, 0, 0);
        }

        /** MOVE 只传锚点，不携带姿态和层序。 */
        public static OperationRequest move(long projectionId, int originX, int originY, int originZ) {
            return new OperationRequest(projectionId, Operation.MOVE, 0L, originX, originY, originZ);
        }

        public long getProjectionId() {
            return projectionId;
        }

        public Operation getOperation() {
            return operation;
        }

        public int getOriginX() {
            return originX;
        }

        public int getOriginY() {
            return originY;
        }

        public int getOriginZ() {
            return originZ;
        }


    }

    /**
     * 终态载荷。
     *
     * <p>形态由失败类别决定：位置级给坐标（哪一格的放置被判失败），首失败给完整根因
     * （原始码 + 阶段 + 可选坐标 + 可选期望/实际），其余不给。位置级定位是玩家唯一能自己去核对的信息，
     * 因此保留；阶段级定位随旧作业阶段机一起删除。</p>
     */
    public static final class ResultDetail {

        /** 载荷形态。 */
        public enum Kind {
            NONE,
            POSITION,
            /**
             * 首次失败的完整根因。
             *
             * <p><b>为什么终态码不够</b>：世界已经写了一部分时，终态码仍可能只表达通用失败；
             * 首失败因此随回执一起走，且只记第一次，不被后续失败覆盖。</p>
             */
            FAILURE
        }

        private static final ResultDetail NONE = new ResultDetail(Kind.NONE, 0, 0, 0, false, null);

        private final Kind kind;
        private final int x;
        private final int y;
        private final int z;
        /** 仅 {@link Kind#FAILURE} 有意义：这次首失败是否指向具体一格。 */
        private final boolean positioned;
        /** 仅 {@link Kind#FAILURE} 非 null。 */
        private final FirstFailure failure;

        private ResultDetail(Kind kind, int x, int y, int z, boolean positioned, FirstFailure failure) {
            this.kind = kind;
            this.x = x;
            this.y = y;
            this.z = z;
            this.positioned = positioned;
            this.failure = failure;
        }

        /** @return 无载荷 */
        public static ResultDetail none() {
            return NONE;
        }

        /**
         * @param x X
         * @param y Y
         * @param z Z
         * @return 位置级载荷
         */
        public static ResultDetail position(int x, int y, int z) {
            return new ResultDetail(Kind.POSITION, x, y, z, true, null);
        }

        /**
         * @param failure 首次失败根因
         * @return 无坐标的首失败载荷（失败不指向具体一格，例如区块供给失败）
         */
        public static ResultDetail failure(FirstFailure failure) {
            return new ResultDetail(Kind.FAILURE, 0, 0, 0, false, Objects.requireNonNull(failure, "failure"));
        }

        /**
         * @param failure 首次失败根因
         * @param x       X
         * @param y       Y
         * @param z       Z
         * @return 带坐标的首失败载荷
         */
        public static ResultDetail failure(FirstFailure failure, int x, int y, int z) {
            return new ResultDetail(Kind.FAILURE, x, y, z, true, Objects.requireNonNull(failure, "failure"));
        }

        public Kind getKind() {
            return kind;
        }

        public int getX() {
            return x;
        }

        public int getY() {
            return y;
        }

        public int getZ() {
            return z;
        }

        /** @return 载荷是否带坐标（{@link Kind#NONE} 恒为 false） */
        public boolean isPositioned() {
            return positioned;
        }

        /** @return 首失败根因；非 {@link Kind#FAILURE} 时为 null */
        public FirstFailure getFailure() {
            return failure;
        }
    }

    /**
     * 首次失败的根因载荷：原始状态码 + 发生阶段 + 可选现场。
     *
     * <p><b>阶段复用 {@link ProgressStage} 的显式码</b>，不另造同形枚举、不用 ordinal：阶段在两个通道里
     * 是同一个语义（"这条读数出在执行链的哪一步"），可靠性差异只来自承载它的通道——首失败走可靠回执，
     * 与可丢帧的 progress 通道无关。</p>
     */
    public static final class FirstFailure {

        private final Status originalStatus;
        private final ProgressStage stage;
        private final ExpectedActual expectedActual;

        /**
         * @param originalStatus 首次失败时的原始状态码（不因后续回滚失败而改写）
         * @param stage          首次失败发生的阶段
         */
        public FirstFailure(Status originalStatus, ProgressStage stage) {
            this(originalStatus, stage, null);
        }

        /**
         * @param originalStatus 首次失败时的原始状态码
         * @param stage          首次失败发生的阶段
         * @param expectedActual 失败现场；未采集时为 null
         */
        public FirstFailure(Status originalStatus, ProgressStage stage, ExpectedActual expectedActual) {
            this.originalStatus = Objects.requireNonNull(originalStatus, "originalStatus");
            this.stage = Objects.requireNonNull(stage, "stage");
            this.expectedActual = expectedActual;
        }

        public Status getOriginalStatus() {
            return originalStatus;
        }

        public ProgressStage getStage() {
            return stage;
        }

        /** @return 失败现场；服务端没能采集时为 null（未知，不是"空气"） */
        public ExpectedActual getExpectedActual() {
            return expectedActual;
        }
    }

    /**
     * 失败现场：期望的样子与实际的样子，各一行有界摘要。
     *
     * <p><b>格式约定</b>（服务端生成、客户端原样展示，两侧都不重新解释这份文本）：</p>
     * <pre>
     * &lt;block&gt;[ te=&lt;te&gt;]
     * block = 方块注册名 + "/" + metadata；读不到的坐标写 unknown
     * te    = none                    该格没有实体，也不该有
     *       | ignored                 该模式刻意不恢复这份实体 NBT（生存/冒险对容器类）
     *       | &lt;实体 id&gt;              有实体，但内容摘要不可用
     *       | &lt;实体 id&gt;#&lt;NBT 文本&gt;    有实体，附内容摘要（已剥离坐标键）
     * </pre>
     *
     * <p>短格式是刻意的：完整 TE NBT 可能以 MiB 计，而回执的职责是让玩家知道"哪一格、差在哪"，
     * 不是搬运存档。摘要<b>只在失败时生成</b>，成功路径一分钱不花。</p>
     *
     * <p><b>null 表示"未采集"，与"空气"是两回事</b>：把没采到当成 {@code minecraft:air} 会让
     * 「诊断不了」伪装成「世界确实是空的」。</p>
     */
    public static final class ExpectedActual {

        /**
         * 单行摘要的 UTF-8 字节上限。
         *
         * <p>它是<b>线上与存档</b>的字节上限，不随全量蓝图 NBT 的大小伸缩：服务端超出即按码点安全截断
         * 并置 {@link #isTruncated()}，编码与解码两侧都按同一常量校验（一侧放宽就等于给畸形帧开门）。</p>
         *
         * <p><b>它不约束诊断生成阶段的峰值内存与耗时</b>：渲染实体 NBT 文本、过一遍 UTF-8 都要先处理
         * 完整输入，截断只发生在最后一步。摘要只在失败时生成，但生成那一刻的代价由输入大小决定——
         * 别把这条常量当成资源保证。</p>
         */
        public static final int MAX_SUMMARY_BYTES = 512;

        private final String expected;
        private final String actual;
        private final boolean truncated;

        private ExpectedActual(String expected, String actual, boolean truncated) {
            this.expected = expected;
            this.actual = actual;
            this.truncated = truncated;
        }

        /**
         * 规范化两侧摘要，再按 {@link #MAX_SUMMARY_BYTES} <b>码点安全</b>裁剪。
         *
         * <p><b>先规范化、再裁剪</b>：{@code String.getBytes(UTF_8)} 对孤立代理（非法 UTF-16）会静默
         * 写出替换字符，因此"对象里的字符串"与"线上往返后的字符串"本会不一致——摘要宁可少一个非法码点，
         * 也不能让服务端日志与客户端屏幕显示成两个值。</p>
         *
         * <p>裁剪用码点累加而不是先 {@code substring} 再假定字节数：后者会切开代理对或多字节序列，
         * 把内容换成替换字符，字节数也不可控。<b>规范化之后</b>每个码点的 UTF-8 宽度才是确定的，
         * {@link #utf8Width} 与实际写出量一致——反过来，没规范化就把孤立代理按 3 字节估，一个本该
         * 合格的 511 字节摘要会被误截并错标 {@code truncated}。</p>
         *
         * @param expected 期望侧原文；null 表示未采集
         * @param actual   实际侧原文；null 表示未采集
         * @return 现场载荷
         */
        public static ExpectedActual of(String expected, String actual) {
            String normalizedExpected = normalize(expected);
            String normalizedActual = normalize(actual);
            String clippedExpected = clip(normalizedExpected);
            String clippedActual = clip(normalizedActual);
            boolean cut = !Objects.equals(clippedExpected, normalizedExpected)
                || !Objects.equals(clippedActual, normalizedActual);
            return new ExpectedActual(clippedExpected, clippedActual, cut);
        }

        /**
         * 与线上写出侧同一套字节模型：往返一趟 UTF-8，非法的 UTF-16 在这一步变成替换字符。
         *
         * <p>不自己写替换映射——{@code getBytes} 用哪个替换字符是实现细节，复刻一份等于给它留第二个
         * 真源；过一遍编解码就自动与写出侧一致。</p>
         */
        private static String normalize(String text) {
            return text == null ? null : new String(text.getBytes(UTF_8), UTF_8);
        }

        /** @return 期望侧；null 表示未采集 */
        public String getExpected() {
            return expected;
        }

        /** @return 实际侧；null 表示未采集 */
        public String getActual() {
            return actual;
        }

        /** @return 任一侧是否被 {@link #of} 截断过 */
        public boolean isTruncated() {
            return truncated;
        }

        private static String clip(String text) {
            if (text == null) {
                return null;
            }
            StringBuilder clipped = new StringBuilder(text.length());
            int bytes = 0;
            for (int index = 0; index < text.length(); ) {
                int codePoint = text.codePointAt(index);
                int width = utf8Width(codePoint);
                if (bytes + width > MAX_SUMMARY_BYTES) {
                    return clipped.toString();
                }
                clipped.appendCodePoint(codePoint);
                bytes += width;
                index += Character.charCount(codePoint);
            }
            return text;
        }

        private static int utf8Width(int codePoint) {
            if (codePoint < 0x80) return 1;
            if (codePoint < 0x800) return 2;
            if (codePoint < 0x10000) return 3;
            return 4;
        }
    }

    /**
     * 创建或操作的唯一回执。
     *
     * <p><b>"受理拒绝"与"运行终态"是两类事件</b>：受理帧带 {@code run}、不带 {@code outcome}；
     * 运行终态帧两者都带且必须同源；被拒绝的请求（状态不允许 / 批次过期 / 投影不存在）两者都不带——
     * 它回答的是"你这次请求没被接下"，而不是"那次正在跑的运行结束了"。混为一谈时，玩家发出一次
     * 被拒的重复填充就会以为当前建造已经结束。</p>
     */
    public static final class Receipt {

        private final SupplyMode supplyMode;

        private final Operation operation;
        private final Status status;
        private final long projectionId;
        private final long requestId;
        private final ResultDetail detail;
        /** 这次回执归属的运行；null ＝ 该回执不产生运行（创建 / 拒绝 / 不产生运行的即时操作）。 */
        private final RunIdentity run;
        /** 运行终态；null ＝ 这不是"某次运行的终态帧"。 */
        private final RunOutcome outcome;
        /**
         * 这一帧是<b>受理答复</b>还是<b>终态答复</b>。
         *
         * <p>只有填充有两帧：受理帧说明"请求已被接下并开始执行"（此时材料还没搬、世界还没写），
         * 终态帧说明"这次填充最终怎么了"（建成 / 材料不足 / 冲突 / 回滚失败）。没有这个标志时，
         * 两帧都是 {@code SUCCESS} 的操作回执，客户端无法区分"已经受理"和"已经建好"——
         * 玩家会在受理瞬间看到"完成"提示，而实际的失败结论被当成重复的成功帧丢掉。</p>
         *
         * <p>取消 / 移除 / 再编辑 / 移动是即时操作，只有一帧（终态），该标志恒为 true。</p>
         */
        private final boolean settled;
        /**
         * 这帧回执的服务端<b>观测序号</b>，与 {@link RunSnapshot#getRevision()} / {@link View#getRevision()}
         * <b>同一水位</b>；0 ＝ 该回执不携带观测水位（创建 / 拒绝 / 不产生运行的即时操作）。
         *
         * <p><b>为什么回执也要带它</b>：受理是一条"运行从此存在"的事实，而清单只带自己的序号。若受理没有
         * 序号，客户端就无法判断一份迟到的清单是"在受理之前生成"还是"之后"——前者会把刚受理的运行
         * 当作"不在途"清掉。让生命周期事件与读数共用同一个时钟，两者才可比较。</p>
         */
        private final long revision;

        /**
         * @param operation    被答复的操作（创建用 {@link Operation#CREATE}）
         * @param status       结果码
         * @param projectionId 投影 id；创建失败时为 0
         * @param requestId    创建请求的 id；操作回执为 0
         * @param detail       定位载荷；无定位时用 {@link ResultDetail#none()}
         */
        public Receipt(
            Operation operation,
            Status status,
            long projectionId,
            long requestId,
            ResultDetail detail) {
            this(operation, status, projectionId, requestId, detail, false);
        }

        private Receipt(
            Operation operation,
            Status status,
            long projectionId,
            long requestId,
            ResultDetail detail,
            boolean settled) {
            this(operation, status, projectionId, requestId, detail, null, null, settled, 0L);
        }

        /**
         * 带运行身份与终态的构造器。
         *
         * <p><b>"必须一致"由构造器强制，而不是靠调用方自觉</b>：终态帧的 {@code status} 与
         * {@code detail} 必须与 {@code outcome} 里的是<b>同一份</b>（引用相等）。两处各写一份时，
         * 迟早会出现"回执说放置失败、终态说回滚失败"这种同帧自相矛盾。</p>
         *
         * @param run     这次运行的身份；{@code outcome} 非 null 时不可为 null
         * @param outcome 运行终态；null ＝ 受理帧或"不产生运行"的回执
         */
        public Receipt(
            Operation operation,
            Status status,
            long projectionId,
            long requestId,
            ResultDetail detail,
            RunIdentity run,
            RunOutcome outcome,
            boolean settled,
            long revision) {
            this(operation, status, projectionId, requestId, detail, run, outcome, settled, revision,
                run == null ? null : run.getSupplyMode());
        }

        /** 拒绝回执也保留供料模式与请求号，避免另一意图的 pending 被清掉。 */
        public Receipt(Operation operation, Status status, long projectionId, long requestId,
            ResultDetail detail, RunIdentity run, RunOutcome outcome, boolean settled, long revision,
            SupplyMode supplyMode) {
            if ((operation == Operation.FILL) != (supplyMode != null)
                || run != null && run.getSupplyMode() != supplyMode) {
                throw new IllegalArgumentException("Receipt supply mode must match its operation and run");
            }
            this.supplyMode = supplyMode;
            ResultDetail resolved = detail == null ? ResultDetail.none() : detail;
            if (run != null && run.getProjectionId() != projectionId) {
                // 解码侧本来就拒收这种帧；产生侧同样当场拒绝，否则错误只会在对端表现为"整帧被丢弃"，
                // 与"同帧自相矛盾由构造器强制"的既有做法不对称
                throw new IllegalArgumentException(
                    "Receipt run identity must belong to the receipt's own projection");
            }
            if (run != null && run.getOperation() != operation.getCode()) {
                // 运行身份自带的操作种类必须与这帧答复的操作一致：否则客户端会把一次 BUILD 的读数
                // 当成 REMOVE 的读数归到当前运行上（或反过来），而这恰恰是身份要消灭的歧义。
                throw new IllegalArgumentException(
                    "Receipt run identity carries another operation: run=" + run.getOperation()
                        + ", receipt=" + operation.getCode());
            }
            if (outcome != null) {
                if (run == null || !run.sameRun(outcome.getIdentity())) {
                    throw new IllegalArgumentException(
                        "Receipt outcome must belong to the receipt's own run");
                }
                if (status != outcome.getStatus() || resolved != outcome.getDetail()) {
                    throw new IllegalArgumentException(
                        "Receipt terminal status and detail must come from the same outcome");
                }
                if (!settled) {
                    // "带终态"与"这是终态答复"必须同时成立：带终态却标成受理帧的帧会让客户端
                    // 一边认为运行已结束、一边还在等第二帧。
                    throw new IllegalArgumentException(
                        "Receipt carrying an outcome must be a terminal answer");
                }
            }
            if (revision < 0L) {
                throw new IllegalArgumentException("Receipt revision must not be negative: " + revision);
            }
            if (run != null && revision <= 0L) {
                // 带运行的回执必然是一个**生命周期事件**（受理或终态）：没有观测序号它就无法与清单排序，
                // 客户端只能靠"哪条通道先到"猜，而那正是本批要消灭的东西。产生侧当场拒绝，不要留到对端
                throw new IllegalArgumentException(
                    "A receipt carrying a run must also carry its observation revision");
            }
            this.operation = Objects.requireNonNull(operation, "operation");
            this.status = Objects.requireNonNull(status, "status");
            this.projectionId = projectionId;
            this.requestId = requestId;
            this.detail = resolved;
            this.run = run;
            this.outcome = outcome;
            this.settled = settled;
            this.revision = revision;
        }

        public SupplyMode getSupplyMode() { return supplyMode; }

        /** 创建回执的便捷构造。 */
        public static Receipt created(Status status, long projectionId, long requestId) {
            return new Receipt(Operation.CREATE, status, projectionId, requestId, ResultDetail.none(), true);
        }

        /** 操作受理回执的便捷构造（即时操作请用 {@link #settled}）。 */
        public static Receipt operated(Operation operation, Status status, long projectionId) {
            return new Receipt(operation, status, projectionId, 0L, ResultDetail.none(), false);
        }

        /**
         * 操作终态回执的便捷构造：这次填充最终是什么结果。
         *
         * <p><b>不产生运行</b>（即时操作、或执行器还没建立身份时的收口）——需要运行身份的终态请用
         * {@link #settled(Operation, long, RunOutcome)}。</p>
         *
         * @param detail 定位载荷；无定位时用 {@link ResultDetail#none()}
         */
        public static Receipt settled(
            Operation operation, Status status, long projectionId, ResultDetail detail) {
            return new Receipt(operation, status, projectionId, 0L, detail, true);
        }

        /**
         * 受理回执：请求已被接下，这次运行的身份就此确定。
         *
         * @param run 运行身份（不可为 null——"被受理"与"有身份"是同一件事）
         */
        public static Receipt accepted(
            Operation operation, Status status, long projectionId, RunIdentity run, long revision) {
            return new Receipt(operation, status, projectionId, 0L, ResultDetail.none(),
                Objects.requireNonNull(run, "run"), null, false, revision);
        }

        /**
         * 运行终态回执：{@code status} 与 {@code detail} <b>由 outcome 同源带出</b>，
         * 调用方不可能分别写两份（构造器还会再校验一次引用相等）。
         */
        public static Receipt settled(
            Operation operation, long projectionId, RunOutcome outcome, long revision) {
            RunOutcome terminal = Objects.requireNonNull(outcome, "outcome");
            return new Receipt(operation, terminal.getStatus(), projectionId, 0L, terminal.getDetail(),
                terminal.getIdentity(), terminal, true, revision);
        }

        public Operation getOperation() {
            return operation;
        }

        public Status getStatus() {
            return status;
        }

        public long getProjectionId() {
            return projectionId;
        }

        public long getRequestId() {
            return requestId;
        }

        public ResultDetail getDetail() {
            return detail;
        }

        /** @return 这次回执归属的运行；null ＝ 该回执不产生运行（创建 / 拒绝 / 即时操作） */
        public RunIdentity getRun() {
            return run;
        }

        /** @return 运行终态；null ＝ 这不是"某次运行的终态帧" */
        public RunOutcome getOutcome() {
            return outcome;
        }

        /** @return 是否终态答复（false = 受理答复，见 {@link #settled} 字段） */
        public boolean isSettled() {
            return settled;
        }

        /** @return 观测序号；0 ＝ 该回执不携带观测水位（创建 / 拒绝 / 不产生运行的即时操作） */
        public long getRevision() {
            return revision;
        }
    }

    /**
     * 投影在世界里的 AABB（已含层规格收缩后的作用域）。
     *
     * <p><b>由服务端算好下发</b>：客户端手上没有投影的原始尺寸，而"变换后尺寸 + 层规格偏移"的语义
     * 全在服务端。客户端拿它只做一件事——判断这份投影是否落在玩家可视半径内。</p>
     *
     * <p>{@code null} 表示服务端暂时算不出这份投影的范围（存档里的蓝图读不出来）。这时视图仍然列出
     * 它（它是玩家的资产，材料读数还要看），只是世界里画不出框。</p>
     */
    public static final class ProjectionBox {

        private final int minX;
        private final int minY;
        private final int minZ;
        private final int maxX;
        private final int maxY;
        private final int maxZ;

        /**
         * @param minX 最小角 X
         * @param minY 最小角 Y
         * @param minZ 最小角 Z
         * @param maxX 最大角 X（含）
         * @param maxY 最大角 Y（含）
         * @param maxZ 最大角 Z（含）
         */
        public ProjectionBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            if (maxX < minX || maxY < minY || maxZ < minZ) {
                throw new IllegalArgumentException(
                    "Projection box is inverted: " + minX + "," + minY + "," + minZ
                        + " - " + maxX + "," + maxY + "," + maxZ);
            }
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
        }

        public int getMinX() {
            return minX;
        }

        public int getMinY() {
            return minY;
        }

        public int getMinZ() {
            return minZ;
        }

        public int getMaxX() {
            return maxX;
        }

        public int getMaxY() {
            return maxY;
        }

        public int getMaxZ() {
            return maxZ;
        }
    }

    /** 一份投影的读数（视图里的一项）：状态、进度、材料，以及它在世界里的范围。 */
    /** 当前有界安装义务 D 的可信度，与预算扫描状态完全独立。 */
    public enum DemandStatus {
        UNKNOWN(0), PREPARING(1), VALID(2);
        private final int code;
        DemandStatus(int code) { this.code = code; }
        public int getCode() { return code; }
        static DemandStatus decode(int code) throws IOException {
            for (DemandStatus value : values()) {
                if (value.code == code) { return value; }
            }
            throw new IOException("Unknown demand status: " + code);
        }
    }

    /** 单个供料意图的完整读模型：缺读数不丢身份，终态不覆盖建造。 */
    public static final class SupplySnapshot {
        private final SupplyMode mode;
        private final long requestId;
        private final RunIdentity identity;
        private final RunSnapshot run;
        private final RunOutcome outcome;

        public SupplySnapshot(SupplyMode mode, long requestId, RunIdentity identity,
            RunSnapshot run, RunOutcome outcome) {
            this.mode = Objects.requireNonNull(mode, "mode");
            this.identity = Objects.requireNonNull(identity, "identity");
            if (requestId <= 0L || identity.getOperation() != Operation.FILL.getCode()
                || identity.getSupplyMode() != mode || run != null && outcome != null
                || run != null && !identity.sameRun(run.getIdentity())
                || outcome != null && !identity.sameRun(outcome.getIdentity())) {
                throw new IllegalArgumentException("Supply snapshot has inconsistent identity or lifecycle");
            }
            this.requestId = requestId;
            this.run = run;
            this.outcome = outcome;
        }

        public SupplyMode getMode() { return mode; }
        public long getRequestId() { return requestId; }
        public RunIdentity getIdentity() { return identity; }
        public RunSnapshot getRun() { return run; }
        public RunOutcome getOutcome() { return outcome; }
    }

    public static final class ProjectionReadout {

        private final LayerOrder layerOrder;
        public LayerOrder getLayerOrder() { return layerOrder; }

        /** 一条材料读数：注册名 + 损害值 + 是否 NBT 匹配 + 需要量 + 容器存量。 */
        public static final class MaterialLine {

            private final String name;
            private final int damage;
            private final boolean nbtMatched;
            private final long runDemand;
            private final long have;
            private final long budgetPrefix;
            private final long budgetTotal;
            private final long suppliedTotal;
            private final long runMissing;
            private final long closingOpeningBalance;

            /**
             * @param name       注册名
             * @param damage     损害值
             * @param nbtMatched 是否按 NBT 匹配
             * @param runDemand  尚未消费义务 D，仅 demandStatus 为 VALID 时可信
             * @param have       虚拟容器存量
             */
            public MaterialLine(String name, int damage, boolean nbtMatched, long runDemand, long have) {
                this(name, damage, nbtMatched, runDemand, have, 0L, 0L, 0L, 0L, 0L);
            }

            /** P/M 是预算前缀与完整预算，S 是实际累计供入；预算完整性由投影读数声明。 */
            public MaterialLine(String name, int damage, boolean nbtMatched, long runDemand, long have,
                long budgetPrefix, long budgetTotal, long suppliedTotal, long runMissing,
                long closingOpeningBalance) {
                if (runDemand < 0L || have < 0L || budgetPrefix < 0L || budgetTotal < 0L
                    || suppliedTotal < 0L || runMissing < 0L || closingOpeningBalance < 0L) {
                    throw new IllegalArgumentException("Projection material counts must not be negative");
                }
                // 动态供料允许 S > M；预算变化也不能反向夹取已供入事实。
                this.budgetPrefix = budgetPrefix;
                this.budgetTotal = budgetTotal;
                this.suppliedTotal = suppliedTotal;
                this.runMissing = runMissing;
                this.closingOpeningBalance = closingOpeningBalance;
                this.name = Objects.requireNonNull(name, "name");
                this.damage = damage;
                this.nbtMatched = nbtMatched;
                this.runDemand = runDemand;
                this.have = have;
            }

            public String getName() {
                return name;
            }

            public int getDamage() {
                return damage;
            }

            public boolean isNbtMatched() {
                return nbtMatched;
            }

            public long getRunDemand() {
                return runDemand;
            }

            public long getHave() {
                return have;
            }

            /** 未消费余额 B 与既有容器读数使用同一事实，不维护第二份账。 */
            public long getBufferBalance() { return have; }
            public long getBudgetPrefix() { return budgetPrefix; }
            public long getBudgetTotal() { return budgetTotal; }
            public long getSuppliedTotal() { return suppliedTotal; }
            public long getRunMissing() { return runMissing; }
            public long getClosingOpeningBalance() { return closingOpeningBalance; }
        }

        /** 持久观察摘要：只表示服务端已经观察到的目标事实，并携带拒绝旧代读数所需的全部水位。 */
        public static final class ObservationSummary {
            private final long targetGeneration;
            private final long ruleGeneration;
            private final long observationGeneration;
            private final long connectionEpoch;
            private final long chunkEpoch;
            private final long batch;
            private final long satisfied;
            private final long missing;
            private final long contentPending;
            private final long unobserved;
            private final long unsupported;
            private final long ignored;
            private final boolean complete;
            private final String diagnostic;

            public ObservationSummary(long targetGeneration, long ruleGeneration, long observationGeneration,
                long connectionEpoch, long chunkEpoch, long batch, long satisfied, long missing,
                long contentPending, long unobserved, long unsupported, long ignored, boolean complete,
                String diagnostic) {
                if (targetGeneration < 0L || ruleGeneration < 0L || observationGeneration < 0L
                    || connectionEpoch < 0L || chunkEpoch < 0L || batch < 0L || satisfied < 0L
                    || missing < 0L || contentPending < 0L || unobserved < 0L || unsupported < 0L
                    || ignored < 0L) {
                    throw new IllegalArgumentException("Observation summary counts must not be negative");
                }
                this.targetGeneration = targetGeneration;
                this.ruleGeneration = ruleGeneration;
                this.observationGeneration = observationGeneration;
                this.connectionEpoch = connectionEpoch;
                this.chunkEpoch = chunkEpoch;
                this.batch = batch;
                this.satisfied = satisfied;
                this.missing = missing;
                this.contentPending = contentPending;
                this.unobserved = unobserved;
                this.unsupported = unsupported;
                this.ignored = ignored;
                this.complete = complete;
                this.diagnostic = diagnostic == null ? "" : diagnostic;
            }

            public static ObservationSummary empty() {
                return new ObservationSummary(0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, false, "");
            }
            public boolean isPresent() {
                return targetGeneration != 0L || ruleGeneration != 0L || observationGeneration != 0L
                    || connectionEpoch != 0L || chunkEpoch != 0L || batch != 0L || satisfied != 0L
                    || missing != 0L || contentPending != 0L || unobserved != 0L || unsupported != 0L
                    || ignored != 0L || complete || !diagnostic.isEmpty();
            }
            public long getTargetGeneration() { return targetGeneration; }
            public long getRuleGeneration() { return ruleGeneration; }
            public long getObservationGeneration() { return observationGeneration; }
            public long getConnectionEpoch() { return connectionEpoch; }
            public long getChunkEpoch() { return chunkEpoch; }
            public long getBatch() { return batch; }
            public long getSatisfied() { return satisfied; }
            public long getMissing() { return missing; }
            public long getContentPending() { return contentPending; }
            public long getUnobserved() { return unobserved; }
            public long getUnsupported() { return unsupported; }
            public long getIgnored() { return ignored; }
            public boolean isComplete() { return complete; }
            public String getDiagnostic() { return diagnostic; }
        }

        private final long id;
        private final String ownerName;
        private final ProjectionState state;
        private final int dimension;
        private final int originX;
        private final int originY;
        private final int originZ;
        private final ProjectionBox box;
        private final OrthogonalTransform transform;
        private final long done;
        private final long total;
        private final boolean truncated;
        private final List<MaterialLine> materials;
        private final boolean budgetEnabled;
        private final BudgetStatus budgetStatus;
        private final long budgetGeneration;
        private final long budgetScannedPrefix;
        private final long budgetExpectedVolume;
        private final UUID closingRecipient;
        private final DemandStatus demandStatus;
        private final List<SupplySnapshot> supplies;
        private final long closingRequestId;
        /** 该投影当前在途运行的快照；null ＝ 现在没有在途运行。 */
        private final RunSnapshot run;
        /**
         * 该投影最近一次运行的终态；null ＝ 还没有终态可报。
         *
         * <p>它与 {@link #run} <b>互斥</b>：在途给快照，结束后给终态。视图必须同时能回答
         * "当前在跑什么"与"上一次是怎么结束的"——只答前者时，一次失败收口之后作业就被摘掉，
         * 客户端再也拿不到这次运行的终态原因与首失败。</p>
         */
        private final RunOutcome outcome;
        /**
         * 该投影当前运行的身份；null ＝ 服务端没有关于它的运行信息。
         *
         * <p><b>身份与"读数读不读得出来"是两件事</b>：快照要问执行器，执行器可能正处在读不出快照的
         * 瞬间，而身份在受理那一刻就已经冻结。把身份绑在快照的成功与否上，就会让一次读数失败
         * 变成"这次运行不存在"——客户端于是丢掉归属，后续读数全被拒。</p>
         */
        private final RunIdentity identity;
        private ObservationSummary observation;
        private String blueprintDigest = "";
        private ObservationDelta observationDelta;

        /**
         * @param box       投影在世界里的范围；null ＝ 服务端暂时算不出（不画框，读数照旧）
         * @param transform 投影当前的姿态——客户端发起「移动投影」时要原样回传（移动只改位置，
         *                  姿态保持不动），因此必须随视图暴露
         * @param materials 材料读数（调用方保证条数不超过 {@link #VIEW_MAX_MATERIAL_ENTRIES}）
         * @param truncated 材料读数是否被截断
         */
        public ProjectionReadout(
            long id,
            String ownerName,
            ProjectionState state,
            int dimension,
            int originX,
            int originY,
            int originZ,
            ProjectionBox box,
            OrthogonalTransform transform,
            long done,
            long total,
            boolean truncated,
            List<MaterialLine> materials) {
            this(id, ownerName, state, dimension, originX, originY, originZ, box, transform,
                done, total, truncated, materials, null, null);
        }

        /**
         * @param run 该投影当前在途运行的快照；null ＝ 现在没有在途运行（终止态、或作业还没建立身份）
         */
        public ProjectionReadout(
            long id,
            String ownerName,
            ProjectionState state,
            int dimension,
            int originX,
            int originY,
            int originZ,
            ProjectionBox box,
            OrthogonalTransform transform,
            long done,
            long total,
            boolean truncated,
            List<MaterialLine> materials,
            RunSnapshot run) {
            this(id, ownerName, state, dimension, originX, originY, originZ, box, transform,
                done, total, truncated, materials, run, null);
        }

        /**
         * @param run     在途运行快照；与 {@code outcome} 互斥
         * @param outcome 最近一次运行的终态；与 {@code run} 互斥
         */
        public ProjectionReadout(
            long id,
            String ownerName,
            ProjectionState state,
            int dimension,
            int originX,
            int originY,
            int originZ,
            ProjectionBox box,
            OrthogonalTransform transform,
            long done,
            long total,
            boolean truncated,
            List<MaterialLine> materials,
            RunSnapshot run,
            RunOutcome outcome) {
            this(id, ownerName, state, dimension, originX, originY, originZ, box, transform,
                done, total, truncated, materials, run, outcome,
                run != null ? run.getIdentity() : outcome != null ? outcome.getIdentity() : null);
        }

        /**
         * @param identity 该投影当前运行的身份；读数可以缺失，身份不可以
         */
        public ProjectionReadout(
            long id,
            String ownerName,
            ProjectionState state,
            int dimension,
            int originX,
            int originY,
            int originZ,
            ProjectionBox box,
            OrthogonalTransform transform,
            long done,
            long total,
            boolean truncated,
            List<MaterialLine> materials,
            RunSnapshot run,
            RunOutcome outcome,
            RunIdentity identity) {
            this(id, ownerName, state, dimension, originX, originY, originZ, box, transform,
                done, total, truncated, materials, run, outcome, identity, false, null, 0L);
        }

        /** 未提供预算完整性时保持 UNKNOWN，不由材料表是否为空推算。 */
        public ProjectionReadout(
            long id, String ownerName, ProjectionState state, int dimension,
            int originX, int originY, int originZ, ProjectionBox box, OrthogonalTransform transform,
            long done, long total, boolean truncated, List<MaterialLine> materials,
            RunSnapshot run, RunOutcome outcome, RunIdentity identity,
            boolean budgetEnabled, UUID closingRecipient, long closingRequestId) {
            this(id, ownerName, state, dimension, originX, originY, originZ, box, transform,
                done, total, truncated, materials, run, outcome, identity, budgetEnabled,
                closingRecipient, closingRequestId, BudgetStatus.UNKNOWN, 0L, 0L, 0L);
        }

        /**
         * 预算是独立扫描的读模型：P 仅表示本世代已扫描前缀，只有 VALID 才能解释为完整 M。
         * 材料表可被截断，也可能完整且为零；完整性必须来自状态与游标，不能推断供料或支付资格。
         */
        public ProjectionReadout(
            long id, String ownerName, ProjectionState state, int dimension,
            int originX, int originY, int originZ, ProjectionBox box, OrthogonalTransform transform,
            long done, long total, boolean truncated, List<MaterialLine> materials,
            RunSnapshot run, RunOutcome outcome, RunIdentity identity,
            boolean budgetEnabled, UUID closingRecipient, long closingRequestId,
            BudgetStatus budgetStatus, long generation, long scannedPrefix, long expectedVolume) {
            this(id, ownerName, state, dimension, originX, originY, originZ, box, transform,
                done, total, truncated, materials, run, outcome, identity, budgetEnabled,
                closingRecipient, closingRequestId, budgetStatus, generation, scannedPrefix, expectedVolume,
                DemandStatus.UNKNOWN, Collections.<SupplySnapshot>emptyList());
        }

        public ProjectionReadout(
            long id, String ownerName, ProjectionState state, int dimension,
            int originX, int originY, int originZ, ProjectionBox box, OrthogonalTransform transform,
            long done, long total, boolean truncated, List<MaterialLine> materials,
            RunSnapshot run, RunOutcome outcome, RunIdentity identity,
            boolean budgetEnabled, UUID closingRecipient, long closingRequestId,
            BudgetStatus budgetStatus, long generation, long scannedPrefix, long expectedVolume,
            DemandStatus demandStatus, List<SupplySnapshot> supplies) {
            this(id, ownerName, state, dimension, originX, originY, originZ, box, transform, done, total,
                truncated, materials, run, outcome, identity, budgetEnabled, closingRecipient, closingRequestId,
                budgetStatus, generation, scannedPrefix, expectedVolume, demandStatus, supplies, LayerOrder.DEFAULT);
        }

        public ProjectionReadout(
            long id, String ownerName, ProjectionState state, int dimension,
            int originX, int originY, int originZ, ProjectionBox box, OrthogonalTransform transform,
            long done, long total, boolean truncated, List<MaterialLine> materials,
            RunSnapshot run, RunOutcome outcome, RunIdentity identity,
            boolean budgetEnabled, UUID closingRecipient, long closingRequestId,
            BudgetStatus budgetStatus, long generation, long scannedPrefix, long expectedVolume,
            DemandStatus demandStatus, List<SupplySnapshot> supplies, LayerOrder layerOrder) {
            this.layerOrder = Objects.requireNonNull(layerOrder, "layerOrder");
            this.demandStatus = Objects.requireNonNull(demandStatus, "demandStatus");
            if (supplies.size() > SupplyMode.values().length) {
                throw new IllegalArgumentException("Too many supply snapshots");
            }
            java.util.EnumSet<SupplyMode> modes = java.util.EnumSet.noneOf(SupplyMode.class);
            for (SupplySnapshot supply : supplies) {
                if (supply.getIdentity().getProjectionId() != id || !modes.add(supply.getMode())) {
                    throw new IllegalArgumentException("Duplicate mode or foreign supply snapshot");
                }
            }
            if (identity != null && identity.getOperation() == Operation.FILL.getCode()
                || run != null && run.getIdentity().getOperation() == Operation.FILL.getCode()
                || outcome != null && outcome.getIdentity().getOperation() == Operation.FILL.getCode()) {
                throw new IllegalArgumentException("Supply belongs in its independent readout");
            }
            this.supplies = Collections.unmodifiableList(new ArrayList<SupplySnapshot>(supplies));
            this.budgetStatus = Objects.requireNonNull(budgetStatus, "budgetStatus");
            if (generation < 0L || scannedPrefix < 0L || expectedVolume < 0L || scannedPrefix > expectedVolume
                || budgetStatus == BudgetStatus.UNKNOWN && (generation != 0L || expectedVolume != 0L)
                || budgetStatus != BudgetStatus.UNKNOWN && generation == 0L
                || budgetStatus == BudgetStatus.PARTIAL && scannedPrefix == expectedVolume
                || budgetStatus == BudgetStatus.VALID && (expectedVolume == 0L || scannedPrefix != expectedVolume)) {
                throw new IllegalArgumentException("Projection budget progress is invalid");
            }
            this.budgetGeneration = generation;
            this.budgetScannedPrefix = scannedPrefix;
            this.budgetExpectedVolume = expectedVolume;
            if (closingRecipient == null ? closingRequestId != 0L : closingRequestId <= 0L) {
                throw new IllegalArgumentException("Closing responsibility requires recipient and positive request id");
            }
            this.budgetEnabled = budgetEnabled;
            this.closingRecipient = closingRecipient;
            this.closingRequestId = closingRequestId;
            if (run != null && outcome != null) {
                throw new IllegalArgumentException(
                    "A projection readout carries either an in-flight run or its terminal outcome");
            }
            if (identity != null && run != null && !identity.sameRun(run.getIdentity())) {
                throw new IllegalArgumentException(
                    "A projection readout run snapshot must belong to its own identity");
            }
            if (identity != null && outcome != null && !identity.sameRun(outcome.getIdentity())) {
                throw new IllegalArgumentException(
                    "A projection readout outcome must belong to its own identity");
            }
            this.id = id;
            this.ownerName = Objects.requireNonNull(ownerName, "ownerName");
            this.state = Objects.requireNonNull(state, "state");
            this.dimension = dimension;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.box = box;
            this.transform = Objects.requireNonNull(transform, "transform");
            this.done = done;
            this.total = total;
            this.truncated = truncated;
            this.materials = Collections.unmodifiableList(new ArrayList<MaterialLine>(materials));
            this.run = run;
            this.outcome = outcome;
            this.identity = identity;
            this.observation = ObservationSummary.empty();
        }

        /** 返回附带观察摘要的读数；旧构造器仍保留空摘要语义。 */
        public ProjectionReadout withObservation(ObservationSummary observation) {
            this.observation = Objects.requireNonNull(observation, "observation");
            if (observationDelta != null && !observationDelta.matches(this.observation)) { observationDelta = null; }
            return this;
        }

        public ProjectionReadout withBlueprintDigest(String digest) {
            Objects.requireNonNull(digest, "digest");
            if (!digest.isEmpty() && !digest.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("蓝图身份必须为空或 SHA-256 十六进制摘要");
            }
            blueprintDigest = digest;
            return this;
        }

        public String getBlueprintDigest() { return blueprintDigest; }
        public ProjectionReadout withObservationDelta(ObservationDelta delta) {
            Objects.requireNonNull(delta, "delta");
            if (delta.getProjectionId() != id || !delta.matches(observation) || delta.getInvalidationSequence() < 0L) {
                throw new IllegalArgumentException("逐格观察页必须与授权摘要同代并携带真实失效水位");
            }
            observationDelta = delta;
            return this;
        }
        public ObservationDelta getObservationDelta() { return observationDelta; }

        public long getId() {
            return id;
        }

        public String getOwnerName() {
            return ownerName;
        }

        public ProjectionState getState() {
            return state;
        }

        public int getDimension() {
            return dimension;
        }

        public int getOriginX() {
            return originX;
        }

        public int getOriginY() {
            return originY;
        }

        public int getOriginZ() {
            return originZ;
        }

        /** @return 世界范围；null ＝ 服务端暂时算不出（客户端因此不画框，读数照旧显示） */
        public ProjectionBox getBox() {
            return box;
        }

        public OrthogonalTransform getTransform() {
            return transform;
        }

        public long getDone() {
            return done;
        }

        public long getTotal() {
            return total;
        }

        public boolean isTruncated() {
            return truncated;
        }

        public DemandStatus getDemandStatus() { return demandStatus; }
        public List<SupplySnapshot> getSupplies() { return supplies; }
        public boolean isBudgetEnabled() { return budgetEnabled; }
        public BudgetStatus getBudgetStatus() { return budgetStatus; }
        public long getBudgetGeneration() { return budgetGeneration; }
        public long getBudgetScannedPrefix() { return budgetScannedPrefix; }
        public long getBudgetExpectedVolume() { return budgetExpectedVolume; }
        public UUID getClosingRecipient() { return closingRecipient; }
        public long getClosingRequestId() { return closingRequestId; }

        public List<MaterialLine> getMaterials() {
            return materials;
        }

        /** @return 该投影当前在途运行的快照；null ＝ 现在没有在途运行 */
        public RunSnapshot getRun() {
            return run;
        }

        /** @return 该投影最近一次运行的终态；null ＝ 还没有终态可报 */
        public RunOutcome getOutcome() {
            return outcome;
        }

        /** @return 该投影当前运行的身份；null ＝ 服务端没有关于它的运行信息 */
        public RunIdentity getIdentity() {
            return identity;
        }

        public ObservationSummary getObservation() {
            return observation;
        }
    }

    /**
     * 投影视图同步：服务端权威的投影列表。
     *
     * <p>读数一律来自这里（蓝图 §5：投影是唯一真源，客户端不自行推断）。列表按投影 id 升序，
     * 天然稳定，不依赖服务端容器顺序。</p>
     */
    /**
     * S2C 局部失效载荷。服务端在编码前必须绑定收件连接代，客户端不得把它当作跨连接事实。
     */
    public static final class ProjectionInvalidation {

        public enum Scope {
            PROJECTION(0), CHUNK(1), CELL(2);

            private final int code;

            Scope(int code) { this.code = code; }
            public int getCode() { return code; }

            private static Scope fromCode(int code) throws IOException {
                for (Scope scope : values()) if (scope.code == code) return scope;
                throw new IOException("Unknown projection invalidation scope: " + code);
            }
        }

        public enum InvalidationReason {
            CHUNK_LOAD, CHUNK_UNLOAD, BLOCK_CHANGE, BUILD_WRITE, TARGET_CHANGE,
            SUBSCRIPTION_STOPPED, MOVE, RECONNECT, PERMISSION, RULE_GENERATION,
            PROJECTION_DELETED, TICK_RECHECK
        }

        private final long projectionId;
        private final int dimension;
        private final Scope scope;
        private final int chunkX;
        private final int chunkZ;
        private final int cellX;
        private final int cellY;
        private final int cellZ;
        private final InvalidationReason reason;
        private final long sequence;
        private final long connectionEpoch;

        private ProjectionInvalidation(long projectionId, int dimension, Scope scope,
            int chunkX, int chunkZ, int cellX, int cellY, int cellZ,
            InvalidationReason reason, long sequence, long connectionEpoch) {
            if (projectionId <= 0L || sequence <= 0L || connectionEpoch <= 0L) {
                throw new IllegalArgumentException("Projection invalidation identity is invalid");
            }
            this.projectionId = projectionId;
            this.dimension = dimension;
            this.scope = Objects.requireNonNull(scope, "scope");
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.cellX = cellX;
            this.cellY = cellY;
            this.cellZ = cellZ;
            this.reason = Objects.requireNonNull(reason, "reason");
            this.sequence = sequence;
            this.connectionEpoch = connectionEpoch;
        }

        public static ProjectionInvalidation projection(long projectionId, int dimension,
            InvalidationReason reason, long sequence, long connectionEpoch) {
            return new ProjectionInvalidation(projectionId, dimension, Scope.PROJECTION,
                0, 0, 0, 0, 0, reason, sequence, connectionEpoch);
        }

        public static ProjectionInvalidation chunk(long projectionId, int dimension, int chunkX, int chunkZ,
            InvalidationReason reason, long sequence, long connectionEpoch) {
            return new ProjectionInvalidation(projectionId, dimension, Scope.CHUNK,
                chunkX, chunkZ, 0, 0, 0, reason, sequence, connectionEpoch);
        }

        public static ProjectionInvalidation cell(long projectionId, int dimension, int cellX, int cellY, int cellZ,
            InvalidationReason reason, long sequence, long connectionEpoch) {
            return new ProjectionInvalidation(projectionId, dimension, Scope.CELL,
                cellX >> 4, cellZ >> 4, cellX, cellY, cellZ, reason, sequence, connectionEpoch);
        }

        public long getProjectionId() { return projectionId; }
        public int getDimension() { return dimension; }
        public Scope getScope() { return scope; }
        public int getChunkX() { return chunkX; }
        public int getChunkZ() { return chunkZ; }
        public int getCellX() { return cellX; }
        public int getCellY() { return cellY; }
        public int getCellZ() { return cellZ; }
        public InvalidationReason getReason() { return reason; }
        public long getSequence() { return sequence; }
        public long getConnectionEpoch() { return connectionEpoch; }
    }

    public static final class View {

        private final List<ProjectionReadout> projections;
        private final long revision;
        private final boolean observationAuthorization;

        /**
         * <p><b>视图也带观测修订号</b>：完整清单的"新旧"必须可判定。清单里没有某份投影，只有在
         * <b>这份清单本身比客户端已知的事实更新</b>时才能当成"它已经不在了"；否则一份迟到的旧清单
         * 会把正在运行的投影当成已删除——那正是"看不见"被误当成"从未见过"。</p>
         *
         * @param projections 投影读数（调用方保证条数不超过 {@link #VIEW_MAX_PROJECTIONS}）
         * @param revision    服务端产生这份清单时的观测序号（与 {@link RunSnapshot#getRevision()} 同一水位）
         */
        public View(List<ProjectionReadout> projections, long revision) {
            this(projections, revision, false);
        }
        public View(List<ProjectionReadout> projections, long revision, boolean observationAuthorization) {
            this.observationAuthorization = observationAuthorization;
            if (revision <= 0L) {
                // 观测序号取正值域是**协议约定**，不是算术推论：0 与负数整段留给"不携带观测水位"的语义
                //（回执用 0 表示创建/拒绝/即时操作）与客户端"还没收到过"的哨兵（-1）。
                // 值域划开之后，收到非正值就一定是产生侧或线路错了，不必在"真水位"与"没有水位"之间猜。
                throw new IllegalArgumentException("View revision must be positive: " + revision);
            }
            this.projections = Collections.unmodifiableList(new ArrayList<ProjectionReadout>(projections));
            this.revision = revision;
        }

        /** 公开框清单不是内容授权清单；只有一对一发送的清单能授予或撤销观察。 */
        public boolean isObservationAuthorization() { return observationAuthorization; }

        public List<ProjectionReadout> getProjections() {
            return projections;
        }

        /** @return 这份清单的观测修订号；与快照的修订号同源，客户端据此拒绝迟到的旧清单。 */
        public long getRevision() {
            return revision;
        }
    }

    /**
     * 阶段是观测语义，不驱动服务端事务；显式码不依赖枚举顺序。
     *
     * <p><b>2B 码表（Q18 裁定，整族替换）</b>：BUILD 的段级准备 / 检查<b>复用</b>
     * {@link #PREFLIGHT} / {@link #VERIFY}（同一个观测概念，从「全域一次」变成「段级可重复」是频率与范围
     * 的变化，不是新概念），因此不新增 PREPARE / CHECK，也不引入跨名映射；新增
     * {@link #RELEASE}（段级活动窗口逐列释放是真新概念）；删除 2B 后无产生点的
     * SNAPSHOT / ROLLBACK_VERIFY / ROLLBACK_NOTIFY。显式码紧凑重排，留空洞只会成为永久的解释负担。
     * 依据：D:/Code/MC/Qz工作站/temp/2B-开放问题裁定.md Q18。</p>
     */
    public enum ProgressStage {
        PREFLIGHT(1), APPLY(2), FINALIZE(3), VERIFY(4), NOTIFY(5), RELEASE(6),
        ROLLBACK(7), ROLLBACK_FINALIZE(8), REMOVE(9), MOVE(10);

        private final int code;

        ProgressStage(int code) {
            this.code = code;
        }

        /** @return 跨端显式码（不依赖枚举声明顺序） */
        public int getCode() {
            return code;
        }

        private static ProgressStage decode(int code) throws IOException {
            for (ProgressStage stage : values()) {
                if (stage.code == code) return stage;
            }
            throw new IOException("Unknown projection progress stage: " + code);
        }

        /** @return 是否处于"在读世界、还没写"的准备相位（删 SNAPSHOT 后只剩 PREFLIGHT，Q18 连带项） */
        public boolean isPreparing() {
            return this == PREFLIGHT;
        }
    }

    /**
     * 一次已受理变更操作的**运行身份**。
     *
     * <p><b>为什么需要它</b>：进度走可丢帧的 realtime 通道，而同一份投影可以被连续填充多次。
     * 没有身份时，上一轮迟到的帧会被画到这一轮上——玩家看到"已经建到 80%"这种假象。
     * 身份把"这条读数属于哪一次运行"变成可判定的事实，而不是靠时间先后猜。</p>
     *
     * <p><b>比较规则由两端共用</b>：{@code epoch} 不同即"不是同一次服务端会话的读数"，<b>不得互相比较</b>
     * ——进程重启后序号水位没有可比性；同 {@code epoch} 下<b>只按 {@code attempt} 判新旧</b>，
     * 因为每一次运行都占用一个独立序号。{@code operation} 只做<b>种类校验</b>（"这条读数是不是这类操作
     * 发起的"、外层回执与内层身份是不是同一种操作），<b>不参与新旧比较</b>：把它当成次级排序键，
     * 反而会把"先 BUILD 后 REMOVE"的两次运行摆错位置。</p>
     *
     * <p><b>{@code attempt} 与填充的批次号是两件事</b>：批次号（{@code OperationRequest.getRequestId()}）
     * 是<b>幂等键</b>——它回答"这次填充是不是重复投递的旧请求"，因此只对填充存在、由客户端递增；
     * {@code attempt} 是<b>运行身份</b>——它回答"这条读数属于哪一次运行"，由服务端受理时分配，
     * 三种操作各有自己的运行。若拿批次号当身份，同一份投影的第二次移除会得到与第一次<b>完全相同</b>
     * 的身份（两者都没有批次号），旧运行的迟到帧于是又能画到新运行上。</p>
     */
    public static final class RunIdentity {

        private final int epoch;
        private final long projectionId;
        private final int operation;
        private final long attempt;
        private final SupplyMode supplyMode;

        /**
         * @param epoch        服务端世代（进程重启即变）
         * @param projectionId 投影 id（必须为正）
         * @param operation    {@link Operation#getCode()}：同一次运行由哪类操作发起
         * @param attempt      服务端受理序号：每次运行唯一且为正
         */
        public RunIdentity(int epoch, long projectionId, int operation, long attempt) {
            this(epoch, projectionId, operation, attempt, null);
        }

        /** 供料模式是身份的一部分，不能从请求号或当前投影档位猜测。 */
        public RunIdentity(int epoch, long projectionId, int operation, long attempt, SupplyMode supplyMode) {
            if ((operation == Operation.FILL.getCode()) != (supplyMode != null)) {
                throw new IllegalArgumentException("Only supply identities require a supply mode");
            }
            this.supplyMode = supplyMode;
            if (projectionId <= 0L) {
                throw new IllegalArgumentException("Run identity needs a positive projection id");
            }
            if (attempt <= 0L) {
                throw new IllegalArgumentException("Run attempt must be positive: " + attempt);
            }
            if (!isKnownOperation(operation)) {
                // 未知种类会让"这条读数属于哪类操作"在客户端变成一个谁也答不上来的值；
                // 与 Phase / Wait 的未知码一样，在模型构造期就拒掉。
                throw new IllegalArgumentException(
                    "Run identity carries an unknown operation code: " + operation);
            }
            this.epoch = epoch;
            this.projectionId = projectionId;
            this.operation = operation;
            this.attempt = attempt;
        }

        private static boolean isKnownOperation(int code) {
            for (Operation candidate : Operation.values()) {
                if (candidate.getCode() == code) {
                    return true;
                }
            }
            return false;
        }

        public int getEpoch() {
            return epoch;
        }

        public long getProjectionId() {
            return projectionId;
        }

        public int getOperation() {
            return operation;
        }

        public SupplyMode getSupplyMode() { return supplyMode; }

        public long getAttempt() {
            return attempt;
        }

        /**
         * @param other 另一条读数携带的身份；null 视为不同运行
         * @return 是否同一次运行
         */
        public boolean sameRun(RunIdentity other) {
            return other != null
                && epoch == other.epoch
                && projectionId == other.projectionId
                && operation == other.operation
                && supplyMode == other.supplyMode
                && attempt == other.attempt;
        }

        @Override
        public boolean equals(Object other) {
            return this == other
                || other instanceof RunIdentity && sameRun((RunIdentity) other);
        }

        @Override
        public int hashCode() {
            int result = epoch;
            result = 31 * result + (int) (projectionId ^ (projectionId >>> 32));
            result = 31 * result + operation;
            result = 31 * result + (supplyMode == null ? 0 : supplyMode.hashCode());
            result = 31 * result + (int) (attempt ^ (attempt >>> 32));
            return result;
        }

        @Override
        public String toString() {
            return "run[epoch=" + epoch + ", projection=" + projectionId
                + ", operation=" + operation + ", attempt=" + attempt + ", supplyMode=" + supplyMode + "]";
        }
    }

    /**
     * 运行生命周期：跨作业种类的统一相位，wire 显式码不依赖枚举顺序。
     *
     * <p><b>它不等于任何一种作业的内部相位</b>——BUILD 的 PREFLIGHT/SNAPSHOT、REMOVE 的准备、
     * MOVE 的搬运都投影到这张表上，客户端因此不必知道每种作业自己的相位名。子相位仍走
     * {@link ProgressStage}，两者一起到达客户端。</p>
     *
     * <p>{@code COMPLETE_WITH_SKIPS} 表示跳过不可恢复的安装组后完成，其余成功单元仍保留；
     * {@code PARTIAL_ERROR} / {@code INTERRUPTED} 表示执行失败或中断后保留已建现场。
     * 这些终态沿用现有 wire 码，诊断明细由作业结果与日志承载。</p>
     */
    public enum RunPhase {
        /** 已受理、尚未推进。 */
        ACCEPTED(1),
        /** 读世界：BUILD 的预检/快照、REMOVE/MOVE 的准备相位。 */
        PREPARING(2),
        /** 写世界：BUILD 的安装、REMOVE 的清扫、MOVE 的搬运。 */
        INSTALLING(3),
        /** 收口：写入收尾、校验与刷新。 */
        FINALIZING(4),
        /** 回滚链（四个 {@code ROLLBACK_*} 相位）。 */
        ROLLING_BACK(5),
        /** 暂停（例如缺料等待继续填充）。 */
        PAUSED(6),
        /** 成功终态。 */
        DONE(7),
        /** 失败终态。 */
        FAILED(8),
        /** 取消 / 接管 / 停机放弃终态。 */
        CANCELLED(9),
        /** 成功但有整组跳过（本批不产生）。 */
        COMPLETE_WITH_SKIPS(10),
        /** 硬失败保留已建现场（本批不产生）。 */
        PARTIAL_ERROR(11),
        /** 被取消/接管且保留已建现场（本批不产生）。 */
        INTERRUPTED(12);

        private final int code;

        RunPhase(int code) {
            this.code = code;
        }

        /** @return 跨端显式码 */
        public int getCode() {
            return code;
        }

        /** @return 是否是终态相位（不会再推进，也不会再有新的进度读数） */
        public boolean isTerminal() {
            return this == DONE || this == FAILED || this == CANCELLED
                || this == COMPLETE_WITH_SKIPS || this == PARTIAL_ERROR || this == INTERRUPTED;
        }

        private static RunPhase decode(int code) throws IOException {
            for (RunPhase phase : values()) {
                if (phase.code == code) return phase;
            }
            throw new IOException("Unknown projection run phase: " + code);
        }
    }

    /**
     * 运行当前在等什么；等待时长由服务端算好下发（两端时钟不同源，不传时刻）。
     *
     * <p>本枚举属于<b>状态域</b>：{@link Status} 那条"没有产生点的码一律不保留"针对的是<b>回执码表</b>
     * （没有产生点的错误码会把玩家引向错误的下一步动作），状态域取值则是排版与解释的一部分，
     * 按最终语义一次定型。</p>
     */
    public enum RunWait {
        NONE(0),
        /** 区块供给未就绪。 */
        CHUNKS(1),
        /** 材料不足（本批只定义，2B 的缺料暂停才产生）。 */
        MATERIALS(2);

        private final int code;

        RunWait(int code) {
            this.code = code;
        }

        /** @return 跨端显式码 */
        public int getCode() {
            return code;
        }

        private static RunWait decode(int code) throws IOException {
            for (RunWait wait : values()) {
                if (wait.code == code) return wait;
            }
            throw new IOException("Unknown projection run wait reason: " + code);
        }
    }

    /**
     * 运行计数：{@code charged / placed / lost}。
     *
     * <p><b>单位不同，客户端不得相加</b>：{@code charged} 是材料件数（身份账），{@code placed} 是
     * 成功安装的格数，{@code lost} 是失败尝试里已消费但未成品的件数。</p>
     *
     * <p>{@link #UNKNOWN}（{@code -1}）表示执行器给不出这个数：例如现执行器没有真实的成品计数，
     * 拿扫描量或 SNAPSHOT 的待修改数冒充会让玩家以为"已建成 N 格"。<b>未知与 0 是两件事</b>，
     * 界面必须分开显示。</p>
     */
    /**
     * 与 {@link club.heiqi.qz_architect.network.BlueprintPlacementProtocol.FirstFailure 首失败}
     * <b>并列</b>的次生观测通道（Q8）：整组跳过、CHECK 漂移等 warning 的<b>有界</b>聚合，以及三态作业结果
     * 告知要用的持久化健康事实。
     *
     * <p><b>为什么不塞进 {@link RunCounters}</b>：那是"件数 / 身份账"（charged / placed / lost），
     * 与警告、存储故障单位不同，强行相加或互相冒充都会让读数失去意义（Q8 原文）。</p>
     *
     * <p><b>为什么必须有界</b>：聚合总数不因样本截断而减少；样本数固定常量上界、每条文本也有字节上界，
     * 因此本值对象的序列化长度有硬上界，不会被一份巨构的漂移坐标列表撑爆。</p>
     */
    public static final class RunWarnings {

        /** 限量样本数上限（常量上界，见类注释）。 */
        public static final int MAX_SAMPLES = 8;

        /** 单条样本文本的 UTF-8 字节上限。 */
        public static final int MAX_SAMPLE_BYTES = 128;

        /** 存储故障文本的 UTF-8 字节上限。 */
        public static final int MAX_STORAGE_FAILURE_BYTES = 256;

        private static final RunWarnings NONE = new RunWarnings(0L, 0L, Collections.<String>emptyList(), null);

        private final long skippedCount;
        private final long warningCount;
        private final List<String> samples;
        private final String storageFailure;

        private RunWarnings(long skippedCount, long warningCount, List<String> samples, String storageFailure) {
            this.skippedCount = skippedCount;
            this.warningCount = warningCount;
            this.samples = samples;
            this.storageFailure = storageFailure;
        }

        /** @return 没有跳过、没有 warning、持久化可靠的读法 */
        public static RunWarnings none() {
            return NONE;
        }

        /**
         * @param skippedCount   整组跳过 / 待补建的聚合总数（&ge; 0；不因样本截断减少）
         * @param warningCount   warning 聚合总数（&ge; 0）
         * @param samples        限量样本；超过 {@link #MAX_SAMPLES} 时截断，单条超长时截断
         * @param storageFailure 可空的"持久化不可靠"事实；null 表示可靠
         */
        public static RunWarnings of(
            long skippedCount, long warningCount, List<String> samples, String storageFailure) {
            if (skippedCount < 0L || warningCount < 0L) {
                throw new IllegalArgumentException("Run warnings counters must not be negative: "
                    + skippedCount + "/" + warningCount);
            }
            List<String> bounded = new ArrayList<String>(Math.min(MAX_SAMPLES,
                samples == null ? 0 : samples.size()));
            if (samples != null) {
                for (String sample : samples) {
                    if (bounded.size() >= MAX_SAMPLES) {
                        break;
                    }
                    bounded.add(clipBytes(sample, MAX_SAMPLE_BYTES));
                }
            }
            return new RunWarnings(skippedCount, warningCount,
                Collections.unmodifiableList(bounded),
                storageFailure == null ? null : clipBytes(storageFailure, MAX_STORAGE_FAILURE_BYTES));
        }

        /** @return 同一份读数但带上持久化故障事实（保留原有跳过 / warning 聚合与样本） */
        public RunWarnings withStorageFailure(String failure) {
            if (failure == null) {
                return this;
            }
            return of(skippedCount, warningCount, samples, failure);
        }

        public long getSkippedCount() {
            return skippedCount;
        }

        public long getWarningCount() {
            return warningCount;
        }

        /** @return 限量样本（不可变；条目数 &le; {@link #MAX_SAMPLES}） */
        public List<String> getSamples() {
            return samples;
        }

        /** @return 持久化不可靠的事实描述；null ＝ 可靠（或本批没有保存失败） */
        public String getStorageFailure() {
            return storageFailure;
        }

        /** @return 是否已观察到"持久化不可靠" */
        public boolean isPersistentlyUnreliable() {
            return storageFailure != null;
        }

        /** @return 是否完全无警告、无跳过、持久化可靠 */
        public boolean isEmpty() {
            return skippedCount == 0L && warningCount == 0L && storageFailure == null;
        }

        private static String clipBytes(String text, int maxBytes) {
            if (text == null) {
                return null;
            }
            byte[] raw = text.getBytes(UTF_8);
            if (raw.length <= maxBytes) {
                return text;
            }
            // 按字节截断后可能切断一个多字节字符：退到最近的合法边界再解码
            int length = maxBytes;
            while (length > 0 && (raw[length] & 0xC0) == 0x80) {
                length--;
            }
            return new String(raw, 0, length, UTF_8);
        }
    }

    /** BUILD 作业动作结果累计；未知值保持为 -1，不与零动作混淆。 */
    public static final class BuildActionCounters {

        public static final long UNKNOWN = -1L;
        private static final BuildActionCounters ALL_UNKNOWN =
            new BuildActionCounters(UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN);

        private final long skippedAir;
        private final long skippedMatched;
        private final long skippedOccupied;
        private final long placed;
        private final long removedThenPlaced;
        private final long failed;

        public BuildActionCounters(long skippedAir, long skippedMatched, long skippedOccupied,
            long placed, long removedThenPlaced, long failed) {
            this.skippedAir = counter(skippedAir, "skippedAir");
            this.skippedMatched = counter(skippedMatched, "skippedMatched");
            this.skippedOccupied = counter(skippedOccupied, "skippedOccupied");
            this.placed = counter(placed, "placed");
            this.removedThenPlaced = counter(removedThenPlaced, "removedThenPlaced");
            this.failed = counter(failed, "failed");
        }

        private static long counter(long value, String name) {
            if (value < UNKNOWN) {
                throw new IllegalArgumentException("Build action counter below unknown marker: " + name);
            }
            return value;
        }

        public static BuildActionCounters unknown() { return ALL_UNKNOWN; }
        public long getSkippedAir() { return skippedAir; }
        public long getSkippedMatched() { return skippedMatched; }
        public long getSkippedOccupied() { return skippedOccupied; }
        public long getPlaced() { return placed; }
        public long getRemovedThenPlaced() { return removedThenPlaced; }
        public long getFailed() { return failed; }
    }

    /** 当前段动作计划的生命周期；UNKNOWN 只表示旧快照没有扩展数据。 */
    public enum SegmentPlanState {
        UNKNOWN(0), NONE(1), PREPARING(2), FROZEN(3), EXECUTING(4);

        private final int code;
        SegmentPlanState(int code) { this.code = code; }
        public int getCode() { return code; }
        private static SegmentPlanState decode(int code) throws IOException {
            for (SegmentPlanState state : values()) {
                if (state.code == code) return state;
            }
            throw new IOException("Unknown segment plan state: " + code);
        }
    }

    public static final class RunCounters {

        /** 未知计数。 */
        public static final long UNKNOWN = -1L;

        private static final RunCounters ALL_UNKNOWN =
            new RunCounters(UNKNOWN, UNKNOWN, UNKNOWN);

        private final long charged;
        private final long placed;
        private final long lost;
        private final long refunded;
        private final long netConsumed;
        private final long supplied;

        /**
         * @param charged 本运行累计扣料件数（grossCharged）；< 0 表示未知
         * @param placed  已成功安装的格数；< 0 表示未知
         * @param lost    已确定失败且未退的耗损件数，不把正常未决或已退款材料记为损失；< 0 表示未知
         */
        public RunCounters(long charged, long placed, long lost) {
            this(charged, placed, lost, 0L, 0L);
        }

        /** BUILD 从同一材料账发布累计扣料、退款与净消费；不得从已安装格数倒推材料件数。 */
        public RunCounters(long charged, long placed, long lost, long refunded, long netConsumed) {
            this(charged, placed, lost, refunded, netConsumed, 0L);
        }

        /** 本次来源实转量与安装扣料分别记账；部分供入也是已完成的真实转入。 */
        public RunCounters(long charged, long placed, long lost, long refunded, long netConsumed, long supplied) {
            if (supplied < 0L) { throw new IllegalArgumentException("Supplied counter must not be negative"); }
            this.supplied = supplied;
            if (refunded < 0L || netConsumed < 0L) {
                throw new IllegalArgumentException("Refunded and net consumed counters must not be negative");
            }
            this.refunded = refunded;
            this.netConsumed = netConsumed;
            if (charged < UNKNOWN || placed < UNKNOWN || lost < UNKNOWN) {
                throw new IllegalArgumentException("Run counters below the unknown marker: "
                    + charged + "/" + placed + "/" + lost);
            }
            this.charged = charged;
            this.placed = placed;
            this.lost = lost;
        }

        /** @return 三项全未知 */
        public static RunCounters unknown() {
            return ALL_UNKNOWN;
        }

        public long getCharged() {
            return charged;
        }

        public long getPlaced() {
            return placed;
        }

        public long getLost() {
            return lost;
        }

        public long getRefunded() { return refunded; }
        public long getNetConsumed() { return netConsumed; }
        public long getSupplied() { return supplied; }
    }

    /**
     * 一次运行的观测快照。
     *
     * <p><b>它不含材料明细</b>：材料是投影资产（清单 ∪ 容器按身份取并集，跨运行存在，取消投影时仍要看），
     * 留在 {@link ProjectionReadout}；这里只表达"这次运行对它们的占用"（{@link RunCounters}）。
     * 资产读数与运行读数的生命周期不同，混在一个结构里迟早会有人拿它当资产。</p>
     *
     * <p>realtime 通道发的是它的<b>可丢帧子集</b>（见 {@link #encodeProgressPayload}）：
     * 首失败只走可靠通道（终态回执与视图），可丢帧的读数不承担"必须到达"的语义。</p>
     */
    public static final class RunSnapshot {

        private final LayerOrder layerOrder;
        private final long layerIndex;
        public LayerOrder getLayerOrder() { return layerOrder; }
        public long getLayerIndex() { return layerIndex; }

        private final RunIdentity identity;
        private final RunPhase phase;
        private final ProgressStage stage;
        /** 整轮内的全局段序号（Q9：three-dimensional segment space 上界远超 int，必须 long）。 */
        private final long segmentIndex;
        private final long done;
        private final long total;
        private final RunWait wait;
        private final long waitedMillis;
        private final RunCounters counters;
        /** 次生观测通道（Q8）：与首失败并列，不与计数混同。 */
        private final RunWarnings warnings;
        private final ResultDetail firstFailure;
        private final long revision;
        private final BuildActionCounters actionCounters;
        private final SegmentPlanState segmentPlanState;
        private final long segmentPlannedActions;
        private final boolean segmentActionPlanningEnabled;
        private final boolean hasActionStatsExtension;

        /**
         * <p><b>为什么快照要带修订号</b>：同一次运行的读数会从两条通道到达——可靠视图（查询）与
         * 可丢的 realtime 帧。没有共同水位时，两者只能互相覆盖，一条迟到的 realtime 帧会把可靠查询
         * 给出的处相退回；而相位枚举本身不构成全序（回滚相位与不同阶段的计数不能简单比较）。
         * 修订号由服务端在一次观测产生时给出，两条通道共用同一水位，客户端只接受更大的那个。</p>
         *
         * @param stage          子相位；该相位没有子相位时为 null
         * @param segmentIndex   整轮内的全局段序号；{@code -1} 表示尚无当前段
         * @param firstFailure   首失败载荷；无失败时用 {@link ResultDetail#none()}
         * @param revision       服务端产生这份读数的观测序号
         */
        public RunSnapshot(
            RunIdentity identity,
            RunPhase phase,
            ProgressStage stage,
            long segmentIndex,
            long done,
            long total,
            RunWait wait,
            long waitedMillis,
            RunCounters counters,
            ResultDetail firstFailure,
            long revision) {
            this(identity, phase, stage, segmentIndex, done, total, wait, waitedMillis, counters,
                RunWarnings.none(), firstFailure, revision);
        }

        /**
         * @param warnings 次生观测通道（Q8）；无 warning / 无存储故障时用 {@link RunWarnings#none()}
         */
        public RunSnapshot(
            RunIdentity identity,
            RunPhase phase,
            ProgressStage stage,
            long segmentIndex,
            long done,
            long total,
            RunWait wait,
            long waitedMillis,
            RunCounters counters,
            RunWarnings warnings,
            ResultDetail firstFailure,
            long revision) {
            this(identity, phase, stage, segmentIndex, done, total, wait, waitedMillis, counters, warnings,
                firstFailure, revision, null, -1L);
        }

        public RunSnapshot(
            RunIdentity identity,
            RunPhase phase,
            ProgressStage stage,
            long segmentIndex,
            long done,
            long total,
            RunWait wait,
            long waitedMillis,
            RunCounters counters,
            RunWarnings warnings,
            ResultDetail firstFailure,
            long revision, LayerOrder layerOrder, long layerIndex) {
            this(identity, phase, stage, segmentIndex, done, total, wait, waitedMillis, counters, warnings,
                firstFailure, revision, layerOrder, layerIndex, null, SegmentPlanState.UNKNOWN, -1L, false);
        }

        /** 带动作统计和当前段策略读数的扩展快照。 */
        public RunSnapshot(
            RunIdentity identity,
            RunPhase phase,
            ProgressStage stage,
            long segmentIndex,
            long done,
            long total,
            RunWait wait,
            long waitedMillis,
            RunCounters counters,
            RunWarnings warnings,
            ResultDetail firstFailure,
            long revision, LayerOrder layerOrder, long layerIndex,
            BuildActionCounters actionCounters, SegmentPlanState segmentPlanState,
            long segmentPlannedActions, boolean segmentActionPlanningEnabled) {
            if (layerOrder == null ? layerIndex != -1L : layerIndex < 0L
                || identity.getOperation() != Operation.BUILD.getCode()) {
                throw new IllegalArgumentException("Invalid build layer progress");
            }
            this.layerOrder = layerOrder;
            this.layerIndex = layerIndex;
            if (revision <= 0L) {
                // 同 View：正值域是与 0（"不携带观测水位"）和 -1（客户端哨兵）划开的协议约定，
                // 不是"0 比 -1 更旧"的算术结论（0 > -1，那条解释不成立）
                throw new IllegalArgumentException("Run snapshot revision must be positive: " + revision);
            }
            if (segmentIndex < -1) {
                throw new IllegalArgumentException("Segment index below the absent marker: " + segmentIndex);
            }
            if (done < 0L || total < done) {
                throw new IllegalArgumentException("Invalid run counters: " + done + "/" + total);
            }
            if (waitedMillis < 0L) {
                throw new IllegalArgumentException("Waited millis must not be negative: " + waitedMillis);
            }
            if (segmentPlannedActions < -1L) {
                throw new IllegalArgumentException("Segment planned actions below absent marker: " + segmentPlannedActions);
            }
            this.identity = Objects.requireNonNull(identity, "identity");
            this.phase = Objects.requireNonNull(phase, "phase");
            this.stage = stage;
            this.segmentIndex = segmentIndex;
            this.done = done;
            this.total = total;
            this.wait = Objects.requireNonNull(wait, "wait");
            this.waitedMillis = waitedMillis;
            this.counters = Objects.requireNonNull(counters, "counters");
            this.warnings = warnings == null ? RunWarnings.none() : warnings;
            this.firstFailure = firstFailure == null ? ResultDetail.none() : firstFailure;
            this.revision = revision;
            this.actionCounters = actionCounters;
            this.segmentPlanState = Objects.requireNonNull(segmentPlanState, "segmentPlanState");
            this.segmentPlannedActions = segmentPlannedActions;
            this.segmentActionPlanningEnabled = segmentActionPlanningEnabled;
            this.hasActionStatsExtension = actionCounters != null;
        }

        public RunIdentity getIdentity() {
            return identity;
        }

        public RunPhase getPhase() {
            return phase;
        }

        /** @return 子相位；无子相位时为 null */
        public ProgressStage getStage() {
            return stage;
        }

        /** @return 整轮内的全局段序号；{@code -1} ＝ 尚无当前段（Q9：三维段空间上界 225000000000000，int 装不下） */
        public long getSegmentIndex() {
            return segmentIndex;
        }

        public long getDone() {
            return done;
        }

        public long getTotal() {
            return total;
        }

        public RunWait getWait() {
            return wait;
        }

        /** @return 当前连续等待已持续的毫秒数 */
        public long getWaitedMillis() {
            return waitedMillis;
        }

        public RunCounters getCounters() {
            return counters;
        }

        public boolean hasActionCounters() { return hasActionStatsExtension; }
        public BuildActionCounters getActionCounters() { return actionCounters; }
        public SegmentPlanState getSegmentPlanState() { return segmentPlanState; }
        public long getSegmentPlannedActions() { return segmentPlannedActions; }
        public boolean isSegmentActionPlanningEnabled() { return segmentActionPlanningEnabled; }

        /** @return 次生观测通道（Q8）；无 warning、持久化可靠时为 {@link RunWarnings#none()} */
        public RunWarnings getWarnings() {
            return warnings;
        }

        /** @return 首失败载荷；无失败时为 {@link ResultDetail#none()} */
        public ResultDetail getFirstFailure() {
            return firstFailure;
        }

        /** @return 服务端产生这份读数时的观测序号；两条通道共用同一水位，越大越新。 */
        public long getRevision() {
            return revision;
        }
    }

    /**
     * 一次运行的终态结论。
     *
     * <p><b>它与受理答复是两类事件</b>：受理帧回答"请求被接下了"，终态帧回答"这次运行最终怎么了"。
     * 请求被拒绝（状态不允许 / 批次过期 / 投影不存在）<b>不产生运行</b>，因此既没有身份也没有终态——
     * 这正是玩家不会把"这次请求被拒"误读成"正在跑的那次运行结束了"的原因。</p>
     */
    public static final class RunOutcome {

        private final RunIdentity identity;
        private final RunPhase phase;
        private final Status status;
        private final ResultDetail detail;
        private final RunCounters counters;
        /** 次生观测通道（Q8）：终态也必须可见存储健康。 */
        private final RunWarnings warnings;

        /**
         * @param phase   终态相位（{@link RunPhase#isTerminal()} 必须为真）
         * @param status  原始终态码
         * @param detail  首失败原载荷；无失败时用 {@link ResultDetail#none()}
         */
        public RunOutcome(
            RunIdentity identity, RunPhase phase, Status status, ResultDetail detail, RunCounters counters) {
            this(identity, phase, status, detail, counters, RunWarnings.none());
        }

        /**
         * @param warnings 次生观测通道（Q8）：跳过聚合、warning 聚合与可空持久化故障事实
         */
        public RunOutcome(
            RunIdentity identity, RunPhase phase, Status status, ResultDetail detail, RunCounters counters,
            RunWarnings warnings) {
            this.identity = Objects.requireNonNull(identity, "identity");
            this.phase = Objects.requireNonNull(phase, "phase");
            if (!phase.isTerminal()) {
                throw new IllegalArgumentException("Run outcome needs a terminal phase, got " + phase);
            }
            this.status = Objects.requireNonNull(status, "status");
            this.detail = detail == null ? ResultDetail.none() : detail;
            this.counters = Objects.requireNonNull(counters, "counters");
            this.warnings = warnings == null ? RunWarnings.none() : warnings;
        }

        public RunIdentity getIdentity() {
            return identity;
        }

        public RunPhase getPhase() {
            return phase;
        }

        public Status getStatus() {
            return status;
        }

        public ResultDetail getDetail() {
            return detail;
        }

        public RunCounters getCounters() {
            return counters;
        }

        /** @return 次生观测通道（Q8）：跳过聚合、warning 聚合与可空持久化故障事实 */
        public RunWarnings getWarnings() {
            return warnings;
        }
    }

    /**
     * 读取帧头后的 kind（含白名单校验）。
     *
     * @param frame 完整帧
     * @return kind
     * @throws IOException 帧损坏或 kind 非法
     */
    public static int messageKind(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        return readKind(input);
    }

    /**
     * @param kind kind 是否属于本协议<b>允许出现在线上</b>的集合
     * @return 是否合法
     */
    public static boolean isKnownKind(int kind) {
        return kind == KIND_PROJECTION_CREATE
            || kind == KIND_PROJECTION_OPERATION
            || kind == KIND_PROJECTION_RECEIPT
            || kind == KIND_PROJECTION_VIEW
            || kind == KIND_PROJECTION_INVALIDATION
            || kind == KIND_LIMIT_REQUEST
            || kind == KIND_LIMIT_RESULT
            || kind == KIND_CAPABILITY_DECLARE
            || kind == KIND_UPLOAD_SHARD
            || kind == KIND_UPLOAD_STATUS;
    }

    /**
     * @param intent 创建意图（不含字节）
     * @return 完整帧
     * @throws IOException 编码失败（字段超界）
     */
    public static byte[] encodeCreate(CreateIntent intent) throws IOException {
        Objects.requireNonNull(intent, "intent");
        byte[] headerBytes = intent.getHeaderBytes();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(96 + headerBytes.length);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_PROJECTION_CREATE);
        output.writeLong(intent.getRequestId());
        output.writeInt(intent.getDimension());
        output.writeInt(intent.getOriginX());
        output.writeInt(intent.getOriginY());
        output.writeInt(intent.getOriginZ());
        output.writeByte(intent.isForce() ? 1 : 0);
        output.writeByte(intent.getMode().getCode());
        output.write(intent.getTransform().toByteArray());
        output.write(intent.getDigest());
        output.writeLong(intent.getTotalBytes());
        // 统一 cell 计划与头部元数据：会话身份的一部分（设计 §8.2）
        output.writeLong(intent.getCellCount());
        output.writeInt(intent.getCellsPerShard());
        output.writeInt(headerBytes.length);
        output.write(headerBytes);
        writeLayerOrder(output, intent.getLayerOrder());
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * @param frame 完整帧
     * @return 创建意图
     * @throws IOException 帧损坏
     */
    public static CreateIntent decodeCreate(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_PROJECTION_CREATE);
        long requestId = input.readLong();
        int dimension = input.readInt();
        int originX = input.readInt();
        int originY = input.readInt();
        int originZ = input.readInt();
        int forceCode = readFlag(input, "create force flag");
        try {
            PlacementMode mode = PlacementMode.fromCode(input.readUnsignedByte());
            byte[] matrix = new byte[9];
            input.readFully(matrix);
            OrthogonalTransform transform = OrthogonalTransform.decode(matrix);
            byte[] digest = readDigest(input);
            long totalBytes = input.readLong();
            // 统一 cell 计划与头部元数据：值域严格校验，声明长度在分配前按实际剩余帧长与服务端可信上限夹取
            long cellCount = input.readLong();
            int cellsPerShard = input.readInt();
            int headerLength = input.readInt();
            if (cellCount < 0L) {
                throw new IOException("Projection create frame declares a negative cell count: " + cellCount);
            }
            if (cellsPerShard <= 0) {
                throw new IOException("Projection create frame declares a non-positive cells per shard: " + cellsPerShard);
            }
            // 声明长度不得作为分配依据（审查 P1-3）：短帧声明 totalBytes=2147483647、headerLength=2147483646
            // 会让接收侧先分配约 2 GiB，再由 readFully 发现 EOF。分配上界只取两个服务端可信量：
            //   ① 本帧实际剩余字节 input.available()——已到达的字节，短帧声明再大也分配不出来；
            //   ② 协议可信的创建帧头部上限 MAX_CREATE_HEADER_BYTES——创建帧只随 QZBP 元数据伸缩。
            int remainingFrameBytes = input.available();
            if (headerLength < 0 || headerLength > remainingFrameBytes) {
                throw new IOException("Projection create frame declares " + headerLength
                    + " header bytes but only " + remainingFrameBytes + " bytes remain in the frame");
            }
            if (headerLength > MAX_CREATE_HEADER_BYTES) {
                throw new IOException("Projection create frame header exceeds the trusted limit: "
                    + headerLength + " > " + MAX_CREATE_HEADER_BYTES);
            }
            if (headerLength >= totalBytes) {
                throw new IOException("Projection create frame declares out-of-range header bytes: " + headerLength);
            }
            byte[] headerBytes = new byte[headerLength];
            input.readFully(headerBytes);
            LayerOrder layerOrder = readLayerOrder(input);
            requireEof(input);
            return new CreateIntent(
                requestId, dimension, originX, originY, originZ, forceCode == 1, mode, transform, digest,
                totalBytes, cellCount, cellsPerShard, headerBytes, layerOrder);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Projection create frame carries an invalid transform or mode", failure);
        }
    }

    /**
     * @param shard 一片蓝图字节
     * @return 完整帧
     * @throws IOException 编码失败
     */
    public static byte[] encodeShard(ShardFrame shard) throws IOException {
        Objects.requireNonNull(shard, "shard");
        byte[] payload = shard.getPayload();
        // 与解码侧同一值域（一侧放宽就等于给畸形帧开门）：本仓诚实产片来自 UploadShards.frame(i)，
        // 载荷 ≤ 通道上限、帧长 ≤ 上限 + 片头上界，这里只是把"自己解不了的帧绝不发出去"钉住。
        if (payload.length <= 0 || payload.length > MAX_UPLOAD_SHARD_BYTES + 64) {
            throw new IOException("Upload shard frame length is out of range: " + payload.length);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(payload.length + 48);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_UPLOAD_SHARD);
        output.write(shard.getDigest());
        output.writeInt(shard.getShardIndex());
        output.writeInt(payload.length);
        output.write(payload);
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * @param frame 完整帧
     * @return 分片
     * @throws IOException 帧损坏
     */
    public static ShardFrame decodeShard(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_UPLOAD_SHARD);
        byte[] digest = readDigest(input);
        int shardIndex = input.readInt();
        int length = input.readInt();
        // 载荷是完整片帧（片头＋载荷）：帧长上界 = 通道载荷硬上限 + 片头上界（64 字节）。
        // 声明长度在分配前检查，免得对端用一个声明长度让接收侧先分配再发现错。
        if (length <= 0 || length > MAX_UPLOAD_SHARD_BYTES + 64) {
            throw new IOException("Upload shard frame length is out of range: " + length);
        }
        if (length != input.available()) {
            throw new IOException("Upload shard frame length does not match the frame");
        }
        byte[] payload = new byte[length];
        input.readFully(payload);
        requireEof(input);
        // 片头解析维持 fail-fast 精确原因：ShardHeader.decode 抛的 BlueprintFormatException（IOException
        // 子类）各自带具体原因（坏 magic 说 magic、截断说 end of stream），不得统一改写吞掉。
        ShardHeader header = ShardHeader.decode(payload);
        // 声明载荷超通道上限：同样在分配载荷之前拒绝
        if (header.payloadBytes() > MAX_UPLOAD_SHARD_BYTES) {
            throw new IOException("Upload shard payload exceeds the channel capacity: " + header.payloadBytes());
        }
        try {
            return new ShardFrame(digest, shardIndex, payload);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Upload shard frame carries an invalid shard index", failure);
        }
    }

    /**
     * @param status 上传答复
     * @return 完整帧
     * @throws IOException 编码失败
     */
    public static byte[] encodeUploadStatus(UploadStatus status) throws IOException {
        Objects.requireNonNull(status, "status");
        byte[] bitmap = status.received().toByteArray();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(bitmap.length + 32);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_UPLOAD_STATUS);
        output.writeLong(status.getRequestId());
        output.writeByte(status.getState());
        output.writeInt(status.getShardCount());
        output.write(bitmap);
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * @param frame 完整帧
     * @return 上传答复
     * @throws IOException 帧损坏
     */
    public static UploadStatus decodeUploadStatus(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_UPLOAD_STATUS);
        long requestId = input.readLong();
        int state = input.readUnsignedByte();
        int shardCount = input.readInt();
        // 片数决定位图要多长：不先夹住它，一个 4 字节字段就能让接收侧为 2^31 片分配位图
        if (shardCount <= 0 || shardCount > MAX_UPLOAD_SHARDS) {
            throw new IOException("Upload status declares an out-of-range shard count: " + shardCount);
        }
        int bitmapBytes = (shardCount + 7) / 8;
        if (input.available() > bitmapBytes) {
            throw new IOException("Upload status bitmap is longer than " + bitmapBytes + " bytes");
        }
        byte[] bitmap = new byte[input.available()];
        input.readFully(bitmap);
        requireEof(input);
        BitSet received = BitSet.valueOf(bitmap);
        // 位图长度按 available 读，因此它可能比片数更宽；超出的位若被置上，两个字段就在说两种话，
        // 而接收侧的循环只信 shardCount——直接拒绝，不让"多发了一位"变成静默忽略。
        if (received.length() > shardCount) {
            throw new IOException("Upload status bitmap names shards beyond its own shard count");
        }
        try {
            return new UploadStatus(requestId, state, shardCount, received);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Upload status frame carries an unknown state", failure);
        }
    }

    private static byte[] readDigest(DataInputStream input) throws IOException {
        byte[] digest = new byte[DIGEST_BYTES];
        input.readFully(digest);
        return digest;
    }

    /**
     * @param request 投影操作
     * @return 完整帧
     * @throws IOException 编码失败
     */
    public static byte[] encodeOperation(OperationRequest request) throws IOException {
        Objects.requireNonNull(request, "request");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(48);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_PROJECTION_OPERATION);
        output.writeLong(request.getProjectionId());
        output.writeByte(request.getOperation().getCode());
        switch (request.getOperation()) {
            case FILL:
                output.writeLong(request.getRequestId());
                output.writeByte(supplyModeCode(request.getSupplyMode()));
                break;
            case CANCEL:
            case REMOVE:
            case BUILD:
                output.writeLong(request.getRequestId());
                break;
            case MOVE:
                output.writeInt(request.getOriginX());
                output.writeInt(request.getOriginY());
                output.writeInt(request.getOriginZ());
                break;
            default:
                break;
        }
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * @param frame 完整帧
     * @return 投影操作
     * @throws IOException 帧损坏
     */
    public static OperationRequest decodeOperation(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_PROJECTION_OPERATION);
        long projectionId = input.readLong();
        Operation operation = Operation.fromCode(input.readUnsignedByte());
        try {
            switch (operation) {
                case FILL:
                    long supplyRequestId = input.readLong();
                    SupplyMode mode = supplyModeOf(input.readUnsignedByte());
                    requireEof(input);
                    return OperationRequest.supply(projectionId, supplyRequestId, mode);
                case BUILD:
                    long buildRequestId = input.readLong();
                    requireEof(input);
                    return OperationRequest.build(projectionId, buildRequestId);
                case MOVE:
                    int originX = input.readInt();
                    int originY = input.readInt();
                    int originZ = input.readInt();
                    requireEof(input);
                    return OperationRequest.move(projectionId, originX, originY, originZ);
                case CANCEL:
                    long closingRequestId = input.readLong();
                    requireEof(input);
                    return OperationRequest.cancel(projectionId, closingRequestId);
                case REMOVE:
                    long removeRequestId = input.readLong();
                    requireEof(input);
                    return OperationRequest.remove(projectionId, removeRequestId);
                case REEDIT:
                    requireEof(input);
                    return OperationRequest.of(projectionId, operation);
                default:
                    throw new IOException("Projection operation code cannot be sent by a client: " + operation);
            }
        } catch (IllegalArgumentException failure) {
            throw new IOException("Projection operation frame carries invalid parameters", failure);
        }
    }

    /**
     * @param receipt 回执
     * @return 完整帧
     * @throws IOException 编码失败
     */
    public static byte[] encodeReceipt(Receipt receipt) throws IOException {
        Objects.requireNonNull(receipt, "receipt");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(32);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_PROJECTION_RECEIPT);
        output.writeByte(receipt.getOperation().getCode());
        output.writeInt(receipt.getStatus().getCode());
        output.writeLong(receipt.getProjectionId());
        output.writeLong(receipt.getRequestId());
        if (receipt.getOperation() == Operation.FILL) {
            output.writeByte(supplyModeCode(receipt.getSupplyMode()));
        }
        // 生命周期事件的观测序号：与清单/读数同一水位，客户端据此把"受理"与"清单"排序
        output.writeLong(receipt.getRevision());
        writeDetailPayload(output, receipt.getDetail());
        output.writeByte(receipt.isSettled() ? 1 : 0);
        RunIdentity run = receipt.getRun();
        RunOutcome outcome = receipt.getOutcome();
        output.writeByte((run != null ? RECEIPT_FLAG_HAS_RUN : 0)
            | (outcome != null ? RECEIPT_FLAG_HAS_OUTCOME : 0));
        if (run != null) {
            writeIdentity(output, run);
        }
        if (outcome != null) {
            // 终态的 status / detail 与外层同源（Receipt 构造器强制引用相等），这里只补相位与计数
            output.writeByte(outcome.getPhase().getCode());
            writeCounters(output, outcome.getCounters());
        }
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * @param frame 完整帧
     * @return 回执
     * @throws IOException 帧损坏
     */
    public static Receipt decodeReceipt(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_PROJECTION_RECEIPT);
        Operation operation = Operation.fromCode(input.readUnsignedByte());
        Status status = Status.fromCode(input.readInt());
        long projectionId = input.readLong();
        long requestId = input.readLong();
        SupplyMode supplyMode = operation == Operation.FILL ? supplyModeOf(input.readUnsignedByte()) : null;
        long revision = input.readLong();
        if (revision < 0L) {
            throw new IOException("Projection receipt carries a negative observation revision");
        }
        ResultDetail detail = readDetailPayload(input);
        boolean settled = readFlag(input, "receipt settled flag") == 1;
        int runFlags = input.readUnsignedByte();
        if ((runFlags & ~RECEIPT_FLAG_ALL) != 0) {
            throw new IOException("Projection receipt run flags carry unknown bits: " + runFlags);
        }
        RunIdentity run = null;
        RunOutcome outcome = null;
        if ((runFlags & RECEIPT_FLAG_HAS_RUN) != 0) {
            run = readIdentity(input);
            if (run.getProjectionId() != projectionId) {
                throw new IOException("Projection receipt carries a run identity of another projection");
            }
        }
        if ((runFlags & RECEIPT_FLAG_HAS_OUTCOME) != 0) {
            if (run == null) {
                throw new IOException("Projection receipt carries a run outcome without a run identity");
            }
            RunPhase phase = RunPhase.decode(input.readUnsignedByte());
            RunCounters counters = readCounters(input);
            try {
                outcome = new RunOutcome(run, phase, status, detail, counters);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Projection receipt carries a non-terminal run outcome", invalid);
            }
        }
        requireEof(input);
        try {
            return new Receipt(
                operation, status, projectionId, requestId, detail, run, outcome, settled, revision, supplyMode);
        } catch (IllegalArgumentException invalid) {
            // 方法声明的是 IOException：拒收语义不变，但异常类型必须与声明一致，
            // 否则调用方按 IOException 兜底时会漏掉这条路径
            throw new IOException("Projection receipt is self-contradictory", invalid);
        }
    }

    /**
     * @param view 投影视图
     * @return 完整帧
     * @throws IOException 条目数或文本超界
     */
    /** 编码 S2C 局部失效帧（不允许未绑定连接代的事件上网）。 */
    public static byte[] encodeInvalidation(ProjectionInvalidation invalidation) throws IOException {
        Objects.requireNonNull(invalidation, "invalidation");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_PROJECTION_INVALIDATION);
        output.writeLong(invalidation.getProjectionId());
        output.writeInt(invalidation.getDimension());
        output.writeByte(invalidation.getScope().getCode());
        if (invalidation.getScope() == ProjectionInvalidation.Scope.CHUNK) {
            output.writeInt(invalidation.getChunkX());
            output.writeInt(invalidation.getChunkZ());
        } else if (invalidation.getScope() == ProjectionInvalidation.Scope.CELL) {
            output.writeInt(invalidation.getCellX());
            output.writeInt(invalidation.getCellY());
            output.writeInt(invalidation.getCellZ());
        }
        output.writeByte(invalidation.getReason().ordinal());
        output.writeLong(invalidation.getSequence());
        output.writeLong(invalidation.getConnectionEpoch());
        output.flush();
        return bytes.toByteArray();
    }

    /** 解码 S2C 局部失效帧；scope、reason、身份与尾随字节全部严格校验。 */
    public static ProjectionInvalidation decodeInvalidation(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_PROJECTION_INVALIDATION);
        long projectionId = input.readLong();
        int dimension = input.readInt();
        ProjectionInvalidation.Scope scope = ProjectionInvalidation.Scope.fromCode(input.readUnsignedByte());
        int chunkX = 0;
        int chunkZ = 0;
        int cellX = 0;
        int cellY = 0;
        int cellZ = 0;
        if (scope == ProjectionInvalidation.Scope.CHUNK) {
            chunkX = input.readInt();
            chunkZ = input.readInt();
        } else if (scope == ProjectionInvalidation.Scope.CELL) {
            cellX = input.readInt();
            cellY = input.readInt();
            cellZ = input.readInt();
            chunkX = cellX >> 4;
            chunkZ = cellZ >> 4;
        }
        int reasonCode = input.readUnsignedByte();
        if (reasonCode >= ProjectionInvalidation.InvalidationReason.values().length) {
            throw new IOException("Unknown projection invalidation reason: " + reasonCode);
        }
        long sequence = input.readLong();
        long connectionEpoch = input.readLong();
        requireEof(input);
        try {
            return new ProjectionInvalidation(projectionId, dimension, scope, chunkX, chunkZ,
                cellX, cellY, cellZ, ProjectionInvalidation.InvalidationReason.values()[reasonCode],
                sequence, connectionEpoch);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Projection invalidation identity is invalid", invalid);
        }
    }

    public static byte[] encodeView(View view) throws IOException {
        Objects.requireNonNull(view, "view");
        List<ProjectionReadout> projections = view.getProjections();
        if (projections.size() > VIEW_MAX_PROJECTIONS) {
            throw new IOException("Projection view carries too many entries: " + projections.size());
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_PROJECTION_VIEW);
        // 清单的修订号：客户端据此拒绝迟到的旧清单（旧清单不得被当成"投影已被删除"）
        output.writeLong(view.getRevision());
        output.writeInt(projections.size());
        for (ProjectionReadout readout : projections) {
            output.writeLong(readout.getId());
            writeText(output, readout.getOwnerName(), OWNER_NAME_MAX_BYTES, "owner name");
            output.writeByte(projectionStateCode(readout.getState()));
            output.writeInt(readout.getDimension());
            output.writeInt(readout.getOriginX());
            output.writeInt(readout.getOriginY());
            output.writeInt(readout.getOriginZ());
            // 世界范围：客户端据此判断"这份投影是否落在我的可视半径内"，是画框的唯一依据。
            // 0 表示服务端算不出（见 ProjectionBox 的说明），此时不写 6 个 int。
            ProjectionBox box = readout.getBox();
            output.writeByte(box == null ? 0 : 1);
            if (box != null) {
                output.writeInt(box.getMinX());
                output.writeInt(box.getMinY());
                output.writeInt(box.getMinZ());
                output.writeInt(box.getMaxX());
                output.writeInt(box.getMaxY());
                output.writeInt(box.getMaxZ());
            }
            // 姿态：客户端发起「移动投影」时要原样回传（移动只改位置）
            output.write(readout.getTransform().toByteArray());
            output.writeLong(readout.getDone());
            output.writeLong(readout.getTotal());
            output.writeByte(readout.isTruncated() ? 1 : 0);
            List<ProjectionReadout.MaterialLine> materials = readout.getMaterials();
            if (materials.size() > VIEW_MAX_MATERIAL_ENTRIES) {
                throw new IOException("Projection readout carries too many material lines: " + materials.size());
            }
            output.writeInt(materials.size());
            for (ProjectionReadout.MaterialLine line : materials) {
                writeText(output, line.getName(), MATERIAL_NAME_MAX_BYTES, "material name");
                output.writeInt(line.getDamage());
                output.writeByte(line.isNbtMatched() ? 1 : 0);
                output.writeLong(line.getRunDemand());
                output.writeLong(line.getHave());
                output.writeLong(line.getBudgetPrefix());
                output.writeLong(line.getBudgetTotal());
                output.writeLong(line.getSuppliedTotal());
                output.writeLong(line.getRunMissing());
                output.writeLong(line.getClosingOpeningBalance());
            }
            output.writeByte(readout.isBudgetEnabled() ? 1 : 0);
            output.writeByte(budgetStatusCode(readout.getBudgetStatus()));
            output.writeLong(readout.getBudgetGeneration());
            output.writeLong(readout.getBudgetScannedPrefix());
            output.writeLong(readout.getBudgetExpectedVolume());
            UUID closingRecipient = readout.getClosingRecipient();
            output.writeByte(closingRecipient == null ? 0 : 1);
            if (closingRecipient != null) {
                output.writeLong(closingRecipient.getMostSignificantBits());
                output.writeLong(closingRecipient.getLeastSignificantBits());
                output.writeLong(readout.getClosingRequestId());
            }
            // 运行观测：在途给快照、终态给终态载荷。客户端据此把目标绑到一次具体运行上
            // （没有它就无法判断迟到帧属于谁），并在运行结束之后仍然拿得到"这次是怎么结束的"。
            RunSnapshot run = readout.getRun();
            RunOutcome outcome = readout.getOutcome();
            RunIdentity identity = readout.getIdentity();
            output.writeByte((run != null ? READOUT_FLAG_HAS_RUN : 0)
                | (outcome != null ? READOUT_FLAG_HAS_OUTCOME : 0)
                | (run == null && outcome == null && identity != null ? READOUT_FLAG_HAS_IDENTITY : 0));
            if (run != null) {
                writeRunSnapshot(output, run, true);
            } else if (outcome != null) {
                writeRunOutcome(output, outcome);
            } else if (identity != null) {
                // 读数读不出来时仍然交出身份：客户端据此继续把这次运行认作当前运行，
                // 而不是因为缺读数就当成"没有运行"（那会把一次观测故障放大成整轮读数丢失）
                writeIdentity(output, identity);
            }
            output.writeByte(readout.getDemandStatus().getCode());
            output.writeByte(readout.getSupplies().size());
            for (SupplySnapshot supply : readout.getSupplies()) {
                output.writeByte(supplyModeCode(supply.getMode()));
                output.writeLong(supply.getRequestId());
                writeIdentity(output, supply.getIdentity());
                output.writeByte(supply.getRun() != null ? 1 : supply.getOutcome() != null ? 2 : 0);
                if (supply.getRun() != null) {
                    writeRunSnapshot(output, supply.getRun(), true);
                } else if (supply.getOutcome() != null) {
                    writeRunOutcome(output, supply.getOutcome());
                }
            }
            writeLayerOrder(output, readout.getLayerOrder());
            ProjectionReadout.ObservationSummary observation = readout.getObservation();
            output.writeByte(observation.isPresent() ? READOUT_OBSERVATION_PRESENT : 0);
            if (observation.isPresent()) {
                writeObservationSummary(output, observation);
                writeText(output, readout.getBlueprintDigest(), 64, "blueprint digest");
                writeObservationDelta(output, readout);
            }
        }
        output.writeByte(view.isObservationAuthorization() ? 1 : 0);
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * @param frame 完整帧
     * @return 投影视图
     * @throws IOException 帧损坏
     */
    public static View decodeView(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_PROJECTION_VIEW);
        long revision = input.readLong();
        if (revision <= 0L) {
            throw new IOException("Projection view carries a non-positive observation revision");
        }
        int count = input.readInt();
        if (count < 0 || count > VIEW_MAX_PROJECTIONS) {
            throw new IOException("Projection view entry count is out of range: " + count);
        }
        List<ProjectionReadout> projections = new ArrayList<ProjectionReadout>(count);
        for (int index = 0; index < count; index++) {
            long id = input.readLong();
            String ownerName = readText(input, OWNER_NAME_MAX_BYTES);
            ProjectionState state = projectionStateOf(input.readUnsignedByte());
            int dimension = input.readInt();
            int originX = input.readInt();
            int originY = input.readInt();
            int originZ = input.readInt();
            ProjectionBox box = null;
            if (readFlag(input, "projection box flag") == 1) {
                int boxMinX = input.readInt();
                int boxMinY = input.readInt();
                int boxMinZ = input.readInt();
                int boxMaxX = input.readInt();
                int boxMaxY = input.readInt();
                int boxMaxZ = input.readInt();
                if (boxMaxX < boxMinX || boxMaxY < boxMinY || boxMaxZ < boxMinZ) {
                    throw new IOException("Projection view carries an inverted box");
                }
                box = new ProjectionBox(boxMinX, boxMinY, boxMinZ, boxMaxX, boxMaxY, boxMaxZ);
            }
            // 3x3 正交矩阵 = 9 个元素（与 encodeCreate / encodeMove 里的 toByteArray() 同长）
            byte[] matrix = new byte[9];
            input.readFully(matrix);
            OrthogonalTransform transform;
            try {
                transform = OrthogonalTransform.decode(matrix);
            } catch (IllegalArgumentException failure) {
                throw new IOException("Projection view carries an invalid transform", failure);
            }
            long done = input.readLong();
            long total = input.readLong();
            boolean truncated = readFlag(input, "material truncated flag") == 1;
            int materialCount = input.readInt();
            if (materialCount < 0 || materialCount > VIEW_MAX_MATERIAL_ENTRIES) {
                throw new IOException("Projection material line count is out of range: " + materialCount);
            }
            List<ProjectionReadout.MaterialLine> materials =
                new ArrayList<ProjectionReadout.MaterialLine>(materialCount);
            for (int line = 0; line < materialCount; line++) {
                try {
                    materials.add(new ProjectionReadout.MaterialLine(
                        readText(input, MATERIAL_NAME_MAX_BYTES), input.readInt(),
                        readFlag(input, "material nbt flag") == 1,
                        input.readLong(), input.readLong(), input.readLong(), input.readLong(),
                        input.readLong(), input.readLong(), input.readLong()));
                } catch (IllegalArgumentException invalid) {
                    throw new IOException("Projection material counts are invalid", invalid);
                }
            }
            boolean budgetEnabled = readFlag(input, "budget enabled flag") == 1;
            BudgetStatus budgetStatus = budgetStatusOf(input.readUnsignedByte());
            long generation = input.readLong();
            long scannedPrefix = input.readLong();
            long expectedVolume = input.readLong();
            UUID closingRecipient = null;
            long closingRequestId = 0L;
            if (readFlag(input, "closing responsibility flag") == 1) {
                closingRecipient = new UUID(input.readLong(), input.readLong());
                closingRequestId = input.readLong();
                if (closingRequestId <= 0L) {
                    throw new IOException("Closing request id must be positive");
                }
            }
            RunSnapshot run = null;
            RunOutcome outcome = null;
            RunIdentity identity = null;
            int runFlags = input.readUnsignedByte();
            // 只接受<b>互斥的四种取值</b>：0 / 仅 run / 仅 outcome / 仅 identity。
            // 不接受组合位：组合位会让解码器静默丢掉其中一个已声明的分支（例如帧声明"带了 outcome"、
            // 解码却仍按 run 解析），于是"帧说自己带了什么"与"实际解出什么"分叉——那不是拒收，是欺骗。
            if (runFlags != 0 && runFlags != READOUT_FLAG_HAS_RUN
                && runFlags != READOUT_FLAG_HAS_OUTCOME && runFlags != READOUT_FLAG_HAS_IDENTITY) {
                throw new IOException(
                    "Projection readout run flags are not an exclusive combination: " + runFlags);
            }
            if ((runFlags & READOUT_FLAG_HAS_RUN) != 0) {
                run = readRunSnapshot(input, true);
                identity = run.getIdentity();
            } else if ((runFlags & READOUT_FLAG_HAS_OUTCOME) != 0) {
                outcome = readRunOutcome(input);
                identity = outcome.getIdentity();
            } else if ((runFlags & READOUT_FLAG_HAS_IDENTITY) != 0) {
                identity = readIdentity(input);
            }
            if (identity != null && identity.getProjectionId() != id) {
                throw new IOException("Projection view carries a run identity of another projection");
            }
            DemandStatus demandStatus = DemandStatus.decode(input.readUnsignedByte());
            int supplyCount = input.readUnsignedByte();
            if (supplyCount > SupplyMode.values().length) {
                throw new IOException("Too many supply snapshots");
            }
            List<SupplySnapshot> supplies = new ArrayList<SupplySnapshot>(supplyCount);
            try {
                for (int supplyIndex = 0; supplyIndex < supplyCount; supplyIndex++) {
                    SupplyMode mode = supplyModeOf(input.readUnsignedByte());
                    long supplyRequestId = input.readLong();
                    RunIdentity supplyIdentity = readIdentity(input);
                    int supplyKind = input.readUnsignedByte();
                    if (supplyKind > 2) { throw new IOException("Unknown supply lifecycle kind"); }
                    RunSnapshot supplyRun = supplyKind == 1 ? readRunSnapshot(input, true) : null;
                    RunOutcome supplyOutcome = supplyKind == 2 ? readRunOutcome(input) : null;
                    supplies.add(new SupplySnapshot(mode, supplyRequestId, supplyIdentity, supplyRun, supplyOutcome));
                }
                LayerOrder layerOrder = readLayerOrder(input);
                ProjectionReadout.ObservationSummary observation = ProjectionReadout.ObservationSummary.empty();
                String blueprintDigest = "";
                ObservationDelta delta = null;
                if (readFlag(input, "observation present flag") == READOUT_OBSERVATION_PRESENT) {
                    observation = readObservationSummary(input);
                    blueprintDigest = readText(input, 64);
                    delta = readObservationDelta(input, id, box, observation);
                }
                ProjectionReadout readout = new ProjectionReadout(
                    id, ownerName, state, dimension, originX, originY, originZ, box,
                    transform, done, total, truncated, materials, run, outcome, identity,
                    budgetEnabled, closingRecipient, closingRequestId,
                    budgetStatus, generation, scannedPrefix, expectedVolume, demandStatus, supplies, layerOrder);
                readout.withObservation(observation).withBlueprintDigest(blueprintDigest);
                if (delta != null) { readout.withObservationDelta(delta); }
                projections.add(readout);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Projection readout is invalid", invalid);
            }
        }
        boolean observationAuthorization = readFlag(input, "observation authorization flag") == 1;
        requireEof(input);
        return new View(projections, revision, observationAuthorization);
    }

    /**
     * 编码 realtime 进度载荷（<b>不含帧头</b>）。
     *
     * <p>发的是运行快照的<b>可丢帧子集</b>：<b>不含首失败</b>——首失败只走可靠通道（终态回执与视图），
     * 可丢帧的读数不承担"必须到达"的语义。丢失任何一帧都只影响读数的新鲜度，不影响正确性。</p>
     *
     * @param snapshot 运行快照
     * @return 载荷（≤ {@link #PROGRESS_PAYLOAD_MAX_BYTES} 字节）
     * @throws IOException 超界（当前字段集不会）
     */
    public static byte[] encodeProgressPayload(RunSnapshot snapshot) throws IOException {
        Objects.requireNonNull(snapshot, "snapshot");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(PROGRESS_PAYLOAD_MAX_BYTES);
        DataOutputStream output = new DataOutputStream(bytes);
        writeRunSnapshot(output, snapshot, false);
        output.flush();
        byte[] payload = bytes.toByteArray();
        if (payload.length > PROGRESS_PAYLOAD_MAX_BYTES) {
            throw new IOException("Projection progress payload is too long: " + payload.length);
        }
        return payload;
    }

    /**
     * 解码 realtime 进度载荷（<b>不含帧头</b>）。
     *
     * <p>逐字段读 + {@code requireEof}：非法长度与尾随字节因此被拒，而不是靠"长度必须等于某个值"。</p>
     *
     * @param payload 载荷
     * @return 运行快照（首失败恒为 {@link ResultDetail#none()}：它不在这个通道上）
     * @throws IOException 长度非法、字段非法或存在尾随字节
     */
    public static RunSnapshot decodeProgressPayload(byte[] payload) throws IOException {
        if (payload == null || payload.length > PROGRESS_PAYLOAD_MAX_BYTES) {
            throw new IOException("Projection progress payload is too long: "
                + (payload == null ? "null" : Integer.valueOf(payload.length)));
        }
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload));
        RunSnapshot snapshot = readRunSnapshot(input, false);
        requireEof(input);
        return snapshot;
    }

    /**
     * 编码客户端提交的蓝图字节上限意愿值。
     *
     * @param requestedMaxBytes 客户端愿意发送的字节上限
     * @return 完整帧
     * @throws IOException 写入失败（当前实现不会）
     */
    public static byte[] encodeLimitRequest(int requestedMaxBytes) throws IOException {
        return encodeLimitFrame(KIND_LIMIT_REQUEST, requestedMaxBytes);
    }

    /**
     * 编码服务端夹取后的生效上限。
     *
     * @param effectiveMaxBytes 生效字节上限
     * @return 完整帧
     * @throws IOException 写入失败（当前实现不会）
     */
    public static byte[] encodeLimitResult(int effectiveMaxBytes) throws IOException {
        return encodeLimitFrame(KIND_LIMIT_RESULT, effectiveMaxBytes);
    }

    /**
     * @param frame 上限协商请求帧
     * @return 客户端意愿值
     * @throws IOException 帧头、kind 或尾随字节不合法
     */
    public static int decodeLimitRequest(byte[] frame) throws IOException {
        return decodeLimitFrame(frame, KIND_LIMIT_REQUEST);
    }

    /**
     * @param frame 上限协商结果帧
     * @return 服务端生效值
     * @throws IOException 帧头、kind 或尾随字节不合法
     */
    public static int decodeLimitResult(byte[] frame) throws IOException {
        return decodeLimitFrame(frame, KIND_LIMIT_RESULT);
    }

    /**
     * 编码客户端能力声明（C2S）。
     *
     * <p>帧体：协议版本 int、契约版本（存在标志 + 文本；缺失原样传递，由协商拒绝而不是补默认值）、
     * 规则代 long、内容条目（计数 + 内容标识 + 能力种类表）。
     * 规则代只让服务端知道声明基于哪一代规则，不参与协议版本判定。</p>
     *
     * <p>环境事实不上线：两端当前都没有运行期来源、只能声明为未知，服务端协商也只用自己的环境；
     * 等真正有消费者时再加字段。已知环境交给本方法时拒绝编码，而不是静默丢弃。</p>
     *
     * @param manifest 本端能力清单
     * @return 完整帧
     * @throws IOException 条目数或文本长度超出上限，或清单携带了已知环境事实
     */
    public static byte[] encodeCapabilityDeclaration(CapabilityManifest manifest) throws IOException {
        Objects.requireNonNull(manifest, "manifest");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_CAPABILITY_DECLARE);
        output.writeInt(manifest.formatVersion());
        String contract = manifest.contractVersion();
        output.writeByte(contract == null ? 0 : 1);
        if (contract != null) {
            writeText(output, contract, CAPABILITY_TEXT_MAX_BYTES, "capability contract version");
        }
        if (manifest.environment().isKnown()) {
            throw new IOException("Capability declaration does not carry environment facts");
        }
        output.writeLong(manifest.rulesGeneration());
        Map<ContentId, Set<ContentId>> contents = manifest.contents();
        if (contents.size() > CAPABILITY_MAX_CONTENTS) {
            throw new IOException("Capability declaration lists too many contents: " + contents.size());
        }
        output.writeInt(contents.size());
        for (Map.Entry<ContentId, Set<ContentId>> content : contents.entrySet()) {
            writeText(output, content.getKey().toString(), CAPABILITY_TEXT_MAX_BYTES, "capability content id");
            if (content.getValue().size() > CAPABILITY_MAX_KINDS) {
                throw new IOException("Capability declaration lists too many kinds for " + content.getKey());
            }
            output.writeShort(content.getValue().size());
            for (ContentId kind : content.getValue()) {
                writeText(output, kind.toString(), CAPABILITY_TEXT_MAX_BYTES, "capability kind id");
            }
        }
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * 解码客户端能力声明；条目数超出上限、内容标识不合规范、内容或能力种类重复都拒绝整帧。
     * 环境事实不在帧内，解码结果如实为未知。
     *
     * @param frame 能力声明帧
     * @return 对端能力清单
     * @throws IOException 帧头、kind、上限、标识或尾随字节不合法
     */
    public static CapabilityManifest decodeCapabilityDeclaration(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_CAPABILITY_DECLARE);
        int formatVersion = input.readInt();
        String contract = readFlag(input, "capability contract flag") == 1
            ? readText(input, CAPABILITY_TEXT_MAX_BYTES) : null;
        long rulesGeneration = input.readLong();
        int contentCount = input.readInt();
        if (contentCount < 0 || contentCount > CAPABILITY_MAX_CONTENTS) {
            throw new IOException("Capability declaration lists an invalid content count: " + contentCount);
        }
        Map<ContentId, Set<ContentId>> contents = new LinkedHashMap<ContentId, Set<ContentId>>();
        for (int index = 0; index < contentCount; index++) {
            ContentId content = readContentId(input);
            int kindCount = input.readUnsignedShort();
            if (kindCount > CAPABILITY_MAX_KINDS) {
                throw new IOException("Capability declaration lists too many kinds for " + content);
            }
            Set<ContentId> kinds = new LinkedHashSet<ContentId>();
            for (int kind = 0; kind < kindCount; kind++) {
                ContentId declared = readContentId(input);
                if (!kinds.add(declared)) {
                    throw new IOException("Capability declaration repeats kind " + declared + " for " + content);
                }
            }
            if (contents.put(content, kinds) != null) {
                throw new IOException("Capability declaration repeats content " + content);
            }
        }
        requireEof(input);
        return CapabilityManifest.of(formatVersion, contract, rulesGeneration, EnvironmentManifest.unknown(), contents);
    }

    private static ContentId readContentId(DataInputStream input) throws IOException {
        String raw = readText(input, CAPABILITY_TEXT_MAX_BYTES);
        try {
            return ContentId.parse(raw);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Capability declaration carries an invalid content id", invalid);
        }
    }

    private static int supplyModeCode(SupplyMode mode) {
        switch (mode) {
            case NORMAL: return 0;
            case REPLENISH: return 1;
            default: throw new IllegalArgumentException("Unknown supply mode: " + mode);
        }
    }

    private static SupplyMode supplyModeOf(int code) throws IOException {
        switch (code) {
            case 0: return SupplyMode.NORMAL;
            case 1: return SupplyMode.REPLENISH;
            default: throw new IOException("Unknown supply mode code: " + code);
        }
    }

    /** 预算状态显式编码，不把枚举排列当作 wire 契约。 */
    private static int budgetStatusCode(BudgetStatus status) {
        switch (status) {
            case UNKNOWN:
                return 0;
            case PARTIAL:
                return 1;
            case VALID:
                return 2;
            case FAILED:
                return 3;
            default:
                throw new IllegalArgumentException("Unmapped budget status: " + status);
        }
    }

    private static BudgetStatus budgetStatusOf(int code) throws IOException {
        switch (code) {
            case 0:
                return BudgetStatus.UNKNOWN;
            case 1:
                return BudgetStatus.PARTIAL;
            case 2:
                return BudgetStatus.VALID;
            case 3:
                return BudgetStatus.FAILED;
            default:
                throw new IOException("Unknown budget status code: " + code);
        }
    }

    /**
     * 投影状态 → 线上码。<b>显式映射</b>，不由枚举声明顺序决定。
     *
     * @param state 状态
     * @return 线上码
     */
    public static int projectionStateCode(ProjectionState state) {
        switch (state) {
            case MARKED:
                return 0;
            case BUILDING:
                return 1;
            case COMPLETE:
                return 2;
            case SUPPLYING:
                return 5;
            case CLOSING:
                return 6;
            default:
                throw new IllegalArgumentException("Unmapped projection state: " + state);
        }
    }

    /**
     * @param code 线上码
     * @return 投影状态
     * @throws IOException 未知码
     */
    public static ProjectionState projectionStateOf(int code) throws IOException {
        switch (code) {
            case 0:
                return ProjectionState.MARKED;
            case 1:
                return ProjectionState.BUILDING;
            case 2:
                return ProjectionState.COMPLETE;
            case 5:
                return ProjectionState.SUPPLYING;
            case 6:
                return ProjectionState.CLOSING;
            default:
                throw new IOException("Unknown projection state code: " + code);
        }
    }

    /**
     * 定位载荷形态 → 线上码。
     *
     * <p><b>显式映射</b>，与结果码 / 操作码 / 投影状态码同一条原则：跨端取值不由枚举声明顺序决定
     * （在枚举中间插入一个形态会让所有旧端的解析静默错位，且错位方向取决于插入位置）。</p>
     */
    private static int detailKindCode(ResultDetail.Kind kind) {
        switch (kind) {
            case NONE:
                return 0;
            case POSITION:
                return 1;
            case FAILURE:
                return 2;
            default:
                throw new IllegalArgumentException("Unmapped receipt detail kind: " + kind);
        }
    }

    /** 首失败扩展块的状态位：带坐标 / 有期望 / 有实际 / 摘要被截断。 */
    private static final int FAILURE_FLAG_POSITIONED = 1;
    private static final int FAILURE_FLAG_EXPECTED = 2;
    private static final int FAILURE_FLAG_ACTUAL = 4;
    private static final int FAILURE_FLAG_TRUNCATED = 8;
    private static final int FAILURE_FLAG_ALL =
        FAILURE_FLAG_POSITIONED | FAILURE_FLAG_EXPECTED | FAILURE_FLAG_ACTUAL | FAILURE_FLAG_TRUNCATED;

    /** 回执携带运行身份 / 运行终态的状态位。 */
    private static final int RECEIPT_FLAG_HAS_RUN = 1;
    private static final int RECEIPT_FLAG_HAS_OUTCOME = 2;
    private static final int RECEIPT_FLAG_ALL = RECEIPT_FLAG_HAS_RUN | RECEIPT_FLAG_HAS_OUTCOME;

    /** 视图项携带在途运行快照的状态位。 */
    private static final int READOUT_FLAG_HAS_RUN = 1;
    /** 视图项携带该投影最近一次运行的终态（与在途快照互斥）。 */
    private static final int READOUT_FLAG_HAS_OUTCOME = 2;
    /** 读数读不出来时只携带身份：身份与读数可用性无关。 */
    private static final int READOUT_FLAG_HAS_IDENTITY = 4;
    // 没有 ALL 掩码：这四个取值互斥，解码侧直接判"是否等于其中之一"，
    // 而不是"有没有未知位之后再看优先顺序"——后者会让组合位被静默丢弃一个分支

    /**
     * 写运行身份。
     *
     * <p><b>为什么 {@code projectionId} 明知与外层帧重复还要再写一遍</b>：重复本身带来的分叉风险由
     * <b>解码侧的交叉校验</b>消掉（回执与视图项都比对身份的投影 id，不一致即整帧拒收），换来的是
     * "身份自描述"——读这段字节的人不必回头看外层帧属于哪个投影就能判断它属于谁。只写外层、
     * 省下这 8 字节的版本一旦被别的帧种类复用，"这条身份是谁的"就只能靠调用方上下文回答。</p>
     */
    private static void writeIdentity(DataOutputStream output, RunIdentity identity) throws IOException {
        output.writeInt(identity.getEpoch());
        output.writeLong(identity.getProjectionId());
        output.writeInt(identity.getOperation());
        output.writeLong(identity.getAttempt());
        if (identity.getOperation() == Operation.FILL.getCode()) {
            output.writeByte(supplyModeCode(identity.getSupplyMode()));
        }
    }

    private static RunIdentity readIdentity(DataInputStream input) throws IOException {
        int epoch = input.readInt();
        long projectionId = input.readLong();
        int operation = input.readInt();
        long attempt = input.readLong();
        SupplyMode mode = operation == Operation.FILL.getCode() ? supplyModeOf(input.readUnsignedByte()) : null;
        try {
            return new RunIdentity(epoch, projectionId, operation, attempt, mode);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Projection run identity is invalid", invalid);
        }
    }

    private static void writeCounters(DataOutputStream output, RunCounters counters) throws IOException {
        output.writeLong(counters.getCharged());
        output.writeLong(counters.getPlaced());
        output.writeLong(counters.getLost());
        output.writeLong(counters.getRefunded());
        output.writeLong(counters.getNetConsumed());
        output.writeLong(counters.getSupplied());
    }

    private static RunCounters readCounters(DataInputStream input) throws IOException {
        long charged = input.readLong();
        long placed = input.readLong();
        long lost = input.readLong();
        long refunded = input.readLong();
        long netConsumed = input.readLong();
        long supplied = input.readLong();
        try {
            return new RunCounters(charged, placed, lost, refunded, netConsumed, supplied);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Projection run counters are invalid", invalid);
        }
    }

    /** 写定位载荷（形态码 + 坐标 + 首失败扩展块），回执与视图项共用同一段格式。 */
    private static void writeDetailPayload(DataOutputStream output, ResultDetail detail) throws IOException {
        output.writeByte(detailKindCode(detail.getKind()));
        output.writeInt(detail.getX());
        output.writeInt(detail.getY());
        output.writeInt(detail.getZ());
        if (detail.getKind() == ResultDetail.Kind.FAILURE) {
            writeFirstFailure(output, detail);
        }
    }

    private static ResultDetail readDetailPayload(DataInputStream input) throws IOException {
        int detailKind = input.readUnsignedByte();
        int x = input.readInt();
        int y = input.readInt();
        int z = input.readInt();
        return readDetail(input, detailKind, x, y, z);
    }

    /**
     * 写运行终态。
     *
     * <p>与快照共用身份段的格式，只是把"当前进展"换成"最终结论"：终态相位、原始终态码、定位载荷
     * （含首失败扩展块）与计数。视图项因此在运行结束之后仍然答得出"哪一格、期望什么、实际什么"。</p>
     */
    private static void writeRunOutcome(DataOutputStream output, RunOutcome outcome) throws IOException {
        writeIdentity(output, outcome.getIdentity());
        output.writeByte(outcome.getPhase().getCode());
        output.writeInt(outcome.getStatus().getCode());
        writeDetailPayload(output, outcome.getDetail());
        writeCounters(output, outcome.getCounters());
        writeWarnings(output, outcome.getWarnings(), true);
    }

    private static RunOutcome readRunOutcome(DataInputStream input) throws IOException {
        RunIdentity identity = readIdentity(input);
        RunPhase phase = RunPhase.decode(input.readUnsignedByte());
        Status status = Status.fromCode(input.readInt());
        ResultDetail detail = readDetailPayload(input);
        RunCounters counters = readCounters(input);
        RunWarnings warnings = readWarnings(input, true);
        try {
            return new RunOutcome(identity, phase, status, detail, counters, warnings);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Projection run outcome is invalid", invalid);
        }
    }

    /**
     * 写次生观测通道（Q8）。
     *
     * @param withDiagnostics 是否带上限量样本与存储故障事实：可靠通道（终态回执 / 视图）带，
     *                        realtime 进度只发聚合读数（{@code skippedCount} / {@code warningCount}）
     */
    private static void writeWarnings(
        DataOutputStream output, RunWarnings warnings, boolean withDiagnostics) throws IOException {
        output.writeLong(warnings.getSkippedCount());
        output.writeLong(warnings.getWarningCount());
        if (!withDiagnostics) {
            return;
        }
        List<String> samples = warnings.getSamples();
        // 样本数由上界常量封顶，编码前再确认一次：超界是模型层缺陷，不能静默写出去
        output.writeByte(samples.size());
        for (String sample : samples) {
            writeText(output, sample, RunWarnings.MAX_SAMPLE_BYTES, "warning sample");
        }
        String storageFailure = warnings.getStorageFailure();
        output.writeByte(storageFailure == null ? 0 : 1);
        if (storageFailure != null) {
            writeText(output, storageFailure, RunWarnings.MAX_STORAGE_FAILURE_BYTES, "storage failure");
        }
    }

    private static RunWarnings readWarnings(DataInputStream input, boolean withDiagnostics)
        throws IOException {
        long skipped = input.readLong();
        long warningCount = input.readLong();
        try {
            if (!withDiagnostics) {
                return RunWarnings.of(skipped, warningCount, null, null);
            }
            int sampleCount = input.readUnsignedByte();
            if (sampleCount > RunWarnings.MAX_SAMPLES) {
                throw new IOException("Projection run warnings carry too many samples: " + sampleCount);
            }
            List<String> samples = new ArrayList<String>(sampleCount);
            for (int index = 0; index < sampleCount; index++) {
                samples.add(readText(input, RunWarnings.MAX_SAMPLE_BYTES));
            }
            int hasStorageFailure = readFlag(input, "storage failure flag");
            String storageFailure = hasStorageFailure == 1
                ? readText(input, RunWarnings.MAX_STORAGE_FAILURE_BYTES)
                : null;
            return RunWarnings.of(skipped, warningCount, samples, storageFailure);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Projection run warnings are invalid", invalid);
        }
    }

    /**
     * 写运行快照。
     *
     * @param withFirstFailure 是否带上首失败载荷：视图项带（可靠通道），realtime 进度不带
     *                         ——可丢帧的读数不承担"必须到达"的语义，首失败只走可靠通道
     */
    private static void writeObservationSummary(DataOutputStream output,
        ProjectionReadout.ObservationSummary summary) throws IOException {
        output.writeLong(summary.getTargetGeneration());
        output.writeLong(summary.getRuleGeneration());
        output.writeLong(summary.getObservationGeneration());
        output.writeLong(summary.getConnectionEpoch());
        output.writeLong(summary.getChunkEpoch());
        output.writeLong(summary.getBatch());
        output.writeLong(summary.getSatisfied());
        output.writeLong(summary.getMissing());
        output.writeLong(summary.getContentPending());
        output.writeLong(summary.getUnobserved());
        output.writeLong(summary.getUnsupported());
        output.writeLong(summary.getIgnored());
        output.writeByte(summary.isComplete() ? 1 : 0);
        writeText(output, summary.getDiagnostic(), 512, "observation diagnostic");
    }

    private static ProjectionReadout.ObservationSummary readObservationSummary(DataInputStream input)
        throws IOException {
        long targetGeneration = input.readLong();
        long ruleGeneration = input.readLong();
        long observationGeneration = input.readLong();
        long connectionEpoch = input.readLong();
        long chunkEpoch = input.readLong();
        long batch = input.readLong();
        long satisfied = input.readLong();
        long missing = input.readLong();
        long contentPending = input.readLong();
        long unobserved = input.readLong();
        long unsupported = input.readLong();
        long ignored = input.readLong();
        boolean complete = readFlag(input, "observation complete flag") == 1;
        String diagnostic = readText(input, 512);
        try {
            return new ProjectionReadout.ObservationSummary(targetGeneration, ruleGeneration,
                observationGeneration, connectionEpoch, chunkEpoch, batch, satisfied, missing,
                contentPending, unobserved, unsupported, ignored, complete, diagnostic);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Projection observation summary is invalid", invalid);
        }
    }

    private static long observationVolume(ProjectionBox box) throws IOException {
        if (box == null) { return 0L; }
        try {
            return Math.multiplyExact(Math.multiplyExact((long) box.getMaxX() - box.getMinX() + 1L,
                (long) box.getMaxY() - box.getMinY() + 1L), (long) box.getMaxZ() - box.getMinZ() + 1L);
        } catch (ArithmeticException overflow) { throw new IOException("观察范围体积溢出", overflow); }
    }

    private static void writeObservationDelta(DataOutputStream output, ProjectionReadout readout) throws IOException {
        ObservationDelta delta = readout.getObservationDelta();
        output.writeByte(delta == null ? 0 : 1);
        if (delta == null) { return; }
        if (!delta.matches(readout.getObservation()) || delta.getInvalidationSequence() < 0L) {
            throw new IOException("逐格观察页与摘要不同代或缺失失效水位");
        }
        output.writeLong(delta.getInvalidationSequence());
        output.writeByte(delta.isComplete() ? 1 : 0);
        output.writeShort(delta.getStates().size());
        long volume = observationVolume(readout.getBox());
        for (ObservationDelta.CellState cell : delta.getStates().values()) {
            if (cell.getIndex() >= volume) { throw new IOException("逐格观察索引超出投影范围"); }
            output.writeInt(cell.getIndex());
            switch (cell.getState()) {
                case SATISFIED: output.writeByte(0); break;
                case MISSING: output.writeByte(1); break;
                case CONTENT_PENDING: output.writeByte(2); break;
                case UNOBSERVED: output.writeByte(3); break;
                case UNSUPPORTED: output.writeByte(4); break;
                case IGNORED: output.writeByte(5); break;
                default: throw new IOException("未知逐格观察状态");
            }
        }
    }

    private static ObservationDelta readObservationDelta(DataInputStream input, long id, ProjectionBox box,
        ProjectionReadout.ObservationSummary summary) throws IOException {
        if (readFlag(input, "observation delta flag") == 0) { return null; }
        long sequence = input.readLong();
        if (sequence < 0L) { throw new IOException("失效水位不得为负"); }
        boolean complete = readFlag(input, "observation delta complete flag") == 1;
        int count = input.readUnsignedShort();
        if (count > ObservationDelta.MAX_STATES) { throw new IOException("逐格观察页超过协议限额"); }
        ObservationDelta.Builder builder = ObservationDelta.builder(id)
            .generation(summary.getTargetGeneration(), summary.getRuleGeneration(), summary.getObservationGeneration(),
                summary.getConnectionEpoch(), summary.getChunkEpoch(), summary.getBatch())
            .invalidationSequence(sequence).complete(complete);
        java.util.Set<Integer> seen = new java.util.HashSet<Integer>();
        long volume = observationVolume(box);
        for (int slot = 0; slot < count; slot++) {
            int index = input.readInt();
            if (index < 0 || index >= volume || !seen.add(index)) { throw new IOException("逐格观察索引重复或越界"); }
            TargetRenderState state;
            switch (input.readUnsignedByte()) {
                case 0: state = TargetRenderState.SATISFIED; break;
                case 1: state = TargetRenderState.MISSING; break;
                case 2: state = TargetRenderState.CONTENT_PENDING; break;
                case 3: state = TargetRenderState.UNOBSERVED; break;
                case 4: state = TargetRenderState.UNSUPPORTED; break;
                case 5: state = TargetRenderState.IGNORED; break;
                default: throw new IOException("未知逐格观察状态");
            }
            builder.state(index, state);
        }
        return builder.build();
    }

    private static void writeLayerOrder(DataOutputStream output, LayerOrder order) throws IOException {
        output.writeByte(order.getAxis());
        output.writeByte(order.getDirection() == LayerOrder.Direction.ASCENDING ? 0 : 1);
    }

    private static LayerOrder readLayerOrder(DataInputStream input) throws IOException {
        int axis = input.readUnsignedByte();
        int direction = readFlag(input, "layer direction");
        if (axis > 2) throw new IOException("Invalid layer axis: " + axis);
        return new LayerOrder(axis, direction == 0 ? LayerOrder.Direction.ASCENDING : LayerOrder.Direction.DESCENDING);
    }

    private static final int RUN_SNAPSHOT_EXTENSION_MARKER = 0x7F;
    private static final int RUN_SNAPSHOT_EXTENSION_VERSION = 1;

    private static void writeRunSnapshot(
        DataOutputStream output, RunSnapshot snapshot, boolean withFirstFailure) throws IOException {
        // 修订号先写：它是两条通道共用的水位，客户端在解析其余字段之前就能判断这条读数要不要采纳
        output.writeLong(snapshot.getRevision());
        writeIdentity(output, snapshot.getIdentity());
        output.writeByte(snapshot.getPhase().getCode());
        ProgressStage stage = snapshot.getStage();
        // 子相位码从 1 开始，0 专门表示"这个相位没有子相位"
        output.writeByte(stage == null ? 0 : stage.getCode());
        output.writeLong(snapshot.getSegmentIndex());
        output.writeLong(snapshot.getDone());
        output.writeLong(snapshot.getTotal());
        output.writeByte(snapshot.getWait().getCode());
        output.writeLong(snapshot.getWaitedMillis());
        writeCounters(output, snapshot.getCounters());
        writeWarnings(output, snapshot.getWarnings(), withFirstFailure);
        if (withFirstFailure) {
            writeDetailPayload(output, snapshot.getFirstFailure());
        }
        if (snapshot.hasActionCounters()) {
            BuildActionCounters actions = snapshot.getActionCounters();
            output.writeByte(RUN_SNAPSHOT_EXTENSION_MARKER);
            output.writeByte(RUN_SNAPSHOT_EXTENSION_VERSION);
            output.writeLong(actions.getSkippedAir());
            output.writeLong(actions.getSkippedMatched());
            output.writeLong(actions.getSkippedOccupied());
            output.writeLong(actions.getPlaced());
            output.writeLong(actions.getRemovedThenPlaced());
            output.writeLong(actions.getFailed());
            output.writeByte(snapshot.getSegmentPlanState().getCode());
            output.writeLong(snapshot.getSegmentPlannedActions());
            output.writeBoolean(snapshot.isSegmentActionPlanningEnabled());
        }
        output.writeBoolean(snapshot.getLayerOrder() != null);
        if (snapshot.getLayerOrder() != null) {
            writeLayerOrder(output, snapshot.getLayerOrder());
            output.writeLong(snapshot.getLayerIndex());
        }
    }

    private static RunSnapshot readRunSnapshot(DataInputStream input, boolean withFirstFailure)
        throws IOException {
        long revision = input.readLong();
        if (revision <= 0L) {
            throw new IOException("Projection run snapshot carries a non-positive observation revision");
        }
        RunIdentity identity = readIdentity(input);
        RunPhase phase = RunPhase.decode(input.readUnsignedByte());
        int stageCode = input.readUnsignedByte();
        ProgressStage stage = stageCode == 0 ? null : ProgressStage.decode(stageCode);
        long segmentIndex = input.readLong();
        long done = input.readLong();
        long total = input.readLong();
        RunWait wait = RunWait.decode(input.readUnsignedByte());
        long waitedMillis = input.readLong();
        RunCounters counters = readCounters(input);
        RunWarnings warnings = readWarnings(input, withFirstFailure);
        ResultDetail firstFailure = withFirstFailure ? readDetailPayload(input) : ResultDetail.none();
        int extensionOrLayer = input.readUnsignedByte();
        BuildActionCounters actionCounters = null;
        SegmentPlanState segmentPlanState = SegmentPlanState.UNKNOWN;
        long segmentPlannedActions = -1L;
        boolean segmentActionPlanningEnabled = false;
        int layerFlag;
        if (extensionOrLayer == RUN_SNAPSHOT_EXTENSION_MARKER) {
            int extensionVersion = input.readUnsignedByte();
            if (extensionVersion != RUN_SNAPSHOT_EXTENSION_VERSION) {
                throw new IOException("Unknown projection run snapshot extension version: " + extensionVersion);
            }
            actionCounters = new BuildActionCounters(input.readLong(), input.readLong(), input.readLong(),
                input.readLong(), input.readLong(), input.readLong());
            segmentPlanState = SegmentPlanState.decode(input.readUnsignedByte());
            segmentPlannedActions = input.readLong();
            segmentActionPlanningEnabled = input.readBoolean();
            layerFlag = readFlag(input, "layer progress");
        } else {
            layerFlag = extensionOrLayer;
            if (layerFlag != 0 && layerFlag != 1) {
                throw new IOException("Invalid layer progress flag: " + layerFlag);
            }
        }
        LayerOrder layerOrder = layerFlag == 1 ? readLayerOrder(input) : null;
        long layerIndex = layerOrder == null ? -1L : input.readLong();
        try {
            return new RunSnapshot(identity, phase, stage, segmentIndex, done, total,
                wait, waitedMillis, counters, warnings, firstFailure, revision, layerOrder, layerIndex,
                actionCounters, segmentPlanState, segmentPlannedActions, segmentActionPlanningEnabled);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Projection run snapshot is invalid", invalid);
        }
    }

    /**
     * 首失败扩展块（紧跟通用的 detailKind + 坐标之后）。
     *
     * <p>布局：{@code [uint8 flags][int32 原始码][uint8 阶段码][可选期望摘要][可选实际摘要]}。
     * 坐标复用通用写出的那 3 个 int（{@code flags} 的 position 位说明它是否有效），不写第二遍——
     * 同一事实两条真源迟早会分叉。</p>
     */
    private static void writeFirstFailure(DataOutputStream output, ResultDetail detail) throws IOException {
        FirstFailure failure = detail.getFailure();
        ExpectedActual states = failure.getExpectedActual();
        boolean hasExpected = states != null && states.getExpected() != null;
        boolean hasActual = states != null && states.getActual() != null;
        int flags = (detail.isPositioned() ? FAILURE_FLAG_POSITIONED : 0)
            | (hasExpected ? FAILURE_FLAG_EXPECTED : 0)
            | (hasActual ? FAILURE_FLAG_ACTUAL : 0)
            | (states != null && states.isTruncated() ? FAILURE_FLAG_TRUNCATED : 0);
        output.writeByte(flags);
        output.writeInt(failure.getOriginalStatus().getCode());
        output.writeByte(failure.getStage().getCode());
        if (hasExpected) {
            writeSummary(output, states.getExpected());
        }
        if (hasActual) {
            writeSummary(output, states.getActual());
        }
    }

    /**
     * @param input 帧输入流（已读完通用的坐标三连）
     * @param code  线上码
     * @param x     X
     * @param y     Y
     * @param z     Z
     * @return 终态载荷
     * @throws IOException 未知码或扩展块损坏
     */
    private static ResultDetail readDetail(DataInputStream input, int code, int x, int y, int z)
        throws IOException {
        switch (code) {
            case 0:
                return ResultDetail.none();
            case 1:
                return ResultDetail.position(x, y, z);
            case 2:
                return readFirstFailure(input, x, y, z);
            default:
                throw new IOException("Unknown projection receipt detail kind: " + code);
        }
    }

    private static ResultDetail readFirstFailure(DataInputStream input, int x, int y, int z)
        throws IOException {
        int flags = input.readUnsignedByte();
        if ((flags & ~FAILURE_FLAG_ALL) != 0) {
            throw new IOException("Projection receipt failure flags carry unknown bits: " + flags);
        }
        boolean truncated = (flags & FAILURE_FLAG_TRUNCATED) != 0;
        boolean hasExpected = (flags & FAILURE_FLAG_EXPECTED) != 0;
        boolean hasActual = (flags & FAILURE_FLAG_ACTUAL) != 0;
        if (truncated && !hasExpected && !hasActual) {
            // 截断位只在真有摘要时成立：没有摘要却说"被截断"是自相矛盾的帧
            throw new IOException("Projection receipt failure marks a truncated summary without one");
        }
        Status originalStatus = Status.fromCode(input.readInt());
        ProgressStage stage = ProgressStage.decode(input.readUnsignedByte());
        String expected = hasExpected ? readSummary(input) : null;
        String actual = hasActual ? readSummary(input) : null;
        ExpectedActual states = !hasExpected && !hasActual
            ? null : new ExpectedActual(expected, actual, truncated);
        FirstFailure failure = new FirstFailure(originalStatus, stage, states);
        return (flags & FAILURE_FLAG_POSITIONED) != 0
            ? ResultDetail.failure(failure, x, y, z)
            : ResultDetail.failure(failure);
    }

    /**
     * 摘要文本的写出侧判据。
     *
     * <p>不走通用的 {@link #writeText}：summary 是唯一由服务端拼接、又原样回显给玩家的字段，
     * 它的长度必须两侧自证——写出侧按字节上限拒绝（服务端构造时已按码点裁剪，走到这里还超限说明是
     * 拼装错误，不该静默截断），读入侧按同一常量拒绝。</p>
     */
    private static void writeSummary(DataOutputStream output, String summary) throws IOException {
        byte[] raw = summary.getBytes(UTF_8);
        if (raw.length > ExpectedActual.MAX_SUMMARY_BYTES) {
            throw new IOException("Projection failure summary is too long: " + raw.length);
        }
        output.writeShort(raw.length);
        output.write(raw);
    }

    /**
     * 摘要文本的读入侧判据：长度有界 + <b>严格 UTF-8</b>。
     *
     * <p>严格解码不是洁癖：宽容解码会把非法字节换成 U+FFFD（每个 3 字节），于是一个 512 字节的畸形帧
     * 能解出 1536 字节的字符串——读入侧的字节上限就此被绕过，而再编码时写出侧还会因此拒帧。</p>
     */
    private static String readSummary(DataInputStream input) throws IOException {
        int length = input.readUnsignedShort();
        if (length > ExpectedActual.MAX_SUMMARY_BYTES) {
            throw new IOException("Projection failure summary is too long: " + length);
        }
        byte[] raw = new byte[length];
        input.readFully(raw);
        try {
            return UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw))
                .toString();
        } catch (CharacterCodingException failure) {
            throw new IOException("Projection failure summary is not valid UTF-8", failure);
        }
    }

    private static byte[] encodeLimitFrame(int kind, int maxBlueprintBytes) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(16);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, kind);
        output.writeInt(maxBlueprintBytes);
        output.flush();
        return bytes.toByteArray();
    }

    private static int decodeLimitFrame(byte[] frame, int expectedKind) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, expectedKind);
        int value = input.readInt();
        requireEof(input);
        return value;
    }

    private static int readFlag(DataInputStream input, String what) throws IOException {
        int value = input.readUnsignedByte();
        if (value != 0 && value != 1) {
            throw new IOException("Projection " + what + " must be 0 or 1");
        }
        return value;
    }

    private static void writeText(DataOutputStream output, String text, int maxBytes, String what)
        throws IOException {
        byte[] raw = text.getBytes(UTF_8);
        if (raw.length > maxBytes) {
            throw new IOException("Projection " + what + " is too long: " + raw.length);
        }
        output.writeShort(raw.length);
        output.write(raw);
    }

    private static String readText(DataInputStream input, int maxBytes) throws IOException {
        int length = input.readUnsignedShort();
        if (length > maxBytes) {
            throw new IOException("Projection text field is too long: " + length);
        }
        byte[] raw = new byte[length];
        input.readFully(raw);
        return new String(raw, UTF_8);
    }

    private static DataInputStream input(byte[] frame) throws IOException {
        if (frame == null || frame.length < 6) {
            throw new IOException("Projection frame is shorter than its header");
        }
        return new DataInputStream(new ByteArrayInputStream(frame));
    }

    private static void writeHeader(DataOutputStream output, int kind) throws IOException {
        output.writeInt(MAGIC);
        output.writeByte(VERSION);
        output.writeByte(kind);
    }

    private static void requireHeader(DataInputStream input) throws IOException {
        if (input.readInt() != MAGIC) {
            throw new IOException("Projection frame magic does not match");
        }
        int version = input.readUnsignedByte();
        if (version != VERSION) {
            throw new IOException("Unsupported projection protocol version: " + version);
        }
    }

    private static int readKind(DataInputStream input) throws IOException {
        int kind = input.readUnsignedByte();
        if (!isKnownKind(kind)) {
            throw new IOException("Unknown projection message kind: " + kind);
        }
        return kind;
    }

    private static void requireKind(DataInputStream input, int expected) throws IOException {
        int kind = readKind(input);
        if (kind != expected) {
            throw new IOException("Projection message kind " + kind + " does not match " + expected);
        }
    }

    private static void requireEof(DataInputStream input) throws IOException {
        if (input.available() != 0) {
            throw new IOException("Projection frame carries " + input.available() + " trailing bytes");
        }
    }
}
