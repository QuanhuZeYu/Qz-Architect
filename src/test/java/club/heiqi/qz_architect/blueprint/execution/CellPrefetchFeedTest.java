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
