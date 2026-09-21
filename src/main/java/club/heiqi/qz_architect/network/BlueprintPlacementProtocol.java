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
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.placement.LayerSpan;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transfer.UploadPlan;

/**
 * 投影操作协议（承载于单条 Qz-UILib 消息内的严格二进制帧格式）。
 *
 * <p><b>整族替换（用户 2026-09-18 裁定）</b>：旧的一次性 Request / Accepted / Result / Cancel /
 * CancelRejected / PreflightDetail / Progress 定义被<b>整族推翻</b>——不保留兼容分支、不写迁移说明、
 * 不做双版本分派。原因是业务语义变了：蓝图放下不再是一次"作业"，而是创建一份<b>跨会话持久的投影</b>，
 * 之后由投影级操作（填充 / 取消投影 / 移除投影 / 再编辑 / 移动）驱动它。</p>
 *
 * <p><b>{@link #VERSION} 保持 0</b>：本仓尚未发布，未发布期间版本常量不递增（见 AGENTS.md
 * "协议版本号与发布绑定"）。用户拍板执行发布后才置 1。</p>
 *
 * <p><b>帧头</b> {@code [int32 MAGIC][uint8 VERSION][uint8 kind]} 固定 6 字节；四道校验（魔数、版本、
 * kind 白名单、尾随字节拒绝）逐条保持。kind 按语义域分段：{@code 1x} 投影指令与回执、{@code 2x} 观测、
 * {@code 4x} 协商、{@code 6x} 字节上传。</p>
 *
 * <p><b>五个操作码一次定义完整</b>（蓝图 §3.2）：即使移除投影（批 B）与再编辑/移动（批 A2）的执行体
 * 后落地，操作码本身也不再改第二遍——协议只被推翻这一次。</p>
 *
 * <p><b>进度走 realtime 通道</b>，载荷<b>不含帧头</b>（见 {@link #encodeProgressPayload}）。</p>
 */
public final class BlueprintPlacementProtocol {

    private static final int MAGIC = 0x515A504C; // 魔数 QZPL
    /** 发布前恒为 0（未发布 ⇒ 直接推翻旧定义，不递增）。 */
    private static final int VERSION = 0;

    /** C2S：创建投影（提交蓝图 → 服务端持久化标记）。 */
    public static final int KIND_PROJECTION_CREATE = 10;
    /** C2S：投影操作（填充 / 取消投影 / 移除投影 / 再编辑 / 移动）。 */
    public static final int KIND_PROJECTION_OPERATION = 11;
    /** S2C：创建或操作的唯一回执（不与观测帧混用）。 */
    public static final int KIND_PROJECTION_RECEIPT = 12;

    /** S2C：投影视图同步（列表 + 每项读数）。 */
    public static final int KIND_PROJECTION_VIEW = 21;

    /** C2S：客户端愿意发送的蓝图字节上限（帧体 = 一个有符号 int）。 */
    public static final int KIND_LIMIT_REQUEST = 41;
    /** S2C：服务端回发夹取后的生效上限（帧体 = 一个有符号 int）。 */
    public static final int KIND_LIMIT_RESULT = 42;

    /** C2S：上传一片蓝图字节（帧体 = 摘要 + 片号 + 片字节）。 */
    public static final int KIND_UPLOAD_SHARD = 61;
    /** S2C：一次上传的答复——"还缺这些片"或"别发了"（帧体 = 请求 id + 状态 + 已收位图）。 */
    public static final int KIND_UPLOAD_STATUS = 62;

    /** 蓝图内容摘要字节数（SHA-256）。{@link CreateIntent} 与 {@link ShardFrame} 都按它钉住。 */
    public static final int DIGEST_BYTES = 32;

    /**
     * 上传片数上限：按 {@link UploadPlan#SHARD_BYTES} 字节一片折算值域上限，真实片数远在其下。
     *
     * <p>它只用来挡住"用荒谬片数让接收侧预分配位图"的帧，<b>不是</b>业务限额——业务限额是
     * {@code maxQzbpBytes}。写 {@code + 1} 是因为整份字节数取到 {@code Integer.MAX_VALUE} 时有余数，
     * 那种长度恰好多出一片，按整除写会把自己声明的最大值挡在门外。</p>
     */
    public static final int MAX_UPLOAD_SHARDS = Integer.MAX_VALUE / UploadPlan.SHARD_BYTES + 1;

    /** 视图里单份投影的材料条目上限；超出即截断并置 truncated。 */
    public static final int VIEW_MAX_MATERIAL_ENTRIES = 512;
    /** 视图里单份投影的条目上限（防一次同步把客户端撑爆）。 */
    public static final int VIEW_MAX_PROJECTIONS = 256;
    /** 明细条目名的 UTF-8 字节上限。 */
    public static final int MATERIAL_NAME_MAX_BYTES = 128;
    /** 归属者显示名的 UTF-8 字节上限。 */
    public static final int OWNER_NAME_MAX_BYTES = 64;

    /** realtime 读数：投影 id、阶段、阶段已处理/总量、实际放置量、区块等待标记。 */
    public static final int PROGRESS_PAYLOAD_BYTES = 34;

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
        /** 填充建造：把材料填进虚拟容器并启动分片建造。 */
        FILL(1),
        /** 取消投影：投影消失，世界里一个方块都不动（不变量 P4）。 */
        CANCEL(2),
        /** 移除投影：投影消失，已建造的块被清掉，材料掉落返还。 */
        REMOVE(3),
        /** 再编辑：把投影取回为可编辑（移动位置；已放置的块不动）。 */
        REEDIT(4),
        /** 移动：投影与已放置的块一起移动（批 A2）。 */
        MOVE(5);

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
        BLUEPRINT_INVALID(6),
        BLUEPRINT_TOO_LARGE(7),
        MALFORMED_BLUEPRINT(8),
        /** 层规格越界（尺寸一律由服务端按自己的变换结果解析）。 */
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
        ROLLBACK_FAILED(17),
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
         * 移动的目标作用域与投影当前作用域重叠。
         *
         * <p><b>为什么重叠移动不被受理</b>：搬运是逐格进行的，重叠时"先搬哪一格"会改变结果
         *（把 A 格搬到 B 格、而 B 格还没搬走 ⇒ B 的内容被覆盖，且两格此后都只留下一份）。
         * 给不出单一正确解的操作不该被受理——玩家可以分几步移到不相交的位置。</p>
         */
        MOVE_OVERLAP(20),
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
         * 该投影已经填充建造过：不再允许再编辑或移动，只能重新投影。
         *
         * <p><b>为什么收紧</b>（用户 2026-09-20 裁定）：再编辑与移动都会把投影的参数（锚点 / 姿态 /
         * 层规格）搬到「已经写出去的块」旁边，于是世界里的已建部分与新的定义对不上——移动更会留下
         * 半搬状态（{@code MovingJob} 的单锚点表达不了）。收紧后这条路径不存在：参数只能属于还没
         * 动过世界的投影。</p>
         *
         * <p><b>判据为什么是「曾经受理过填充」</b>：不变量 P3 明确不追踪已放置块，服务端手上没有
         * 「哪些块是它放的」这份事实，唯一持久可信的记录就是受理过的填充批次，因此判据偏保守——
         * 预检期失败、零写入的投影也会被冻结。这是刻意的：宁可让玩家重新投影，也不让参数追着已建块跑。</p>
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
        private final LayerSpan layer;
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
         * @param layer     层规格；null 表示未指定（满域）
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
            LayerSpan layer,
            byte[] qzbp) {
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
            this.layer = layer;
            this.qzbp = Objects.requireNonNull(qzbp, "qzbp").clone();
        }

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

        /** @return 层规格；null 表示满域 */
        public LayerSpan getLayer() {
            return layer;
        }

        public byte[] getQzbp() {
            return qzbp.clone();
        }
    }

    /**
     * 创建投影的<b>意图</b>：放置参数齐全，但<b>不含蓝图字节</b>；字节走分片通道。
     *
     * <p><b>为什么把这两件事拆开</b>：2026-09-20 实机日志实证——整包发送 27,047,028 字节撞上 UILib 普通
     * 逻辑消息的 16 MiB 上限，提交当场失败（用户反馈"我要求的分片传输呢？怎么会一次性传这么大？"）。
     * 整包发送被推翻后，单帧大小与蓝图大小再无关系：线上创建帧恒为百字节量级，字节按
     * {@link UploadPlan#SHARD_BYTES} 一片分次送达。</p>
     *
     * <p>{@code digest} 是整份 QZBP（header + cell 字节）的 SHA-256。它承担两件事：服务端据此判断
     * "这份字节我已经有了"（命中则整份免传，直接进创建），以及收齐后校验收到的字节确实就是声明的
     * 这一份（不符即拒，见 {@code ServerUploadInbox}）。</p>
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
        private final LayerSpan layer;
        private final byte[] digest;
        private final long totalBytes;

        /**
         * @param requestId  客户端生成的请求 id（正数，只用于把回执对上是哪次创建）
         * @param dimension  目标维度
         * @param originX    完整变换后蓝图 AABB 的 min X
         * @param originY    完整变换后蓝图 AABB 的 min Y
         * @param originZ    完整变换后蓝图 AABB 的 min Z
         * @param force      是否强制覆盖非 air 位置
         * @param mode       不可表达槽的处理模式
         * @param transform  正交变换
         * @param layer      层规格；null 表示未指定（满域）
         * @param digest     整份蓝图的 SHA-256（恰 {@value #DIGEST_BYTES} 字节）
         * @param totalBytes 待送达的蓝图字节数（正数）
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
            LayerSpan layer,
            byte[] digest,
            long totalBytes) {
            if (requestId <= 0L) {
                throw new IllegalArgumentException("Create request id must be positive: " + requestId);
            }
            if (totalBytes <= 0L) {
                throw new IllegalArgumentException("Create intent byte count must be positive: " + totalBytes);
            }
            this.requestId = requestId;
            this.dimension = dimension;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.force = force;
            this.mode = Objects.requireNonNull(mode, "mode");
            this.transform = Objects.requireNonNull(transform, "transform");
            this.layer = layer;
            this.digest = requireDigest(digest);
            this.totalBytes = totalBytes;
        }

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

        /** @return 层规格；null 表示满域 */
        public LayerSpan getLayer() {
            return layer;
        }

        /** @return 整份蓝图的 SHA-256 副本 */
        public byte[] getDigest() {
            return digest.clone();
        }

        /** @return 待送达的蓝图字节数 */
        public long getTotalBytes() {
            return totalBytes;
        }

        /** @return 分片规划；片数由声明字节数推出，不单独上线（两个字段就能说两种话） */
        public UploadPlan plan() {
            return UploadPlan.of(totalBytes);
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
                requestId, dimension, originX, originY, originZ, force, mode, transform, layer, qzbp);
        }
    }

    /**
     * 一片蓝图字节（C2S）。
     *
     * <p><b>片里为什么带摘要</b>：服务端按玩家存一份进行中的上传，片里没有摘要时，玩家在中途改了
     * 蓝图重新提交，两批片会混进同一个重组缓冲——那正是"错误数据混进蓝图"的入口。带上摘要后，
     * 片自己就说明了它属于哪次上传。</p>
     */
    public static final class ShardFrame {

        private final byte[] digest;
        private final int shardIndex;
        private final byte[] payload;

        /**
         * @param digest     所属上传的整份摘要（恰 {@value #DIGEST_BYTES} 字节）
         * @param shardIndex 片号（非负；上界由上传规划定，不在这里）
         * @param payload    片字节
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
     * <p><b>已知偏差（待用户裁定）</b>：MOVE 线上仍带 {@code transform} 与 {@code layer} 两段，
     * 但服务端<b>不消费</b>它们——移动只改位置，目标姿态与层规格一律取投影当前值（见
     * {@code ServerProjectionRegistry.move}）。仓内唯一发送方恒回传视图读到的投影当前值，故当前无
     * 运行时差异；第三方客户端若指望"移动顺带换姿态"会被静默忽略，与蓝图 §3.3「拒绝必须带原因、
     * 不得静默丢弃」有张力。是否把这两个字段从 MOVE 请求移除属 wire 语义变更，按 {@code AGENTS.md}
     * 需用户确认（独立审查第 60 路 R60-O2 登记）。</p>
     */
    public static final class OperationRequest {

        private final long projectionId;
        private final Operation operation;
        private final long batchId;
        private final int originX;
        private final int originY;
        private final int originZ;
        private final OrthogonalTransform transform;
        private final LayerSpan layer;

        /**
         * @param projectionId 投影 id
         * @param operation    操作码（不得为 {@link Operation#CREATE}）
         * @param batchId      填充批次号（仅 FILL 使用，调用方必须严格递增）
         * @param originX      新锚点 X（仅 MOVE 使用）
         * @param originY      新锚点 Y（仅 MOVE 使用）
         * @param originZ      新锚点 Z（仅 MOVE 使用）
         * @param transform    姿态（仅 MOVE 分支使用；服务端已不消费，见类注释"已知偏差"）
         * @param layer        层规格（同上；null 表示满域）
         */
        public OperationRequest(
            long projectionId,
            Operation operation,
            long batchId,
            int originX,
            int originY,
            int originZ,
            OrthogonalTransform transform,
            LayerSpan layer) {
            if (projectionId <= 0L) {
                throw new IllegalArgumentException("Projection id must be positive: " + projectionId);
            }
            this.projectionId = projectionId;
            this.operation = Objects.requireNonNull(operation, "operation");
            if (operation == Operation.CREATE) {
                throw new IllegalArgumentException("CREATE is not a projection operation");
            }
            if (operation == Operation.FILL && batchId <= 0L) {
                throw new IllegalArgumentException("Fill batch id must be positive: " + batchId);
            }
            if (operation == Operation.MOVE && transform == null) {
                throw new IllegalArgumentException("Move requires the new transform");
            }
            this.batchId = batchId;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.transform = transform;
            this.layer = layer;
        }

        /** 无参操作的便捷构造。 */
        public static OperationRequest of(long projectionId, Operation operation) {
            return new OperationRequest(
                projectionId, operation, 0L, 0, 0, 0, null, null);
        }

        /**
         * 填充操作的便捷构造。
         *
         * @param batchId 批次号（同一投影内严格递增）
         */
        public static OperationRequest fill(long projectionId, long batchId) {
            return new OperationRequest(
                projectionId, Operation.FILL, batchId, 0, 0, 0, null, null);
        }

        /**
         * 移动操作的便捷构造。
         *
         * @param transform 姿态；仅随线上格式传，服务端不消费（移动只改位置，见类注释"已知偏差"）
         * @param layer     层规格；服务端同样不消费；null 表示满域
         */
        public static OperationRequest move(
            long projectionId,
            int originX,
            int originY,
            int originZ,
            OrthogonalTransform transform,
            LayerSpan layer) {
            return new OperationRequest(
                projectionId, Operation.MOVE, 0L, originX, originY, originZ, transform, layer);
        }

        public long getProjectionId() {
            return projectionId;
        }

        public Operation getOperation() {
            return operation;
        }

        public long getBatchId() {
            return batchId;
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

        public OrthogonalTransform getTransform() {
            return transform;
        }

        /** @return 层规格；null 表示满域（MOVE 场景下服务端不消费，见类注释"已知偏差"） */
        public LayerSpan getLayer() {
            return layer;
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
             * <p><b>为什么终态码不够</b>：世界已经写了一部分的失败会走回滚链，最终收口码变成
             * {@code ROLLBACK_FAILED}——玩家与运维从那一个码里读不出「最初是哪一格、因为什么判失败」。
             * 首失败因此随回执一起走，且只记第一次（后续失败、尤其回滚链上的，不覆盖它）。</p>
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

    /** 创建或操作的唯一回执。 */
    public static final class Receipt {

        private final Operation operation;
        private final Status status;
        private final long projectionId;
        private final long requestId;
        private final ResultDetail detail;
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
            this.operation = Objects.requireNonNull(operation, "operation");
            this.status = Objects.requireNonNull(status, "status");
            this.projectionId = projectionId;
            this.requestId = requestId;
            this.detail = detail == null ? ResultDetail.none() : detail;
            this.settled = settled;
        }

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
         * @param detail 定位载荷；无定位时用 {@link ResultDetail#none()}
         */
        public static Receipt settled(
            Operation operation, Status status, long projectionId, ResultDetail detail) {
            return new Receipt(operation, status, projectionId, 0L, detail, true);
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

        /** @return 是否终态答复（false = 受理答复，见 {@link #settled} 字段） */
        public boolean isSettled() {
            return settled;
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
    public static final class ProjectionReadout {

        /** 一条材料读数：注册名 + 损害值 + 是否 NBT 匹配 + 需要量 + 容器存量。 */
        public static final class MaterialLine {

            private final String name;
            private final int damage;
            private final boolean nbtMatched;
            private final long need;
            private final long have;

            /**
             * @param name       注册名
             * @param damage     损害值
             * @param nbtMatched 是否按 NBT 匹配
             * @param need       需要量
             * @param have       虚拟容器存量
             */
            public MaterialLine(String name, int damage, boolean nbtMatched, long need, long have) {
                this.name = Objects.requireNonNull(name, "name");
                this.damage = damage;
                this.nbtMatched = nbtMatched;
                this.need = need;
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

            public long getNeed() {
                return need;
            }

            public long getHave() {
                return have;
            }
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
        private final LayerSpan layer;
        private final long done;
        private final long total;
        private final boolean truncated;
        private final List<MaterialLine> materials;

        /**
         * @param box       投影在世界里的范围；null ＝ 服务端暂时算不出（不画框，读数照旧）
         * @param transform 投影当前的姿态——客户端发起「移动投影」时要原样回传（移动只改位置，
         *                  姿态与层规格保持不动），因此必须随视图暴露
         * @param layer     投影当前的层规格（同上；null ＝ 全层）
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
            LayerSpan layer,
            long done,
            long total,
            boolean truncated,
            List<MaterialLine> materials) {
            this.id = id;
            this.ownerName = Objects.requireNonNull(ownerName, "ownerName");
            this.state = Objects.requireNonNull(state, "state");
            this.dimension = dimension;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.box = box;
            this.transform = Objects.requireNonNull(transform, "transform");
            this.layer = layer;
            this.done = done;
            this.total = total;
            this.truncated = truncated;
            this.materials = Collections.unmodifiableList(new ArrayList<MaterialLine>(materials));
        }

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

        /** @return 层规格；null ＝ 全层 */
        public LayerSpan getLayer() {
            return layer;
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

        public List<MaterialLine> getMaterials() {
            return materials;
        }
    }

    /**
     * 投影视图同步：服务端权威的投影列表。
     *
     * <p>读数一律来自这里（蓝图 §5：投影是唯一真源，客户端不自行推断）。列表按投影 id 升序，
     * 天然稳定，不依赖服务端容器顺序。</p>
     */
    public static final class View {

        private final List<ProjectionReadout> projections;

        /**
         * @param projections 投影读数（调用方保证条数不超过 {@link #VIEW_MAX_PROJECTIONS}）
         */
        public View(List<ProjectionReadout> projections) {
            this.projections = Collections.unmodifiableList(new ArrayList<ProjectionReadout>(projections));
        }

        public List<ProjectionReadout> getProjections() {
            return projections;
        }
    }

    /** 阶段是观测语义，不驱动服务端事务；显式码不依赖枚举顺序。 */
    public enum ProgressStage {
        PREFLIGHT(1), SNAPSHOT(2), APPLY(3), FINALIZE(4), VERIFY(5), NOTIFY(6),
        ROLLBACK(7), ROLLBACK_FINALIZE(8), ROLLBACK_VERIFY(9), ROLLBACK_NOTIFY(10),
        REMOVE(11), MOVE(12);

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

        public boolean isPreparing() {
            return this == PREFLIGHT || this == SNAPSHOT;
        }
    }

    /** 阶段内处理读数；不能相加成总体百分比，回滚处理量也不是成功恢复量。 */
    public static final class Progress {
        private final long projectionId;
        private final ProgressStage stage;
        private final long done;
        private final long total;
        private final long placed;
        private final boolean waitingForChunks;

        /** placed 为 -1 表示执行器没有真实放置计数，不能拿扫描量或待修改量冒充。 */
        public Progress(long projectionId, ProgressStage stage, long done, long total,
            long placed, boolean waitingForChunks) {
            if (projectionId <= 0 || done < 0 || total < done || placed < -1
                || (stage != null && stage.isPreparing() && placed != 0)) {
                throw new IllegalArgumentException("Invalid projection progress counters");
            }
            this.projectionId = projectionId;
            this.stage = Objects.requireNonNull(stage, "stage");
            this.done = done;
            this.total = total;
            this.placed = placed;
            this.waitingForChunks = waitingForChunks;
        }

        public long getProjectionId() { return projectionId; }
        public ProgressStage getStage() { return stage; }
        public long getDone() { return done; }
        public long getTotal() { return total; }
        public long getPlaced() { return placed; }
        public boolean isWaitingForChunks() { return waitingForChunks; }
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
            || kind == KIND_LIMIT_REQUEST
            || kind == KIND_LIMIT_RESULT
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
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(96);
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
        writeLayer(output, intent.getLayer());
        output.write(intent.getDigest());
        output.writeLong(intent.getTotalBytes());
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
            LayerSpan layer = readLayer(input);
            byte[] digest = readDigest(input);
            long totalBytes = input.readLong();
            requireEof(input);
            return new CreateIntent(
                requestId, dimension, originX, originY, originZ, forceCode == 1, mode, transform, layer, digest,
                totalBytes);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Projection create frame carries an invalid transform, mode or layer", failure);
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
        // 片长的真源是上传规划；这里只挡住"大得不可能是一片"的帧，免得对端用一个
        // 声明长度让接收侧先分配再发现错。上界取片大小本身，语义就是"一片不可能更大"。
        if (length <= 0 || length > UploadPlan.SHARD_BYTES) {
            throw new IOException("Upload shard payload length is out of range: " + length);
        }
        if (length != input.available()) {
            throw new IOException("Upload shard payload length does not match the frame");
        }
        byte[] payload = new byte[length];
        input.readFully(payload);
        requireEof(input);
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
                output.writeLong(request.getBatchId());
                break;
            case MOVE:
                output.writeInt(request.getOriginX());
                output.writeInt(request.getOriginY());
                output.writeInt(request.getOriginZ());
                output.write(request.getTransform().toByteArray());
                writeLayer(output, request.getLayer());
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
                    long batchId = input.readLong();
                    requireEof(input);
                    return OperationRequest.fill(projectionId, batchId);
                case MOVE:
                    int originX = input.readInt();
                    int originY = input.readInt();
                    int originZ = input.readInt();
                    byte[] matrix = new byte[9];
                    input.readFully(matrix);
                    OrthogonalTransform transform = OrthogonalTransform.decode(matrix);
                    LayerSpan layer = readLayer(input);
                    requireEof(input);
                    return OperationRequest.move(projectionId, originX, originY, originZ, transform, layer);
                case CANCEL:
                case REMOVE:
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
        ResultDetail detail = receipt.getDetail();
        output.writeByte(detailKindCode(detail.getKind()));
        output.writeInt(detail.getX());
        output.writeInt(detail.getY());
        output.writeInt(detail.getZ());
        if (detail.getKind() == ResultDetail.Kind.FAILURE) {
            writeFirstFailure(output, detail);
        }
        output.writeByte(receipt.isSettled() ? 1 : 0);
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
        int detailKind = input.readUnsignedByte();
        int x = input.readInt();
        int y = input.readInt();
        int z = input.readInt();
        ResultDetail detail = readDetail(input, detailKind, x, y, z);
        boolean settled = readFlag(input, "receipt settled flag") == 1;
        requireEof(input);
        return new Receipt(operation, status, projectionId, requestId, detail, settled);
    }

    /**
     * @param view 投影视图
     * @return 完整帧
     * @throws IOException 条目数或文本超界
     */
    public static byte[] encodeView(View view) throws IOException {
        Objects.requireNonNull(view, "view");
        List<ProjectionReadout> projections = view.getProjections();
        if (projections.size() > VIEW_MAX_PROJECTIONS) {
            throw new IOException("Projection view carries too many entries: " + projections.size());
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_PROJECTION_VIEW);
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
            // 姿态与层规格：客户端发起「移动投影」时要原样回传（移动只改位置）
            output.write(readout.getTransform().toByteArray());
            writeLayer(output, readout.getLayer());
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
                output.writeLong(line.getNeed());
                output.writeLong(line.getHave());
            }
        }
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
            LayerSpan layer = readLayer(input);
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
                materials.add(new ProjectionReadout.MaterialLine(
                    readText(input, MATERIAL_NAME_MAX_BYTES),
                    input.readInt(),
                    readFlag(input, "material nbt flag") == 1,
                    input.readLong(),
                    input.readLong()));
            }
            projections.add(new ProjectionReadout(
                id, ownerName, state, dimension, originX, originY, originZ, box,
                transform, layer, done, total, truncated, materials));
        }
        requireEof(input);
        return new View(projections);
    }

    /**
     * 编码 realtime 进度载荷（<b>不含帧头</b>）。
     *
     * @param progress 进度
     * @return 固定 {@link #PROGRESS_PAYLOAD_BYTES} 字节
     * @throws IOException 编码失败（当前实现不会）
     */
    public static byte[] encodeProgressPayload(Progress progress) throws IOException {
        Objects.requireNonNull(progress, "progress");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(PROGRESS_PAYLOAD_BYTES);
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeLong(progress.getProjectionId());
        output.writeByte(progress.getStage().code);
        output.writeLong(progress.getDone());
        output.writeLong(progress.getTotal());
        output.writeLong(progress.getPlaced());
        output.writeBoolean(progress.isWaitingForChunks());
        output.flush();
        byte[] payload = bytes.toByteArray();
        if (payload.length != PROGRESS_PAYLOAD_BYTES) {
            throw new IOException("Projection progress payload must be " + PROGRESS_PAYLOAD_BYTES + " bytes");
        }
        return payload;
    }

    /**
     * 解码 realtime 进度载荷（<b>不含帧头</b>）。
     *
     * @param payload 载荷
     * @return 进度
     * @throws IOException 长度非法
     */
    public static Progress decodeProgressPayload(byte[] payload) throws IOException {
        if (payload == null || payload.length != PROGRESS_PAYLOAD_BYTES) {
            throw new IOException("Projection progress payload must be " + PROGRESS_PAYLOAD_BYTES + " bytes");
        }
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload));
        long projectionId = input.readLong();
        ProgressStage stage = ProgressStage.decode(input.readUnsignedByte());
        long done = input.readLong();
        long total = input.readLong();
        long placed = input.readLong();
        int waiting = input.readUnsignedByte();
        if (waiting > 1) throw new IOException("Invalid chunk waiting flag");
        try {
            return new Progress(projectionId, stage, done, total, placed, waiting == 1);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid projection progress", invalid);
        }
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
            case REMOVING:
                return 3;
            case MOVING:
                return 4;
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
            case 3:
                return ProjectionState.REMOVING;
            case 4:
                return ProjectionState.MOVING;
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

    private static void writeLayer(DataOutputStream output, LayerSpan layer) throws IOException {
        if (layer == null) {
            output.writeByte(0);
            output.writeByte(0);
            output.writeInt(0);
            output.writeInt(0);
            return;
        }
        output.writeByte(1);
        output.writeByte(layer.getAxis());
        output.writeInt(layer.getStart());
        output.writeInt(layer.getEnd());
    }

    private static LayerSpan readLayer(DataInputStream input) throws IOException {
        int hasLayer = input.readUnsignedByte();
        int axis = input.readUnsignedByte();
        int start = input.readInt();
        int end = input.readInt();
        if (hasLayer == 0) {
            return null;
        }
        if (hasLayer != 1) {
            throw new IOException("Projection layer flag must be 0 or 1");
        }
        return new LayerSpan(axis, start, end);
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
