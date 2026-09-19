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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.library.BlueprintEntry;
import club.heiqi.qz_architect.blueprint.library.BlueprintMetadata;
import club.heiqi.qz_architect.blueprint.library.Visibility;

/**
 * 库端点（{@code library-v1}）的线协议：列表 / 取件 / 逐片 / 切换可见性（设计裁定 §四）。
 *
 * <p><b>为什么与捕获端点分开</b>：捕获是「提交一次生成」，库是「按 id 反复取件」。两者的会话身份不同
 * （一次性 requestId vs 稳定 id）、拒绝词表不同（作用域 / 世界变化 vs 不存在 / 越界 / 无权），把两套语义
 * 塞进一条端点只会让两边都变形。它们共用的是承载（UILib 流端点）与片格式（{@code blueprint/transfer}），
 * 不是消息族。</p>
 *
 * <p><b>分派靠帧魔数</b>：本端点只服务库请求，魔数不符即 {@code INVALID_REQUEST}（不做静默忽略）。</p>
 *
 * <p><b>编码口径</b>：与捕获协议一致——魔数 + 版本 + 严格 UTF-8 字符串 + 定长整数；解码拒绝尾随字节、
 * 未知版本、未知类型与非法取值。{@link Summary} / {@link Entry} 是 wire 侧的只读描述，不是核心域模型：
 * 客户端没有库（它只按服务端给的结果渲染与下载）。</p>
 */
public final class BlueprintLibraryProtocol {

    /** 库请求帧魔数（"QZLR"）。 */
    private static final int MAGIC = 0x515A4C52;
    private static final int VERSION = 1;

    /** 列表响应魔数（"QZLL"）。 */
    private static final int LIST_MAGIC = 0x515A4C4C;
    /** 单条目响应魔数（"QZLH"，取件与切换可见性回执共用）。 */
    private static final int ENTRY_MAGIC = 0x515A4C48;
    private static final int RESPONSE_VERSION = 1;

    /** 可见性的线表示：显式数字，不用名字（改枚举名不该改 wire）。 */
    private static final byte VISIBILITY_PRIVATE = 0;
    private static final byte VISIBILITY_PUBLIC = 1;

    private BlueprintLibraryProtocol() {}

    /**
     * 库请求的拒绝 / 成功词表。
     *
     * <p>「不存在」与「不可见」共用一个码：区分二者等于给出一个探测他人蓝图存在性的接口（权限硬语义是
     * 「不可见」）。</p>
     */
    public enum Status {
        SUCCESS,
        INVALID_REQUEST,
        /** 蓝图不存在，或对请求方不可见（两者不作区分）。 */
        NOT_FOUND,
        /** 蓝图存在且可见，但片号越界。 */
        OUT_OF_RANGE,
        /** 蓝图可见，但请求方无权切换它的公开状态。 */
        FORBIDDEN;

        public static Status fromWire(String value) throws IOException {
            try {
                return valueOf(value);
            } catch (IllegalArgumentException | NullPointerException failure) {
                throw new IOException("Unknown library status: " + value, failure);
            }
        }
    }

    /** 请求类型。 */
    public enum Kind {
        LIST,
        HEAD,
        SHARD,
        SET_VISIBILITY
    }

    /** 一次库请求（解码后的值对象）。 */
    public static final class Request {

        private final Kind kind;
        private final String blueprintId;
        private final int shardIndex;
        private final Visibility visibility;

        private Request(Kind kind, String blueprintId, int shardIndex, Visibility visibility) {
            this.kind = kind;
            this.blueprintId = blueprintId;
            this.shardIndex = shardIndex;
            this.visibility = visibility;
        }

        /** @return 列表请求（不带参数） */
        public static Request list() {
            return new Request(Kind.LIST, null, -1, null);
        }

        /** @return 取件请求（按 id 取 header 与元数据） */
        public static Request head(String blueprintId) {
            return new Request(Kind.HEAD, requireId(blueprintId), -1, null);
        }

        /** @return 逐片请求 */
        public static Request shard(String blueprintId, int shardIndex) {
            if (shardIndex < 0) {
                throw new IllegalArgumentException("Shard index must not be negative");
            }
            return new Request(Kind.SHARD, requireId(blueprintId), shardIndex, null);
        }

        /** @return 可见性切换请求 */
        public static Request setVisibility(String blueprintId, Visibility visibility) {
            Objects.requireNonNull(visibility, "visibility");
            return new Request(Kind.SET_VISIBILITY, requireId(blueprintId), -1, visibility);
        }

        public Kind kind() {
            return kind;
        }

        /** @return 蓝图 id；列表请求为 null */
        public String blueprintId() {
            return blueprintId;
        }

        /** @return 片号；非逐片请求为 -1 */
        public int shardIndex() {
            return shardIndex;
        }

        /** @return 目标可见性；非切换请求为 null */
        public Visibility visibility() {
            return visibility;
        }
    }

    /** 列表条目：元数据 + 派生量，<b>不含 header</b>（那要取件才有；列表只用于渲染）。 */
    public static final class Summary {

        private final String id;
        private final String name;
        private final String ownerId;
        private final String ownerName;
        private final long createdAt;
        private final Visibility visibility;
        private final BlueprintMetadata.Bounds bounds;
        private final int shardCount;
        private final String digest;
        private final long contentBytes;

        private Summary(String id, String name, String ownerId, String ownerName, long createdAt,
                        Visibility visibility, BlueprintMetadata.Bounds bounds, int shardCount,
                        String digest, long contentBytes) {
            this.id = id;
            this.name = name;
            this.ownerId = ownerId;
            this.ownerName = ownerName;
            this.createdAt = createdAt;
            this.visibility = visibility;
            this.bounds = bounds;
            this.shardCount = shardCount;
            this.digest = digest;
            this.contentBytes = contentBytes;
        }

        public String id() {
            return id;
        }

        public String name() {
            return name;
        }

        public String ownerId() {
            return ownerId;
        }

        public String ownerName() {
            return ownerName;
        }

        public long createdAt() {
            return createdAt;
        }

        public Visibility visibility() {
            return visibility;
        }

        public BlueprintMetadata.Bounds bounds() {
            return bounds;
        }

        public int shardCount() {
            return shardCount;
        }

        /** @return 整份摘要（十六进制小写） */
        public String digest() {
            return digest;
        }

        public long contentBytes() {
            return contentBytes;
        }
    }

    /** 取件回执：条目描述 + QZBP header 字节（客户端据此组装整份档案）。 */
    public static final class Entry {

        private final Summary summary;
        private final byte[] headerBytes;

        private Entry(Summary summary, byte[] headerBytes) {
            this.summary = summary;
            this.headerBytes = headerBytes;
        }

        public Summary summary() {
            return summary;
        }

        public byte[] headerBytes() {
            return headerBytes.clone();
        }
    }

    public static byte[] encodeRequest(Request request) throws IOException {
        Objects.requireNonNull(request, "request");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(MAGIC);
        output.writeByte(VERSION);
        switch (request.kind()) {
            case LIST:
                output.writeByte(1);
                break;
            case HEAD:
                output.writeByte(2);
                writeString(output, request.blueprintId());
                break;
            case SHARD:
                output.writeByte(3);
                writeString(output, request.blueprintId());
                output.writeInt(request.shardIndex());
                break;
            case SET_VISIBILITY:
                output.writeByte(4);
                writeString(output, request.blueprintId());
                output.writeByte(visibilityCode(request.visibility()));
                break;
            default:
                throw new IllegalStateException("Unhandled library request kind: " + request.kind());
        }
        output.flush();
        return bytes.toByteArray();
    }

    public static Request decodeRequest(byte[] frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(frame));
        if (input.readInt() != MAGIC) {
            throw new IOException("Invalid library request magic");
        }
        int version = input.readUnsignedByte();
        if (version != VERSION) {
            throw new IOException("Unsupported library request version: " + version);
        }
        int kind = input.readUnsignedByte();
        try {
            Request decoded;
            switch (kind) {
                case 1:
                    decoded = Request.list();
                    break;
                case 2:
                    decoded = Request.head(readString(input, "blueprint id"));
                    break;
                case 3:
                    decoded = Request.shard(readString(input, "blueprint id"), input.readInt());
                    break;
                case 4:
                    decoded = Request.setVisibility(
                        readString(input, "blueprint id"), visibilityOf(input.readByte()));
                    break;
                default:
                    throw new IOException("Unknown library request kind: " + kind);
            }
            if (input.read() != -1) {
                throw new IOException("Library request has trailing bytes");
            }
            return decoded;
        } catch (IllegalArgumentException failure) {
            throw new IOException("Invalid library request", failure);
        }
    }

    /** @return 该帧是否是库请求（服务端据此分派；太短或魔数不符一律 false） */
    public static boolean isLibraryRequest(byte[] frame) {
        if (frame == null || frame.length < 4) {
            return false;
        }
        int magic = (frame[0] & 0xFF) << 24 | (frame[1] & 0xFF) << 16 | (frame[2] & 0xFF) << 8 | (frame[3] & 0xFF);
        return magic == MAGIC;
    }

    /** @return 列表回执（服务端编码） */
    public static byte[] encodeList(List<BlueprintEntry> entries) throws IOException {
        Objects.requireNonNull(entries, "entries");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(LIST_MAGIC);
        output.writeByte(RESPONSE_VERSION);
        output.writeInt(entries.size());
        for (BlueprintEntry entry : entries) {
            writeSummary(output, summaryOf(entry));
        }
        output.flush();
        return bytes.toByteArray();
    }

    public static List<Summary> decodeList(byte[] frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(frame));
        if (input.readInt() != LIST_MAGIC) {
            throw new IOException("Invalid library list magic");
        }
        int version = input.readUnsignedByte();
        if (version != RESPONSE_VERSION) {
            throw new IOException("Unsupported library list version: " + version);
        }
        int count = input.readInt();
        if (count < 0) {
            throw new IOException("Library list count is negative: " + count);
        }
        List<Summary> summaries = new ArrayList<Summary>(count);
        for (int index = 0; index < count; index++) {
            summaries.add(readSummary(input));
        }
        if (input.read() != -1) {
            throw new IOException("Library list has trailing bytes");
        }
        return summaries;
    }

    /** @return 取件 / 切换可见性回执（服务端编码） */
    public static byte[] encodeEntry(BlueprintEntry entry) throws IOException {
        Objects.requireNonNull(entry, "entry");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(ENTRY_MAGIC);
        output.writeByte(RESPONSE_VERSION);
        writeSummary(output, summaryOf(entry));
        writeBlock(output, entry.headerBytes());
        output.flush();
        return bytes.toByteArray();
    }

    public static Entry decodeEntry(byte[] frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(frame));
        if (input.readInt() != ENTRY_MAGIC) {
            throw new IOException("Invalid library entry magic");
        }
        int version = input.readUnsignedByte();
        if (version != RESPONSE_VERSION) {
            throw new IOException("Unsupported library entry version: " + version);
        }
        Summary summary = readSummary(input);
        byte[] headerBytes = readBlock(input, "header");
        if (input.read() != -1) {
            throw new IOException("Library entry has trailing bytes");
        }
        return new Entry(summary, headerBytes);
    }

    /** @return HTTP 风格的状态码（承载层用它区分拒绝类别） */
    public static int errorCode(Status status) {
        switch (status) {
            case INVALID_REQUEST:
                return 400;
            case FORBIDDEN:
                return 403;
            case NOT_FOUND:
                return 404;
            case OUT_OF_RANGE:
                return 416;
            default:
                throw new IllegalArgumentException("Status is not a library failure: " + status);
        }
    }

    private static Summary summaryOf(BlueprintEntry entry) {
        BlueprintMetadata metadata = entry.metadata();
        return new Summary(
            metadata.id(),
            metadata.name(),
            metadata.ownerId(),
            metadata.ownerName(),
            metadata.createdAt(),
            metadata.visibility(),
            metadata.bounds(),
            entry.shardCount(),
            entry.digest(),
            entry.contentBytes());
    }

    private static void writeSummary(DataOutputStream output, Summary summary) throws IOException {
        writeString(output, summary.id());
        writeString(output, summary.name());
        writeString(output, summary.ownerId());
        writeString(output, summary.ownerName());
        output.writeLong(summary.createdAt());
        output.writeByte(visibilityCode(summary.visibility()));
        BlueprintMetadata.Bounds bounds = summary.bounds();
        output.writeInt(bounds.dimension());
        output.writeLong(bounds.minX());
        output.writeLong(bounds.minY());
        output.writeLong(bounds.minZ());
        output.writeLong(bounds.maxX());
        output.writeLong(bounds.maxY());
        output.writeLong(bounds.maxZ());
        output.writeLong(bounds.originX());
        output.writeLong(bounds.originY());
        output.writeLong(bounds.originZ());
        output.writeInt(summary.shardCount());
        writeString(output, summary.digest());
        output.writeLong(summary.contentBytes());
    }

    private static Summary readSummary(DataInputStream input) throws IOException {
        String id = readString(input, "blueprint id");
        String name = readString(input, "name");
        String ownerId = readString(input, "owner");
        String ownerName = readString(input, "owner name");
        long createdAt = input.readLong();
        Visibility visibility = visibilityOf(input.readByte());
        BlueprintMetadata.Bounds bounds = new BlueprintMetadata.Bounds(
            input.readInt(),
            input.readLong(), input.readLong(), input.readLong(),
            input.readLong(), input.readLong(), input.readLong(),
            input.readLong(), input.readLong(), input.readLong());
        int shardCount = input.readInt();
        if (shardCount <= 0) {
            throw new IOException("Library entry shard count must be positive: " + shardCount);
        }
        String digest = readString(input, "digest");
        long contentBytes = input.readLong();
        try {
            return new Summary(id, name, ownerId, ownerName, createdAt, visibility, bounds,
                shardCount, digest, contentBytes);
        } catch (IllegalArgumentException | NullPointerException failure) {
            throw new IOException("Invalid library entry summary", failure);
        }
    }

    private static byte visibilityCode(Visibility visibility) {
        switch (visibility) {
            case PRIVATE:
                return VISIBILITY_PRIVATE;
            case PUBLIC:
                return VISIBILITY_PUBLIC;
            default:
                throw new IllegalStateException("Unhandled visibility: " + visibility);
        }
    }

    private static Visibility visibilityOf(byte code) throws IOException {
        switch (code) {
            case VISIBILITY_PRIVATE:
                return Visibility.PRIVATE;
            case VISIBILITY_PUBLIC:
                return Visibility.PUBLIC;
            default:
                throw new IOException("Unknown visibility code: " + code);
        }
    }

    private static String requireId(String blueprintId) {
        Objects.requireNonNull(blueprintId, "blueprintId");
        if (blueprintId.isEmpty()) {
            throw new IllegalArgumentException("Blueprint id must not be empty");
        }
        return blueprintId;
    }

    private static void writeBlock(DataOutputStream output, byte[] bytes) throws IOException {
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    private static byte[] readBlock(DataInputStream input, String what) throws IOException {
        int length = input.readInt();
        if (length <= 0 || length > input.available()) {
            throw new IOException("Library " + what + " length is invalid");
        }
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        return bytes;
    }

    private static void writeString(DataOutputStream output, String value) throws IOException {
        byte[] bytes = strictUtf8(value);
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    private static String readString(DataInputStream input, String what) throws IOException {
        int length = input.readInt();
        if (length <= 0 || length > input.available()) {
            throw new IOException("Library " + what + " length is invalid");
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
            throw new IOException("Library " + what + " is not strict UTF-8");
        }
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
            throw new IOException("Library string is not well-formed Unicode", failure);
        }
    }
}
