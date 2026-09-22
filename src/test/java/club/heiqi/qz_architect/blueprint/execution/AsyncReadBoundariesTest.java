package club.heiqi.qz_architect.blueprint.execution;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.capture.LocalCaptureReadPort;
import club.heiqi.qz_architect.blueprint.capture.ObservationResult;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprintTest;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;

/**
 * 异步读取边界的真实行为防线：完成恰一次、回调只经 owner 邮箱、败者租约归还、越界拒绝。
 * 断言都是行为（交付计数、执行线程、租约计数），不写字面快照。
 */
public class AsyncReadBoundariesTest {

    private static final ExecutionBudget ONCE_PER_CALL = () -> true;

    @Test
    public void cellReadsDeliverExactlyOnceThroughTheOwnerMailbox() throws Exception {
        IndexedBlueprint source = validatedSource();
        OwnerMailbox mailbox = new OwnerMailbox();
        SerialCellReadPort port = new SerialCellReadPort(source, mailbox);
        List<ReadResult<CubicCell>> seen = new ArrayList<ReadResult<CubicCell>>();
        port.request(0L, seen::add);
        port.advance(ONCE_PER_CALL);
        assertTrue("回调只投递 owner 邮箱：排空前不得执行", seen.isEmpty());
        assertEquals(1, mailbox.drain(16));
        assertEquals(1, seen.size());
        assertSame(ReadResult.Kind.SUCCEEDED, seen.get(0).kind());
        assertNotNull(seen.get(0).value());
        // 再推进不产生第二份完成
        port.advance(ONCE_PER_CALL);
        mailbox.drain(16);
        assertEquals("完成必须恰一次", 1, seen.size());
        source.close();
    }

    @Test
    public void cancellationCompetesExactlyOnceAndTheLateValueReleasesItsLease() throws Exception {
        OwnerMailbox mailbox = new OwnerMailbox();
        CountingLease lease = new CountingLease();
        AtomicInteger reads = new AtomicInteger();
        LocalCaptureReadPort port = new LocalCaptureReadPort(
            (x, y, z) -> {
                reads.incrementAndGet();
                return content();
            }, mailbox);
        RegionBounds scope = RegionBounds.at(0, 0, 0, 4, 4, 4);
        List<ReadResult<ObservationResult>> seen = new ArrayList<ReadResult<ObservationResult>>();
        // 取消是请求语义：在途观察照常执行，但成功与取消竞争恰一次交付
        PendingRead racing = port.request(1L, 1L, 1L, scope, seen::add);
        racing.cancel();
        port.advance(ONCE_PER_CALL);
        mailbox.drain(16);
        assertEquals("成功与取消竞争恰一次交付", 1, seen.size());
        assertSame(ReadResult.Kind.CANCELLED, seen.get(0).kind());
        assertEquals("取消不能中断已在途的观察", 1, reads.get());
        // 取消已交付后推进者跳过读取，不再产生值
        PendingRead settled = port.request(2L, 2L, 2L, scope, seen::add);
        settled.cancel();
        mailbox.drain(16);
        port.advance(ONCE_PER_CALL);
        mailbox.drain(16);
        assertEquals("取消交付后推进者跳过读取", 1, reads.get());
        assertEquals(2, seen.size());
        // 迟到成功值败诉时，其带租约值必须被归还（§6.6 迟到结果自持租约责任）
        ReadTicket<ObservationResult> ticket = new ReadTicket<ObservationResult>(mailbox, seen::add);
        ObservationResult late = new ObservationResult(0, 0, 0, content(), lease);
        ticket.cancel();
        ticket.succeed(late);
        mailbox.drain(16);
        assertEquals("败者不得再次交付", 3, seen.size());
        assertEquals("败者的带租约值必须被归还", 1, lease.closes.get());
    }

    @Test
    public void failedReadsDeliverTheFailureExactlyOnce() {
        OwnerMailbox mailbox = new OwnerMailbox();
        CellSource broken = new CellSource() {
            @Override public BlueprintHeader getHeader() {
                return new BlueprintHeader(club.heiqi.qz_architect.blueprint.model.ContentId.parse(
                    "qz_architect:read_test"), "read", 1, 1, 1);
            }
            @Override public long getCellCount() { return 1L; }
            @Override public CubicCell getCell(long cellIndex) throws IOException {
                throw new IOException("injected read failure");
            }
        };
        SerialCellReadPort port = new SerialCellReadPort(broken, mailbox);
        List<ReadResult<CubicCell>> seen = new ArrayList<ReadResult<CubicCell>>();
        port.request(0L, seen::add);
        port.advance(ONCE_PER_CALL);
        port.advance(ONCE_PER_CALL);
        mailbox.drain(16);
        assertEquals(1, seen.size());
        assertSame(ReadResult.Kind.FAILED, seen.get(0).kind());
        assertTrue(seen.get(0).failure() instanceof IOException);
    }

    @Test
    public void observationOutsideTheScopeFailsWithoutTouchingTheSource() {
        OwnerMailbox mailbox = new OwnerMailbox();
        AtomicInteger reads = new AtomicInteger();
        LocalCaptureReadPort port = new LocalCaptureReadPort(
            (x, y, z) -> {
                reads.incrementAndGet();
                return content();
            }, mailbox);
        List<ReadResult<ObservationResult>> seen = new ArrayList<ReadResult<ObservationResult>>();
        port.request(9L, 0L, 0L, RegionBounds.at(0, 0, 0, 4, 4, 4), seen::add);
        port.advance(ONCE_PER_CALL);
        mailbox.drain(16);
        assertEquals(1, seen.size());
        assertSame("越界必须按失败完成，不静默截断", ReadResult.Kind.FAILED, seen.get(0).kind());
        assertEquals("越界请求不得触碰观察源", 0, reads.get());
    }

    @Test
    public void mailboxExecutesOnlyOnItsOwnerAndKeepsOrder() {
        OwnerMailbox mailbox = new OwnerMailbox();
        List<Integer> order = new ArrayList<Integer>();
        mailbox.post(() -> order.add(1));
        mailbox.post(() -> order.add(2));
        assertTrue("排空前不得执行", order.isEmpty());
        AtomicBoolean outsiderRejected = new AtomicBoolean();
        Thread outsider = new Thread(() -> {
            try {
                mailbox.drain(16);
            } catch (IllegalStateException expected) {
                outsiderRejected.set(true);
            }
        }, "mailbox-outsider");
        outsider.start();
        try {
            outsider.join(10_000L);
        } catch (InterruptedException failure) {
            throw new AssertionError(failure);
        }
        assertTrue("非 owner 排空必须被拒绝", outsiderRejected.get());
        assertEquals("limit=1 只排空一条", 1, mailbox.drain(1));
        assertEquals(1, order.size());
        assertEquals(1, mailbox.drain(16));
        assertEquals("排空保持投递顺序", 2, order.size());
        assertEquals(1, order.get(0).intValue());
        assertEquals(2, order.get(1).intValue());
    }

    @Test
    public void probeFormsCarryExactlyTheirOwnResponsibilities() throws Exception {
        CountingLease lease = new CountingLease();
        ProbeResult ready = ProbeResult.ready(lease);
        assertTrue(ready.ready());
        assertSame(lease, ready.lease());
        ready.close();
        ready.close();
        assertEquals("资源租约归还必须幂等", 1, lease.closes.get());
        ProbeResult waiting = ProbeResult.waiting(WorkAdvance.Wait.RESOURCE);
        assertFalse(waiting.ready());
        assertThrows(IllegalStateException.class, waiting::lease);
        waiting.close();
        ProbeResult failed = ProbeResult.failed(new IOException("probe"));
        assertTrue(failed.failure() instanceof IOException);
        assertThrows(IllegalStateException.class, failed::lease);
        failed.close();
    }

    @Test
    public void observationResultClosesItsLeaseIdempotently() throws Exception {
        CountingLease lease = new CountingLease();
        ObservationResult result = new ObservationResult(1, 2, 3, content(), lease);
        result.close();
        result.close();
        assertEquals(1, lease.closes.get());
        assertNotNull(result.content());
    }

    private static BlueprintContent content() {
        return new BlueprintContent(BlueprintState.empty(), new ComponentData[0]);
    }

    private static IndexedBlueprint validatedSource() throws Exception {
        IndexedBlueprint source = new IndexedBlueprint(
            IndexedBlueprintTest.encodedCells(2), BlueprintDecodePolicy.defaultPolicy());
        while (!source.isReady()) source.advance();
        return source;
    }

    private static final class CountingLease implements AutoCloseable {
        private final AtomicInteger closes = new AtomicInteger();
        @Override public void close() {
            closes.incrementAndGet();
        }
    }
}
