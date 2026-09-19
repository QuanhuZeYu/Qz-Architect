package club.heiqi.qz_architect.client.capture;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;
import club.heiqi.qz_architect.blueprint.transfer.ShardRetryPolicy;

/**
 * 接收侧逐片编排的纯 JVM 用例（S7-4 / S7-5）。
 *
 * <p>通道与延迟都是注入的，所以「只补缺片、退避重试、坏帧重试、重试用尽保留暂存、整体校验失败整体丢弃、
 * 取消即停」六条全部可以同步驱动、逐步断言——不必跑 MC，也不必等真实定时器。</p>
 */
public class ShardReceptionDriverTest {

    /** 会话身份是服务端生成的蓝图 id（十六进制）；用例用序号造 id。 */
    private static String id(long value) {
        return String.format("%032x", Long.valueOf(value));
    }

    private static final byte[] HEADER = new byte[] { 0x51, 0x5A, 0x42, 0x50 };

    /** 假通道：按脚本回答片请求（失败次数 / 一次性坏帧），并记录请求顺序。 */
    private static final class FakeChannel implements ShardReceptionDriver.Channel {

        final List<Integer> requested = new ArrayList<Integer>();
        final Map<Integer, byte[]> frames = new HashMap<Integer, byte[]>();
        final Map<Integer, Integer> failuresLeft = new HashMap<Integer, Integer>();
        final Map<Integer, byte[]> corruptOnce = new HashMap<Integer, byte[]>();

        @Override
        public void request(int shardIndex, ShardReceptionDriver.Reply reply) {
            requested.add(Integer.valueOf(shardIndex));
            Integer remaining = failuresLeft.get(Integer.valueOf(shardIndex));
            if (remaining != null && remaining.intValue() > 0) {
                failuresLeft.put(Integer.valueOf(shardIndex), Integer.valueOf(remaining.intValue() - 1));
                reply.failure(new IOException("injected network failure"));
                return;
            }
            byte[] corrupt = corruptOnce.remove(Integer.valueOf(shardIndex));
            if (corrupt != null) {
                reply.frame(corrupt);
                return;
            }
            byte[] frame = frames.get(Integer.valueOf(shardIndex));
            if (frame == null) {
                reply.failure(new IOException("no frame scripted for shard " + shardIndex));
                return;
            }
            reply.frame(frame);
        }
    }

    /** 挂起通道：保存回执不回答，用于驱动取消路径。 */
    private static final class HangingChannel implements ShardReceptionDriver.Channel {

        final List<Integer> requested = new ArrayList<Integer>();
        ShardReceptionDriver.Reply pending;

        @Override
        public void request(int shardIndex, ShardReceptionDriver.Reply reply) {
            requested.add(Integer.valueOf(shardIndex));
            pending = reply;
        }
    }

    /** 同步延迟：立即执行任务，并记录等待序列（退避是纯决策，等多久可断言）。 */
    private static final class RecordingDelay implements ShardReceptionDriver.Delay {

        final List<Long> waits = new ArrayList<Long>();

        @Override
        public void schedule(long delayMillis, Runnable task) {
            waits.add(Long.valueOf(delayMillis));
            task.run();
        }
    }

    private static final class Recorder implements ShardReceptionDriver.Outcome {

        byte[] bytes;
        Throwable failure;

        @Override
        public void assembled(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public void failed(Throwable failure) {
            this.failure = failure;
        }
    }

    @Test
    public void onlyMissingShardsAreRequestedInAscendingOrder() throws Exception {
        Path game = Files.createTempDirectory("qz-driver-resume");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(21), 3, HEADER);
        reception.accept(1, frame(1, 3, new byte[] {0x11}));

        byte[] expected = new byte[] {0x7F, 0x01, 0x02, 0x11, 0x03};
        FakeChannel channel = new FakeChannel();
        channel.frames.put(Integer.valueOf(0), frame(0, 3, new byte[] {0x01, 0x02}));
        channel.frames.put(Integer.valueOf(2), frame(2, 3, new byte[] {0x03}));
        RecordingDelay delay = new RecordingDelay();
        Recorder recorder = new Recorder();

        ShardReceptionDriver.start(
            reception, new byte[] {0x7F}, digestOf(expected), policy(), channel, delay, recorder, null);

        assertEquals("已落盘的片不得重收，缺失片按升序请求",
            Arrays.asList(Integer.valueOf(0), Integer.valueOf(2)), channel.requested);
        assertNull(recorder.failure);
        assertArrayEquals(expected, recorder.bytes);
        assertEquals("成功路径不等待", 0, delay.waits.size());
        assertFalse("交付完成后暂存必须清空", Files.exists(reception.directory()));
    }

    /**
     * <b>进度必须可观测</b>（批次 149）：起手报续传起点、之后每收一片报一次、到齐报满。
     *
     * <p>消费者是 HUD / 库界面（{@code qz_architect.hud.downloading}）；失败与取消不再回调，终态由
     * {@link ShardReceptionDriver.Outcome} 负责。</p>
     */
    @Test
    public void progressReportsTheResumeStartAndEveryAcceptedShard() throws Exception {
        Path game = Files.createTempDirectory("qz-driver-progress");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(91), 3, HEADER);
        reception.accept(1, frame(1, 3, new byte[] {0x11}));
        byte[] expected = new byte[] {0x7F, 0x01, 0x02, 0x11, 0x03};
        FakeChannel channel = new FakeChannel();
        channel.frames.put(Integer.valueOf(0), frame(0, 3, new byte[] {0x01, 0x02}));
        channel.frames.put(Integer.valueOf(2), frame(2, 3, new byte[] {0x03}));
        Recorder recorder = new Recorder();
        final List<String> progress = new ArrayList<String>();

        ShardReceptionDriver.start(
            reception, new byte[] {0x7F}, digestOf(expected), policy(), channel, new RecordingDelay(), recorder,
            new ShardReceptionDriver.Progress() {

                @Override
                public void progress(int received, int total) {
                    progress.add(received + "/" + total);
                }
            });

        assertArrayEquals(expected, recorder.bytes);
        assertEquals("起手先报续传起点（1 片已落盘），之后每收一片报一次",
            Arrays.asList("1/3", "2/3", "3/3"), progress);
    }

    @Test
    public void aFailedShardIsRetriedWithExponentialBackoff() throws Exception {
        Path game = Files.createTempDirectory("qz-driver-retry");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(22), 1, HEADER);
        byte[] expected = new byte[] {0x7F, 0x2A};
        FakeChannel channel = new FakeChannel();
        channel.failuresLeft.put(Integer.valueOf(0), Integer.valueOf(2));
        channel.frames.put(Integer.valueOf(0), frame(0, 1, new byte[] {0x2A}));
        RecordingDelay delay = new RecordingDelay();
        Recorder recorder = new Recorder();

        ShardReceptionDriver.start(
            reception, new byte[] {0x7F}, digestOf(expected), policy(), channel, delay, recorder, null);

        assertEquals("退避必须是 base×2^(n-1)", Arrays.asList(Long.valueOf(100L), Long.valueOf(200L)), delay.waits);
        assertEquals("同一片被请求三次（两次失败 + 一次成功）",
            Arrays.asList(Integer.valueOf(0), Integer.valueOf(0), Integer.valueOf(0)), channel.requested);
        assertArrayEquals(expected, recorder.bytes);
        assertNull(recorder.failure);
    }

    @Test
    public void exhaustedRetriesReportFailureAndKeepTheStagedShardsForResume() throws Exception {
        Path game = Files.createTempDirectory("qz-driver-exhausted");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(23), 1, HEADER);
        FakeChannel channel = new FakeChannel();
        channel.failuresLeft.put(Integer.valueOf(0), Integer.valueOf(99));
        RecordingDelay delay = new RecordingDelay();
        Recorder recorder = new Recorder();

        ShardReceptionDriver.start(
            reception, new byte[] {0x7F}, digestOf(new byte[] {0x7F}), policy(), channel, delay, recorder, null);

        assertNotNull("重试用尽必须收口", recorder.failure);
        assertNull(recorder.bytes);
        assertEquals("最多尝试 3 次", 3, channel.requested.size());
        assertTrue("暂存必须保留（同一 requestId 可续收）", Files.isDirectory(reception.directory()));
        assertEquals(0, reception.receivedCount());
    }

    @Test
    public void aCorruptFrameIsRetriedInsteadOfFailingTheWholeCapture() throws Exception {
        Path game = Files.createTempDirectory("qz-driver-corrupt");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(24), 1, HEADER);
        byte[] good = frame(0, 1, new byte[] {0x5A});
        byte[] corrupt = good.clone();
        corrupt[corrupt.length - 1] ^= 0x7F;
        byte[] expected = new byte[] {0x7F, 0x5A};
        FakeChannel channel = new FakeChannel();
        channel.corruptOnce.put(Integer.valueOf(0), corrupt);
        channel.frames.put(Integer.valueOf(0), good);
        RecordingDelay delay = new RecordingDelay();
        Recorder recorder = new Recorder();

        ShardReceptionDriver.start(
            reception, new byte[] {0x7F}, digestOf(expected), policy(), channel, delay, recorder, null);

        assertArrayEquals("坏帧只触发重试，不报废整次捕获", expected, recorder.bytes);
        assertNull(recorder.failure);
        assertEquals(Arrays.asList(Long.valueOf(100L)), delay.waits);
    }

    @Test
    public void aDigestMismatchDiscardsTheWholeReception() throws Exception {
        Path game = Files.createTempDirectory("qz-driver-digest");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(26), 1, HEADER);
        FakeChannel channel = new FakeChannel();
        channel.frames.put(Integer.valueOf(0), frame(0, 1, new byte[] {0x0A}));
        RecordingDelay delay = new RecordingDelay();
        Recorder recorder = new Recorder();

        ShardReceptionDriver.start(
            reception,
            new byte[] {0x7F},
            digestOf(new byte[] {0x7F, 0x0B}),
            policy(),
            channel,
            delay,
            recorder,
            null);

        assertNotNull("摘要不符必须收口为失败", recorder.failure);
        assertNull("绝不交付半成品", recorder.bytes);
        assertFalse("摘要不符必须整目录丢弃", Files.exists(reception.directory()));
    }

    @Test
    public void cancelStopsFurtherRequestsAndIgnoresInFlightReplies() throws Exception {
        Path game = Files.createTempDirectory("qz-driver-cancel");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(25), 2, HEADER);
        HangingChannel channel = new HangingChannel();
        RecordingDelay delay = new RecordingDelay();
        Recorder recorder = new Recorder();

        ShardReceptionDriver driver = ShardReceptionDriver.start(
            reception, new byte[] {0x7F}, digestOf(new byte[] {0x7F, 0x01, 0x02}), policy(), channel, delay, recorder, null);
        assertEquals(Arrays.asList(Integer.valueOf(0)), channel.requested);

        driver.cancel();
        assertTrue(driver.isFinished());
        channel.pending.frame(frame(0, 2, new byte[] {0x01}));

        assertEquals("取消后不得再发请求", 1, channel.requested.size());
        assertNull(recorder.bytes);
        assertNull(recorder.failure);
        assertEquals("取消后不再收片", 0, reception.receivedCount());
    }

    /**
     * <b>attempt 必须逐片复位</b>（第 66 路 R66-O1：删掉 {@code attempt = 1} 后全仓 0 红）。
     *
     * <p>不复位时，第一片重试过的会话会把累积的 attempt 带到后续片——后续片的首次失败就少一次重试机会、
     * 退避也按更大的 attempt 计算。</p>
     */
    @Test
    public void theAttemptCounterResetsForEachShard() throws Exception {
        Path game = Files.createTempDirectory("qz-driver-attempt-reset");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(27), 2, HEADER);
        byte[] expected = new byte[] {0x7F, 0x01, 0x02};
        FakeChannel channel = new FakeChannel();
        channel.frames.put(Integer.valueOf(0), frame(0, 2, new byte[] {0x01}));
        channel.frames.put(Integer.valueOf(1), frame(1, 2, new byte[] {0x02}));
        // 两片各失败一次：第一片的失败会把 attempt 推到 2，成功后若不复位，第二片的首次失败就会等
        // base×2 而不是 base——这才是 attempt 复位的区分力所在（只让第二片失败时两种实现都等 base，
        // 变异存活；本条实测过 M30）。
        channel.failuresLeft.put(Integer.valueOf(0), Integer.valueOf(1));
        channel.failuresLeft.put(Integer.valueOf(1), Integer.valueOf(1));
        RecordingDelay delay = new RecordingDelay();
        Recorder recorder = new Recorder();

        ShardReceptionDriver.start(
            reception, new byte[] {0x7F}, digestOf(expected), policy(), channel, delay, recorder, null);

        assertEquals("每片首次失败都从 base 起等待（attempt 逐片复位）",
            Arrays.asList(Long.valueOf(100L), Long.valueOf(100L)), delay.waits);
        assertEquals("请求顺序：片 0 失败→成功、片 1 失败→成功",
            Arrays.asList(
                Integer.valueOf(0), Integer.valueOf(0), Integer.valueOf(1), Integer.valueOf(1)),
            channel.requested);
        assertArrayEquals(expected, recorder.bytes);
        assertNull(recorder.failure);
    }

    /**
     * <b>取消后已排定的重试不得再执行</b>（第 66 路 R66-O2：三处 {@code finished} 入口检查当时全无承重；
     * 第三处 {@code failed()} 由 {@code cancelIgnoresALateFailureAfterTheRetriesAreExhausted} 钉住，第 68 路 F3）。
     *
     * <p>这是取消语义里最危险的一路：退避任务已经排定，取消发生在等待窗口内。</p>
     */
    @Test
    public void cancelStopsAlreadyScheduledRetries() throws Exception {
        Path game = Files.createTempDirectory("qz-driver-cancel-retry");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(28), 1, HEADER);
        FakeChannel channel = new FakeChannel();
        channel.failuresLeft.put(Integer.valueOf(0), Integer.valueOf(99));
        ManualDelay delay = new ManualDelay();
        Recorder recorder = new Recorder();

        ShardReceptionDriver driver = ShardReceptionDriver.start(
            reception, new byte[] {0x7F}, digestOf(new byte[] {0x7F, 0x01}), policy(), channel, delay, recorder, null);
        assertEquals("首次请求已发出", 1, channel.requested.size());
        assertEquals("失败已排定一次退避（尚未执行）", 1, delay.waits.size());
        assertEquals(1, delay.pendingCount());

        driver.cancel();
        delay.flush();

        assertEquals("取消后已排定的重试不得再发请求", 1, channel.requested.size());
        assertNull(recorder.bytes);
        assertNull(recorder.failure);
        assertEquals("取消后不再收片", 0, reception.receivedCount());
    }

    /**
     * <b>取消后「在途回执失败」且重试已用尽，也不得收口</b>（第 68 路 F3：该守卫此前无承重）。
     *
     * <p>这是取消语义的第三处 {@code finished} 入口：{@code failed()} 里若没有取消守卫，
     * 「取消发生在第 3 次请求在途时」会让迟到的失败照常回调 {@code outcome.failed}——违反 {@code Outcome}
     * 契约里的「取消即停」（第 68 路探针实测：现行 {@code outcomes=[]}，去掉守卫则收到
     * {@code failed(boom-3-late)}）。</p>
     */
    @Test
    public void cancelIgnoresALateFailureAfterTheRetriesAreExhausted() throws Exception {
        Path game = Files.createTempDirectory("qz-driver-cancel-late-failure");
        CaptureReception reception = CaptureReception.open(game.toFile(), id(29), 1, HEADER);
        HangingChannel channel = new HangingChannel();
        ManualDelay delay = new ManualDelay();
        Recorder recorder = new Recorder();

        ShardReceptionDriver driver = ShardReceptionDriver.start(
            reception, new byte[] {0x7F}, digestOf(new byte[] {0x7F, 0x01}), policy(), channel, delay, recorder, null);
        channel.pending.failure(new IOException("boom-1"));
        delay.flush();
        channel.pending.failure(new IOException("boom-2"));
        delay.flush();
        assertEquals("重试用尽前的最后一次请求已发出", 3, channel.requested.size());

        driver.cancel();
        channel.pending.failure(new IOException("boom-3-late"));

        assertNull("取消后迟到的失败不得收口", recorder.failure);
        assertTrue(driver.isFinished());
        assertEquals("取消后不得再发请求", 3, channel.requested.size());
        assertNull(recorder.bytes);
    }

    /** 可手动 flush 的延迟：把任务排队，由用例决定何时执行（驱动「取消后已排定的重试」这条路径）。 */
    private static final class ManualDelay implements ShardReceptionDriver.Delay {

        final List<Long> waits = new ArrayList<Long>();
        private final List<Runnable> pending = new ArrayList<Runnable>();

        @Override
        public void schedule(long delayMillis, Runnable task) {
            waits.add(Long.valueOf(delayMillis));
            pending.add(task);
        }

        int pendingCount() {
            return pending.size();
        }

        void flush() {
            List<Runnable> tasks = new ArrayList<Runnable>(pending);
            pending.clear();
            for (Runnable task : tasks) {
                task.run();
            }
        }
    }

    private static ShardRetryPolicy policy() {
        return ShardRetryPolicy.of(3, 100L, 1000L);
    }

    private static byte[] frame(int shardIndex, int shardCount, byte[] payload) {
        return ShardHeader.of(
            shardIndex, shardCount, shardIndex, shardIndex + 1L, payload.length, ShardHeader.crc32(payload))
            .frame(payload);
    }

    private static byte[] digestOf(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 must be available", impossible);
        }
    }
}
