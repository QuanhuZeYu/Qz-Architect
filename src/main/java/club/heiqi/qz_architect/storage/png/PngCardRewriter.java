package club.heiqi.qz_architect.storage.png;

import java.io.ByteArrayOutputStream;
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
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;

/** 名称或封面更新保留本体段字节；调用方负责权限和同一卡片写入串行化。 */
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

    /** 调用方已核对索引和删除权限；读者未退出时原卡保持不动。 */
    public static void delete(Path card) throws IOException {
        CardFileAccess.publish(card, () -> Files.delete(card));
    }

    public static void atomicReplace(Path staged, Path target) throws IOException {
        CardFileAccess.publish(target, () -> {
            try {
                Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException | RuntimeException error) {
                throw new PublicationUnknown("卡片原子替换结果未知", error);
            }
        });
    }

    @FunctionalInterface
    public interface RevisionMarks {
        void publish() throws IOException;
    }

    /** 旧版仍有固定身份的引用。只有原址发布结果确定为失败时，才清理由本次创建的归档。 */
    public static void revise(Path staged, Path source, Path archived, RevisionMarks marks, BooleanSupplier active)
        throws IOException {
        CardFileAccess.publish(source, () -> {
            try {
                Files.createLink(archived, source);
            } catch (UnsupportedOperationException | java.nio.file.FileSystemException unsupported) {
                if (Files.exists(archived, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new IOException("原图归档已存在");
                // 不支持硬链接的文件系统仍须先保存旧版本，目标从不覆盖。
                Files.copy(source, archived);
            }
            try {
                if (!active.getAsBoolean()) throw new java.io.InterruptedIOException("蓝图修订已停止");
                marks.publish();
            } catch (IOException | RuntimeException error) {
                try {
                    Files.delete(archived);
                } catch (IOException cleanup) {
                    error.addSuppressed(cleanup);
                }
                throw error;
            }
            try {
                Files.move(staged, source, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException | RuntimeException error) {
                throw new PublicationUnknown("蓝图更新结果未知，原版保存在 " + archived, error);
            }
        });
    }

    /** 先取得旧文件的发布权，再公开新名称；旧读者忙时还没有产生第二份正式卡。 */
    public static void publishRename(Path staged, Path source, Path target) throws IOException {
        if (source.equals(target)) {
            atomicReplace(staged, source);
            return;
        }
        CardFileAccess.publish(source, () -> {
            Files.move(staged, target);
            try {
                Files.delete(source);
            } catch (IOException | RuntimeException error) {
                throw new PublicationUnknown("新文件已保存，但未能移除旧名称：" + source, error);
            }
        });
    }

    public static RewriteSession beginRename(Path card, BlueprintIdentity expected, String name) throws IOException {
        return beginRename(card, expected, name, PngCardRewriter::atomicReplace);
    }

    public static RewriteSession beginRename(Path card, BlueprintIdentity expected, String name,
        Replacement replacement) throws IOException {
        return new RewriteSession(card, expected, Objects.requireNonNull(name), null, replacement);
    }

    /** 受理时固定左上原点、逐行紧排的非预乘 RGBA8 快照（每边最多 512 像素）；保留源卡片名称和归属。 */
    public static RewriteSession beginCover(Path file, BlueprintIdentity identity, int width, int height, byte[] rgba,
        Replacement publisher) throws IOException {
        return new RewriteSession(file, identity, null, new Cover(width, height, rgba), publisher);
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

    /** 沿重写的完整块校验路径只读核对来源，既不生成副本也不取得发布权。 */
    public static RewriteSession beginVerify(Path card, BlueprintIdentity expected, BooleanSupplier active)
        throws IOException {
        return new RewriteSession(card, expected, null, null, null, active);
    }

    public static void verify(Path card, BlueprintIdentity expected, BooleanSupplier active) throws IOException {
        try (RewriteSession check = beginVerify(card, expected, active)) {
            while (!check.advance(Long.MAX_VALUE)) {}
        }
    }

    /** 单一后台拥有句柄与游标；cancel 可跨线程失效用途，close 在原所有者收尾。 */
    public static final class RewriteSession implements java.io.Closeable {

        private final Path card, temporary;
        private final BasicFileAttributes version;
        private final Metadata metadata;
        private final String name;
        private final Cover cover;
        private final int headerLength;
        private final Replacement replacement;
        private final BooleanSupplier enabled;
        private final byte[] buffer = new byte[64 * 1024], typeBytes = new byte[4];
        private final MessageDigest digest = PngCardWriter.sha256();
        private final CRC32 crc = new CRC32();
        private final CopyState state;
        private final java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        private RandomAccessFile original;
        private CardFileAccess reading;
        private CompletionStage<Void> waiting;
        private FileOutputStream file;
        private DataOutputStream output;
        private String type;
        private byte[] chunkMetadata;
        private int chunkLength, chunkUsed, phase;
        private long copied;
        private BlueprintIdentity published;
        private boolean copyChunk;
        private boolean closed;
        private volatile boolean unknown;

        private RewriteSession(Path card, BlueprintIdentity expected, String newName, Cover cover,
            Replacement replacement) throws IOException {
            this(card, expected, newName, cover, Objects.requireNonNull(replacement), () -> true);
        }

        private RewriteSession(Path card, BlueprintIdentity expected, String newName, Cover cover,
            Replacement replacement, BooleanSupplier enabled) throws IOException {
            this.card = card;
            this.cover = cover;
            this.replacement = replacement;
            this.enabled = Objects.requireNonNull(enabled);
            Objects.requireNonNull(expected);
            version = attributes(card);
            try (PngCardReader reader = PngCardReader.openStreaming(card, enabled)) {
                if (!expected.equals(reader.identity())) throw new IOException("重写蓝图身份不匹配");
                metadata = new Metadata(reader);
            }
            requireSource(card, version);
            name = newName != null ? newName : metadata.name;
            headerLength = metadata.header(name, 0).length;
            if (headerLength > PngCardWriter.MAX_HEADER) throw new IOException("卡片说明超过限额");
            state = new CopyState(metadata.bodyLength);
            temporary = replacement == null ? null : Files.createTempFile(
                card.toAbsolutePath()
                    .getParent(),
                cover == null ? "card-rename-" : "card-cover-",
                ".tmp");
            try {
                reading = CardFileAccess.beginRead(card);
                original = new RandomAccessFile(card.toFile(), "r");
                if (original.length() != version.size() || original.readLong() != PngCardWriter.PNG_SIGNATURE)
                    throw new IOException("不是稳定的 PNG 来源");
                if (temporary != null) {
                    file = new FileOutputStream(temporary.toFile());
                    output = new DataOutputStream(file);
                    output.writeLong(PngCardWriter.PNG_SIGNATURE);
                }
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

        /** 非空表示封面已封口但尚未尝试替换。读句柄归还后沿原版本续行，不重新生成临时卡。 */
        public CompletionStage<Void> waitingForReaders() {
            return waiting;
        }

        public long copiedBytes() {
            return copied;
        }

        public long totalBytes() {
            return version.size();
        }

        private void active() {
            if (!enabled.getAsBoolean() || cancelled.get() || Thread.currentThread()
                .isInterrupted()) throw new java.util.concurrent.CancellationException("卡片重写已取消");
        }

        public boolean advance(long deadline) throws IOException {
            if (published != null) return true;
            if (closed) throw new IOException("卡片重写用途已关闭");
            boolean attempted = false;
            try {
                while (!attempted || System.nanoTime() < deadline) {
                    active();
                    attempted = true;
                    if (phase == 0) {
                        if (cover != null && state.imageData && cover.pending()) {
                            cover.advance(output, buffer);
                            continue;
                        }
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
                            copyChunk = output != null && !type.equals("qzHd")
                                && (cover == null || cover.copyChunk(type, typeBytes));
                            if (copyChunk) {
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
                            if (copyChunk) output.write(target, offset, amount);
                            chunkUsed += amount;
                            copied += amount;
                        }
                        if (chunkUsed == chunkLength) {
                            int stored = original.readInt();
                            if (stored != (int) crc.getValue()) throw new IOException("PNG CRC 错误：" + type);
                            if (type.equals("qzHd")) {
                                state.bodyOffset = original.getFilePointer();
                                if (!Arrays.equals(chunkMetadata, metadata.header(metadata.name, state.bodyOffset)))
                                    throw new IOException("重写期间卡片头已变化");
                                // 源定位用于校验旧本体；目标定位按已写出的封面和附属块实际长度计算。
                                if (output != null) {
                                    long offset = Math.addExact(file.getChannel().position(), 12L + headerLength);
                                    byte[] changed = metadata.header(name, offset);
                                    PngCardWriter.chunk(output, "qzHd", changed, changed.length);
                                }
                            } else {
                                if (copyChunk) output.writeInt(stored);
                                if (type.equals("IHDR")) {
                                    state.image = new PngCardReader.ImageHeader(chunkMetadata);
                                    if (cover != null) cover.writeHeader(output, state.image);
                                }
                            }
                            copied += 4;
                            type = null;
                            chunkMetadata = null;
                        }
                    } else if (phase == 1) {
                        if (original.getFilePointer() != version.size()) throw new IOException("PNG 末尾有多余数据");
                        if (state.imageBytes == 0) throw new IOException("PNG 缺少图像数据");
                        if (!state.headerSeen || state.bodySeen != metadata.bodyLength) throw new IOException("本体段缺失");
                        if (!Arrays.equals(digest.digest(), metadata.identity.hash()))
                            throw new IOException("本体 SHA-256 不匹配");
                        if (output == null) {
                            requireSource(card, version);
                            return true;
                        }
                        output.flush();
                        file.getFD()
                            .sync();
                        closeStreams();
                        try (PngCardReader rewritten = PngCardReader.openStreaming(temporary, () -> !cancelled.get())) {
                            if (!metadata.matches(rewritten, name)) throw new IOException("重写产物元数据不匹配");
                            if (cover != null && (cover.width != rewritten.imageWidth()
                                || cover.height != rewritten.imageHeight())) throw new IOException("重写产物封面尺寸不匹配");
                        }
                        phase = 2;
                    } else {
                        waiting = null;
                        try {
                            if (!CardFileAccess.betweenSegments(card, deadline, () -> {
                                requireSource(card, version);
                                active();
                                replacement.publish(temporary, card);
                            })) return false;
                        } catch (CardFileAccess.Reading busy) {
                            if (cover == null) throw busy;
                            waiting = busy.drained;
                            return false;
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
            if (reading != null) {
                reading.endRead();
                reading = null;
            }
            if (cover != null) try {
                cover.close();
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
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
                if (temporary != null) Files.deleteIfExists(temporary);
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
            if (failure != null) throw failure;
        }
    }

    /** 首个原 IDAT 处插入一条 zlib 流；各片只压缩一批扫描行，旧 IDAT 仍逐块校验。 */
    private static final class Cover {

        private static final int MAX_SIDE = 512;
        private final int width, height, stride;
        private final byte[] pixels;
        private final ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        private DeflaterOutputStream compressor;
        private int offset;

        Cover(int width, int height, byte[] rgba) throws IOException {
            if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE) {
                throw new IOException("封面边长须在 1 至 " + MAX_SIDE + " 像素之间");
            }
            this.width = width;
            this.height = height;
            stride = width * 4;
            if (rgba == null || rgba.length != stride * height) {
                throw new IOException("封面 RGBA8 数据长度与尺寸不符");
            }
            pixels = rgba.clone();
        }

        boolean copyChunk(String type, byte[] typeBytes) throws IOException {
            if (type.equals("IHDR") || type.equals("IDAT")) return false;
            // 改写关键块后，不能原样继承调色板或未标记为可安全复制的附属块。
            if (!type.equals("IEND") && (typeBytes[3] & 32) == 0) {
                throw new IOException("封面替换不支持 PNG 块：" + type);
            }
            return true;
        }

        void writeHeader(DataOutputStream output, PngCardReader.ImageHeader image) throws IOException {
            if ((image.colorType != 2 && image.colorType != 6) || image.depth != 8 || image.interlace != 0) {
                throw new IOException("封面替换仅支持非隔行 RGB8 或 RGBA8 卡片");
            }
            byte[] header = PngCardWriter.rgbaHeader(width, height);
            PngCardWriter.chunk(output, "IHDR", header, header.length);
        }

        boolean pending() {
            return offset < pixels.length;
        }

        void advance(DataOutputStream output, byte[] buffer) throws IOException {
            if (compressor == null) compressor = new DeflaterOutputStream(encoded);
            int used = 0;
            while (pending() && buffer.length - used >= stride + 1) {
                buffer[used++] = 0; // PNG 每行使用 None 滤波。
                System.arraycopy(pixels, offset, buffer, used, stride);
                used += stride;
                offset += stride;
            }
            compressor.write(buffer, 0, used);
            if (!pending()) close();
            if (encoded.size() > 0) {
                PngCardWriter.chunk(output, "IDAT", encoded.toByteArray(), encoded.size());
                encoded.reset();
            }
        }

        void close() throws IOException {
            if (compressor != null) {
                compressor.close();
                compressor = null;
            }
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
            || !Objects.equals(current.fileKey(), version.fileKey())) throw new IOException("重写期间蓝图来源已变化");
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
        PngCardReader.ImageHeader image;
        boolean imageData, imageDataEnded, paletteSeen, headerSeen, bodyEnded, modelSeen, ended;

        CopyState(long bodyLength) {
            this.bodyLength = bodyLength;
        }

        void accept(String type, byte[] typeBytes, long position, int length) throws IOException {
            for (byte c : typeBytes)
                if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'))) throw new IOException("非法 PNG 块类型");
            if ((typeBytes[2] & 32) != 0) throw new IOException("非法 PNG 块类型");
            if (image == null && !type.equals("IHDR")) throw new IOException("IHDR 必须为首块");
            if (bodySeen > 0 && !type.equals("qzBd")) bodyEnded = true;
            if (imageData && !type.equals("IDAT")) imageDataEnded = true;
            switch (type) {
                case "IHDR":
                    if (image != null || length != 13) throw new IOException("非法 IHDR");
                    break;
                case "IDAT":
                    if (headerSeen || imageDataEnded || (image.colorType == 3 && !paletteSeen))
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
                        || image.colorType == 0
                        || image.colorType == 4) throw new IOException("非法 PLTE");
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
                case "qzMd":
                    if (bodySeen != bodyLength || modelSeen || length > PngCardWriter.MAX_MODEL)
                        throw new IOException("非法节点源图位置或长度");
                    modelSeen = true;
                    break;
                case "IEND":
                    if (length != 0 || !imageData) throw new IOException("非法 IEND");
                    ended = true;
                    break;
                default:
                    if ((typeBytes[0] & 32) == 0) throw new IOException("未知 PNG 关键块：" + type);
            }
        }
    }
}
