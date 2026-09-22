package club.heiqi.qz_architect.blueprint.execution;

import static org.junit.Assert.*;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException;
import club.heiqi.qz_architect.blueprint.job.JobId;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.transfer.ShardPlan;
import club.heiqi.qz_architect.blueprint.transfer.ShardStore;

/** 真实线程与文件验证预留拒绝、身份隔离及owner停止后的迟到清理，不以接口存在代替行为。 */
public class StageExecutorTest {
    private static final long CAPACITY = 16L * 1024L * 1024L;
    private static final BlueprintDecodePolicy POLICY = BlueprintDecodePolicy.defaultPolicy();
    private static BlueprintHeader header() {
        return new BlueprintHeader(ContentId.parse("qz_architect:stage_test"), "stage", 1, 1, 1, 0, 0, 0);
    }
    private static CubicCell cell() throws IOException {
        return new DenseBlueprintCellSource(header(),
            (x, y, z) -> new BlueprintContent(BlueprintState.empty(), new ComponentData[0])).getCell(0L);
    }

    @Test
    public void invalidReservationDoesNotConsumeCapacityAndOutputCannotExceedItsTicket() throws Exception {
        try (StageExecutor executor = new StageExecutor(4)) {
            StageExecutor.Session first = executor.open(JobId.create(), "source", 3);
            StageExecutor.Session foreign = executor.open(JobId.create(), "source", 3);
            assertThrows(NullPointerException.class,
                () -> first.reserveEncoding(0L, "rules", 0L, 1, null, CAPACITY));
            assertEquals(0, executor.outstandingTasks());
            assertEquals(0L, executor.retainedBytes());
            StageExecutor.Ticket<StageExecutor.EncodedCell> ticket = first.reserveEncoding(
                0L, "rules", CellCost.BASE, 1, POLICY, CAPACITY);
            assertNotNull(ticket);
            assertThrows(IllegalArgumentException.class, () -> foreign.encode(ticket, header(), cell()));
            first.encode(ticket, header(), cell());
            StageExecutor.Completion<StageExecutor.EncodedCell> result = receive(first, ticket);
            assertTrue("实际codec必须被预留票上的1字节上限拒绝", result.failure() instanceof BlueprintTooLargeException);
            assertEquals("完成槽在owner明确释放前不能提前归还", 1, executor.outstandingTasks());
            assertThrows(IllegalStateException.class, () -> first.receive(ticket, 0L, "rules"));
            ticket.close(); first.close(); foreign.close();
            assertEquals(0, executor.outstandingTasks());
            assertEquals(0L, executor.retainedBytes());
        }
    }

    /** 多 session 接纳 floor：饱和下零在途 session 的首任务仍有保底超售槽；单 session 上限不变。 */
    @Test
    public void zeroInflightSessionsKeepTheirAdmissionFloorUnderSaturation() throws Exception {
        try (StageExecutor executor = new StageExecutor(4)) {
            executor.configure(3, CAPACITY);
            StageExecutor.Session alpha = executor.open(JobId.create(), "source", 3);
            StageExecutor.Session beta = executor.open(JobId.create(), "source", 3);
            StageExecutor.Session gamma = executor.open(JobId.create(), "source", 3);
            StageExecutor.Session delta = executor.open(JobId.create(), "source", 3);
            java.util.List<StageExecutor.Ticket<StageExecutor.EncodedCell>> held =
                new java.util.ArrayList<StageExecutor.Ticket<StageExecutor.EncodedCell>>();
            for (int index = 0; index < 3; index++) {
                StageExecutor.Ticket<StageExecutor.EncodedCell> ticket =
                    alpha.reserveEncoding(0L, "rules", CellCost.BASE, 1, POLICY, CAPACITY);
                assertNotNull(ticket);
                held.add(ticket);
            }
            assertNull("单 session 非零在途不得突破普通上限",
                alpha.reserveEncoding(0L, "rules", CellCost.BASE, 1, POLICY, CAPACITY));

            StageExecutor.Ticket<StageExecutor.EncodedCell> betaFirst =
                beta.reserveEncoding(0L, "rules", CellCost.BASE, 1, POLICY, CAPACITY);
            assertNotNull("饱和下零在途 session 的首任务仍有保底超售槽", betaFirst);
            held.add(betaFirst);
            StageExecutor.Ticket<StageExecutor.EncodedCell> gammaFirst =
                gamma.reserveEncoding(0L, "rules", CellCost.BASE, 1, POLICY, CAPACITY);
            assertNotNull(gammaFirst);
            held.add(gammaFirst);
            assertNull("超售槽有界，第四个零在途 session 必须等待",
                delta.reserveEncoding(0L, "rules", CellCost.BASE, 1, POLICY, CAPACITY));

            betaFirst.close();
            StageExecutor.Ticket<StageExecutor.EncodedCell> betaAgain =
                beta.reserveEncoding(0L, "rules", CellCost.BASE, 1, POLICY, CAPACITY);
            assertNotNull("归零在途的 session 重新获得保底", betaAgain);
            held.add(betaAgain);

            for (StageExecutor.Ticket<StageExecutor.EncodedCell> ticket : held) {
                ticket.close();
            }
            alpha.close();
            beta.close();
            gamma.close();
            delta.close();
            assertEquals("票全部归还后在途归零", 0, executor.outstandingTasks());
        }
    }

    @Test
    public void cancelledStoreClosesAfterRunningWriteAndRetriesWithoutOwnerAdvancement() throws Exception {
        Path dir = Files.createTempDirectory("stage-cleanup");
        StageExecutor executor = new StageExecutor(4);
        StageExecutor.Session session = executor.open(JobId.create(), "source", 3);
        ShardPlan plan = ShardPlan.of(1L, 1);
        StageExecutor.StoreLease lease = session.reserveStore(ShardStore.retainedCost(plan, 0), CAPACITY);
        ShardStore store = ShardStore.create(dir, plan, new byte[0]);
        lease.bind(store);
        Path file = store.file();
        CountDownLatch entered = new CountDownLatch(1), proceed = new CountDownLatch(1);
        AtomicInteger closes = new AtomicInteger();
        Thread owner = Thread.currentThread();
        Field handle = ShardStore.class.getDeclaredField("handle");
        handle.setAccessible(true);
        ((RandomAccessFile) handle.get(store)).close();
        RandomAccessFile blocked = new RandomAccessFile(file.toFile(), "rw") {
            @Override public void write(byte[] bytes) throws IOException {
                assertNotSame("IO不得回到owner", owner, Thread.currentThread());
                entered.countDown();
                try {
                    if (!proceed.await(5L, TimeUnit.SECONDS)) throw new IOException("Timed out waiting for test write gate");
                } catch (InterruptedException failure) { throw new IOException(failure); }
                super.write(bytes);
            }
            @Override public void close() throws IOException {
                assertEquals("写未返回时绝不能关闭共享句柄", 0L, proceed.getCount());
                if (closes.incrementAndGet() == 1) throw new IOException("暂时无法关闭");
                super.close();
            }
        };
        handle.set(store, blocked);
        try {
            StageExecutor.Ticket<StageExecutor.EncodedCell> encoding = session.reserveEncoding(
                0L, "rules", CellCost.BASE, 65536, POLICY, CAPACITY);
            session.encode(encoding, header(), cell());
            StageExecutor.Completion<StageExecutor.EncodedCell> encoded = receive(session, encoding);
            assertTrue(encoded.succeeded());
            session.retainOnlyResult(encoding);
            assertNotNull(session.append(0L, "rules", store, encoded.value(), CAPACITY));
            encoding.close();
            assertTrue(entered.await(5L, TimeUnit.SECONDS));
            session.close();
            executor.close();
            assertFalse(lease.isClosed());
            assertEquals(0, closes.get());
            proceed.countDown();
            await(() -> lease.isClosed() && executor.outstandingTasks() == 0);
            assertTrue("关闭失败必须由独立服务重试，不依赖job再tick", closes.get() >= 2);
            assertFalse(Files.exists(file));
            assertEquals(0L, executor.retainedBytes());
        } finally {
            proceed.countDown(); session.close(); executor.close();
            await(() -> lease.isClosed());
            Path root = dir.resolve(".qz-architect-temporary");
            if (Files.exists(root)) Files.delete(root);
            Files.delete(dir);
        }
    }

    @Test
    public void cancelledReservationCannotAcquireAStoreLater() throws Exception {
        Path dir = Files.createTempDirectory("stage-late-bind");
        try (StageExecutor executor = new StageExecutor(4)) {
            StageExecutor.Session session = executor.open(JobId.create(), "source", 3);
            ShardPlan plan = ShardPlan.of(1L, 1);
            StageExecutor.StoreLease lease = session.reserveStore(ShardStore.retainedCost(plan, 0), CAPACITY);
            session.close();
            try (ShardStore store = ShardStore.create(dir, plan, new byte[0])) {
                assertThrows(IllegalStateException.class, () -> lease.bind(store));
            }
            assertEquals(0, executor.outstandingTasks());
        } finally {
            Path root = dir.resolve(".qz-architect-temporary");
            if (Files.exists(root)) Files.delete(root);
            Files.delete(dir);
        }
    }

    @Test
    public void storeCleanupReservationsDoNotStarveOrdinaryStageWork() throws Exception {
        // 回归：清理票走独立控制额度。两个会话仅持 store（各占一张清理票）占满控制额度时，
        // 普通编码预留仍必须成功，否则多会话并发捕获会在「等清理槽释放、清理又等普通槽」上死等。
        // finally 必须先收敛会话与清理责任再删目录：失败路径若不收敛，删目录异常会遮蔽真正断言失败。
        Path dir = Files.createTempDirectory("stage-cleanup-quota");
        StageExecutor executor = new StageExecutor(2);
        ShardPlan plan = ShardPlan.of(1L, 1);
        StageExecutor.Session one = executor.open(JobId.create(), "source", 2);
        StageExecutor.Session two = executor.open(JobId.create(), "source", 2);
        StageExecutor.Session three = executor.open(JobId.create(), "source", 2);
        StageExecutor.StoreLease leaseOne = one.reserveStore(ShardStore.retainedCost(plan, 0), CAPACITY);
        StageExecutor.StoreLease leaseTwo = two.reserveStore(ShardStore.retainedCost(plan, 0), CAPACITY);
        try {
            assertNotNull(leaseOne);
            assertNotNull(leaseTwo);
            leaseOne.bind(ShardStore.create(dir, plan, new byte[0]));
            leaseTwo.bind(ShardStore.create(dir, plan, new byte[0]));
            assertNull("控制额度上限是全局槽位数，超出的清理预留必须被拒",
                three.reserveStore(ShardStore.retainedCost(plan, 0), CAPACITY));
            assertNotNull("清理票占满控制额度时普通编码仍必须可预留",
                one.reserveEncoding(0L, "rules", CellCost.BASE, 1, POLICY, CAPACITY));
            assertNotNull("清理票占满控制额度时普通编码仍必须可预留",
                two.reserveEncoding(0L, "rules", CellCost.BASE, 1, POLICY, CAPACITY));
            one.close(); two.close(); three.close();
            await(() -> leaseOne.isClosed() && leaseTwo.isClosed() && executor.outstandingTasks() == 0);
        } finally {
            one.close(); two.close(); three.close();
            executor.close();
            if (leaseOne != null) await(leaseOne::isClosed);
            if (leaseTwo != null) await(leaseTwo::isClosed);
            Path root = dir.resolve(".qz-architect-temporary");
            if (Files.exists(root)) Files.delete(root);
            Files.delete(dir);
        }
    }

    private static <T extends StageExecutor.Value> StageExecutor.Completion<T> receive(
        StageExecutor.Session session, StageExecutor.Ticket<T> ticket) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);
        while (System.nanoTime() < deadline) {
            StageExecutor.Completion<T> result = session.receive(ticket, 0L, "rules");
            if (result != null) return result;
            Thread.sleep(1L);
        }
        throw new AssertionError("Stage completion did not arrive");
    }
    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(1L);
        assertTrue("Asynchronous cleanup did not finish", condition.getAsBoolean());
    }
}
