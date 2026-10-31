package club.heiqi.qz_architect.storage.png;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.zip.CRC32;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;

/** 外层名称更新保留全部封面、未知附属块及本体段字节；调用方负责权限和同一卡片写入串行化。 */
public final class PngCardRewriter {

    private PngCardRewriter() {}

    public interface Replacement {

        void publish(Path staged, Path target) throws IOException;
    }

    /** 已尝试正式替换而实际结果不明；所属数据拥有者必须停步，不能自动处理下一次写入。 */
    public static final class PublicationUnknown extends IOException {

        private static final long serialVersionUID = 1L;

        public PublicationUnknown(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static void atomicReplace(Path staged, Path target) throws IOException {
        try {
            Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException error) {
            throw new PublicationUnknown("卡片原子替换结果未知", error);
        }
    }

    public static RewriteSession beginRename(Path card, BlueprintIdentity expected, String name) throws IOException {
        return beginRename(card, expected, name, PngCardRewriter::atomicReplace);
    }

    public static RewriteSession beginRename(Path card, BlueprintIdentity expected, String name,
        Replacement replacement) throws IOException {
        return new RewriteSession(card, expected, name, replacement);
    }

    /** 同步入口沿用同一续片实现；后台队列调用 beginRename/advance 公平交接。 */
    public static BlueprintIdentity rename(Path card, BlueprintIdentity expected, String name) throws IOException {
        try (RewriteSession rewrite = beginRename(card, expected, name)) {
            while (!rewrite.advance(Long.MAX_VALUE)) {}
            return rewrite.publishedIdentity();
        }
    }

    public static BlueprintIdentity rename(Path card, BlueprintIdentity expected, String name, Replacement replacement)
        throws IOException {
        try (RewriteSession rewrite = beginRename(card, expected, name, replacement)) {
            while (!rewrite.advance(Long.MAX_VALUE)) {}
            return rewrite.publishedIdentity();
        }
    }

    /** 单一后台拥有句柄与游标；cancel 可跨线程失效用途，close 在原所有者收尾。 */
    public static final class RewriteSession implements java.io.Closeable {

        private final Path card, temporary;
        private final BasicFileAttributes version;
        private final Metadata metadata;
        private final String name;
        private final int headerLength;
        private final Replacement replacement;
        private final byte[] buffer = new byte[64 * 1024], typeBytes = new byte[4];
        private final MessageDigest digest = PngCardWriter.sha256();
        private final CRC32 crc = new CRC32();
        private final CopyState state;
        private final java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        private RandomAccessFile original;
        private FileOutputStream file;
        private DataOutputStream output;
        private String type;
        private byte[] chunkMetadata;
        private int chunkLength, chunkUsed, phase;
        private long copied;
        private BlueprintIdentity published;
        private boolean closed;
        private volatile boolean unknown;

        private RewriteSession(Path card, BlueprintIdentity expected, String name, Replacement replacement)
            throws IOException {
            this.card = card;
            this.name = Objects.requireNonNull(name);
            this.replacement = Objects.requireNonNull(replacement);
            Objects.requireNonNull(expected);
            version = attributes(card);
            try (PngCardReader reader = PngCardReader.openStreaming(card, () -> true)) {
                if (!expected.equals(reader.identity())) throw new IOException("改名蓝图身份不匹配");
                metadata = new Metadata(reader);
            }
            requireSource(card, version);
            headerLength = metadata.header(name, 0).length;
            if (headerLength > PngCardWriter.MAX_HEADER) throw new IOException("卡片说明超过限额");
            state = new CopyState(metadata.bodyLength);
            temporary = Files.createTempFile(
                card.toAbsolutePath()
                    .getParent(),
                "card-rename-",
                ".tmp");
            try {
                original = new RandomAccessFile(card.toFile(), "r");
                file = new FileOutputStream(temporary.toFile());
                output = new DataOutputStream(file);
                if (original.length() != version.size() || original.readLong() != PngCardWriter.PNG_SIGNATURE)
                    throw new IOException("不是稳定的 PNG 来源");
                output.writeLong(PngCardWriter.PNG_SIGNATURE);
                copied = Long.BYTES;
            } catch (IOException | RuntimeException | Error error) {
                try {
                    close();
                } catch (IOException cleanup) {
                    error.addSuppressed(cleanup);
                }
                throw error;
            }
        }

        public void cancel() {
            cancelled.set(true);
        }

        public BlueprintIdentity publishedIdentity() {
            return published;
        }

        public boolean unknown() {
            return unknown;
        }

        public long copiedBytes() {
            return copied;
        }

        public long totalBytes() {
            return version.size();
        }

        private void active() {
            if (cancelled.get() || Thread.currentThread()
                .isInterrupted()) throw new java.util.concurrent.CancellationException("卡片改名已取消");
        }

        public boolean advance(long deadline) throws IOException {
            if (published != null) return true;
            if (closed) throw new IOException("卡片改名用途已关闭");
            boolean attempted = false;
            try {
                while (!attempted || System.nanoTime() < deadline) {
                    active();
                    attempted = true;
                    if (phase == 0) {
                        if (type == null) {
                            if (state.ended) {
                                phase = 1;
                                continue;
                            }
                            long start = original.getFilePointer();
                            chunkLength = original.readInt();
                            original.readFully(typeBytes);
                            if (chunkLength < 0 || chunkLength > version.size() - original.getFilePointer() - 4)
                                throw new IOException("非法 PNG 块边界");
                            type = new String(typeBytes, StandardCharsets.US_ASCII);
                            state.accept(type, typeBytes, start, chunkLength);
                            chunkMetadata = type.equals("qzHd") || type.equals("IHDR") ? new byte[chunkLength] : null;
                            chunkUsed = 0;
                            crc.reset();
                            crc.update(typeBytes);
                            if (!type.equals("qzHd")) {
                                output.writeInt(chunkLength);
                                output.write(typeBytes);
                            }
                            copied += 8;
                        }
                        int amount = Math.min(chunkLength - chunkUsed, buffer.length);
                        if (amount > 0) {
                            byte[] target = chunkMetadata == null ? buffer : chunkMetadata;
                            int offset = chunkMetadata == null ? 0 : chunkUsed;
                            original.readFully(target, offset, amount);
                            crc.update(target, offset, amount);
                            if (type.equals("qzBd")) digest.update(target, offset, amount);
                            if (!type.equals("qzHd")) output.write(target, offset, amount);
                            chunkUsed += amount;
                            copied += amount;
                        }
                        if (chunkUsed == chunkLength) {
                            int stored = original.readInt();
                            if (stored != (int) crc.getValue()) throw new IOException("PNG CRC 错误：" + type);
                            if (type.equals("qzHd")) {
                                state.bodyOffset = original.getFilePointer();
                                if (!Arrays.equals(chunkMetadata, metadata.header(metadata.name, state.bodyOffset)))
                                    throw new IOException("改名期间卡片头已变化");
                                long offset = Math
                                    .addExact(state.bodyOffset, Math.subtractExact((long) headerLength, chunkLength));
                                byte[] changed = metadata.header(name, offset);
                                PngCardWriter.chunk(output, "qzHd", changed, changed.length);
                            } else {
                                output.writeInt(stored);
                                if (type.equals("IHDR")) state.readImageHeader(chunkMetadata);
                            }
                            copied += 4;
                            type = null;
                            chunkMetadata = null;
                        }
                    } else if (phase == 1) {
                        if (original.getFilePointer() != version.size()) throw new IOException("PNG 末尾有多余数据");
                        if (!state.headerSeen || state.bodySeen != metadata.bodyLength) throw new IOException("本体段缺失");
                        if (!Arrays.equals(digest.digest(), metadata.identity.hash()))
                            throw new IOException("本体 SHA-256 不匹配");
                        output.flush();
                        file.getFD()
                            .sync();
                        closeStreams();
                        try (PngCardReader rewritten = PngCardReader.openStreaming(temporary, () -> !cancelled.get())) {
                            if (!metadata.matches(rewritten, name)) throw new IOException("改名产物元数据不匹配");
                        }
                        phase = 2;
                    } else {
                        requireSource(card, version);
                        active();
                        try {
                            replacement.publish(temporary, card);
                        } catch (PublicationUnknown error) {
                            unknown = true;
                            throw error;
                        }
                        // 发布事实先落定；后续临时资源清理异常不得伪报“未发布”。
                        published = metadata.identity;
                        close();
                        return true;
                    }
                }
                return false;
            } catch (IOException | RuntimeException | Error error) {
                try {
                    close();
                } catch (IOException cleanup) {
                    error.addSuppressed(cleanup);
                }
                throw error;
            }
        }

        private void closeStreams() throws IOException {
            IOException failure = null;
            if (output != null) try {
                output.close();
            } catch (IOException error) {
                failure = error;
            } finally {
                output = null;
                file = null;
            }
            else if (file != null) try {
                file.close();
            } catch (IOException error) {
                failure = error;
            } finally {
                file = null;
            }
            if (original != null) try {
                original.close();
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            } finally {
                original = null;
            }
            if (failure != null) throw failure;
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            IOException failure = null;
            try {
                closeStreams();
            } catch (IOException error) {
                failure = error;
            }
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
            if (failure != null) throw failure;
        }
    }

    private static BasicFileAttributes attributes(Path card) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(card, BasicFileAttributes.class);
        if (!attributes.isRegularFile()) throw new IOException("不是普通卡片文件");
        return attributes;
    }

    private static void requireSource(Path card, BasicFileAttributes version) throws IOException {
        BasicFileAttributes current = attributes(card);
        if (current.size() != version.size() || !current.lastModifiedTime()
            .equals(version.lastModifiedTime())
            || !current.creationTime()
                .equals(version.creationTime())
            || !Objects.equals(current.fileKey(), version.fileKey())) throw new IOException("改名期间蓝图来源已变化");
    }

    private static final class Metadata {

        final BlueprintIdentity identity;
        final UUID owner;
        final String name, world;
        final long bodyLength;

        Metadata(PngCardReader card) {
            identity = card.identity();
            owner = card.owner();
            name = card.name();
            world = card.world();
            bodyLength = card.length();
        }

        byte[] header(String name, long offset) throws IOException {
            return PngCardWriter.header(owner, name, world, identity, bodyLength, offset);
        }

        boolean matches(PngCardReader card, String name) {
            return identity.equals(card.identity()) && owner.equals(card.owner())
                && world.equals(card.world())
                && name.equals(card.name())
                && bodyLength == card.length();
        }
    }

    /** 沿复制进度校验卡片格式与块顺序。 */
    private static final class CopyState {

        final long bodyLength;
        long bodyOffset, bodySeen, imageBytes;
        int colorType = -1;
        boolean imageHeader, imageData, imageDataEnded, paletteSeen, headerSeen, bodyEnded, ended;

        CopyState(long bodyLength) {
            this.bodyLength = bodyLength;
        }

        void accept(String type, byte[] typeBytes, long position, int length) throws IOException {
            for (byte c : typeBytes)
                if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'))) throw new IOException("非法 PNG 块类型");
            if ((typeBytes[2] & 32) != 0) throw new IOException("非法 PNG 块类型");
            if (!imageHeader && !type.equals("IHDR")) throw new IOException("IHDR 必须为首块");
            if (bodySeen > 0 && !type.equals("qzBd")) bodyEnded = true;
            if (imageData && !type.equals("IDAT")) imageDataEnded = true;
            switch (type) {
                case "IHDR":
                    if (imageHeader || length != 13) throw new IOException("非法 IHDR");
                    imageHeader = true;
                    break;
                case "IDAT":
                    if (headerSeen || imageDataEnded || (colorType == 3 && !paletteSeen))
                        throw new IOException("非法 IDAT 位置或缺少调色板");
                    imageData = true;
                    imageBytes = Math.addExact(imageBytes, length);
                    if (imageBytes > 64L * 1024 * 1024) throw new IOException("封面数据超过读取限额");
                    break;
                case "PLTE":
                    if (paletteSeen || imageData
                        || length == 0
                        || length > 768
                        || length % 3 != 0
                        || colorType == 0
                        || colorType == 4) throw new IOException("非法 PLTE");
                    paletteSeen = true;
                    break;
                case "qzHd":
                    if (headerSeen || !imageData || bodySeen != 0 || length > PngCardWriter.MAX_HEADER)
                        throw new IOException("非法卡片头位置或长度");
                    headerSeen = true;
                    break;
                case "qzBd":
                    long expectedPosition = Math.addExact(
                        bodyOffset,
                        Math.multiplyExact(bodySeen / PngCardWriter.BLOCK_SIZE, PngCardWriter.BLOCK_SIZE + 12L));
                    if (!headerSeen || bodyEnded
                        || bodySeen >= bodyLength
                        || position != expectedPosition
                        || length != Math.min(PngCardWriter.BLOCK_SIZE, bodyLength - bodySeen))
                        throw new IOException("本体段定位或长度错误");
                    bodySeen = Math.addExact(bodySeen, length);
                    break;
                case "IEND":
                    if (length != 0 || !imageData) throw new IOException("非法 IEND");
                    ended = true;
                    break;
                default:
                    if ((typeBytes[0] & 32) == 0) throw new IOException("未知 PNG 关键块：" + type);
            }
        }

        void readImageHeader(byte[] metadata) throws IOException {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(metadata));
            int width = in.readInt(), height = in.readInt();
            if (width <= 0 || height <= 0 || width > 8192 || height > 8192) throw new IOException("封面尺寸超过读取限额");
            int depth = in.readUnsignedByte();
            colorType = in.readUnsignedByte();
            boolean validDepth = (colorType == 0
                && (depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16))
                || (colorType == 3 && (depth == 1 || depth == 2 || depth == 4 || depth == 8))
                || ((colorType == 2 || colorType == 4 || colorType == 6) && (depth == 8 || depth == 16));
            if (!validDepth || in.readUnsignedByte() != 0 || in.readUnsignedByte() != 0 || in.readUnsignedByte() > 1)
                throw new IOException("非法 PNG 图像描述");
        }
    }
}
