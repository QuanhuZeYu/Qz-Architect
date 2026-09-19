package club.heiqi.qz_architect.client.capture;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.transfer.ShardRetryPolicy;

/**
 * 接收侧逐片编排（S7-4）：按缺失片号升序请求、片级失败退避重试、到齐后交回调用方收口。
 *
 * <p><b>为什么单独成类</b>：这段编排（请求哪一片、失败等多久、什么时候算完）是纯决策，与「怎么发一次
 * 请求」「怎么等」无关。通道与延迟都由调用方注入，于是整条链路可以在纯 JVM 用例里用假通道 + 假调度器
 * 同步驱动；网络层只留一层薄适配（UILib 端点 + 真实定时器）。</p>
 *
 * <p><b>缺失片就是进度</b>：{@link CaptureReception#missingShards()} 在启动时取一次，此后每收下一片就
 * 前进一格——已落盘的片不重收（断点续收的直接落点）。</p>
 *
 * <p><b>取消</b>：{@link #cancel()} 之后所有在途与后续回调都被忽略；暂存文件的删除由调用方负责
 * （暂存归 {@link CaptureReception} 所有）。</p>
 */
public final class ShardReceptionDriver {

    /** 一次片请求的通道（由网络层适配 UILib 端点）。 */
    public interface Channel {

        /**
         * 请求第 {@code shardIndex} 片。
         *
         * @param shardIndex 片号
         * @param reply      回执（帧或失败）；实现必须保证只回调一次
         */
        void request(int shardIndex, Reply reply);
    }

    /** 一次片请求的回执。 */
    public interface Reply {

        /** @param frame 完整片帧（片头 + 载荷） */
        void frame(byte[] frame);

        /** @param failure 失败原因 */
        void failure(Throwable failure);
    }

    /** 退避等待（由调用方注入；用例可用同步实现直接驱动）。 */
    public interface Delay {

        /**
         * 延迟执行。
         *
         * @param delayMillis 等待毫秒数（非负）
         * @param task        待执行任务
         */
        void schedule(long delayMillis, Runnable task);
    }

    /**
     * 下载进度回调（可选；传 {@code null} = 不关心进度）。
     *
     * <p>「下载进度」是这件事的可观测面：{@code received} 是已落盘的片数（含续传时上次留下的），
     * {@code total} 是总片数——两者相减就是还要跑多少片。补片按缺失片升序进行，因此进度单调不减；
     * 失败与取消不再回调（收口由 {@link Outcome} 负责）。</p>
     */
    public interface Progress {

        /**
         * @param received 已收到的片数
         * @param total    总片数
         */
        void progress(int received, int total);
    }

    /** 收口回调。 */
    public interface Outcome {

        /** @param bytes 整份 QZBP 字节（header + 全部片载荷） */
        void assembled(byte[] bytes);

        /** @param failure 失败原因 */
        void failed(Throwable failure);
    }

    private final CaptureReception reception;
    private final byte[] headerBytes;
    private final byte[] digest;
    private final ShardRetryPolicy policy;
    private final Channel channel;
    private final Delay delay;
    private final Outcome outcome;
    private final Progress progress;
    private final int[] missing;

    private int missingIndex;
    private int attempt = 1;
    private boolean finished;

    private ShardReceptionDriver(
        CaptureReception reception,
        byte[] headerBytes,
        byte[] digest,
        ShardRetryPolicy policy,
        Channel channel,
        Delay delay,
        Outcome outcome,
        Progress progress) {
        this.reception = reception;
        this.headerBytes = headerBytes;
        this.digest = digest;
        this.policy = policy;
        this.channel = channel;
        this.delay = delay;
        this.outcome = outcome;
        this.progress = progress;
        this.missing = reception.missingShards();
    }

    /**
     * 开始补齐一次接收会话的缺失片（立即发出第一片请求）。
     *
     * @param reception   接收会话（缺失片从它读取）
     * @param headerBytes 元数据里带回的 QZBP header
     * @param digest      服务端给的整份摘要（SHA-256），到齐后据此做整体校验
     * @param policy      片级重传策略
     * @param channel     片请求通道
     * @param delay       退避等待
     * @param outcome     收口回调
     * @param progress    下载进度回调（{@code null} = 不关心）
     * @return 驱动句柄（可取消）
     */
    public static ShardReceptionDriver start(
        CaptureReception reception,
        byte[] headerBytes,
        byte[] digest,
        ShardRetryPolicy policy,
        Channel channel,
        Delay delay,
        Outcome outcome,
        Progress progress) {
        Objects.requireNonNull(reception, "reception");
        Objects.requireNonNull(headerBytes, "headerBytes");
        Objects.requireNonNull(digest, "digest");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(delay, "delay");
        Objects.requireNonNull(outcome, "outcome");
        ShardReceptionDriver driver = new ShardReceptionDriver(
            reception, headerBytes.clone(), digest.clone(), policy, channel, delay, outcome, progress);
        // 起手先报一次：续传时会话里已经有片，界面要先看到「已完成多少」，而不是从 0 开始
        driver.notifyProgress();
        driver.requestNext();
        return driver;
    }

    /** 取消：在途与后续回调一律忽略。 */
    public void cancel() {
        finished = true;
    }

    /** @return 是否已收口（成功 / 失败 / 取消） */
    public boolean isFinished() {
        return finished;
    }

    /** 报一次进度（{@code null} 回调 = 不关心；已收口后不再报）。 */
    private void notifyProgress() {
        if (finished || progress == null) {
            return;
        }
        progress.progress(reception.receivedCount(), reception.shardCount());
    }

    private void requestNext() {
        if (finished) {
            return;
        }
        if (missingIndex >= missing.length) {
            finish();
            return;
        }
        final int shardIndex = missing[missingIndex];
        channel.request(shardIndex, new Reply() {

            @Override
            public void frame(byte[] frame) {
                if (finished) {
                    return;
                }
                try {
                    reception.accept(shardIndex, frame);
                } catch (IOException | RuntimeException rejected) {
                    // 帧本身不可信（片头不符 / CRC 失败 / 落盘失败）与网络失败同路：退避重试，
                    // 重试用尽才收口——「收到一片坏字节」不该让整次捕获当场作废。
                    failed(rejected);
                    return;
                }
                missingIndex++;
                attempt = 1;
                notifyProgress();
                requestNext();
            }

            @Override
            public void failure(Throwable failure) {
                failed(failure);
            }
        });
    }

    private void failed(Throwable failure) {
        if (finished) {
            return;
        }
        if (!policy.hasNextAttempt(attempt)) {
            finished = true;
            outcome.failed(failure);
            return;
        }
        final long wait = policy.delayMillis(attempt);
        attempt++;
        delay.schedule(wait, new Runnable() {

            @Override
            public void run() {
                requestNext();
            }
        });
    }

    /**
     * 到齐后的收口：整体摘要校验 → 交付并删除暂存；不符或拼接失败则整目录丢弃。
     *
     * <p>「不产出半成品档案」的落点就在这里：摘要不符时先 {@code discard()} 再回调失败，交付面永远拿不到
     * 半成品。校验用 {@link MessageDigest#isEqual}（常量时间比较）。</p>
     */
    private void finish() {
        if (finished) {
            return;
        }
        finished = true;
        try {
            byte[] bytes = reception.assemble(headerBytes);
            if (!MessageDigest.isEqual(sha256(bytes), digest)) {
                reception.discard();
                outcome.failed(new IOException("Assembled blueprint digest does not match"));
                return;
            }
            reception.discard();
            outcome.assembled(bytes);
        } catch (IOException | RuntimeException failure) {
            reception.discard();
            outcome.failed(failure);
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 must be available", impossible);
        }
    }
}
