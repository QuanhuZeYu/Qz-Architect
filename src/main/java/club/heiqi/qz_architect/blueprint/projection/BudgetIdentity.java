package club.heiqi.qz_architect.blueprint.projection;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/**
 * 全蓝图预算的稳定身份。位置、层序、世界匹配和资产余额均不参与；策略与解释环境由生产端给出。
 * 环境不可证明时不能调用本类伪造稳定签名，应由编排层使用会话身份并在首次活跃时重算。
 */
public final class BudgetIdentity {

    /** 成本口径或规范扫描顺序变更必须改此语义版本；与存档字节版本无关。 */
    private static final String SEMANTICS = "FULL_BLUEPRINT:required-placement-cost:canonical-prefix:v1";

    private BudgetIdentity() {}

    public static String create(String qzbpDigest, OrthogonalTransform transform,
        String policyFingerprint, String environmentFingerprint) {
        if (qzbpDigest == null || !qzbpDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Budget identity requires a full SHA-256 blueprint digest");
        }
        requireFingerprint(policyFingerprint);
        requireFingerprint(environmentFingerprint);
        return fingerprint(Arrays.asList(SEMANTICS, qzbpDigest,
            Arrays.toString(Objects.requireNonNull(transform, "transform").toByteArray()),
            policyFingerprint, environmentFingerprint));
    }

    /** 有长度边界的稳定字段摘要，避免插件签名含分隔符时发生拼接歧义。 */
    public static String fingerprint(Iterable<String> fields) {
        MessageDigest digest = sha256();
        for (String field : fields) {
            byte[] bytes = Objects.requireNonNull(field, "fingerprint field").getBytes(StandardCharsets.UTF_8);
            digest.update((byte) (bytes.length >>> 24));
            digest.update((byte) (bytes.length >>> 16));
            digest.update((byte) (bytes.length >>> 8));
            digest.update((byte) bytes.length);
            digest.update(bytes);
        }
        return hex(digest.digest());
    }

    /** 必须传入完整 QZBP 字节；不以文件名、头部或局部哈希代表内容。 */
    public static String digest(byte[] qzbp) {
        return hex(sha256().digest(Objects.requireNonNull(qzbp, "qzbp")));
    }

    private static void requireFingerprint(String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Budget identity requires verifiable policy and environment fingerprints");
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError("SHA-256 must be available", impossible);
        }
    }

    private static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        StringBuilder result = new StringBuilder();
        for (byte value : bytes) {
            result.append(digits[(value >>> 4) & 15]).append(digits[value & 15]);
        }
        return result.toString();
    }
}
