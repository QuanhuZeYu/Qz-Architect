package club.heiqi.qz_architect.blueprint.job;

import static org.junit.Assert.*;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.execution.ExecutionBudget;
import club.heiqi.qz_architect.blueprint.execution.WorkAdvance;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprintTest;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/**
 * 三能力面装配的真实行为防线：来源租约的接管与归还、owner 隔离、事件隔离与控制收口。
 * 断言都是行为（计数、可读性、线程拒绝、投递结果），不写接口字面快照。
 */
public class BlueprintJobBoardTest {

    private static final ExecutionBudget BUDGET = () -> true;

    @Test
    public void rejectedPlacementDoesNotTouchTheCallerLease() throws Exception {
        IndexedBlueprint caller = source();
        int before = leases(caller);
        AtomicReference<PlacementRequest> seen = new AtomicReference<PlacementRequest>();
        // 绑定授权上下文拒绝：工厂返回 null
        BlueprintJobBoard board = new BlueprintJobBoard(4, recording(null, null, seen));
        SubmissionResult result = board.submitPlacement(placement(caller));
        assertFalse(result.accepted());
        assertEquals(SubmissionResult.Reject.NOT_AUTHORIZED, result.reject());
        assertEquals("被拒不接管调用者资源：租约计数零变化", before, leases(caller));
        caller.close();
    }

    @Test
    public void acceptedPlacementKeepsReadingAfterCallerClosesItsLease() throws Exception {
        IndexedBlueprint caller = source();
        validate(caller);
        AtomicReference<PlacementRequest> seen = new AtomicReference<PlacementRequest>();
        StepJob job = new StepJob(1);
        BlueprintJobBoard board = new BlueprintJobBoard(4, recording(null, job, seen));
        SubmissionResult result = board.submitPlacement(placement(caller));
        assertTrue(result.accepted());
        caller.close();
        assertThrows(IllegalStateException.class, caller::isReady);
        // 调用者关闭自己的租约不终止作业：作业侧的独立副本仍可读
        IndexedBlueprint jobSource = seen.get().source();
        assertNotSame("作业必须持有独立来源副本", caller, jobSource);
        validate(jobSource);
        assertNotNull(jobSource.getCell(0L));
        JobDriver driver = board.driver(result.handle().id());
        assertNotNull(driver);
        assertEquals(WorkAdvance.Kind.ADVANCED, driver.advance(BUDGET).kind());
        assertEquals(WorkAdvance.Kind.PLAN_COMPLETE, driver.advance(BUDGET).kind());
        assertTrue(result.handle().snapshot().isTerminal());
        assertEquals("作业终态后登记处归还副本：租约计数归零", 0, leases(caller));
    }

    @Test
    public void boardMutationOutsideOwnerIsRejected() throws Exception {
        IndexedBlueprint caller = source();
        StepJob job = new StepJob(1);
        BlueprintJobBoard board = new BlueprintJobBoard(4, recording(null, job, new AtomicReference<PlacementRequest>()));
        SubmissionResult accepted = board.submitPlacement(placement(caller));
        JobHandle handle = accepted.handle();
        JobDriver driver = board.driver(handle.id());
        AtomicReference<Throwable> escaped = new AtomicReference<Throwable>();
        Thread outsider = new Thread(() -> {
            List<Runnable> mutations = new ArrayList<Runnable>();
            mutations.add(() -> board.submitCapture(capture()));
            mutations.add(() -> handle.requestControl(JobControl.CANCEL));
            mutations.add(() -> handle.subscribe(snapshot -> { }));
            mutations.add(() -> driver.advance(BUDGET));
            for (Runnable mutation : mutations) {
                try {
                    mutation.run();
                    escaped.compareAndSet(null, new AssertionError("非 owner 变更未被拒绝"));
                } catch (IllegalStateException expected) {
                    // owner 隔离生效
                } catch (Throwable unexpected) {
                    escaped.compareAndSet(null, unexpected);
                }
            }
        }, "board-outsider");
        outsider.start();
        outsider.join(10_000L);
        assertFalse("隔离检查线程未在期限内结束", outsider.isAlive());
        assertNull("非 owner 的提交/控制/订阅/推进必须被拒绝", escaped.get());
        caller.close();
    }

    @Test
    public void observerFailureIsIsolatedAndDoesNotChangeTheLedger() throws Exception {
        StepJob job = new StepJob(2);
        BlueprintJobBoard board = new BlueprintJobBoard(4, recording(job, null, new AtomicReference<PlacementRequest>()));
        SubmissionResult accepted = board.submitCapture(capture());
        JobHandle handle = accepted.handle();
        List<JobSnapshot> seen = new ArrayList<JobSnapshot>();
        handle.subscribe(snapshot -> { throw new IllegalStateException("observer bug"); });
        handle.subscribe(seen::add);
        JobDriver driver = board.driver(handle.id());
        driver.advance(BUDGET);
        driver.advance(BUDGET);
        assertTrue("坏观察者不得阻断好观察者的投递", seen.size() >= 3);
        long last = seen.get(seen.size() - 1).revision();
        assertEquals("观察者异常不得改变账本水位", handle.snapshot().revision(), last);
    }

    @Test
    public void cancellingSubscriptionStopsDeliveryButNotTheTask() throws Exception {
        StepJob job = new StepJob(1);
        BlueprintJobBoard board = new BlueprintJobBoard(4, recording(job, null, new AtomicReference<PlacementRequest>()));
        JobHandle handle = board.submitCapture(capture()).handle();
        List<JobSnapshot> seen = new ArrayList<JobSnapshot>();
        EventSubscription subscription = handle.subscribe(seen::add);
        subscription.cancel();
        assertTrue(subscription.isCancelled());
        JobDriver driver = board.driver(handle.id());
        driver.advance(BUDGET);
        driver.advance(BUDGET);
        assertTrue("取消订阅不取消任务", handle.snapshot().isTerminal());
        assertEquals("取消后不再投递（只有订阅时的当前水位）", 1, seen.size());
    }

    @Test
    public void capacityAndStructureRejectsCarryNoSideEffects() {
        BlueprintJobBoard tight = new BlueprintJobBoard(1, recording(new StepJob(1), new StepJob(1),
            new AtomicReference<PlacementRequest>()));
        assertTrue(tight.submitCapture(capture()).accepted());
        SubmissionResult crowded = tight.submitCapture(capture());
        assertFalse(crowded.accepted());
        assertEquals(SubmissionResult.Reject.CAPACITY, crowded.reject());
        BlueprintJobBoard board = new BlueprintJobBoard(4, recording(new StepJob(1), null,
            new AtomicReference<PlacementRequest>()));
        CaptureRequest malformed = new CaptureRequest(RegionBounds.at(0, 0, 0, 2, 1, 1), 5L, 0L, 0L,
            new CaptureOptions(ContentId.parse("qz_architect:board_test"), "board"));
        SubmissionResult rejected = board.submitCapture(malformed);
        assertFalse(rejected.accepted());
        assertEquals(SubmissionResult.Reject.MALFORMED, rejected.reject());
    }

    @Test
    public void terminalJobsRefuseFurtherAdvanceAndControl() {
        StepJob job = new StepJob(1);
        BlueprintJobBoard board = new BlueprintJobBoard(4, recording(job, null, new AtomicReference<PlacementRequest>()));
        JobHandle handle = board.submitCapture(capture()).handle();
        JobDriver driver = board.driver(handle.id());
        driver.advance(BUDGET);
        driver.advance(BUDGET);
        assertTrue(handle.snapshot().isTerminal());
        assertNull("终态作业不再提供驱动面", board.driver(handle.id()));
        assertThrows(IllegalStateException.class, () -> driver.advance(BUDGET));
        assertEquals("终态控制回执必须如实", ControlReceipt.TERMINAL, handle.requestControl(JobControl.CANCEL));
    }

    private static IndexedBlueprint source() throws Exception {
        return new IndexedBlueprint(IndexedBlueprintTest.encodedCells(2), BlueprintDecodePolicy.defaultPolicy());
    }

    private static void validate(IndexedBlueprint source) throws IOException {
        while (!source.isReady()) source.advance();
    }

    private static PlacementRequest placement(IndexedBlueprint source) {
        BlueprintHeader header = source.getHeader();
        return new PlacementRequest(source, 0, 0, 0, OrthogonalTransform.identity(),
            PlacementScope.full(header.getSizeX(), header.getSizeY(), header.getSizeZ()), PlacementMode.STRICT);
    }

    private static CaptureRequest capture() {
        return new CaptureRequest(RegionBounds.at(0, 0, 0, 2, 1, 1), 0L, 0L, 0L,
            new CaptureOptions(ContentId.parse("qz_architect:board_test"), "board"));
    }

    private static BlueprintJobBoard.JobFactory recording(StepJob captureJob, StepJob placementJob,
        AtomicReference<PlacementRequest> seen) {
        return new BlueprintJobBoard.JobFactory() {
            @Override public BlueprintJob openCapture(CaptureRequest request) { return captureJob; }
            @Override public BlueprintJob openPlacement(PlacementRequest request) {
                seen.set(request);
                return placementJob;
            }
        };
    }

    /** 租约计数是接管与否的直接事实：拒绝前后必须零变化，终态归还后必须归零。 */
    private static int leases(IndexedBlueprint lease) throws Exception {
        Field definition = IndexedBlueprint.class.getDeclaredField("definition");
        definition.setAccessible(true);
        Object def = definition.get(lease);
        Field leases = def.getClass().getDeclaredField("leases");
        leases.setAccessible(true);
        return leases.getInt(def);
    }

    private static final class StepJob implements BlueprintJob {

        private enum Phase { WORK }

        private final JobLifecycle<Phase> lifecycle = new JobLifecycle<Phase>(Phase.WORK);
        private final int steps;
        private int done;

        StepJob(int steps) {
            this.steps = steps;
        }

        @Override public JobLifecycle<Phase> lifecycle() {
            return lifecycle;
        }

        @Override public WorkAdvance advance(ExecutionBudget budget) {
            if (lifecycle.state().lifecycle() == JobState.Lifecycle.CREATED) {
                lifecycle.start();
            }
            if (done < steps) {
                done++;
                lifecycle.phase(Phase.WORK);
                return WorkAdvance.advanced();
            }
            // 完成也要走收口语义：终结意图 → DRAINING → 责任清空后终态。
            lifecycle.beginDrain(JobState.TerminalIntent.SUCCEEDED, null);
            lifecycle.completeDrain();
            return WorkAdvance.planComplete();
        }
    }
}
