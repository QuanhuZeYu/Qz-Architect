package club.heiqi.qz_architect.storage.png;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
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
    private PngCardWriter() {}
    public static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    public static BlueprintIdentity write(Path body, Path target, CaptureRequest request) throws IOException {
        return write(body, target, request.id, request.owner, request.name, request.world);
    }
    /** 跨端入库保留本体 UUID；所有者由接收边界取得，不能从来件自行授予。 */
    public static BlueprintIdentity write(Path body, Path target, UUID id, UUID owner, String name, String world) throws IOException {
        MessageDigest hash = sha256(); byte[] buffer = new byte[BLOCK_SIZE];
        try (InputStream in = Files.newInputStream(body)) { int n; while ((n = in.read(buffer)) != -1) hash.update(buffer, 0, n); }
        BlueprintIdentity identity = new BlueprintIdentity(id, hash.digest());
        ByteArrayOutputStream imageHeader = new ByteArrayOutputStream(); DataOutputStream ihdr = new DataOutputStream(imageHeader);
        ihdr.writeInt(1); ihdr.writeInt(1); ihdr.writeByte(8); ihdr.writeByte(6); ihdr.writeByte(0); ihdr.writeByte(0); ihdr.writeByte(0);
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        try (DeflaterOutputStream compressed = new DeflaterOutputStream(image)) {
            // 无需服务端渲染的 RGBA 占位图。
            compressed.write(new byte[] { 0, 80, 100, 120, (byte) 255 });
        }
        byte[] preliminary = header(owner, name, world, identity, Files.size(body), 0);
        long bodyOffset = 8L + 12 + imageHeader.size() + 12 + image.size() + 12 + preliminary.length;
        byte[] metadata = header(owner, name, world, identity, Files.size(body), bodyOffset);
        if (metadata.length > MAX_HEADER) throw new IOException("卡片说明超过限额");
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(target)); InputStream in = Files.newInputStream(body)) {
            out.writeLong(PNG_SIGNATURE); chunk(out, "IHDR", imageHeader.toByteArray(), imageHeader.size());
            chunk(out, "IDAT", image.toByteArray(), image.size()); chunk(out, "qzHd", metadata, metadata.length);
            int n;
            while ((n = fill(in, buffer)) != 0) chunk(out, "qzBd", buffer, n);
            chunk(out, "IEND", new byte[0], 0);
        }
        return identity;
    }
    private static int fill(InputStream in, byte[] bytes) throws IOException {
        int used = 0, n;
        while (used < bytes.length && (n = in.read(bytes, used, bytes.length - used)) != -1) used += n;
        return used;
    }
    private static byte[] header(UUID owner, String name, String world, BlueprintIdentity identity, long length, long offset) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); DataOutputStream out = new DataOutputStream(bytes);
        out.writeLong(identity.id.getMostSignificantBits()); out.writeLong(identity.id.getLeastSignificantBits());
        out.write(identity.hash()); out.writeLong(length); out.writeInt(BLOCK_SIZE); out.writeLong(offset);
        out.writeLong(owner.getMostSignificantBits()); out.writeLong(owner.getLeastSignificantBits());
        ValueCodec.writeText(out, name); ValueCodec.writeText(out, world); return bytes.toByteArray();
    }
    static void chunk(DataOutputStream out, String type, byte[] bytes, int length) throws IOException {
        byte[] name = type.getBytes(StandardCharsets.US_ASCII); CRC32 crc = new CRC32(); crc.update(name); crc.update(bytes, 0, length);
        out.writeInt(length); out.write(name); out.write(bytes, 0, length); out.writeInt((int) crc.getValue());
    }
}
