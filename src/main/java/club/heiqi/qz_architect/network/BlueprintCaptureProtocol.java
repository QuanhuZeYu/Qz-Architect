package club.heiqi.qz_architect.network;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.ContentId;

/** Strict framing for one server-authoritative blueprint capture request. */
public final class BlueprintCaptureProtocol {

    private static final int MAGIC = 0x515A4352; // QZCR

    /**
     * 捕获请求的帧版本。
     *
     * <p>2 = 请求携带放置原点（局部坐标，三个 int64）。实验阶段不背兼容包袱（本仓 AGENTS.md）：
     * 不提供 v1 解码入口，旧客户端与本版服务端配对时直接报「不支持的捕获请求版本」。</p>
     */
    private static final int VERSION = 2;

    /**
     * 捕获元数据帧的魔数（"QZCM"）：捕获完成后的第一响应，替代原来的整份字节。
     *
     * <p>版本 2（批次 148）：带上服务端生成的蓝图 id——下载改由库端点（{@code library-v1}）按 id 进行，
     * 一次性 requestId 不再是传输身份。实验阶段不背兼容包袱：不提供 v1 解码入口。</p>
     */
    private static final int META_MAGIC = 0x515A434D;
    private static final int META_VERSION = 2;

    /**
     * 供给进度载荷的字节上限（realtime 通道单帧业务负载上限 1200，留足余量）。
     *
     * <p>本载荷是<b>定长</b>的（64 + 阶段名长度），上限只用于拒绝畸形帧：不设上限的话，一个超大载荷会
     * 在 realtime 通道上被丢掉，而调用方只能看到「进度不动了」。</p>
     */
    public static final int PROGRESS_PAYLOAD_MAX_BYTES = 120;

    private BlueprintCaptureProtocol() {}

    public enum Status {
        SUCCESS,
        INVALID_REQUEST,
        OWNER_ONLY,
        WORLD_CHANGED,
        /**
         * 区块提供者不可用（<b>保留原义</b>）。
         *
         * <p>批次 157 起它<b>不再表示「区块没加载」</b>：缺区块已由区块供给层按需准备（用户 2026-09-19
         * 裁定 ①「允许生成，带进度、限额、可中断」），不再是失败。这个码如今只剩「世界的区块提供者没了」
         * 这一条防御分支——经仓内唯一实现不可达（第 77 路 F8），但端口契约必须完整。</p>
         */
        CHUNK_UNLOADED,
        /** 某个区块在 {@code chunkLoadTimeoutMillis} 内没能准备好；回执带该区块的位置。 */
        CHUNK_LOAD_TIMEOUT,
        /** 某个区块反复准备不成（生成期抛异常，或加载调用返回后仍不可读）；回执带该区块的位置。 */
        CHUNK_READ_FAILED,
        /** 本次捕获新生成的区块数超出 {@code maxGeneratedChunks}；回执带该区块的位置。 */
        CHUNK_BUDGET_EXCEEDED,
        CAPTURE_FAILED,
        NETWORK_FAILED;

        public static Status fromWire(String value) throws IOException {
            try {
                return valueOf(value);
            } catch (IllegalArgumentException | NullPointerException failure) {
                throw new IOException("Unknown capture status: " + value, failure);
            }
        }
    }

    /**
     * 终态定位载荷：告诉玩家「是哪一块出的问题」。
     *
     * <p><b>为什么在捕获协议里另立一个而不是复用放置协议的</b>：两个协议各自演进（版本、编解码、
     * 失败语义都不同），共用一个类型会造出跨协议耦合——放置协议改一次形态，捕获侧得跟着改。形态
     * 刻意与 {@code BlueprintPlacementProtocol.ResultDetail} 保持一致，读代码的人不必学两套。</p>
     */
    public static final class ResultDetail {

        /** 定位载荷形态。 */
        public enum Kind {
            NONE,
            POSITION
        }

        private static final ResultDetail NONE = new ResultDetail(Kind.NONE, 0, 0, 0);

        private final Kind kind;
        private final int x;
        private final int y;
        private final int z;

        private ResultDetail(Kind kind, int x, int y, int z) {
            this.kind = kind;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        /** @return 无定位载荷 */
        public static ResultDetail none() {
            return NONE;
        }

        /**
         * @param x 世界坐标 X
         * @param y 世界坐标 Y
         * @param z 世界坐标 Z
         * @return 位置级定位载荷
         */
        public static ResultDetail position(int x, int y, int z) {
            return new ResultDetail(Kind.POSITION, x, y, z);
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

        @Override
        public String toString() {
            return kind == Kind.POSITION ? "ResultDetail[position=" + x + "," + y + "," + z + "]" : "ResultDetail[none]";
        }
    }

    /**
     * 失败回执：状态码 + 定位载荷。
     *
     * <p>wire 形态是<b>纯文本</b>：{@code <STATUS>} 或 {@code <STATUS> <x> <y> <z>}。这是批次 157 的
     * wire 变更（用户 2026-09-19 裁定 ⑦「一起升级协议」）——状态按名字上 wire，新增成员与新增坐标段
     * 都要求双端成对升级；旧客户端遇到新状态的正文会解析失败并收成 {@code NETWORK_FAILED}，
     * 不会崩，但看不到具体原因。</p>
     */
    public static final class FailureReply {

        private final Status status;
        private final ResultDetail detail;

        public FailureReply(Status status, ResultDetail detail) {
            if (status == Status.SUCCESS) {
                throw new IllegalArgumentException("Failure reply cannot use SUCCESS");
            }
            this.status = status;
            this.detail = detail == null ? ResultDetail.none() : detail;
        }

        public Status getStatus() {
            return status;
        }

        public ResultDetail getDetail() {
            return detail;
        }

        @Override
        public String toString() {
            return "FailureReply[" + encodeFailure(status, detail) + "]";
        }
    }

    /**
     * 失败回执要用的网络错误码（客户端据此区分「服务端拒绝」与「传输失败」）。
     *
     * <p>搬进协议类而不是留在网络层：这是<b>协议面的约定</b>，而且必须逐码覆盖——漏一个新码会在回执
     * 组装时抛 {@code IllegalArgumentException}，把一次本可读懂的拒绝变成服务端内部错误
     * （第 78 路 F78-7 实测：把新码全改成 200 也是全仓零红）。</p>
     *
     * @param status 失败状态码
     * @return 网络错误码
     */
    public static int errorCode(Status status) {
        switch (status) {
            case INVALID_REQUEST:
                return 400;
            case OWNER_ONLY:
                return 403;
            case WORLD_CHANGED:
            case CHUNK_UNLOADED:
            case CHUNK_LOAD_TIMEOUT:
            case CHUNK_READ_FAILED:
            case CHUNK_BUDGET_EXCEEDED:
                return 409;
            case CAPTURE_FAILED:
            case NETWORK_FAILED:
                return 500;
            default:
                throw new IllegalArgumentException("Status is not a capture failure: " + status);
        }
    }

    /**
     * 编码失败回执正文。
     *
     * @param status 失败状态码（不得为 {@link Status#SUCCESS}）
     * @param detail 定位载荷；null 或 {@link ResultDetail#none()} 时正文只含状态名
     * @return 正文文本
     */
    public static String encodeFailure(Status status, ResultDetail detail) {
        if (status == Status.SUCCESS) {
            throw new IllegalArgumentException("Failure reply cannot use SUCCESS");
        }
        if (detail == null || detail.getKind() == ResultDetail.Kind.NONE) {
            return status.name();
        }
        return status.name() + " " + detail.getX() + " " + detail.getY() + " " + detail.getZ();
    }

    /**
     * 解析失败回执正文。
     *
     * @param body 正文（{@code <STATUS>} 或 {@code <STATUS> <x> <y> <z>}）
     * @return 解析结果
     * @throws IOException 正文为空、状态名未知、段数不是 1 或 4，或坐标不是整数
     */
    public static FailureReply decodeFailure(String body) throws IOException {
        if (body == null) {
            throw new IOException("Missing capture failure body");
        }
        String[] parts = body.trim().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) {
            throw new IOException("Empty capture failure body");
        }
        Status status = Status.fromWire(parts[0]);
        if (status == Status.SUCCESS) {
            // FailureReply 的构造器会抛 IllegalArgumentException（未检查）；本方法的契约是
            // IOException，不能让一种畸形正文以另一种异常类型逃出去（第 78 路 F78-12）
            throw new IOException("Capture failure body must not carry SUCCESS: " + body);
        }
        if (parts.length == 1) {
            return new FailureReply(status, ResultDetail.none());
        }
        if (parts.length != 4) {
            throw new IOException("Malformed capture failure body: " + body);
        }
        try {
            return new FailureReply(status, ResultDetail.position(
                Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3])));
        } catch (NumberFormatException failure) {
            throw new IOException("Malformed capture failure coordinates: " + body, failure);
        }
    }

    /**
     * 供给阶段（HUD 的「当前阶段」读数，设计稿 §七）。
     *
     * <p>阶段名<b>按名字上 wire</b>（与 {@link Status} 同款）：双端成对升级，旧客户端遇到不认识的阶段名
     * 会解析失败并丢弃该帧。观测帧可丢弃，不影响业务结论。</p>
     */
    public enum SupplyStage {

        /** 读已经生成过的地形：视距内或磁盘上已有、只差加载的区块。 */
        READING_EXISTING,

        /** 需要新生成地形：GTNH 下单区块可能数秒且级联，这是耗时最长的一档。 */
        GENERATING;

        /**
         * @param value wire 上的阶段名
         * @return 阶段
         * @throws IOException 名字未知（新增阶段的旧客户端走这条路）
         */
        public static SupplyStage fromWire(String value) throws IOException {
            try {
                return valueOf(value);
            } catch (IllegalArgumentException | NullPointerException failure) {
                throw new IOException("Unknown capture supply stage: " + value, failure);
            }
        }
    }

    /**
     * 区块供给进度（realtime 载荷，可丢弃、要新鲜度）。
     *
     * <p><b>为什么这些读数不能只靠回执</b>：用户 2026-09-19 裁定 ① 要求「允许生成，带进度、限额、
     * 可中断」，裁定 ⑤/A2 点名要「已加载 / 未加载 / 正在加载 / 总数」四项读数，A5(c) 再加「预计剩余 +
     * 当前阶段」。生成新地形是整次捕获里唯一可能长到分钟级的一步，没有屏上读数玩家只能以为卡死。</p>
     *
     * <p><b>读数语义是「单调进度」而不是「当下可用性」</b>（第 77 路 F1 的教训，设计稿 §九.6）：
     * {@code ready} 是<b>读过的</b>区块列数，不会因为列被释放而回退；作业能不能读某一列是另一回事，
     * 由 {@code ChunkSupply.Demand.conclusion()} 表达。两者合成一个字段会同时失真。</p>
     *
     * <p><b>为什么不带 failed</b>：供给层一旦判定失败，作业当场收口、HUD 随即被回执清空——这个字段
     * 永远来不及显示。失败归因走失败回执（细分状态码 + 区块位置），那是唯一会被玩家真正看到的地方。</p>
     */
    public static final class SupplyProgress {

        private final long requestId;
        private final SupplyStage stage;
        private final long total;
        private final long ready;
        private final long loading;
        private final long waiting;
        private final long generatedChunks;
        private final long cellsDone;
        private final long cellsTotal;

        /**
         * @param requestId       一次性请求 id（客户端据此丢弃上一次捕获的迟到帧）
         * @param stage           当前阶段
         * @param total           本次作业需要触碰的区块列总数
         * @param ready           已读过的区块列数（单调）
         * @param loading         已登记、正在准备的区块列数
         * @param waiting         还没轮到的区块列数
         * @param generatedChunks 本次捕获真正触发过生成的区块数
         * @param cellsDone       已编码的 CubicCell 数
         * @param cellsTotal      选区总 CubicCell 数
         */
        public SupplyProgress(
            long requestId,
            SupplyStage stage,
            long total,
            long ready,
            long loading,
            long waiting,
            long generatedChunks,
            long cellsDone,
            long cellsTotal) {
            if (stage == null) {
                throw new IllegalArgumentException("Supply progress stage must not be null");
            }
            if (total < 0L || ready < 0L || loading < 0L || waiting < 0L
                || generatedChunks < 0L || cellsDone < 0L || cellsTotal < 0L) {
                throw new IllegalArgumentException("Supply progress counters must not be negative");
            }
            this.requestId = requestId;
            this.stage = stage;
            this.total = total;
            this.ready = ready;
            this.loading = loading;
            this.waiting = waiting;
            this.generatedChunks = generatedChunks;
            this.cellsDone = cellsDone;
            this.cellsTotal = cellsTotal;
        }

        public long getRequestId() {
            return requestId;
        }

        public SupplyStage getStage() {
            return stage;
        }

        public long getTotal() {
            return total;
        }

        public long getReady() {
            return ready;
        }

        public long getLoading() {
            return loading;
        }

        public long getWaiting() {
            return waiting;
        }

        public long getGeneratedChunks() {
            return generatedChunks;
        }

        public long getCellsDone() {
            return cellsDone;
        }

        public long getCellsTotal() {
            return cellsTotal;
        }

        @Override
        public String toString() {
            return "SupplyProgress[request=" + requestId + ", stage=" + stage + ", ready=" + ready
                + ", loading=" + loading + ", waiting=" + waiting + ", total=" + total
                + ", generated=" + generatedChunks + ", cells=" + cellsDone + "/" + cellsTotal + "]";
        }
    }

    /**
     * 编码供给进度载荷（<b>不含帧头</b>；realtime 通道的帧头由 UILib 承载）。
     *
     * <p><b>契约与解码侧对称</b>：null 也抛 {@link IOException}（第 79 路 F79-6 实测：本方法原先抛未检查的
     * NPE，而 {@code decodeProgressPayload(null)} 抛 IOException——同一对入口对同一种坏输入给出两种异常
     * 类型，调用方按契约写 catch 就会漏掉一个）。</p>
     *
     * @param progress 进度
     * @return 载荷
     * @throws IOException 载荷为 null，或超过 {@link #PROGRESS_PAYLOAD_MAX_BYTES}
     */
    public static byte[] encodeProgressPayload(SupplyProgress progress) throws IOException {
        if (progress == null) {
            throw new IOException("Capture supply progress must not be null");
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(96);
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeLong(progress.getRequestId());
        writeString(output, progress.getStage().name());
        output.writeLong(progress.getTotal());
        output.writeLong(progress.getReady());
        output.writeLong(progress.getLoading());
        output.writeLong(progress.getWaiting());
        output.writeLong(progress.getGeneratedChunks());
        output.writeLong(progress.getCellsDone());
        output.writeLong(progress.getCellsTotal());
        output.flush();
        byte[] payload = bytes.toByteArray();
        if (payload.length > PROGRESS_PAYLOAD_MAX_BYTES) {
            throw new IOException("Capture supply progress payload exceeds "
                + PROGRESS_PAYLOAD_MAX_BYTES + " bytes");
        }
        return payload;
    }

    /**
     * 解码供给进度载荷。
     *
     * @param payload 载荷
     * @return 进度
     * @throws IOException 载荷过长、阶段名未知、字段截断或存在尾随字节
     */
    public static SupplyProgress decodeProgressPayload(byte[] payload) throws IOException {
        if (payload == null || payload.length > PROGRESS_PAYLOAD_MAX_BYTES) {
            throw new IOException("Capture supply progress payload exceeds "
                + PROGRESS_PAYLOAD_MAX_BYTES + " bytes");
        }
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload));
        try {
            long requestId = input.readLong();
            SupplyStage stage = SupplyStage.fromWire(readString(input));
            long total = input.readLong();
            long ready = input.readLong();
            long loading = input.readLong();
            long waiting = input.readLong();
            long generatedChunks = input.readLong();
            long cellsDone = input.readLong();
            long cellsTotal = input.readLong();
            if (input.read() != -1) {
                throw new IOException("Capture supply progress has trailing bytes");
            }
            return new SupplyProgress(
                requestId, stage, total, ready, loading, waiting, generatedChunks, cellsDone, cellsTotal);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Invalid capture supply progress", failure);
        }
    }

    public static final class Request {

        private final long requestId;
        private final int dimension;
        private final int minX;
        private final int minY;
        private final int minZ;
        private final int maxX;
        private final int maxY;
        private final int maxZ;
        private final String blueprintId;
        private final String blueprintName;
        private final long originX;
        private final long originY;
        private final long originZ;

        /**
         * 全参构造器。
         *
         * @param originX 放置原点的局部 X（落在 {@code [0, maxX - minX]} 内）
         * @param originY 放置原点的局部 Y
         * @param originZ 放置原点的局部 Z
         */
        public Request(
            long requestId,
            int dimension,
            int minX,
            int minY,
            int minZ,
            int maxX,
            int maxY,
            int maxZ,
            String blueprintId,
            String blueprintName,
            long originX,
            long originY,
            long originZ) {
            if (requestId <= 0) {
                throw new IllegalArgumentException("Capture request id must be positive");
            }
            if (minX > maxX || minY > maxY || minZ > maxZ) {
                throw new IllegalArgumentException("Capture bounds are reversed");
            }
            requireOriginWithin(originX, (long) maxX - minX + 1L, "originX");
            requireOriginWithin(originY, (long) maxY - minY + 1L, "originY");
            requireOriginWithin(originZ, (long) maxZ - minZ + 1L, "originZ");
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.requestId = requestId;
            this.dimension = dimension;
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
            this.blueprintId = ContentId.parse(requireText(blueprintId, "blueprintId")).toString();
            this.blueprintName = requireText(blueprintName, "blueprintName");
        }

        public long getRequestId() {
            return requestId;
        }

        public int getDimension() {
            return dimension;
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

        public String getBlueprintId() {
            return blueprintId;
        }

        public String getBlueprintName() {
            return blueprintName;
        }

        /** @return 放置原点的局部 X */
        public long getOriginX() {
            return originX;
        }

        /** @return 放置原点的局部 Y */
        public long getOriginY() {
            return originY;
        }

        /** @return 放置原点的局部 Z */
        public long getOriginZ() {
            return originZ;
        }
    }

    /**
     * 捕获元数据：捕获完成后的第一响应（S7-3）。
     *
     * <p>整份字节不再一次送达——客户端拿到元数据后逐片拉取、在本地组装并做整体校验。
     * 元数据携带三样客户端必需的信息：片数、整份摘要（SHA-256，组装后校验）、QZBP header 字节
     * （组装时前置，因为片载荷只承载 cell 字节）。</p>
     */
    public static final class CaptureMetadata {

        private final long requestId;
        private final String blueprintId;
        private final int shardCount;
        private final byte[] digest;
        private final byte[] headerBytes;

        public CaptureMetadata(long requestId, String blueprintId, int shardCount, byte[] digest, byte[] headerBytes) {
            if (requestId <= 0L) {
                throw new IllegalArgumentException("Capture metadata id must be positive");
            }
            if (blueprintId == null || blueprintId.isEmpty()) {
                throw new IllegalArgumentException("Capture metadata blueprint id must not be empty");
            }
            if (shardCount < 0) {
                throw new IllegalArgumentException("Shard count must not be negative");
            }
            if (digest == null || digest.length == 0) {
                throw new IllegalArgumentException("Capture metadata digest must not be empty");
            }
            if (headerBytes == null) {
                throw new IllegalArgumentException("Capture metadata header must not be null");
            }
            this.requestId = requestId;
            this.blueprintId = blueprintId;
            this.shardCount = shardCount;
            this.digest = digest.clone();
            this.headerBytes = headerBytes.clone();
        }

        public long getRequestId() {
            return requestId;
        }

        /** @return 服务端生成的稳定蓝图 id（下载与续传的会话身份） */
        public String getBlueprintId() {
            return blueprintId;
        }

        public int getShardCount() {
            return shardCount;
        }

        public byte[] getDigest() {
            return digest.clone();
        }

        public byte[] getHeaderBytes() {
            return headerBytes.clone();
        }
    }

    public static byte[] encodeMetadata(CaptureMetadata metadata) throws IOException {
        Objects.requireNonNull(metadata, "metadata");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(META_MAGIC);
        output.writeByte(META_VERSION);
        output.writeLong(metadata.getRequestId());
        writeString(output, metadata.getBlueprintId());
        output.writeInt(metadata.getShardCount());
        byte[] digest = metadata.getDigest();
        output.writeInt(digest.length);
        output.write(digest);
        byte[] headerBytes = metadata.getHeaderBytes();
        output.writeInt(headerBytes.length);
        output.write(headerBytes);
        output.flush();
        return bytes.toByteArray();
    }

    public static CaptureMetadata decodeMetadata(byte[] frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(frame));
        if (input.readInt() != META_MAGIC) {
            throw new IOException("Invalid capture metadata magic");
        }
        int version = input.readUnsignedByte();
        if (version != META_VERSION) {
            throw new IOException("Unsupported capture metadata version: " + version);
        }
        long requestId = input.readLong();
        String blueprintId = readString(input);
        int shardCount = input.readInt();
        byte[] digest = readBlock(input, "digest");
        byte[] headerBytes = readBlock(input, "header");
        if (input.read() != -1) {
            throw new IOException("Capture metadata has trailing bytes");
        }
        try {
            return new CaptureMetadata(requestId, blueprintId, shardCount, digest, headerBytes);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Invalid capture metadata", failure);
        }
    }

    private static byte[] readBlock(DataInputStream input, String what) throws IOException {
        int length = input.readInt();
        if (length <= 0 || length > input.available()) {
            throw new IOException("Capture metadata " + what + " length is invalid");
        }
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        return bytes;
    }

    public static byte[] encodeRequest(Request request) throws IOException {
        Objects.requireNonNull(request, "request");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(MAGIC);
        output.writeByte(VERSION);
        output.writeLong(request.getRequestId());
        output.writeInt(request.getDimension());
        output.writeInt(request.getMinX());
        output.writeInt(request.getMinY());
        output.writeInt(request.getMinZ());
        output.writeInt(request.getMaxX());
        output.writeInt(request.getMaxY());
        output.writeInt(request.getMaxZ());
        writeString(output, request.getBlueprintId());
        writeString(output, request.getBlueprintName());
        output.writeLong(request.getOriginX());
        output.writeLong(request.getOriginY());
        output.writeLong(request.getOriginZ());
        output.flush();
        return bytes.toByteArray();
    }

    public static Request decodeRequest(byte[] frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(frame));
        if (input.readInt() != MAGIC) {
            throw new IOException("Invalid capture request magic");
        }
        int version = input.readUnsignedByte();
        if (version != VERSION) {
            throw new IOException("Unsupported capture request version: " + version);
        }
        long requestId = input.readLong();
        int dimension = input.readInt();
        int minX = input.readInt();
        int minY = input.readInt();
        int minZ = input.readInt();
        int maxX = input.readInt();
        int maxY = input.readInt();
        int maxZ = input.readInt();
        String blueprintId = readString(input);
        String blueprintName = readString(input);
        long originX = input.readLong();
        long originY = input.readLong();
        long originZ = input.readLong();
        if (input.read() != -1) {
            throw new IOException("Capture request has trailing bytes");
        }
        try {
            return new Request(
                requestId,
                dimension,
                minX,
                minY,
                minZ,
                maxX,
                maxY,
                maxZ,
                blueprintId,
                blueprintName,
                originX,
                originY,
                originZ);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Invalid capture request", failure);
        }
    }

    private static void writeString(DataOutputStream output, String value) throws IOException {
        byte[] bytes = strictUtf8(value);
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    private static String readString(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length <= 0 || length > input.available()) {
            throw new IOException("Capture request string length is invalid");
        }
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        try {
            return StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
        } catch (CharacterCodingException failure) {
            throw new IOException("Capture request string is not strict UTF-8");
        }
    }

    private static void requireOriginWithin(long origin, long size, String label) {
        if (origin < 0 || origin >= size) {
            throw new IllegalArgumentException(label + " must be within [0, " + size + ") but was " + origin);
        }
    }

    private static String requireText(String value, String label) {
        Objects.requireNonNull(value, label);
        if (value.isEmpty()) {
            throw new IllegalArgumentException(label + " must not be empty");
        }
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isHighSurrogate(character)) {
                if (++index >= value.length() || !Character.isLowSurrogate(value.charAt(index))) {
                    throw new IllegalArgumentException(label + " is not well-formed Unicode");
                }
            } else if (Character.isLowSurrogate(character)) {
                throw new IllegalArgumentException(label + " is not well-formed Unicode");
            }
        }
        return value;
    }

    private static byte[] strictUtf8(String value) throws IOException {
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8
                .newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(java.nio.CharBuffer.wrap(value));
            byte[] bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
            return bytes;
        } catch (CharacterCodingException failure) {
            throw new IOException("Capture request string is not well-formed Unicode", failure);
        }
    }
}
