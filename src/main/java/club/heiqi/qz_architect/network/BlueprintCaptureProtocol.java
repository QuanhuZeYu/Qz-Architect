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

    /** 片请求的帧魔数（"QZCS"）：与捕获请求共用端点，靠魔数分派。 */
    private static final int SHARD_MAGIC = 0x515A4353;
    /** 片请求的帧版本（用户 2026-09-19 裁定：每片一次 request/response）。 */
    private static final int SHARD_VERSION = 1;

    /** 捕获元数据帧的魔数（"QZCM"）：捕获完成后的第一响应，替代原来的整份字节。 */
    private static final int META_MAGIC = 0x515A434D;
    private static final int META_VERSION = 1;

    private BlueprintCaptureProtocol() {}

    public enum Status {
        SUCCESS,
        INVALID_REQUEST,
        OWNER_ONLY,
        WORLD_CHANGED,
        CHUNK_UNLOADED,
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
        private final int shardCount;
        private final byte[] digest;
        private final byte[] headerBytes;

        public CaptureMetadata(long requestId, int shardCount, byte[] digest, byte[] headerBytes) {
            if (requestId <= 0L) {
                throw new IllegalArgumentException("Capture metadata id must be positive");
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
            this.shardCount = shardCount;
            this.digest = digest.clone();
            this.headerBytes = headerBytes.clone();
        }

        public long getRequestId() {
            return requestId;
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
        int shardCount = input.readInt();
        byte[] digest = readBlock(input, "digest");
        byte[] headerBytes = readBlock(input, "header");
        if (input.read() != -1) {
            throw new IOException("Capture metadata has trailing bytes");
        }
        try {
            return new CaptureMetadata(requestId, shardCount, digest, headerBytes);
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

    /**
     * 片请求：{@code requestId + 片号}（"每片一次 request/response"，用户 2026-09-19 裁定）。
     *
     * <p>与捕获请求共用同一个流端点，靠帧魔数分派——这样承载通道仍是 Qz-UILib 的既有能力
     * （零跨仓改动），而片语义（{@code blueprint/transfer}）与承载解耦。</p>
     */
    public static final class ShardRequest {

        private final long requestId;
        private final int shardIndex;

        public ShardRequest(long requestId, int shardIndex) {
            if (requestId <= 0L) {
                throw new IllegalArgumentException("Shard request id must be positive");
            }
            if (shardIndex < 0) {
                throw new IllegalArgumentException("Shard index must not be negative");
            }
            this.requestId = requestId;
            this.shardIndex = shardIndex;
        }

        public long getRequestId() {
            return requestId;
        }

        public int getShardIndex() {
            return shardIndex;
        }
    }

    public static byte[] encodeShardRequest(ShardRequest request) throws IOException {
        Objects.requireNonNull(request, "request");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(SHARD_MAGIC);
        output.writeByte(SHARD_VERSION);
        output.writeLong(request.getRequestId());
        output.writeInt(request.getShardIndex());
        output.flush();
        return bytes.toByteArray();
    }

    public static ShardRequest decodeShardRequest(byte[] frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(frame));
        if (input.readInt() != SHARD_MAGIC) {
            throw new IOException("Invalid capture shard request magic");
        }
        int version = input.readUnsignedByte();
        if (version != SHARD_VERSION) {
            throw new IOException("Unsupported capture shard request version: " + version);
        }
        long requestId = input.readLong();
        int shardIndex = input.readInt();
        if (input.read() != -1) {
            throw new IOException("Capture shard request has trailing bytes");
        }
        try {
            return new ShardRequest(requestId, shardIndex);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Invalid capture shard request", failure);
        }
    }

    /** @return 该帧是否是片请求（服务端据此分派；太短或魔数不符一律 false，交给下游报错） */
    public static boolean isShardRequest(byte[] frame) {
        if (frame == null || frame.length < 4) {
            return false;
        }
        int magic = (frame[0] & 0xFF) << 24 | (frame[1] & 0xFF) << 16 | (frame[2] & 0xFF) << 8 | (frame[3] & 0xFF);
        return magic == SHARD_MAGIC;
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
