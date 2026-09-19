package club.heiqi.qz_architect.blueprint.library;

import java.util.Objects;

/**
 * 库里的一条蓝图：元数据 + 由内容派生的量（片数、整份摘要、内容字节数）。
 *
 * <p><b>派生量不进元数据</b>：片数 / 摘要 / 字节数是内容的函数，只由 {@link BlueprintLibrary#store} 从
 * 真实片存储读出，调用方无法伪造——否则列表里会出现「摘要写着 A、内容其实是 B」的条目。</p>
 */
public final class BlueprintEntry {

    private final BlueprintMetadata metadata;
    private final int shardCount;
    private final String digest;
    private final long contentBytes;

    private BlueprintEntry(BlueprintMetadata metadata, int shardCount, String digest, long contentBytes) {
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.shardCount = shardCount;
        this.digest = Objects.requireNonNull(digest, "digest");
        this.contentBytes = contentBytes;
    }

    /**
     * @param metadata     元数据
     * @param shardCount   片数
     * @param digest       整份 QZBP（header + cell 字节）的 SHA-256
     * @param contentBytes 内容字节数
     * @return 条目
     */
    public static BlueprintEntry of(BlueprintMetadata metadata, int shardCount, byte[] digest, long contentBytes) {
        Objects.requireNonNull(digest, "digest");
        if (digest.length == 0) {
            throw new IllegalArgumentException("Digest must not be empty");
        }
        return new BlueprintEntry(metadata, shardCount, hex(digest), contentBytes);
    }

    /** @return 重建索引用：摘要已经是十六进制字符串 */
    public static BlueprintEntry fromStored(BlueprintMetadata metadata, int shardCount, String digest, long contentBytes) {
        if (shardCount <= 0) {
            throw new IllegalArgumentException("Shard count must be positive: " + shardCount);
        }
        return new BlueprintEntry(metadata, shardCount, digest, contentBytes);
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

    /** @return 整份摘要（十六进制小写；下载完成后客户端按它整体校验） */
    public String digest() {
        return digest;
    }

    public long contentBytes() {
        return contentBytes;
    }

    /** @return 只改可见性的副本 */
    public BlueprintEntry withVisibility(Visibility visibility) {
        return new BlueprintEntry(metadata.withVisibility(visibility), shardCount, digest, contentBytes);
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            text.append(Character.forDigit((value >> 4) & 0xF, 16));
            text.append(Character.forDigit(value & 0xF, 16));
        }
        return text.toString();
    }
}
