package club.heiqi.qz_architect.blueprint.transfer;

/**
 * 上传分片规划：把一个字节数切成若干片。
 *
 * <p><b>与 {@link ShardPlan} 的分工</b>：{@code ShardPlan} 按 <b>cell</b> 切，服务的是「捕获结果下发 +
 * 服务端存库」——那条路上两侧都理解 qzbp 结构；本类按 <b>字节</b> 切，服务的是「放置提交上传」，传输层
 * 不需要理解 qzbp，格式换版本也不用动它。</p>
 *
 * <p><b>为什么必须有它</b>：2026-09-20 实机日志实证——放置上传走的是普通逻辑消息整包发送，
 * 27,047,028 字节撞上 UILib 的 16 MiB 逻辑上限，{@code requireLogicalMessageSize} 抛
 * {@code IllegalArgumentException}，提交当场失败。分片此前只实现了<b>下发方向</b>，上传方向从来没切过。
 * 片大小取 {@value #SHARD_BYTES} 字节，天然远在 16 MiB 之内。</p>
 */
public final class UploadPlan {

    /** 片大小：512 KiB。实机那份 27,047,028 字节的蓝图切成 52 片，单片远小于 UILib 逻辑上限（16 MiB）。 */
    public static final int SHARD_BYTES = 512 * 1024;

    private final long totalBytes;
    private final int shardCount;

    private UploadPlan(long totalBytes, int shardCount) {
        this.totalBytes = totalBytes;
        this.shardCount = shardCount;
    }

    /**
     * @param totalBytes 待上传的总字节数，必须为正
     * @return 该字节数的分片规划
     */
    public static UploadPlan of(long totalBytes) {
        if (totalBytes <= 0L) {
            throw new IllegalArgumentException("Upload total bytes must be positive: " + totalBytes);
        }
        // 先除后补余数：不用 (total + size - 1) / size——后者在 total 接近 Long.MAX_VALUE 时溢出
        long count = totalBytes / SHARD_BYTES + (totalBytes % SHARD_BYTES == 0L ? 0L : 1L);
        if (count > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Upload needs too many shards: " + count);
        }
        return new UploadPlan(totalBytes, (int) count);
    }

    /** @return 总字节数 */
    public long totalBytes() {
        return totalBytes;
    }

    /** @return 片数（>= 1） */
    public int shardCount() {
        return shardCount;
    }

    /**
     * @param shardIndex 片号，取值 {@code [0, shardCount())}
     * @return 该片在总字节里的起始偏移
     */
    public int offsetOf(int shardIndex) {
        requireValidIndex(shardIndex);
        return shardIndex * SHARD_BYTES;
    }

    /**
     * @param shardIndex 片号，取值 {@code [0, shardCount())}
     * @return 该片的字节数（末片可少于 {@link #SHARD_BYTES}）
     */
    public int lengthOf(int shardIndex) {
        requireValidIndex(shardIndex);
        long remaining = totalBytes - (long) shardIndex * SHARD_BYTES;
        return remaining < SHARD_BYTES ? (int) remaining : SHARD_BYTES;
    }

    /** 越界片号 fail-fast，不做静默夹取（与 {@link ShardBitmap} 同一口径）。 */
    private void requireValidIndex(int shardIndex) {
        if (shardIndex < 0 || shardIndex >= shardCount) {
            throw new IllegalArgumentException(
                "Shard index out of range: " + shardIndex + " (count " + shardCount + ")");
        }
    }

    @Override
    public String toString() {
        return "UploadPlan[bytes=" + totalBytes + ", shardBytes=" + SHARD_BYTES
            + ", shards=" + shardCount + "]";
    }
}
