package club.heiqi.qz_architect.storage.png;

import java.io.DataOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.UUID;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;

/** 外层名称更新保留全部封面、未知附属块及本体段字节；调用方负责权限和同一卡片写入串行化。 */
public final class PngCardRewriter {
    private PngCardRewriter() {}

    public interface Replacement { void publish(Path staged,Path target) throws IOException; }

    /** 原文件和临时产物完整校验通过后才原子替换；不支持原子替换时保留原文件并报错。 */
    public static BlueprintIdentity rename(Path card, BlueprintIdentity expected, String name) throws IOException {
        return rename(card,expected,name,(staged,target)->Files.move(staged,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING));
    }
    /** 宿主在最终发布点校验会话所有权；后台重写期间不持有业务锁。 */
    public static BlueprintIdentity rename(Path card,BlueprintIdentity expected,String name,Replacement replacement) throws IOException {
        Objects.requireNonNull(expected); Objects.requireNonNull(name); Objects.requireNonNull(replacement);
        if (!expected.equals(CardValidator.validate(card))) throw new IOException("改名蓝图身份不匹配");
        UUID owner; String world; long bodyLength;
        try (PngCardReader original = new PngCardReader(card)) {
            owner = original.owner(); world = original.world(); bodyLength = original.length();
        }
        byte[] preliminary = PngCardWriter.header(owner, name, world, expected, bodyLength, 0);
        if (preliminary.length > PngCardWriter.MAX_HEADER) throw new IOException("卡片说明超过限额");
        Path temporary = Files.createTempFile(card.toAbsolutePath().getParent(), "card-rename-", ".tmp");
        try {
            rewrite(card, temporary, owner, name, world, expected, bodyLength, preliminary.length);
            if (!expected.equals(CardValidator.validate(temporary))) throw new IOException("改名产物蓝图身份变化");
            try (PngCardReader rewritten = new PngCardReader(temporary)) {
                if (!owner.equals(rewritten.owner()) || !world.equals(rewritten.world()) || !name.equals(rewritten.name()) || bodyLength != rewritten.length())
                    throw new IOException("改名产物元数据不匹配");
            }
            replacement.publish(temporary,card);
        } catch (IOException | RuntimeException failure) {
            try { Files.deleteIfExists(temporary); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        return expected;
    }

    private static void rewrite(Path card, Path temporary, UUID owner, String name, String world,
        BlueprintIdentity identity, long bodyLength, int headerLength) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        try (RandomAccessFile original = new RandomAccessFile(card.toFile(), "r");
            FileOutputStream file = new FileOutputStream(temporary.toFile()); DataOutputStream out = new DataOutputStream(file)) {
            out.writeLong(original.readLong());
            while (original.getFilePointer() < original.length()) {
                long chunkStart = original.getFilePointer();
                int length = original.readInt(); byte[] type = new byte[4]; original.readFully(type);
                if (length < 0 || length > original.length() - original.getFilePointer() - 4) throw new IOException("改名时 PNG 块边界变化");
                if (new String(type, StandardCharsets.US_ASCII).equals("qzHd")) {
                    // qzHd 的结束位置就是首个本体块；只有说明长度变化，其余块保持原字节。
                    long oldOffset = Math.addExact(chunkStart, Math.addExact(12L, length));
                    long delta = Math.subtractExact((long) headerLength, length);
                    long newOffset = Math.addExact(oldOffset, delta);
                    byte[] metadata = PngCardWriter.header(owner, name, world, identity, bodyLength, newOffset);
                    original.seek(oldOffset); PngCardWriter.chunk(out, "qzHd", metadata, metadata.length);
                } else {
                    out.writeInt(length); out.write(type);
                    for (int remaining = length; remaining > 0;) {
                        int amount = Math.min(remaining, buffer.length); original.readFully(buffer, 0, amount); out.write(buffer, 0, amount); remaining -= amount;
                    }
                    out.writeInt(original.readInt());
                }
            }
            out.flush(); file.getFD().sync();
        }
    }
}
