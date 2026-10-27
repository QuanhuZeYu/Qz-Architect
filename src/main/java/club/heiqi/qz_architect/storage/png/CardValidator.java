package club.heiqi.qz_architect.storage.png;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 发布边界完整检查哈希和结构；业务契约未知不作为损坏。 */
public final class CardValidator {
    private CardValidator() {}
    /** 在同一已验证文件句柄上继续后台解算，避免再次完整扫描 PNG 或读入全内容。 */
    public static BodyReader open(Path path, BlueprintIdentity expected, java.util.function.BooleanSupplier active) throws IOException {
        return open(path, expected, active, 0);
    }
    /** 仅校验后取元信息的调用保留有界条目缓存，避免在重复格位中反复解码相同条目。 */
    public static BodyReader open(Path path, BlueprintIdentity expected, java.util.function.BooleanSupplier active, int cacheLimit) throws IOException {
        PngCardReader card = new PngCardReader(path, active);
        try {
            if (!card.identity().equals(expected)) throw new IOException("蓝图 UUID 或本体哈希已变化");
            MessageDigest digest = PngCardWriter.sha256(); byte[] bytes = new byte[64 * 1024];
            for (long offset = 0; offset < card.length();) {
                int n = (int) Math.min(bytes.length, card.length() - offset);
                card.readFully(offset, bytes, 0, n); digest.update(bytes, 0, n); offset += n;
            }
            if (!Arrays.equals(digest.digest(), expected.hash())) throw new IOException("本体 SHA-256 不匹配");
            BodyReader body = new BodyReader(card, cacheLimit, active); body.validate(); return body;
        } catch (IOException | RuntimeException failure) {
            try { card.close(); } catch (IOException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }
    public static BlueprintIdentity validate(Path path) throws IOException {
        try (PngCardReader card = new PngCardReader(path)) {
            MessageDigest digest = PngCardWriter.sha256(); byte[] bytes = new byte[64 * 1024];
            for (long offset = 0; offset < card.length();) {
                int n = (int) Math.min(bytes.length, card.length() - offset);
                card.readFully(offset, bytes, 0, n); digest.update(bytes, 0, n); offset += n;
            }
            if (!Arrays.equals(digest.digest(), card.identity().hash())) throw new IOException("本体 SHA-256 不匹配");
            try (BodyReader body = new BodyReader(card)) { body.validate(); }
            return card.identity();
        }
    }
}
