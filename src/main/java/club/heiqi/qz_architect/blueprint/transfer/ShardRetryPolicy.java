package club.heiqi.qz_architect.blueprint.transfer;

/**
 * 片级重传策略（S7-4）：最大尝试次数 / 退避基数 / 单次超时。
 *
 * <p><b>参数一律由调用方传入</b>（设计稿 §六：运行态可调）：本类不读配置层、不写死生效值；下面三个
 * DEFAULT 只作配置缺失时的回落口径，由<b>客户端配置层</b>显式引用（{@code client.shardMaxAttempts} /
 * {@code shardBackoffMillis} / {@code shardTimeoutMillis} 的 schema 默认值，见
 * {@code QzArchitectClientConfigSchema}），避免「默认值」散落成两处真源。</p>
 *
 * <p><b>退避是指数且封顶在单次超时</b>：第 n 次尝试失败后等待 {@code backoffBase * 2^(n-1)}，但不超过
 * {@code timeoutMillis}——单次等待超过单次超时，重试就退化成「更长的挂起」，与「快速失败、重新决策」
 * 的取向相反。</p>
 */
public final class ShardRetryPolicy {

    /** 配置缺失时的回落默认：最多 3 次尝试。 */
    public static final int DEFAULT_MAX_ATTEMPTS = 3;
    /** 配置缺失时的回落默认：退避基数 250ms。 */
    public static final long DEFAULT_BACKOFF_BASE_MILLIS = 250L;
    /** 配置缺失时的回落默认：单次超时 30s。 */
    public static final long DEFAULT_TIMEOUT_MILLIS = 30_000L;

    private final int maxAttempts;
    private final long backoffBaseMillis;
    private final long timeoutMillis;

    private ShardRetryPolicy(int maxAttempts, long backoffBaseMillis, long timeoutMillis) {
        this.maxAttempts = maxAttempts;
        this.backoffBaseMillis = backoffBaseMillis;
        this.timeoutMillis = timeoutMillis;
    }

    /**
     * 构造策略。
     *
     * @param maxAttempts       单片最多尝试次数（含首次），必须为正
     * @param backoffBaseMillis 退避基数（毫秒），不得为负；0 = 立即重试
     * @param timeoutMillis     单次超时（毫秒），必须为正；同时是退避等待的封顶
     * @return 策略
     */
    public static ShardRetryPolicy of(int maxAttempts, long backoffBaseMillis, long timeoutMillis) {
        if (maxAttempts <= 0) {
            throw new IllegalArgumentException("Max attempts must be positive: " + maxAttempts);
        }
        if (backoffBaseMillis < 0L) {
            throw new IllegalArgumentException("Backoff base must not be negative: " + backoffBaseMillis);
        }
        if (timeoutMillis <= 0L) {
            throw new IllegalArgumentException("Timeout must be positive: " + timeoutMillis);
        }
        return new ShardRetryPolicy(maxAttempts, backoffBaseMillis, timeoutMillis);
    }

    /** @return 回落默认策略（3 次尝试 / 250ms 基数 / 30s 超时） */
    public static ShardRetryPolicy defaults() {
        return new ShardRetryPolicy(
            DEFAULT_MAX_ATTEMPTS, DEFAULT_BACKOFF_BASE_MILLIS, DEFAULT_TIMEOUT_MILLIS);
    }

    /** @return 单片最多尝试次数（含首次） */
    public int maxAttempts() {
        return maxAttempts;
    }

    /** @return 退避基数（毫秒） */
    public long backoffBaseMillis() {
        return backoffBaseMillis;
    }

    /** @return 单次超时（毫秒），同时是退避等待的封顶 */
    public long timeoutMillis() {
        return timeoutMillis;
    }

    /**
     * 第 {@code attempt} 次尝试失败后应等待的毫秒数。
     *
     * @param attempt 尝试序号，从 1 起
     * @return 等待毫秒数（0 = 立即重试）
     */
    public long delayMillis(int attempt) {
        requireAttempt(attempt);
        if (backoffBaseMillis == 0L) {
            return 0L;
        }
        long delay = backoffBaseMillis;
        for (int step = 1; step < attempt; step++) {
            if (delay >= timeoutMillis) {
                return timeoutMillis;
            }
            delay <<= 1;
            if (delay <= 0L) {
                return timeoutMillis;
            }
        }
        return Math.min(delay, timeoutMillis);
    }

    /**
     * 第 {@code attempt} 次尝试是否还有下一次机会。
     *
     * @param attempt 尝试序号，从 1 起
     * @return true = 失败后应重试
     */
    public boolean hasNextAttempt(int attempt) {
        requireAttempt(attempt);
        return attempt < maxAttempts;
    }

    private static void requireAttempt(int attempt) {
        if (attempt < 1) {
            throw new IllegalArgumentException("Attempt must start at 1: " + attempt);
        }
    }
}
