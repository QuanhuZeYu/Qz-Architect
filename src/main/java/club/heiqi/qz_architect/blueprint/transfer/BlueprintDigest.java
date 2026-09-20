package club.heiqi.qz_architect.blueprint.transfer;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 蓝图内容的身份：整份 QZBP（header + cell 字节）的 SHA-256。
 *
 * <p><b>为什么两端必须共用这一个实现</b>：客户端算摘要、服务端收齐后复算，两者比的正是对方算出来的东西。
 * 两处各写一遍、哪怕只有"十六进制大小写"这一处差异，命中的缓存也永远命不中——而这种不一致在单侧看
 * 完全正常，只会表现为"缓存好像从来没生效过"。</p>
 *
 * <p>摘要本身不是安全边界（蓝图不是密钥），它是<b>内容标识</b>：用于命中复用与传输完整性校验。</p>
 */
public final class BlueprintDigest {

    private static final String ALGORITHM = "SHA-256";

    private BlueprintDigest() {}

    /**
     * @param bytes 待摘要的字节
     * @return SHA-256 摘要（32 字节）
     */
    public static byte[] sha256(byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("Cannot digest null bytes");
        }
        try {
            return MessageDigest.getInstance(ALGORITHM).digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            // SHA-256 是 JRE 必备算法，拿不到说明运行环境已损坏；没有内容标识就没有"命中免传"，
            // 只能让这次上传失败（调用方按失败回执处理），而不是悄悄退化成每次都全量传。
            throw new IllegalStateException("SHA-256 is not available in this JRE", impossible);
        }
    }

    /** @return 小写十六进制文本；{@code null} 输入返回 {@code null} */
    public static String hex(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            text.append(Character.forDigit((value >> 4) & 0xF, 16));
            text.append(Character.forDigit(value & 0xF, 16));
        }
        return text.toString();
    }
}
