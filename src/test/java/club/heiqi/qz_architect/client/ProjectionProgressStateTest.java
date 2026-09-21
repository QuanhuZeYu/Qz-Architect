package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProgressStage;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWait;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;

/**
 * 防止重复操作隐藏在途作业、旧帧冻结新作业以及断线残留。
 *
 * <p>本批起"旧帧"的判据从"序号够新"升级为"<b>属于同一次运行</b>"：同一份投影被连续填充两次时，
 * 上一轮迟到的帧序号可能比新一轮的更大，只按序号判会把它画到新运行上。</p>
 */
public class ProjectionProgressStateTest {

    private static final int EPOCH = 7;
    private static final long BATCH = 3L;

    @Test
    public void rejectedRequestDoesNotHideActiveJobAndViewEndsIt() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.updateView(new View(Arrays.asList(row(1, ProjectionState.BUILDING), row(2, ProjectionState.BUILDING))));
        state.select(1);
        RunSnapshot first = fillReading(1L, ProgressStage.SNAPSHOT, 2);
        assertTrue(state.receive(first, 10, 100));
        state.requested(1);
        // 拒绝回执没有运行身份：它回答"你这次请求没被接下"，不是"当前运行结束了"
        state.receipt(Receipt.operated(Operation.FILL, Status.STATE_NOT_ALLOWED, 1L));
        assertSame(first, state.reading());
        assertTrue(state.receive(first, 11, 200));
        state.select(2);
        assertNull(state.reading());
        assertFalse(state.receive(first, 12, 300));
        state.select(1);
        assertFalse(state.receive(first, 11, 400));
        assertTrue(state.receive(first, 13, 500));
        state.updateView(view(ProjectionState.COMPLETE));
        assertNull(state.reading());
        assertFalse(state.receive(first, 14, 600));
        state.updateView(view(ProjectionState.BUILDING));
        assertFalse(state.receive(first, 13, 700));
        RunSnapshot next = fillReading(1L, ProgressStage.PREFLIGHT, 0);
        assertTrue(state.receive(next, 15, 800));
        state.clear();
        assertNull(state.reading());
        assertFalse(state.receive(first, 16, 900));
    }

    @Test
    public void duplicateFramesCannotRefreshStaleReadingButNewHeartbeatCan() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1);
        state.updateView(view(ProjectionState.BUILDING));
        assertTrue(state.isAwaiting());
        RunSnapshot reading = fillReading(1L, ProgressStage.APPLY, 2);
        assertTrue(state.receive(reading, 100, 100));
        long expired = 100 + ProjectionProgressState.STALE_NANOS;
        assertFalse(state.isStale(expired - 1));
        assertTrue(state.isStale(expired));
        assertFalse(state.receive(reading, 100, expired));
        assertTrue(state.isStale(expired));
        assertSame(reading, state.reading());
        assertFalse(state.receive(fillReading(1L, ProgressStage.SNAPSHOT, 9), 99, expired));
        assertTrue(state.receive(reading, 101, expired));
        assertFalse(state.isStale(expired));
        // 新序号才是真正的新事实；上一轮的高阶段不能永久阻塞重新开始的低阶段
        assertTrue(state.receive(fillReading(1L, ProgressStage.PREFLIGHT, 0), 102, expired + 1));
    }

    @Test
    public void requestAndTakeoverKeepDistinctLifecycles() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1);
        state.updateView(view(ProjectionState.MARKED));
        state.requested(1);
        assertTrue(state.isRequestPending());
        assertFalse(state.isAwaiting());
        state.receipt(Receipt.operated(Operation.FILL, Status.OWNER_ONLY, 1L));
        assertFalse(state.isRequestPending());
        state.updateView(view(ProjectionState.BUILDING));
        assertTrue(state.receive(fillReading(1L, ProgressStage.APPLY, 2), 1, 0));
        // 接管请求回执同样没有运行身份，不能封住新作业
        state.receipt(Receipt.operated(Operation.FILL, Status.STATE_NOT_ALLOWED, 1L));
        state.updateView(view(ProjectionState.MOVING));
        assertNull(state.reading());
        assertTrue(state.receive(moveReading(1L, ProgressStage.PREFLIGHT, 0), 2, 1));
        assertTrue(state.receive(moveReading(1L, ProgressStage.MOVE, 2), 3, 2));
        assertTrue(state.receive(moveReading(1L, ProgressStage.ROLLBACK, 1), 4, 3));
        state.updateView(view(ProjectionState.REMOVING));
        assertTrue(state.receive(removeReading(1L, ProgressStage.REMOVE, 2), 5, 4));
        assertTrue(state.receive(removeReading(1L, ProgressStage.ROLLBACK_FINALIZE, 1), 6, 5));
        state.updateView(new View(Collections.<ProjectionReadout>emptyList()));
        assertNull(state.reading());
    }

    @Test
    public void realtimeSequenceWrapAndReconnectRemainUsable() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1);
        state.updateView(view(ProjectionState.BUILDING));
        RunSnapshot reading = fillReading(1L, ProgressStage.SNAPSHOT, 0);
        assertTrue(state.receive(reading, Integer.MAX_VALUE, 0));
        assertTrue(state.receive(reading, 0, 1));
        assertFalse(state.receive(reading, Integer.MAX_VALUE, 2));
        state.clear();
        state.select(1);
        state.updateView(view(ProjectionState.BUILDING));
        assertTrue(state.receive(reading, 0, 3));
    }

    /**
     * <b>上一轮的迟到帧不得画到这一轮上</b>——本批新增身份判定的直接目的。
     *
     * <p>两次填充的批次不同（批次是单调递增的幂等键），因此身份不同；即使旧帧的序号更大也要拒。</p>
     */
    @Test
    public void staleRunFramesCannotPaintOverTheNextRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1);
        state.updateView(view(ProjectionState.BUILDING, BATCH));
        RunSnapshot oldRun = fillReading(1L, ProgressStage.APPLY, 5);
        assertTrue(state.receive(oldRun, 100, 0));

        // 第二次填充受理：视图里的运行身份换成新批次
        state.updateView(view(ProjectionState.BUILDING, BATCH + 1));
        assertNull("换 run 后旧读数必须作废", state.reading());
        assertFalse("旧批次的帧即使序号更新也必须被拒",
            state.receive(fillReading(1L, ProgressStage.APPLY, 6), 101, 1));
        RunSnapshot newRun = snapshot(1L, 1L, Operation.FILL.getCode(), BATCH + 1,
            ProgressStage.PREFLIGHT, 0);
        assertTrue(state.receive(newRun, 102, 2));

        // 服务端重启：世代不同即是另一次会话，不得互相比较
        state.updateView(view(ProjectionState.BUILDING, BATCH + 1, EPOCH + 1));
        assertFalse("上一代的读数不得画到新一代上",
            state.receive(newRun, 103, 3));
    }

    /**
     * <b>已终态的 run 不会因为新序号复活</b>。
     *
     * <p>终态帧把当前运行清空，因此后续任何同身份的帧都过不了归属判定——不需要额外写一个
     * "复活判据"，这正是"先归属、再看内容"顺序的价值。</p>
     */
    @Test
    public void finishedRunDoesNotReviveOnNewSequence() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1);
        state.updateView(view(ProjectionState.BUILDING));
        RunSnapshot reading = fillReading(1L, ProgressStage.NOTIFY, 9);
        assertTrue(state.receive(reading, 10, 0));

        RunIdentity identity = reading.getIdentity();
        state.receipt(Receipt.settled(Operation.FILL, 1L,
            new RunOutcome(identity, RunPhase.DONE, Status.SUCCESS,
                ResultDetail.none(), RunCounters.unknown())));
        assertNull(state.reading());
        assertTrue("终态可查询", state.outcome() != null);
        assertFalse("终态之后的新序号不得让它复活", state.receive(reading, 11, 1));
    }

    private static RunSnapshot reading(long id, ProgressStage phase, long done) {
        return fillReading(id, phase, done);
    }

    private static RunSnapshot fillReading(long id, ProgressStage phase, long done) {
        return snapshot(id, id, Operation.FILL.getCode(), BATCH, phase, done);
    }

    private static RunSnapshot moveReading(long id, ProgressStage phase, long done) {
        return snapshot(id, id, Operation.MOVE.getCode(), 0L, phase, done);
    }

    private static RunSnapshot removeReading(long id, ProgressStage phase, long done) {
        return snapshot(id, id, Operation.REMOVE.getCode(), 0L, phase, done);
    }

    private static RunSnapshot snapshot(long projection, long identityProjection, int operation,
        long batch, ProgressStage phase, long done) {
        return snapshot(EPOCH, projection, identityProjection, operation, batch, phase, done);
    }

    private static RunSnapshot snapshot(int epoch, long projection, long identityProjection,
        int operation, long batch, ProgressStage phase, long done) {
        return new RunSnapshot(
            new RunIdentity(epoch, identityProjection, operation, batch),
            RunPhase.INSTALLING, phase, -1, done, 10L, RunWait.NONE, 0L,
            RunCounters.unknown(), ResultDetail.none());
    }

    private static View view(ProjectionState state) {
        return view(state, BATCH);
    }

    private static View view(ProjectionState state, long batch) {
        return view(state, batch, EPOCH);
    }

    private static View view(ProjectionState state, long batch, int epoch) {
        return new View(Collections.singletonList(row(1, state, batch, epoch)));
    }

    private static ProjectionReadout row(long id, ProjectionState state) {
        return row(id, state, BATCH, EPOCH);
    }

    private static ProjectionReadout row(long id, ProjectionState state, long batch, int epoch) {
        return new ProjectionReadout(id, "owner", state, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), null, 0, 0, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList(), runOf(id, state, batch, epoch));
    }

    /** 视图里的运行快照：身份与 {@code receive} 的帧一致，操作类型与投影档位匹配。 */
    private static RunSnapshot runOf(long id, ProjectionState state, long batch, int epoch) {
        // REMOVE / MOVE 不是批式操作：它们的运行身份批次恒为 0（见 RunIdentity 的比较规则）
        if (state == ProjectionState.REMOVING) {
            return snapshot(epoch, id, id, Operation.REMOVE.getCode(), 0L, ProgressStage.PREFLIGHT, 0);
        }
        if (state == ProjectionState.MOVING) {
            return snapshot(epoch, id, id, Operation.MOVE.getCode(), 0L, ProgressStage.PREFLIGHT, 0);
        }
        if (state == ProjectionState.BUILDING) {
            return snapshot(epoch, id, id, Operation.FILL.getCode(), batch, ProgressStage.PREFLIGHT, 0);
        }
        // 待填充 / 已完成没有在途运行：视图里的 run 为空
        return null;
    }
}
