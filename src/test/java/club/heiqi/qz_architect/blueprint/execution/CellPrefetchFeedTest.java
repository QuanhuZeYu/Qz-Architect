package club.heiqi.qz_architect.blueprint.execution;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprintTest;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * 受限异步预取供给（§6.7）的行为防线：按序就绪与单调消费、窗口有界、失败按位携带、
 * 未就绪拒绝与租约归还责任（幂等、失败可重试）。断言都是行为，不写字面快照。
 */
public class CellPrefetchFeedTest {

    private static final ExecutionBudget ONCE_PER_CALL = () -> true;

    @Test
    public void companionReadsCrossTheWindowWithoutAdvancingConsumption() throws Exception {
        byte[] bytes = IndexedBlueprintTest.encodedCells(20);
        Blueprint eager = QzbpCodec.read(new ByteArrayInputStream(bytes), BlueprintDecodePolicy.defaultPolicy());
        IndexedBlueprint lease = validated(bytes);
        CellPrefetchFeed feed = new CellPrefetchFeed(lease, lease, 2, new OwnerMailbox());
        feed.start();
        // 先填满就绪窗口；伙伴回执不能被顺序预取的背压饿死。
        for (int i = 0; i < 4; i++) { feed.advance(ONCE_PER_CALL); feed.drainReady(); }
        assertFalse(feed.requestCompanion(19L));
        for (int i = 0; i < 8 && !feed.requestCompanion(19L); i++) {
            feed.advance(ONCE_PER_CALL); feed.drainReady();
        }
        assertTrue(feed.requestCompanion(19L));
        assertEquals(eager.getCell(19L), feed.getCompanion(19L));
        assertEquals(eager.getCell(0L), feed.getCell(0L));
        // 伙伴读取不淘汰当前消费位，也不能让整份来源驻留。
        assertFalse(feed.isCellReady(10L));
        for (long index = 1L; index < 20L; index++) {
            while (!feed.isCellReady(index)) { feed.advance(ONCE_PER_CALL); feed.drainReady(); }
            feed.getCell(index);
        }
        assertFalse(feed.requestCompanion(0L));
        feed.advance(ONCE_PER_CALL); feed.drainReady();
        assertTrue(feed.requestCompanion(0L));
        assertEquals(eager.getCell(0L), feed.getCompanion(0L));
        feed.close();
        assertThrows(IllegalStateException.class, () -> feed.requestCompanion(1L));
    }

    @Test
    public void prefetchedCellsMatchDirectReadsInMonotonicOrder() throws Exception {
        byte[] qzbp = IndexedBlueprintTest.encodedCells(5);
        Blueprint eager = QzbpCodec.read(new ByteArrayInputStream(qzbp), BlueprintDecodePolicy.defaultPolicy());
        IndexedBlueprint lease = validated(qzbp);
        CellPrefetchFeed feed = new CellPrefetchFeed(lease, lease, 2, new OwnerMailbox());
        assertFalse("启动前没有就绪位", feed.isCellReady(0L));
        feed.start();
        for (long index = 0; index < 5L; index++) {
            while (!feed.isCellReady(index)) {
                feed.advance(ONCE_PER_CALL);
                feed.drainReady();
            }
            assertEquals("预取供给的 cell 必须与直接读取逐格一致", eager.getCell(index), feed.getCell(index));
            assertSame("同一 cell 可重复读同一实例", feed.getCell(index), feed.getCell(index));
        }
        feed.close();
    }

    @Test
    public void theWindowBoundsInFlightReadsAndRefusesUnreadyCells() throws Exception {
        IndexedBlueprint lease = validated(IndexedBlueprintTest.encodedCells(5));
        CellPrefetchFeed feed = new CellPrefetchFeed(lease, lease, 2, new OwnerMailbox());
        feed.start();
        feed.advance(ONCE_PER_CALL);
        feed.drainReady();
        assertTrue(feed.isCellReady(0L));
        assertTrue(feed.isCellReady(1L));
        assertFalse("窗口 2：第三格不得提前就绪", feed.isCellReady(2L));
        assertThrows("未就绪必须拒绝而不是同步读", IllegalStateException.class, () -> feed.getCell(2L));
        feed.getCell(0L);
        feed.getCell(0L);
        // 背压：不消费时就绪缓存顶多保留「窗口＋当前可重读一格」，第四格不得挤进来
        feed.advance(ONCE_PER_CALL);
        feed.drainReady();
        assertTrue(feed.isCellReady(2L));
        feed.advance(ONCE_PER_CALL);
        feed.drainReady();
        assertFalse("就绪缓存有界：第四格不得越过窗口高水位", feed.isCellReady(3L));
        // 消费推进腾出位置，第四格才进入就绪缓存
        feed.getCell(1L);
        feed.advance(ONCE_PER_CALL);
        feed.drainReady();
        assertTrue("消费腾出窗口后补发的下一格就绪", feed.isCellReady(3L));
        feed.close();
    }

    @Test
    public void aReadFailureCarriesAtItsPosition() throws Exception {
        final IOException injected = new IOException("injected read failure");
        CellSource broken = new CellSource() {

            @Override
            public BlueprintHeader getHeader() {
                return new BlueprintHeader(ContentId.parse("qz_architect:prefetch_test"), "read", 1, 1, 1);
            }

            @Override
            public long getCellCount() {
                return 1L;
            }

            @Override
            public CubicCell getCell(long cellIndex) throws IOException {
                throw injected;
            }
        };
        CellPrefetchFeed feed = new CellPrefetchFeed(broken, new CountingLease(), 2, new OwnerMailbox());
        feed.start();
        feed.advance(ONCE_PER_CALL);
        feed.drainReady();
        assertTrue("失败也是按位完成", feed.isCellReady(0L));
        try {
            feed.getCell(0L);
            fail("读取失败必须原样上抛");
        } catch (IOException seen) {
            assertSame("失败不得被改写", injected, seen);
        }
        feed.close();
    }

    @Test
    public void closeReturnsTheLeaseIdempotentlyAndRetriesOnFailure() throws Exception {
        IndexedBlueprint source = validated(IndexedBlueprintTest.encodedCells(2));
        CountingLease lease = new CountingLease();
        CellPrefetchFeed feed = new CellPrefetchFeed(source, lease, 2, new OwnerMailbox());
        feed.start();
        feed.cancel();
        feed.cancel();
        feed.close();
        feed.close();
        assertEquals("租约归还必须恰一次", 1, lease.closes.get());

        FlakyLease flaky = new FlakyLease();
        CellPrefetchFeed retryable = new CellPrefetchFeed(
            validated(IndexedBlueprintTest.encodedCells(2)), flaky, 2, new OwnerMailbox());
        try {
            retryable.close();
            fail("租约归还失败必须响亮");
        } catch (IOException expected) {
            // 责任保留，重复 close 即重试
        }
        retryable.close();
        retryable.close();
        assertEquals("重试成功后不得重复归还", 2, flaky.attempts.get());
    }

    /**
     * 非法上界必须在取得推进权之前被拒绝：否则它会变成一次「永不归还」的推进——端口此后
     * {@code beginAdvance} 恒 false，消费方静默停住（审查 A1）。
     */
    @Test
    public void aNonPositiveBoundNeitherAdvancesNorHoldsTheAdvanceRight() throws Exception {
        IndexedBlueprint lease = validated(IndexedBlueprintTest.encodedCells(2));
        CellPrefetchFeed feed = new CellPrefetchFeed(lease, lease, 2, new OwnerMailbox());
        feed.start();
        try {
            feed.requestAdvance((port, maxReads) -> port.advanceBounded(maxReads), 0);
            fail("非法上界必须响亮拒绝，而不是静默占住推进权");
        } catch (IllegalArgumentException expected) {
            // 契约违规在取权之前暴露
        }
        assertTrue("推进权不得被非法请求占住，否则端口此后永不推进",
            feed.requestAdvance((port, maxReads) -> port.advanceBounded(maxReads), 2));
        feed.drainReady();
        assertTrue(feed.isCellReady(0L));
        feed.close();
    }

    /**
     * 在途读取结束前不得归还来源租约（审查 B1）：§6.7「IO 域持有来源租约并在其完成回执处收敛」，
     * §6.6「取消是请求语义」——已开始的读取不能中断，所以责任留到它结束之后，重复 close 即重试。
     */
    @Test
    public void closeRetainsTheLeaseWhileAReadIsStillInFlight() throws Exception {
        IndexedBlueprint source = validated(IndexedBlueprintTest.encodedCells(2));
        CountingLease lease = new CountingLease();
        CellPrefetchFeed feed = new CellPrefetchFeed(source, lease, 2, new OwnerMailbox());
        feed.start();
        final SerialCellReadPort[] pump = new SerialCellReadPort[1];
        assertTrue(feed.requestAdvance((port, maxReads) -> {
            pump[0] = port;
        }, 2));
        try {
            feed.close();
            fail("在途读取结束前不得归还来源租约");
        } catch (IOException expected) {
            // 责任保留在本对象上
        }
        assertEquals("在途期间不得归还租约", 0, lease.closes.get());
        pump[0].endAdvance();
        feed.close();
        assertEquals("在途读取结束后重试即可归还", 1, lease.closes.get());
    }

    /** 丢弃必须覆盖全部「已排队但还没开始读」的请求：归还租约后它们不得再去碰来源。 */
    @Test
    public void discardingPendingRequestsStopsReadsThatHaveNotStarted() {
        final AtomicInteger reads = new AtomicInteger();
        CellSource source = new CellSource() {

            @Override
            public BlueprintHeader getHeader() {
                return new BlueprintHeader(ContentId.parse("qz_architect:prefetch_test"), "read", 1, 1, 1);
            }

            @Override
            public long getCellCount() {
                return 2L;
            }

            @Override
            public CubicCell getCell(long cellIndex) {
                reads.incrementAndGet();
                throw new AssertionError("a discarded request must not read the source");
            }
        };
        SerialCellReadPort port = new SerialCellReadPort(source, new OwnerMailbox());
        port.request(0L, result -> { });
        port.request(1L, result -> { });
        assertEquals("丢弃必须覆盖全部未开始的请求", 2, port.discardPending());
        assertEquals("丢弃后推进不得再读来源", 0, port.advanceBounded(2));
        assertEquals(0, reads.get());
    }

    private static IndexedBlueprint validated(byte[] qzbp) throws IOException {
        IndexedBlueprint source = new IndexedBlueprint(qzbp, BlueprintDecodePolicy.defaultPolicy());
        while (!source.isReady()) {
            source.advance();
        }
        return source;
    }

    private static final class CountingLease implements AutoCloseable {

        private final AtomicInteger closes = new AtomicInteger();

        @Override
        public void close() {
            closes.incrementAndGet();
        }
    }

    /** 首次归还失败、之后成功的租约：验证「失败保留责任、重复 close 即重试」。 */
    private static final class FlakyLease implements AutoCloseable {

        private final AtomicInteger attempts = new AtomicInteger();

        @Override
        public void close() throws IOException {
            attempts.incrementAndGet();
            if (attempts.get() == 1) {
                throw new IOException("injected lease release failure");
            }
        }
    }
}
