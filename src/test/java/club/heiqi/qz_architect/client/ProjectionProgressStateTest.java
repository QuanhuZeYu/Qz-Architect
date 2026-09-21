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
    private static final long ATTEMPT = 3L;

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
     * <p>两次填充的受理序号不同，因此身份不同；即使旧帧的序号更大也要拒。</p>
     */
    @Test
    public void staleRunFramesCannotPaintOverTheNextRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1);
        state.updateView(view(ProjectionState.BUILDING, ATTEMPT));
        RunSnapshot oldRun = fillReading(1L, ProgressStage.APPLY, 5);
        assertTrue(state.receive(oldRun, 100, 0));

        // 第二次填充受理：视图里的运行身份换成新受理序号
        state.updateView(view(ProjectionState.BUILDING, ATTEMPT + 1));
        assertNull("换 run 后旧读数必须作废", state.reading());
        assertFalse("旧运行的帧即使序号更新也必须被拒",
            state.receive(fillReading(1L, ProgressStage.APPLY, 6), 101, 1));
        RunSnapshot newRun = snapshot(1L, 1L, Operation.FILL.getCode(), ATTEMPT + 1,
            ProgressStage.PREFLIGHT, 0);
        assertTrue(state.receive(newRun, 102, 2));

        // 服务端重启：世代不同即是另一次会话，不得互相比较
        state.updateView(view(ProjectionState.BUILDING, ATTEMPT + 1, EPOCH + 1));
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

    /**
     * <b>同一投影连续两次同类变更必须得到不同身份</b>。
     *
     * <p>移除与移动没有批次号——身份若退回"用批次号（对它们恒为某个常量）"，两次运行会撞成同一个，
     * 上一次的迟到帧就又能画到这一次上。这条判据只有受理序号能闭合。</p>
     */
    @Test
    public void consecutiveRunsOfTheSameChangeGetDistinctIdentities() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1);
        state.updateView(new View(Collections.singletonList(row(1, ProjectionState.MOVING, ATTEMPT, EPOCH))));
        RunSnapshot first = moveReading(1L, ProgressStage.MOVE, 4);
        assertTrue(state.receive(first, 20, 0));

        // 第二次移动受理：受理序号前进一格，视图随之换身份
        state.updateView(new View(Collections.singletonList(
            row(1, ProjectionState.MOVING, ATTEMPT + 1, EPOCH))));
        assertNull("换身份后旧读数必须作废", state.reading());
        assertFalse("上一次移动的帧即使序号更新也必须被拒",
            state.receive(moveReading(1L, ProgressStage.MOVE, 5), 21, 1));
        assertTrue(state.receive(
            snapshot(1L, 1L, Operation.MOVE.getCode(), ATTEMPT + 1, ProgressStage.MOVE, 5), 22, 2));
    }

    /**
     * <b>视图读不出运行快照时不得吊销整轮归属</b>。
     *
     * <p>服务端的快照查询失败会返回"没有在途运行"，而运行期间没有周期性的视图广播：若这里跟着把身份
     * 清掉，该次运行的 realtime 帧会被全部拒收，直到运行结束都不恢复——一次读数失败被放大成整轮空白。
     * 档位仍在途时保留原身份，档位离开在途才清。</p>
     */
    @Test
    public void missingRunInViewKeepsTheCurrentRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1);
        state.updateView(view(ProjectionState.BUILDING));
        RunSnapshot reading = fillReading(1L, ProgressStage.APPLY, 3);
        assertTrue(state.receive(reading, 30, 0));

        state.updateView(new View(Collections.singletonList(
            row(1, ProjectionState.BUILDING, ATTEMPT, EPOCH, null))));
        assertSame("视图缺身份不得清掉当前读数", reading, state.reading());
        assertTrue("视图缺身份不得拒收该次运行的后续帧",
            state.receive(fillReading(1L, ProgressStage.APPLY, 4), 31, 1));

        state.updateView(view(ProjectionState.COMPLETE));
        assertNull(state.reading());
        assertFalse(state.receive(fillReading(1L, ProgressStage.APPLY, 5), 32, 2));
    }

    private static RunSnapshot reading(long id, ProgressStage phase, long done) {
        return fillReading(id, phase, done);
    }

    private static RunSnapshot fillReading(long id, ProgressStage phase, long done) {
        return snapshot(id, id, Operation.FILL.getCode(), ATTEMPT, phase, done);
    }

    private static RunSnapshot moveReading(long id, ProgressStage phase, long done) {
        return snapshot(id, id, Operation.MOVE.getCode(), ATTEMPT, phase, done);
    }

    private static RunSnapshot removeReading(long id, ProgressStage phase, long done) {
        return snapshot(id, id, Operation.REMOVE.getCode(), ATTEMPT, phase, done);
    }

    private static RunSnapshot snapshot(long projection, long identityProjection, int operation,
        long batch, ProgressStage phase, long done) {
        return snapshot(EPOCH, projection, identityProjection, operation, batch, phase, done);
    }

    private static RunSnapshot snapshot(int epoch, long projection, long identityProjection,
        int operation, long attempt, ProgressStage phase, long done) {
        return new RunSnapshot(
            new RunIdentity(epoch, identityProjection, operation, attempt),
            RunPhase.INSTALLING, phase, -1, done, 10L, RunWait.NONE, 0L,
            RunCounters.unknown(), ResultDetail.none());
    }

    private static View view(ProjectionState state) {
        return view(state, ATTEMPT);
    }

    private static View view(ProjectionState state, long batch) {
        return view(state, batch, EPOCH);
    }

    private static View view(ProjectionState state, long batch, int epoch) {
        return new View(Collections.singletonList(row(1, state, batch, epoch)));
    }

    private static ProjectionReadout row(long id, ProjectionState state) {
        return row(id, state, ATTEMPT, EPOCH);
    }

    private static ProjectionReadout row(long id, ProjectionState state, long attempt, int epoch) {
        return row(id, state, attempt, epoch, runOf(id, state, attempt, epoch));
    }

    /** 显式给运行快照的版本：{@code run} 为 null 表示"这一次视图读不出运行"。 */
    private static ProjectionReadout row(
        long id, ProjectionState state, long attempt, int epoch, RunSnapshot run) {
        return new ProjectionReadout(id, "owner", state, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), null, 0, 0, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList(), run);
    }

    /** 视图里的运行快照：身份与 {@code receive} 的帧一致，操作类型与投影档位匹配。 */
    private static RunSnapshot runOf(long id, ProjectionState state, long attempt, int epoch) {
        // 三种操作各自占用一个受理序号（见 RunIdentity）：移除与移动没有批次号，序号同样必须为正
        if (state == ProjectionState.REMOVING) {
            return snapshot(epoch, id, id, Operation.REMOVE.getCode(), attempt, ProgressStage.PREFLIGHT, 0);
        }
        if (state == ProjectionState.MOVING) {
            return snapshot(epoch, id, id, Operation.MOVE.getCode(), attempt, ProgressStage.PREFLIGHT, 0);
        }
        if (state == ProjectionState.BUILDING) {
            return snapshot(epoch, id, id, Operation.FILL.getCode(), attempt, ProgressStage.PREFLIGHT, 0);
        }
        // 待填充 / 已完成没有在途运行：视图里的 run 为空
        return null;
    }
}
