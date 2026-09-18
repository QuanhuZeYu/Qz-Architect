package club.heiqi.qz_architect.network;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/**
 * 承载于单条 Qz-UILib 消息内的严格二进制帧格式（阶段 B 作业层协议 v2）。
 *
 * <p>帧头 {@code [int32 MAGIC][uint8 VERSION][uint8 kind]} 固定 6 字节；五道校验（魔数、版本、kind 白名单、
 * 长度匹配、尾随字节拒绝）逐条保持。kind 按语义域分段：{@code 1x} 作业、{@code 2x} 观测、{@code 3x} 控制、
 * {@code 4x} 协商。</p>
 *
 * <p>{@link #VERSION} 在发布前固定为 {@code 0}：试验阶段一律破坏式更新，不保留兼容分支、旧字段或弃用期；
 * 正式发布时一次性置 {@code 1}。</p>
 *
 * <p>{@code PROGRESS} 走 realtime 通道，载荷<b>不含帧头</b>（见 {@link #encodeProgressPayload}），长度固定
 * {@link #PROGRESS_PAYLOAD_BYTES} 字节；其余消息一律带帧头。</p>
 */
public final class BlueprintPlacementProtocol {

    private static final int MAGIC = 0x515A504C; // 魔数 QZPL

    /** 发布前恒为 0（阶段 B 裁定 P1）。 */
    private static final int VERSION = 0;

    /** C2S：提交放置作业（含可选层规格）。 */
    public static final int KIND_JOB_REQUEST = 11;

    /** S2C：受理确认（独立消息，不与终态混用）。 */
    public static final int KIND_JOB_ACCEPTED = 12;

    /** S2C：唯一终态。 */
    public static final int KIND_JOB_RESULT = 13;

    /** S2C：预检明细快照（材料 / 计数），一次性。 */
    public static final int KIND_OBSERVATION_PREFLIGHT_DETAIL = 21;

    /** C2S：请求中止。 */
    public static final int KIND_CONTROL_CANCEL = 31;

    /** S2C：中止被拒（作业继续）。 */
    public static final int KIND_CONTROL_CANCEL_REJECTED = 32;

    /** C2S：客户端愿意发送的蓝图字节上限（帧体 = 一个有符号 int）。 */
    public static final int KIND_LIMIT_REQUEST = 41;

    /** S2C：服务端回发夹取后的生效上限（帧体 = 一个有符号 int）。 */
    public static final int KIND_LIMIT_RESULT = 42;

    /** 预检明细条目上限；超出即截断并置 truncated。 */
    public static final int PREFLIGHT_DETAIL_MAX_ENTRIES = 512;

    /** 明细条目名的 UTF-8 字节上限。 */
    public static final int MATERIAL_NAME_MAX_BYTES = 128;

    /** realtime 进度载荷的固定字节数。 */
    public static final int PROGRESS_PAYLOAD_BYTES = 25;

    /** 层规格区间的 wire 上限（uint16）。 */
    private static final int LAYER_COORDINATE_MAX = 0xFFFF;

    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private BlueprintPlacementProtocol() {}

    /**
     * 终态与拒绝码表。
     *
     * <p>每个取值都必须有产生点：无产生点的码一律不保留（阶段 B 计划 v2 的 D5）。</p>
     */
    public enum Status {
        SUCCESS(0),
        OWNER_ONLY(1),
        WORLD_CHANGED(2),
        BUSY(3),
        BLUEPRINT_INVALID(4),
        BLUEPRINT_TOO_LARGE(5),
        MALFORMED_BLUEPRINT(6),
        OUT_OF_BOUNDS(7),
        CHUNK_UNLOADED(8),
        CONFLICT(9),
        UNSUPPORTED_TRANSFORM(10),
        ADVENTURE_DENIED(11),
        NOT_ENOUGH_ITEMS(12),
        NOTHING_PLACEABLE(13),
        PLACEMENT_FAILED(14),
        ROLLBACK_FAILED(15),
        CANCELLED(16),
        /**
         * 服务端存储不可用：回滚依据（溢出账本）建不出来 / 写不下去。
         *
         * <p><b>为什么需要独立码</b>：此前这种失败落在 {@link #BLUEPRINT_INVALID}，
         * 文案是"蓝图无效或超出解码预算"——玩家会以为是自己的蓝图有问题、反复缩小重试，
         * 而真因在服务端（存档目录不可写、磁盘满）。错误提示即操作指南：码错了，
         * 玩家就会朝错误方向排查。</p>
         */
        SERVER_STORAGE_UNAVAILABLE(17);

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
            throw new IOException("Unknown placement result status: " + code);
        }
    }

    /**
     * 层规格：沿一条变换后轴截取的闭区间（变换后蓝图局部坐标）。
     *
     * <p>wire 上不含尺寸——尺寸由服务端按自己的变换结果解析，客户端无法借此越界。</p>
     */
    public static final class LayerSpec {

        public static final int AXIS_X = 0;
        public static final int AXIS_Y = 1;
        public static final int AXIS_Z = 2;

        private final int axis;
        private final int start;
        private final int end;

        /**
         * @param axis  轴（0/1/2）
         * @param start 起始局部坐标（含）
         * @param end   结束局部坐标（含）
         */
        public LayerSpec(int axis, int start, int end) {
            if (axis != AXIS_X && axis != AXIS_Y && axis != AXIS_Z) {
                throw new IllegalArgumentException("Placement layer axis must be 0, 1 or 2: " + axis);
            }
            if (start < 0 || end < start || end > LAYER_COORDINATE_MAX) {
                throw new IllegalArgumentException("Placement layer range is invalid: " + start + ".." + end);
            }
            this.axis = axis;
            this.start = start;
            this.end = end;
        }

        public int getAxis() {
            return axis;
        }

        public int getStart() {
            return start;
        }

        public int getEnd() {
            return end;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof LayerSpec)) {
                return false;
            }
            LayerSpec that = (LayerSpec) other;
            return axis == that.axis && start == that.start && end == that.end;
        }

        @Override
        public int hashCode() {
            return (axis * 31 + start) * 31 + end;
        }

        @Override
        public String toString() {
            return "LayerSpec{axis=" + axis + ", range=" + start + ".." + end + "}";
        }
    }

    /** 提交作业的一次请求。 */
    public static final class Request {

        private final long requestId;
        private final int dimension;
        private final int originX;
        private final int originY;
        private final int originZ;
        private final boolean force;
        private final PlacementMode mode;
        private final OrthogonalTransform transform;
        private final LayerSpec layer;
        private final byte[] qzbp;

        /**
         * @param requestId 客户端生成的请求 id（正数）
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
        public Request(
            long requestId,
            int dimension,
            int originX,
            int originY,
            int originZ,
            boolean force,
            PlacementMode mode,
            OrthogonalTransform transform,
            LayerSpec layer,
            byte[] qzbp) {
            if (requestId <= 0) {
                throw new IllegalArgumentException("Placement request id must be positive");
            }
            Objects.requireNonNull(qzbp, "qzbp");
            if (qzbp.length == 0) {
                throw new IllegalArgumentException("Placement QZBP must not be empty");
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
            this.qzbp = qzbp.clone();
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

        /** @return 层规格；null 表示未指定（满域） */
        public LayerSpec getLayer() {
            return layer;
        }

        public byte[] getQzbp() {
            return qzbp.clone();
        }
    }

    /** 受理确认。 */
    public static final class Accepted {

        private final long requestId;

        public Accepted(long requestId) {
            if (requestId <= 0) {
                throw new IllegalArgumentException("Placement request id must be positive");
            }
            this.requestId = requestId;
        }

        public long getRequestId() {
            return requestId;
        }
    }

    /**
     * 终态定位载荷。
     *
     * <p>形态由失败类别决定：位置级给维度与坐标，终态级给阶段码（服务端 {@code Stage.wireCode()}），其余不给
     * （阶段 B 计划 v2 的 §1.5 / §3.3）。</p>
     */
    public static final class ResultDetail {

        /** 定位载荷形态。 */
        public enum Kind {
            NONE,
            POSITION,
            STAGE
        }

        private static final ResultDetail NONE = new ResultDetail(Kind.NONE, 0, 0, 0, 0, 0);

        private final Kind kind;
        private final int dimension;
        private final int x;
        private final int y;
        private final int z;
        private final int stage;

        private ResultDetail(Kind kind, int dimension, int x, int y, int z, int stage) {
            this.kind = kind;
            this.dimension = dimension;
            this.x = x;
            this.y = y;
            this.z = z;
            this.stage = stage;
        }

        /** @return 无定位载荷 */
        public static ResultDetail none() {
            return NONE;
        }

        /**
         * @param dimension 维度
         * @param x         X
         * @param y         Y
         * @param z         Z
         * @return 位置级定位载荷
         */
        public static ResultDetail position(int dimension, int x, int y, int z) {
            return new ResultDetail(Kind.POSITION, dimension, x, y, z, 0);
        }

        /**
         * @param stage 阶段码（服务端 {@code Stage.wireCode()}：显式稳定码，不再等于枚举序号）
         * @return 终态级定位载荷
         */
        public static ResultDetail stage(int stage) {
            if (stage < 0 || stage > 255) {
                throw new IllegalArgumentException("Placement stage ordinal is out of range: " + stage);
            }
            return new ResultDetail(Kind.STAGE, 0, 0, 0, 0, stage);
        }

        public Kind getKind() {
            return kind;
        }

        public int getDimension() {
            return dimension;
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

        public int getStage() {
            return stage;
        }
    }

    /** 唯一终态。 */
    public static final class Result {

        private final long requestId;
        private final Status status;
        private final long changedBlocks;
        private final ResultDetail detail;

        /**
         * @param requestId     请求 id
         * @param status        终态码
         * @param changedBlocks 需要改变的格数（SNAPSHOT 阶段判定；失败与回滚路径也回执同一个数，
         *                      不代表实际写入量）
         */
        public Result(long requestId, Status status, long changedBlocks) {
            this(requestId, status, changedBlocks, ResultDetail.none());
        }

        /**
         * @param requestId     请求 id
         * @param status        终态码
         * @param changedBlocks 需要改变的格数（SNAPSHOT 阶段判定；失败与回滚路径也回执同一个数，
         *                      不代表实际写入量）
         * @param detail        定位载荷
         */
        public Result(long requestId, Status status, long changedBlocks, ResultDetail detail) {
            if (requestId <= 0) {
                throw new IllegalArgumentException("Placement request id must be positive");
            }
            if (changedBlocks < 0) {
                throw new IllegalArgumentException("Changed block count must be non-negative");
            }
            this.requestId = requestId;
            this.status = Objects.requireNonNull(status, "status");
            this.changedBlocks = changedBlocks;
            this.detail = Objects.requireNonNull(detail, "detail");
        }

        public long getRequestId() {
            return requestId;
        }

        public Status getStatus() {
            return status;
        }

        public long getChangedBlocks() {
            return changedBlocks;
        }

        public ResultDetail getDetail() {
            return detail;
        }
    }

    /**
     * 预检明细快照（服务端权威的一次性观测帧）。
     *
     * <p>条目按需截断到 {@link #PREFLIGHT_DETAIL_MAX_ENTRIES}；截断时 {@code truncated} 为真。</p>
     */
    public static final class PreflightDetail {

        /** 一条材料需求：注册名 + 损害值 + 是否参与 NBT 匹配 + 需要量 + 已有量。 */
        public static final class Entry {

            private final String name;
            private final int damage;
            private final boolean nbtMatched;
            private final int need;
            private final int have;

            /**
             * @param name       注册名
             * @param damage     损害值
             * @param nbtMatched 是否需要 NBT 匹配
             * @param need       需要量
             * @param have       已有量
             */
            public Entry(String name, int damage, boolean nbtMatched, int need, int have) {
                Objects.requireNonNull(name, "name");
                if (name.isEmpty()) {
                    throw new IllegalArgumentException("Placement material name must not be empty");
                }
                if (need < 0 || have < 0) {
                    throw new IllegalArgumentException("Placement material counts must be non-negative");
                }
                this.name = name;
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

            public int getNeed() {
                return need;
            }

            public int getHave() {
                return have;
            }
        }

        private final long requestId;
        private final int actionableSlots;
        private final int unsupportedSkipped;
        private final boolean truncated;
        private final List<Entry> entries;

        /**
         * @param requestId          请求 id
         * @param actionableSlots    需要写的位置数
         * @param unsupportedSkipped 被跳过的不可表达槽数
         * @param truncated          条目是否被截断
         * @param entries            材料条目
         */
        public PreflightDetail(
            long requestId,
            int actionableSlots,
            int unsupportedSkipped,
            boolean truncated,
            List<Entry> entries) {
            if (requestId <= 0) {
                throw new IllegalArgumentException("Placement request id must be positive");
            }
            if (actionableSlots < 0 || unsupportedSkipped < 0) {
                throw new IllegalArgumentException("Placement preflight counters must be non-negative");
            }
            Objects.requireNonNull(entries, "entries");
            if (entries.size() > PREFLIGHT_DETAIL_MAX_ENTRIES) {
                throw new IllegalArgumentException(
                    "Placement preflight detail exceeds " + PREFLIGHT_DETAIL_MAX_ENTRIES + " entries");
            }
            this.requestId = requestId;
            this.actionableSlots = actionableSlots;
            this.unsupportedSkipped = unsupportedSkipped;
            this.truncated = truncated;
            this.entries = Collections.unmodifiableList(new ArrayList<Entry>(entries));
        }

        public long getRequestId() {
            return requestId;
        }

        public int getActionableSlots() {
            return actionableSlots;
        }

        public int getUnsupportedSkipped() {
            return unsupportedSkipped;
        }

        public boolean isTruncated() {
            return truncated;
        }

        public List<Entry> getEntries() {
            return entries;
        }
    }

    /** 阶段内进度（realtime 载荷，无帧头）。 */
    public static final class Progress {

        private final long requestId;
        private final int stage;
        private final long done;
        private final long total;

        /**
         * @param requestId 请求 id
         * @param stage     阶段码（服务端 {@code Stage.wireCode()}：显式稳定码）
         * @param done      已完成步数
         * @param total     总步数
         */
        public Progress(long requestId, int stage, long done, long total) {
            if (requestId <= 0) {
                throw new IllegalArgumentException("Placement request id must be positive");
            }
            if (stage < 0 || stage > 255) {
                throw new IllegalArgumentException("Placement stage ordinal is out of range: " + stage);
            }
            if (done < 0L || total < 0L) {
                throw new IllegalArgumentException("Placement progress counters must be non-negative");
            }
            this.requestId = requestId;
            this.stage = stage;
            this.done = done;
            this.total = total;
        }

        public long getRequestId() {
            return requestId;
        }

        public int getStage() {
            return stage;
        }

        public long getDone() {
            return done;
        }

        public long getTotal() {
            return total;
        }
    }

    /** 中止请求。 */
    public static final class Cancel {

        private final long requestId;

        public Cancel(long requestId) {
            if (requestId <= 0) {
                throw new IllegalArgumentException("Placement request id must be positive");
            }
            this.requestId = requestId;
        }

        public long getRequestId() {
            return requestId;
        }
    }

    /** 中止被拒（作业继续）。 */
    public static final class CancelRejected {

        private final long requestId;
        private final int reason;

        /**
         * @param requestId 请求 id
         * @param reason    拒绝原因（见 PlacementCancelPolicy）
         */
        public CancelRejected(long requestId, int reason) {
            if (requestId <= 0) {
                throw new IllegalArgumentException("Placement request id must be positive");
            }
            if (reason <= 0 || reason > 255) {
                throw new IllegalArgumentException("Placement cancel rejection reason is out of range: " + reason);
            }
            this.requestId = requestId;
            this.reason = reason;
        }

        public long getRequestId() {
            return requestId;
        }

        public int getReason() {
            return reason;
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
     * @param request 提交请求
     * @return 完整帧
     * @throws IOException 编码失败（当前实现不会）
     */
    public static byte[] encodeRequest(Request request) throws IOException {
        Objects.requireNonNull(request, "request");
        byte[] qzbp = request.getQzbp();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(qzbp.length + 32);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_JOB_REQUEST);
        output.writeLong(request.getRequestId());
        output.writeInt(request.getDimension());
        output.writeInt(request.getOriginX());
        output.writeInt(request.getOriginY());
        output.writeInt(request.getOriginZ());
        output.writeByte(request.isForce() ? 1 : 0);
        output.writeByte(request.getMode().getCode());
        output.write(request.getTransform().toByteArray());
        LayerSpec layer = request.getLayer();
        if (layer == null) {
            output.writeByte(0);
        } else {
            output.writeByte(1);
            output.writeByte(layer.getAxis());
            output.writeShort(layer.getStart());
            output.writeShort(layer.getEnd());
        }
        output.writeInt(qzbp.length);
        output.write(qzbp);
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * @param frame 完整帧
     * @return 提交请求
     * @throws IOException 帧损坏
     */
    public static Request decodeRequest(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_JOB_REQUEST);
        long requestId = input.readLong();
        int dimension = input.readInt();
        int originX = input.readInt();
        int originY = input.readInt();
        int originZ = input.readInt();
        int forceCode = input.readUnsignedByte();
        if (forceCode != 0 && forceCode != 1) {
            throw new IOException("Placement force flag must be 0 or 1");
        }
        PlacementMode mode;
        OrthogonalTransform transform;
        LayerSpec layer = null;
        try {
            mode = PlacementMode.fromCode(input.readUnsignedByte());
            byte[] matrix = new byte[9];
            input.readFully(matrix);
            transform = OrthogonalTransform.decode(matrix);
            int hasLayer = input.readUnsignedByte();
            if (hasLayer == 1) {
                layer = new LayerSpec(input.readUnsignedByte(), input.readUnsignedShort(), input.readUnsignedShort());
            } else if (hasLayer != 0) {
                throw new IOException("Placement layer flag must be 0 or 1");
            }
        } catch (IllegalArgumentException exception) {
            throw new IOException("Placement transform, mode or layer is invalid", exception);
        }
        int qzbpLength = input.readInt();
        if (qzbpLength <= 0 || qzbpLength != input.available()) {
            throw new IOException("Placement QZBP byte length does not match the request frame");
        }
        byte[] qzbp = new byte[qzbpLength];
        input.readFully(qzbp);
        requireEof(input);
        try {
            return new Request(
                requestId, dimension, originX, originY, originZ, forceCode == 1, mode, transform, layer, qzbp);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid placement request", exception);
        }
    }

    /**
     * @param accepted 受理确认
     * @return 完整帧
     * @throws IOException 编码失败（当前实现不会）
     */
    public static byte[] encodeAccepted(Accepted accepted) throws IOException {
        Objects.requireNonNull(accepted, "accepted");
        return encodeRequestIdFrame(KIND_JOB_ACCEPTED, accepted.getRequestId());
    }

    /**
     * @param frame 完整帧
     * @return 受理确认
     * @throws IOException 帧损坏
     */
    public static Accepted decodeAccepted(byte[] frame) throws IOException {
        return new Accepted(decodeRequestIdFrame(frame, KIND_JOB_ACCEPTED));
    }

    /**
     * @param cancel 中止请求
     * @return 完整帧
     * @throws IOException 编码失败（当前实现不会）
     */
    public static byte[] encodeCancel(Cancel cancel) throws IOException {
        Objects.requireNonNull(cancel, "cancel");
        return encodeRequestIdFrame(KIND_CONTROL_CANCEL, cancel.getRequestId());
    }

    /**
     * @param frame 完整帧
     * @return 中止请求
     * @throws IOException 帧损坏
     */
    public static Cancel decodeCancel(byte[] frame) throws IOException {
        return new Cancel(decodeRequestIdFrame(frame, KIND_CONTROL_CANCEL));
    }

    /**
     * @param rejected 中止被拒
     * @return 完整帧
     * @throws IOException 编码失败（当前实现不会）
     */
    public static byte[] encodeCancelRejected(CancelRejected rejected) throws IOException {
        Objects.requireNonNull(rejected, "rejected");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(15);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_CONTROL_CANCEL_REJECTED);
        output.writeLong(rejected.getRequestId());
        output.writeByte(rejected.getReason());
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * @param frame 完整帧
     * @return 中止被拒
     * @throws IOException 帧损坏
     */
    public static CancelRejected decodeCancelRejected(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_CONTROL_CANCEL_REJECTED);
        long requestId = input.readLong();
        int reason = input.readUnsignedByte();
        requireEof(input);
        try {
            return new CancelRejected(requestId, reason);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid placement cancel rejection", exception);
        }
    }

    /**
     * @param result 终态
     * @return 完整帧
     * @throws IOException 编码失败（当前实现不会）
     */
    public static byte[] encodeResult(Result result) throws IOException {
        Objects.requireNonNull(result, "result");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(32);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_JOB_RESULT);
        output.writeLong(result.getRequestId());
        output.writeByte(result.getStatus().getCode());
        output.writeLong(result.getChangedBlocks());
        ResultDetail detail = result.getDetail();
        output.writeByte(detail.getKind().ordinal());
        if (detail.getKind() == ResultDetail.Kind.POSITION) {
            output.writeInt(detail.getDimension());
            output.writeInt(detail.getX());
            output.writeInt(detail.getY());
            output.writeInt(detail.getZ());
        } else if (detail.getKind() == ResultDetail.Kind.STAGE) {
            output.writeByte(detail.getStage());
        }
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * @param frame 完整帧
     * @return 终态
     * @throws IOException 帧损坏
     */
    public static Result decodeResult(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_JOB_RESULT);
        long requestId = input.readLong();
        Status status = Status.fromCode(input.readUnsignedByte());
        long changedBlocks = input.readLong();
        ResultDetail detail;
        int detailKind = input.readUnsignedByte();
        if (detailKind == ResultDetail.Kind.NONE.ordinal()) {
            detail = ResultDetail.none();
        } else if (detailKind == ResultDetail.Kind.POSITION.ordinal()) {
            detail = ResultDetail.position(input.readInt(), input.readInt(), input.readInt(), input.readInt());
        } else if (detailKind == ResultDetail.Kind.STAGE.ordinal()) {
            detail = ResultDetail.stage(input.readUnsignedByte());
        } else {
            throw new IOException("Unknown placement result detail kind: " + detailKind);
        }
        requireEof(input);
        try {
            return new Result(requestId, status, changedBlocks, detail);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid placement result", exception);
        }
    }

    /**
     * @param detail 预检明细
     * @return 完整帧
     * @throws IOException 条目名超长或编码失败
     */
    public static byte[] encodePreflightDetail(PreflightDetail detail) throws IOException {
        Objects.requireNonNull(detail, "detail");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(64 + detail.getEntries().size() * 32);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_OBSERVATION_PREFLIGHT_DETAIL);
        output.writeLong(detail.getRequestId());
        output.writeInt(detail.getActionableSlots());
        output.writeInt(detail.getUnsupportedSkipped());
        output.writeByte(detail.isTruncated() ? 1 : 0);
        output.writeShort(detail.getEntries().size());
        for (PreflightDetail.Entry entry : detail.getEntries()) {
            byte[] name = entry.getName().getBytes(UTF_8);
            if (name.length > MATERIAL_NAME_MAX_BYTES) {
                throw new IOException("Placement material name exceeds " + MATERIAL_NAME_MAX_BYTES + " bytes");
            }
            output.writeShort(name.length);
            output.write(name);
            output.writeInt(entry.getDamage());
            output.writeByte(entry.isNbtMatched() ? 1 : 0);
            output.writeInt(entry.getNeed());
            output.writeInt(entry.getHave());
        }
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * @param frame 完整帧
     * @return 预检明细
     * @throws IOException 帧损坏
     */
    public static PreflightDetail decodePreflightDetail(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_OBSERVATION_PREFLIGHT_DETAIL);
        long requestId = input.readLong();
        int actionableSlots = input.readInt();
        int unsupportedSkipped = input.readInt();
        int truncatedCode = input.readUnsignedByte();
        if (truncatedCode != 0 && truncatedCode != 1) {
            throw new IOException("Placement preflight truncated flag must be 0 or 1");
        }
        int itemCount = input.readUnsignedShort();
        if (itemCount > PREFLIGHT_DETAIL_MAX_ENTRIES) {
            throw new IOException("Placement preflight detail exceeds " + PREFLIGHT_DETAIL_MAX_ENTRIES + " entries");
        }
        List<PreflightDetail.Entry> entries = new ArrayList<PreflightDetail.Entry>(itemCount);
        for (int index = 0; index < itemCount; index++) {
            int nameLength = input.readUnsignedShort();
            if (nameLength <= 0 || nameLength > MATERIAL_NAME_MAX_BYTES) {
                throw new IOException("Placement material name length is invalid: " + nameLength);
            }
            byte[] name = new byte[nameLength];
            input.readFully(name);
            int damage = input.readInt();
            int nbtCode = input.readUnsignedByte();
            if (nbtCode != 0 && nbtCode != 1) {
                throw new IOException("Placement material NBT flag must be 0 or 1");
            }
            entries.add(new PreflightDetail.Entry(
                new String(name, UTF_8), damage, nbtCode == 1, input.readInt(), input.readInt()));
        }
        requireEof(input);
        try {
            return new PreflightDetail(
                requestId, actionableSlots, unsupportedSkipped, truncatedCode == 1, entries);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid placement preflight detail", exception);
        }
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
        output.writeLong(progress.getRequestId());
        output.writeByte(progress.getStage());
        output.writeLong(progress.getDone());
        output.writeLong(progress.getTotal());
        output.flush();
        return bytes.toByteArray();
    }

    /**
     * 解码 realtime 进度载荷（<b>不含帧头</b>）。
     *
     * @param payload 载荷
     * @return 进度
     * @throws IOException 长度或内容非法
     */
    public static Progress decodeProgressPayload(byte[] payload) throws IOException {
        Objects.requireNonNull(payload, "payload");
        if (payload.length != PROGRESS_PAYLOAD_BYTES) {
            throw new IOException("Placement progress payload must be " + PROGRESS_PAYLOAD_BYTES + " bytes");
        }
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload));
        try {
            return new Progress(input.readLong(), input.readUnsignedByte(), input.readLong(), input.readLong());
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid placement progress payload", exception);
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

    private static byte[] encodeRequestIdFrame(int kind, long requestId) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(14);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, kind);
        output.writeLong(requestId);
        output.flush();
        return bytes.toByteArray();
    }

    private static long decodeRequestIdFrame(byte[] frame, int expectedKind) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, expectedKind);
        long requestId = input.readLong();
        requireEof(input);
        return requestId;
    }

    private static byte[] encodeLimitFrame(int kind, int maxBlueprintBytes) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(10);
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

    private static DataInputStream input(byte[] frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        if (frame.length < 6) {
            throw new IOException("Placement frame is truncated");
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
            throw new IOException("Invalid placement protocol magic");
        }
        int version = input.readUnsignedByte();
        if (version != VERSION) {
            throw new IOException("Unsupported placement protocol version: " + version);
        }
    }

    private static int readKind(DataInputStream input) throws IOException {
        int kind = input.readUnsignedByte();
        if (kind != KIND_JOB_REQUEST && kind != KIND_JOB_ACCEPTED && kind != KIND_JOB_RESULT
            && kind != KIND_OBSERVATION_PREFLIGHT_DETAIL && kind != KIND_CONTROL_CANCEL
            && kind != KIND_CONTROL_CANCEL_REJECTED && kind != KIND_LIMIT_REQUEST
            && kind != KIND_LIMIT_RESULT) {
            throw new IOException("Unknown placement message kind: " + kind);
        }
        return kind;
    }

    private static void requireKind(DataInputStream input, int expected) throws IOException {
        int actual = readKind(input);
        if (actual != expected) {
            throw new IOException("Unexpected placement message kind: " + actual);
        }
    }

    private static void requireEof(DataInputStream input) throws IOException {
        if (input.read() != -1) {
            throw new IOException("Placement protocol frame has trailing bytes");
        }
    }
}
