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

    public interface Replacement { void publish(Path staged,Path target) throws IOException; }

    /** 复制时核对 PNG 与本体哈希，再原子替换；不支持原子替换时保留原文件并报错。 */
    public static BlueprintIdentity rename(Path card, BlueprintIdentity expected, String name) throws IOException {
        return rename(card,expected,name,(staged,target)->Files.move(staged,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING));
    }
    /** 宿主在最终发布点校验会话所有权；后台重写期间不持有业务锁。 */
    public static BlueprintIdentity rename(Path card,BlueprintIdentity expected,String name,Replacement replacement) throws IOException {
        Objects.requireNonNull(expected); Objects.requireNonNull(name); Objects.requireNonNull(replacement);
        BasicFileAttributes version = attributes(card);
        Metadata metadata;
        try (PngCardReader original = PngCardReader.openStreaming(card, () -> true)) {
            if (!expected.equals(original.identity())) throw new IOException("改名蓝图身份不匹配");
            metadata = new Metadata(original);
        }
        requireSource(card, version);
        byte[] preliminary = metadata.header(name, 0);
        if (preliminary.length > PngCardWriter.MAX_HEADER) throw new IOException("卡片说明超过限额");
        Path temporary = Files.createTempFile(card.toAbsolutePath().getParent(), "card-rename-", ".tmp");
        try {
            // 改名本来就需复制整文件；CRC、顺序和 SHA 在这一次有界复制中完成，不遍历本体语义。
            rewrite(card, temporary, metadata, name, preliminary.length);
            try (PngCardReader rewritten = PngCardReader.openStreaming(temporary, () -> true)) {
                if (!metadata.matches(rewritten, name)) throw new IOException("改名产物元数据不匹配");
            }
            requireSource(card, version);
            replacement.publish(temporary,card);
        } catch (IOException | RuntimeException | Error failure) {
            try { Files.deleteIfExists(temporary); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        return expected;
    }

    private static BasicFileAttributes attributes(Path card) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(card, BasicFileAttributes.class);
        if (!attributes.isRegularFile()) throw new IOException("不是普通卡片文件");
        return attributes;
    }
    private static void requireSource(Path card, BasicFileAttributes version) throws IOException {
        BasicFileAttributes current = attributes(card);
        if (current.size() != version.size() || !current.lastModifiedTime().equals(version.lastModifiedTime())
            || !current.creationTime().equals(version.creationTime()) || !Objects.equals(current.fileKey(), version.fileKey()))
            throw new IOException("改名期间蓝图来源已变化");
    }

    private static void rewrite(Path card, Path temporary, Metadata metadata, String name, int headerLength) throws IOException {
        byte[] buffer = new byte[64 * 1024], typeBytes = new byte[4];
        MessageDigest digest = PngCardWriter.sha256();
        CopyState state = new CopyState(metadata.bodyLength);
        try (RandomAccessFile original = new RandomAccessFile(card.toFile(), "r");
            FileOutputStream file = new FileOutputStream(temporary.toFile()); DataOutputStream out = new DataOutputStream(file)) {
            long fileLength = original.length();
            if (original.readLong() != PngCardWriter.PNG_SIGNATURE) throw new IOException("不是 PNG 文件");
            out.writeLong(PngCardWriter.PNG_SIGNATURE);
            while (!state.ended) {
                checkInterrupted();
                long chunkStart = original.getFilePointer();
                int length = original.readInt(); original.readFully(typeBytes);
                if (length < 0 || length > fileLength - original.getFilePointer() - 4) throw new IOException("非法 PNG 块边界");
                String type = new String(typeBytes, StandardCharsets.US_ASCII);
                state.accept(type, typeBytes, chunkStart, length);
                byte[] chunkMetadata = copyChunk(original, out, type, typeBytes, length, buffer, digest);
                if (type.equals("qzHd")) {
                    state.bodyOffset = original.getFilePointer();
                    // 重读到的原始头须仍与流式快照一致，不能把期间变化的所有者或本体定位带入产物。
                    if (!Arrays.equals(chunkMetadata, metadata.header(metadata.name, state.bodyOffset)))
                        throw new IOException("改名期间卡片头已变化");
                    long newOffset = Math.addExact(state.bodyOffset, Math.subtractExact((long) headerLength, length));
                    byte[] changed = metadata.header(name, newOffset);
                    PngCardWriter.chunk(out, "qzHd", changed, changed.length);
                } else if (type.equals("IHDR")) state.readImageHeader(chunkMetadata);
            }
            if (original.getFilePointer() != fileLength) throw new IOException("PNG 末尾有多余数据");
            if (!state.headerSeen || state.bodySeen != metadata.bodyLength) throw new IOException("本体段缺失");
            if (!Arrays.equals(digest.digest(), metadata.identity.hash())) throw new IOException("本体 SHA-256 不匹配");
            out.flush(); file.getFD().sync();
        } catch (ArithmeticException e) { throw new IOException("改名时 PNG 定位溢出", e); }
    }

    /** qzHd 只读入有界头缓冲，其余块直接复制；每个字节同时进入原块 CRC 和本体摘要。 */
    private static byte[] copyChunk(RandomAccessFile original, DataOutputStream out, String type, byte[] typeBytes,
        int length, byte[] buffer, MessageDigest digest) throws IOException {
        boolean header = type.equals("qzHd"), body = type.equals("qzBd");
        byte[] metadata = header || type.equals("IHDR") ? new byte[length] : null;
        CRC32 crc = new CRC32(); crc.update(typeBytes);
        if (!header) { out.writeInt(length); out.write(typeBytes); }
        for (int used = 0; used < length;) {
            checkInterrupted();
            int amount = Math.min(length - used, buffer.length);
            byte[] target = metadata == null ? buffer : metadata;
            int start = metadata == null ? 0 : used;
            original.readFully(target, start, amount); crc.update(target, start, amount);
            if (body) digest.update(target, start, amount);
            if (!header) out.write(target, start, amount);
            used += amount;
        }
        int storedCrc = original.readInt();
        if (storedCrc != (int) crc.getValue()) throw new IOException("PNG CRC 错误：" + type);
        if (!header) out.writeInt(storedCrc);
        return metadata;
    }
    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("卡片改名已中断");
    }

    private static final class Metadata {
        final BlueprintIdentity identity;
        final UUID owner;
        final String name, world;
        final long bodyLength;
        Metadata(PngCardReader card) {
            identity = card.identity(); owner = card.owner(); name = card.name(); world = card.world(); bodyLength = card.length();
        }
        byte[] header(String name, long offset) throws IOException {
            return PngCardWriter.header(owner, name, world, identity, bodyLength, offset);
        }
        boolean matches(PngCardReader card, String name) {
            return identity.equals(card.identity()) && owner.equals(card.owner()) && world.equals(card.world())
                && name.equals(card.name()) && bodyLength == card.length();
        }
    }

    /** 复制中的格式状态沿用卡片要求，既不提前扫源文件，也不回头扫描产物。 */
    private static final class CopyState {
        final long bodyLength;
        long bodyOffset, bodySeen, imageBytes;
        int colorType = -1;
        boolean imageHeader, imageData, imageDataEnded, paletteSeen, headerSeen, bodyEnded, ended;
        CopyState(long bodyLength) { this.bodyLength = bodyLength; }
        void accept(String type, byte[] typeBytes, long position, int length) throws IOException {
            for (byte c : typeBytes) if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'))) throw new IOException("非法 PNG 块类型");
            if ((typeBytes[2] & 32) != 0) throw new IOException("非法 PNG 块类型");
            if (!imageHeader && !type.equals("IHDR")) throw new IOException("IHDR 必须为首块");
            if (bodySeen > 0 && !type.equals("qzBd")) bodyEnded = true;
            if (imageData && !type.equals("IDAT")) imageDataEnded = true;
            switch (type) {
                case "IHDR":
                    if (imageHeader || length != 13) throw new IOException("非法 IHDR");
                    imageHeader = true; break;
                case "IDAT":
                    if (headerSeen || imageDataEnded || (colorType == 3 && !paletteSeen)) throw new IOException("非法 IDAT 位置或缺少调色板");
                    imageData = true; imageBytes = Math.addExact(imageBytes, length);
                    if (imageBytes > 64L * 1024 * 1024) throw new IOException("封面数据超过读取限额");
                    break;
                case "PLTE":
                    if (paletteSeen || imageData || length == 0 || length > 768 || length % 3 != 0 || colorType == 0 || colorType == 4)
                        throw new IOException("非法 PLTE");
                    paletteSeen = true; break;
                case "qzHd":
                    if (headerSeen || !imageData || bodySeen != 0 || length > PngCardWriter.MAX_HEADER) throw new IOException("非法卡片头位置或长度");
                    headerSeen = true; break;
                case "qzBd":
                    long expectedPosition = Math.addExact(bodyOffset, Math.multiplyExact(bodySeen / PngCardWriter.BLOCK_SIZE, PngCardWriter.BLOCK_SIZE + 12L));
                    if (!headerSeen || bodyEnded || bodySeen >= bodyLength || position != expectedPosition
                        || length != Math.min(PngCardWriter.BLOCK_SIZE, bodyLength - bodySeen)) throw new IOException("本体段定位或长度错误");
                    bodySeen = Math.addExact(bodySeen, length); break;
                case "IEND":
                    if (length != 0 || !imageData) throw new IOException("非法 IEND");
                    ended = true; break;
                default:
                    if ((typeBytes[0] & 32) == 0) throw new IOException("未知 PNG 关键块：" + type);
            }
        }
        void readImageHeader(byte[] metadata) throws IOException {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(metadata));
            int width = in.readInt(), height = in.readInt();
            if (width <= 0 || height <= 0 || width > 8192 || height > 8192) throw new IOException("封面尺寸超过读取限额");
            int depth = in.readUnsignedByte(); colorType = in.readUnsignedByte();
            boolean validDepth = (colorType == 0 && (depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16))
                || (colorType == 3 && (depth == 1 || depth == 2 || depth == 4 || depth == 8))
                || ((colorType == 2 || colorType == 4 || colorType == 6) && (depth == 8 || depth == 16));
            if (!validDepth || in.readUnsignedByte() != 0 || in.readUnsignedByte() != 0 || in.readUnsignedByte() > 1)
                throw new IOException("非法 PNG 图像描述");
        }
    }
}
