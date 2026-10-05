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
