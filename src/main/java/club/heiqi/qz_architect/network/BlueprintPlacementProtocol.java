package club.heiqi.qz_architect.network;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 承载于单条 Qz-UILib 普通频道消息内的严格二进制帧格式。 */
public final class BlueprintPlacementProtocol {

    private static final int MAGIC = 0x515A504C; // 魔数 QZPL
    private static final int VERSION = 2;
    public static final int KIND_REQUEST = 1;
    public static final int KIND_RESULT = 2;
    private BlueprintPlacementProtocol() {}

    public enum Status {
        ACCEPTED(0),
        SUCCESS(1),
        INVALID_REQUEST(2),
        OWNER_ONLY(3),
        CREATIVE_REQUIRED(4),
        WORLD_CHANGED(5),
        BUSY(6),
        BLUEPRINT_INVALID(7),
        UNSUPPORTED_BLOCK(8),
        OUT_OF_BOUNDS(9),
        CHUNK_UNLOADED(10),
        CONFLICT(11),
        PLACEMENT_FAILED(12),
        ROLLBACK_FAILED(13),
        UNSUPPORTED_TRANSFORM(14),
        NOTHING_PLACEABLE(15),
        NOT_ENOUGH_ITEMS(16),
        ADVENTURE_DENIED(17),
        BLUEPRINT_TOO_LARGE(18),
        MALFORMED_BLUEPRINT(19);

        private final int code;

        Status(int code) {
            this.code = code;
        }

        public int getCode() {
            return code;
        }

        public static Status fromCode(int code) throws IOException {
            for (Status status : values()) {
                if (status.code == code) {
                    return status;
                }
            }
            throw new IOException("Unknown placement result status: " + code);
        }
    }

    public static final class Request {

        private final long requestId;
        private final int dimension;
        private final int originX;
        private final int originY;
        private final int originZ;
        private final boolean force;
        private final PlacementMode mode;
        private final OrthogonalTransform transform;
        private final byte[] qzbp;

        public Request(
            long requestId,
            int dimension,
            int originX,
            int originY,
            int originZ,
            boolean force,
            PlacementMode mode,
            OrthogonalTransform transform,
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

        public byte[] getQzbp() {
            return qzbp.clone();
        }
    }

    public static final class Result {

        private final long requestId;
        private final Status status;
        private final long changedBlocks;

        public Result(long requestId, Status status, long changedBlocks) {
            if (requestId <= 0) {
                throw new IllegalArgumentException("Placement request id must be positive");
            }
            if (changedBlocks < 0) {
                throw new IllegalArgumentException("Changed block count must be non-negative");
            }
            this.requestId = requestId;
            this.status = Objects.requireNonNull(status, "status");
            this.changedBlocks = changedBlocks;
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
    }

    public static int messageKind(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        return readKind(input);
    }

    public static byte[] encodeRequest(Request request) throws IOException {
        Objects.requireNonNull(request, "request");
        byte[] qzbp = request.getQzbp();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_REQUEST);
        output.writeLong(request.getRequestId());
        output.writeInt(request.getDimension());
        output.writeInt(request.getOriginX());
        output.writeInt(request.getOriginY());
        output.writeInt(request.getOriginZ());
        output.writeByte(request.isForce() ? 1 : 0);
        output.writeByte(request.getMode().getCode());
        output.write(request.getTransform().toByteArray());
        output.writeInt(qzbp.length);
        output.write(qzbp);
        output.flush();
        return bytes.toByteArray();
    }

    public static Request decodeRequest(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_REQUEST);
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
        try {
            mode = PlacementMode.fromCode(input.readUnsignedByte());
            byte[] matrix = new byte[9];
            input.readFully(matrix);
            transform = OrthogonalTransform.decode(matrix);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Placement transform or mode is invalid", exception);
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
                requestId, dimension, originX, originY, originZ, forceCode == 1, mode, transform, qzbp);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid placement request", exception);
        }
    }

    public static byte[] encodeResult(Result result) throws IOException {
        Objects.requireNonNull(result, "result");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(24);
        DataOutputStream output = new DataOutputStream(bytes);
        writeHeader(output, KIND_RESULT);
        output.writeLong(result.getRequestId());
        output.writeByte(result.getStatus().getCode());
        output.writeLong(result.getChangedBlocks());
        output.flush();
        return bytes.toByteArray();
    }

    public static Result decodeResult(byte[] frame) throws IOException {
        DataInputStream input = input(frame);
        requireHeader(input);
        requireKind(input, KIND_RESULT);
        long requestId = input.readLong();
        Status status = Status.fromCode(input.readUnsignedByte());
        long changedBlocks = input.readLong();
        requireEof(input);
        try {
            return new Result(requestId, status, changedBlocks);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid placement result", exception);
        }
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
        if (kind != KIND_REQUEST && kind != KIND_RESULT) {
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
