package club.heiqi.qz_architect.blueprint.transfer;

/**
 * 接收侧片位图（S7-3 / S7-4）：记录哪些片已经落到本地，用于「只补齐缺失片」。
 *
 * <p><b>位图不是持久化真源</b>：跨会话的进度由片暂存文件的存在性重建（见
 * {@code club.heiqi.qz_architect.client.capture.CaptureReception}）。本类只承载一次接收会话内的进度
 * 查询与缺失片枚举，因此不提供 encode / decode——落盘形态与位图形态解耦。</p>
 *
 * <p>片号域与 {@link ShardHeader#shardIndex()} 同为 int；越界片号 fail-fast，不做静默夹取。</p>
 */
public final class ShardBitmap {

    private final int shardCount;
    private final long[] words;
    private int received;

    private ShardBitmap(int shardCount) {
        this.shardCount = shardCount;
        this.words = new long[(shardCount + 63) >>> 6];
    }

    /**
     * 建一张全空的片位图。
     *
     * @param shardCount 总片数，必须为正
     * @return 空位图
     */
    public static ShardBitmap of(int shardCount) {
        if (shardCount <= 0) {
            throw new IllegalArgumentException("Shard count must be positive: " + shardCount);
        }
        return new ShardBitmap(shardCount);
    }

    /** @return 总片数 */
    public int shardCount() {
        return shardCount;
    }

    /** @return 已收到的片数 */
    public int receivedCount() {
        return received;
    }

    /** @return 仍缺的片数 */
    public int missingCount() {
        return shardCount - received;
    }

    /** @return 是否全部到齐 */
    public boolean isComplete() {
        return received == shardCount;
    }

    /**
     * 查一片是否已收到。
     *
     * @param shardIndex 片号
     * @return true = 已收到
     */
    public boolean isReceived(int shardIndex) {
        requireIndex(shardIndex);
        return (words[shardIndex >>> 6] & (1L << (shardIndex & 63))) != 0L;
    }

    /**
     * 标记一片已收到。
     *
     * @param shardIndex 片号
     * @return true = 本次新标记；false = 此前已标记（重复片）
     */
    public boolean markReceived(int shardIndex) {
        requireIndex(shardIndex);
        int word = shardIndex >>> 6;
        long mask = 1L << (shardIndex & 63);
        if ((words[word] & mask) != 0L) {
            return false;
        }
        words[word] |= mask;
        received++;
        return true;
    }

    /**
     * 缺失片号（升序）。
     *
     * @return 缺失片号数组；全部到齐时为空数组
     */
    public int[] missingShards() {
        int[] missing = new int[missingCount()];
        int cursor = 0;
        for (int word = 0; word < words.length; word++) {
            long bits = words[word];
            for (int bit = 0; bit < 64; bit++) {
                int shardIndex = (word << 6) + bit;
                if (shardIndex >= shardCount) {
                    break;
                }
                if ((bits & (1L << bit)) == 0L) {
                    missing[cursor++] = shardIndex;
                }
            }
        }
        return missing;
    }

    private void requireIndex(int shardIndex) {
        if (shardIndex < 0 || shardIndex >= shardCount) {
            throw new IllegalArgumentException(
                "Shard index is outside the shard count: " + shardIndex + " / " + shardCount);
        }
    }
}
