package club.heiqi.qz_architect.storage.png;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;

import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.storage.binary.ValueCodec;

/** qzHd 是固定可发现入口；等长 qzBd 段以起点、段长和本体长度构成定位表。 */
public final class PngCardWriter {

    public static final long PNG_SIGNATURE = 0x89504e470d0a1a0aL;
    public static final int BLOCK_SIZE = 1024 * 1024;
    public static final int MAX_HEADER = 64 * 1024;
    public static final int MAX_MODEL = 16 * 1024 * 1024;

    private PngCardWriter() {}

    public static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static BlueprintIdentity write(Path body, Path target, CaptureRequest request) throws IOException {
        return write(body, target, request.id, request.owner, request.name, request.world);
    }

    /** 跨端入库保留本体 UUID，所有者由接收边界授权。 */
    public static BlueprintIdentity write(Path body, Path target, UUID id, UUID owner, String name, String world)
        throws IOException {
        try (WriteSession session = new WriteSession(body, target, id, owner, name, world)) {
            while (!session.advance(Long.MAX_VALUE, () -> true)) if (Thread.currentThread()
                .isInterrupted()) throw new java.io.InterruptedIOException("卡片打包已中断");
            return session.identity();
        }
    }

    /** PNG 段尺寸保持不变；每次只复制/散列固定小块，一个段可以跨多个响应片。 */
    public static final class WriteSession implements java.io.Closeable {

        private final Path body, target;
        private final UUID id, owner;
        private final String name, world;
        private final long length;
        private final int modelLength;
        private byte[] model;
        private final MessageDigest hash = sha256();
        private final byte[] buffer = new byte[64 * 1024];
        private final CRC32 crc = new CRC32();
        private InputStream input;
        private DataOutputStream output;
        private BlueprintIdentity identity;
        private long hashed, packed, remaining;
        private int phase, blockRemaining;
        private boolean closed;

        public WriteSession(Path body, Path target, CaptureRequest request) throws IOException {
            this(body, target, request, null);
        }

        public WriteSession(Path body, Path target, CaptureRequest request, byte[] model) throws IOException {
            this(body, target, request.id, request.owner, request.name, request.world, model);
        }

        public WriteSession(Path body, Path target, UUID id, UUID owner, String name, String world) throws IOException {
            this(body, target, id, owner, name, world, null);
        }

        private WriteSession(Path body, Path target, UUID id, UUID owner, String name, String world, byte[] model)
            throws IOException {
            modelLength = model == null ? 0 : model.length;
            if (modelLength > MAX_MODEL) throw new IOException("节点源图超过限额");
            this.model = model == null ? null : model.clone();
            this.body = body;
            this.target = target;
            this.id = id;
            this.owner = owner;
            this.name = name;
            this.world = world;
            length = Files.size(body);
            input = Files.newInputStream(body);
        }

        public long revision() {
            return hashed + packed + phase;
        }

        public String progress() {
            return "散列bytes=" + hashed
                + "/"
                + length
                + "，打包bytes="
                + packed
                + "/"
                + (length + modelLength);
        }

        public BlueprintIdentity identity() {
            if (phase != 2) throw new IllegalStateException("卡片打包尚未完成");
            return identity;
        }

        private void beginCard() throws IOException {
            identity = new BlueprintIdentity(id, hash.digest());
            byte[] imageHeader = rgbaHeader(1, 1);
            ByteArrayOutputStream image = new ByteArrayOutputStream();
            try (DeflaterOutputStream compressed = new DeflaterOutputStream(image)) {
                compressed.write(new byte[] { 0, 80, 100, 120, (byte) 255 });
            }
            byte[] preliminary = header(owner, name, world, identity, length, 0);
            long offset = 8L + 12 + imageHeader.length + 12 + image.size() + 12 + preliminary.length;
            byte[] metadata = header(owner, name, world, identity, length, offset);
            if (metadata.length > MAX_HEADER) throw new IOException("卡片说明超过限额");
            output = new DataOutputStream(Files.newOutputStream(target));
            output.writeLong(PNG_SIGNATURE);
            chunk(output, "IHDR", imageHeader, imageHeader.length);
            chunk(output, "IDAT", image.toByteArray(), image.size());
            chunk(output, "qzHd", metadata, metadata.length);
            input = Files.newInputStream(body);
            remaining = length;
            phase = 1;
        }

        private void beginBlock(String name, int size) throws IOException {
            blockRemaining = size;
            byte[] type = name.getBytes(StandardCharsets.US_ASCII);
            output.writeInt(size);
            output.write(type);
            crc.reset();
            crc.update(type);
        }

        public boolean advance(long deadline, java.util.function.BooleanSupplier active) throws IOException {
            if (phase == 2) return true;
            if (closed) throw new IOException("卡片打包会话已关闭");
            boolean attempted = false;
            while (active.getAsBoolean() && !Thread.currentThread()
                .isInterrupted() && (!attempted || System.nanoTime() < deadline)) {
                attempted = true;
                if (phase == 0) {
                    int count = input.read(buffer);
                    if (count < 0) {
                        input.close();
                        input = null;
                        if (hashed != length) throw new IOException("打包期间本体长度变化");
                        beginCard();
                    } else {
                        hash.update(buffer, 0, count);
                        hashed = Math.addExact(hashed, count);
                    }
                } else {
                    if (blockRemaining == 0) {
                        if (remaining == 0) {
                            if (input.read() != -1) throw new IOException("打包期间本体长度变化");
                            if (model == null || modelLength == 0) {
                                if (model != null) chunk(output, "qzMd", model, 0);
                                chunk(output, "IEND", new byte[0], 0);
                                close();
                                phase = 2;
                                return true;
                            }
                            // 源图单独成块，复用本体的分片复制和 CRC，不进入本体散列。
                            input.close();
                            input = new ByteArrayInputStream(model);
                            model = null;
                            remaining = modelLength;
                            beginBlock("qzMd", modelLength);
                        } else {
                            beginBlock("qzBd", (int) Math.min(BLOCK_SIZE, remaining));
                        }
                    }
                    int count = input.read(buffer, 0, Math.min(buffer.length, blockRemaining));
                    if (count < 0) throw new IOException("打包期间本体被截断");
                    output.write(buffer, 0, count);
                    crc.update(buffer, 0, count);
                    blockRemaining -= count;
                    remaining -= count;
                    packed += count;
                    if (blockRemaining == 0) output.writeInt((int) crc.getValue());
                }
            }
            return false;
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            model = null;
            IOException failure = null;
            if (input != null) try {
                input.close();
            } catch (IOException error) {
                failure = error;
            } finally {
                input = null;
            }
            if (output != null) try {
                output.close();
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            } finally {
                output = null;
            }
            if (failure != null) throw failure;
        }
    }

    static byte[] rgbaHeader(int width, int height) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream ihdr = new DataOutputStream(bytes);
        ihdr.writeInt(width);
        ihdr.writeInt(height);
        ihdr.writeByte(8);
        ihdr.writeByte(6);
        ihdr.writeByte(0);
        ihdr.writeByte(0);
        ihdr.writeByte(0);
        return bytes.toByteArray();
    }

    static byte[] header(UUID owner, String name, String world, BlueprintIdentity identity, long length, long offset)
        throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeLong(identity.id.getMostSignificantBits());
        out.writeLong(identity.id.getLeastSignificantBits());
        out.write(identity.hash());
        out.writeLong(length);
        out.writeInt(BLOCK_SIZE);
        out.writeLong(offset);
        out.writeLong(owner.getMostSignificantBits());
        out.writeLong(owner.getLeastSignificantBits());
        ValueCodec.writeText(out, name);
        ValueCodec.writeText(out, world);
        return bytes.toByteArray();
    }

    static void chunk(DataOutputStream out, String type, byte[] bytes, int length) throws IOException {
        byte[] name = type.getBytes(StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(name);
        crc.update(bytes, 0, length);
        out.writeInt(length);
        out.write(name);
        out.write(bytes, 0, length);
        out.writeInt((int) crc.getValue());
    }
}
