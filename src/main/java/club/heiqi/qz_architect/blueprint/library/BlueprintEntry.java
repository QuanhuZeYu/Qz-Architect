package club.heiqi.qz_architect.blueprint.library;

import java.util.Objects;

/**
 * 库里的一条蓝图：元数据 + 由内容派生的量（片数、整份摘要、内容字节数、QZBP header）。
 *
 * <p><b>派生量不进元数据</b>：片数 / 摘要 / 字节数 / header 都是内容的函数，只由
 * {@link BlueprintLibrary#store} 从真实片存储读出，调用方无法伪造——否则列表里会出现「摘要写着 A、
 * 内容其实是 B」的条目。</p>
 *
 * <p><b>为什么 header 也归内容</b>：整份档案 = header + 各片载荷，而片文件只承载载荷；下载侧要拼出
 * 能被整体摘要校验的档案就必须拿到 header。它与元数据一起落盘（见 {@link BlueprintLibrary} 的 meta
 * 格式）是「库里存的东西一定拼得回原档案」这条不变量的落点。</p>
 */
public final class BlueprintEntry {

    /** 整份摘要的字节数：SHA-256 定长，下载侧的校验根。 */
    private static final int DIGEST_BYTES = 32;

    private final BlueprintMetadata metadata;
    private final int shardCount;
    private final String digest;
    private final long contentBytes;
    private final byte[] headerBytes;

    private BlueprintEntry(BlueprintMetadata metadata, int shardCount, String digest, long contentBytes,
                           byte[] headerBytes) {
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.shardCount = shardCount;
        this.digest = Objects.requireNonNull(digest, "digest");
        this.contentBytes = contentBytes;
        this.headerBytes = Objects.requireNonNull(headerBytes, "headerBytes").clone();
        if (this.headerBytes.length == 0) {
            throw new IllegalArgumentException("QZBP header must not be empty");
        }
    }

    /**
     * @param metadata     元数据
     * @param shardCount   片数
     * @param digest       整份 QZBP（header + cell 字节）的 SHA-256（恰 {@value #DIGEST_BYTES} 字节）
     * @param contentBytes 内容字节数
     * @param headerBytes  QZBP header 字节（整体摘要的前半段）
     * @return 条目
     */
    public static BlueprintEntry of(BlueprintMetadata metadata, int shardCount, byte[] digest, long contentBytes,
                                    byte[] headerBytes) {
        Objects.requireNonNull(digest, "digest");
        // 长度口径与 fromStored 同一处：写侧少验一位，读侧就会把这条判成畸形，条目在下次 open 时静默消失
        // （第 71 路 R71-O1）。SHA-256 是唯一受支持的摘要，两个入口都按 DIGEST_BYTES 钉住。
        if (digest.length != DIGEST_BYTES) {
            throw new IllegalArgumentException(
                "Digest must be " + DIGEST_BYTES + " bytes but was " + digest.length);
        }
        return new BlueprintEntry(metadata, shardCount, hex(digest), contentBytes, headerBytes);
    }

    /** @return 重建索引用：摘要与 header 都以十六进制字符串落盘 */
    public static BlueprintEntry fromStored(BlueprintMetadata metadata, int shardCount, String digest,
                                            long contentBytes, String headerHex) {
        if (shardCount <= 0) {
            throw new IllegalArgumentException("Shard count must be positive: " + shardCount);
        }
        // 摘要是下载侧的校验根，它与 header 一样是从磁盘文本重建的，因此必须先证明「是它自称的那种字节」：
        // 只验 header 会让 digest=zz 的条目照进索引——列表里看得见、片也下得动，但下载侧一取摘要就抛，
        // 该条目永远下载不下来（第 70 路 R70-I4）。长度也一并钉住：SHA-256 之外的摘要长度同样拼不回档案。
        byte[] digestBytes = unhex(digest, "Digest");
        if (digestBytes.length != DIGEST_BYTES) {
            throw new IllegalArgumentException(
                "Digest must be " + DIGEST_BYTES + " bytes but was " + digestBytes.length);
        }
        // 统一落成小写十六进制：磁盘文本可能被手改成大写，而 digest() 的契约是小写。
        return new BlueprintEntry(metadata, shardCount, hex(digestBytes), contentBytes,
            unhex(headerHex, "Header"));
    }

    public BlueprintMetadata metadata() {
        return metadata;
    }

    public String id() {
        return metadata.id();
    }

    /** @return 片数（下载与续传的分片依据） */
    public int shardCount() {
        return shardCount;
    }

    /** @return 整份摘要（十六进制小写；meta 里存的就是它） */
    public String digest() {
        return digest;
    }

    /** @return 整份摘要的原始字节（回执与下载校验用；与 {@link #digest()} 同源） */
    public byte[] digestBytes() {
        return unhex(digest, "Digest");
    }

    public long contentBytes() {
        return contentBytes;
    }

    /** @return QZBP header 字节（下载侧组装整份档案时前置；整体摘要的前半段） */
    public byte[] headerBytes() {
        return headerBytes.clone();
    }

    /** @return 只改可见性的副本 */
    public BlueprintEntry withVisibility(Visibility visibility) {
        return new BlueprintEntry(
            metadata.withVisibility(visibility), shardCount, digest, contentBytes, headerBytes);
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            text.append(Character.forDigit((value >> 4) & 0xF, 16));
            text.append(Character.forDigit(value & 0xF, 16));
        }
        return text.toString();
    }

    /** @param what 报错里点名的字段（hex 文本可能来自 digest 或 header，文案必须指得准） */
    private static byte[] unhex(String text, String what) {
        if (text == null || text.isEmpty() || (text.length() & 1) != 0) {
            throw new IllegalArgumentException(what + " hex is malformed");
        }
        byte[] bytes = new byte[text.length() / 2];
        for (int index = 0; index < bytes.length; index++) {
            int high = Character.digit(text.charAt(index * 2), 16);
            int low = Character.digit(text.charAt(index * 2 + 1), 16);
            if (high < 0 || low < 0) {
                throw new IllegalArgumentException(what + " hex is malformed");
            }
            bytes[index] = (byte) ((high << 4) | low);
        }
        return bytes;
    }
}
