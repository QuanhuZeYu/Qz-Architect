package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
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
 * 运行归属：谁在跑、跑到哪、是不是已经结束——以及<b>旧运行的观测不得覆盖新运行</b>。
 *
 * <p>判据从"序号够新"升级为"<b>属于同一次运行，且不比已知的更旧</b>"。同一份投影会被连续填充 /
 * 移除 / 移动多次，而可靠通道与可丢通道的到达顺序并不保证：旧运行的终态帧、旧查询带回来的视图、
 * 旧运行的受理帧都可能在新运行开始之后才到。没有单调水位，它们会逐个把新运行打掉。</p>
 *
 * <p>下面标 "astra 探针" 的几条，对应用生产类跑出来的真实反例序列——它们在本批修复前<b>全部失败</b>。</p>
 */
public class ProjectionProgressStateTest {

    private static final int EPOCH = 7;

    /** 受理序号：每次运行唯一（服务端 {@code ++nextAttempt} 保证），三种操作共用同一个号段。 */
    private static final long FILL_RUN = 11L;
    private static final long FILL_RUN_2 = 12L;
    private static final long MOVE_RUN = 21L;
    private static final long MOVE_RUN_2 = 22L;
    private static final long REMOVE_RUN = 31L;

    private static final int FILL = Operation.FILL.getCode();
    private static final int MOVE = Operation.MOVE.getCode();
    private static final int REMOVE = Operation.REMOVE.getCode();

    @Test
    public void rejectedRequestDoesNotHideActiveJobAndViewEndsIt() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.updateView(new View(Arrays.asList(
            row(1L, ProjectionState.BUILDING, FILL_RUN),
            row(2L, ProjectionState.BUILDING, FILL_RUN))));
        state.select(1L);
        RunSnapshot first = fillFrame(1L, FILL_RUN, ProgressStage.SNAPSHOT, 2);
        assertTrue(state.receive(first, 10, 100));
        state.requested(1L);
        // 拒绝回执没有运行身份：它回答"你这次请求没被接下"，不是"当前运行结束了"
        assertFalse(state.receipt(Receipt.operated(Operation.FILL, Status.STATE_NOT_ALLOWED, 1L)));
        assertSame(first, state.reading());
        assertTrue(state.receive(first, 11, 200));
        // 切到另一个投影：状态归投影，切走不会抹掉投影 1 的事实
        state.select(2L);
        assertNotSame(first, state.reading());
        assertTrue(state.receive(first, 12, 300));
        state.select(1L);
        assertTrue(state.receive(first, 13, 500));
        // 档位离开在途：读数作废，且该运行的帧不再被接受
        state.updateView(view(ProjectionState.COMPLETE, FILL_RUN));
        assertNull(state.reading());
        assertFalse(state.receive(first, 14, 600));
        state.clear();
        assertNull(state.reading());
        assertFalse(state.receive(first, 16, 900));
    }

    @Test
    public void duplicateFramesCannotRefreshStaleReadingButNewHeartbeatCan() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN));
        // 可靠视图本身就是一次有效读数：面板不该"空等 realtime"（realtime 是可丢的那一路）
        assertNotNull(state.reading());
        assertFalse(state.isAwaiting());
        RunSnapshot reading = fillFrame(1L, FILL_RUN, ProgressStage.APPLY, 2);
        assertTrue(state.receive(reading, 100, 100));
        long expired = 100 + ProjectionProgressState.STALE_NANOS;
        assertFalse(state.isStale(expired - 1));
        assertTrue(state.isStale(expired));
        assertFalse(state.receive(reading, 100, expired));
        assertTrue(state.isStale(expired));
        assertSame(reading, state.reading());
        assertFalse(state.receive(fillFrame(1L, FILL_RUN, ProgressStage.SNAPSHOT, 9), 99, expired));
        assertTrue(state.receive(reading, 101, expired));
        assertFalse(state.isStale(expired));
        // 新序号才是真正的新事实；上一轮的高阶段不能永久阻塞重新开始的低阶段
        assertTrue(state.receive(fillFrame(1L, FILL_RUN, ProgressStage.PREFLIGHT, 0), 102, expired + 1));
    }

    @Test
    public void requestAndTakeoverKeepDistinctLifecycles() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(new View(Collections.singletonList(row(1L, ProjectionState.MARKED, 0L))));
        state.requested(1L);
        assertTrue(state.isRequestPending());
        assertFalse(state.isAwaiting());
        assertFalse(state.receipt(Receipt.operated(Operation.FILL, Status.OWNER_ONLY, 1L)));
        assertFalse(state.isRequestPending());
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN));
        assertTrue(state.receive(fillFrame(1L, FILL_RUN, ProgressStage.APPLY, 2), 1, 0));
        // 接管请求回执同样没有运行身份，不能封住新作业
        assertFalse(state.receipt(Receipt.operated(Operation.FILL, Status.STATE_NOT_ALLOWED, 1L)));
        // 搬运是另一次运行：受理序号前进，旧身份立刻失效
        state.updateView(new View(Collections.singletonList(row(1L, ProjectionState.MOVING, MOVE_RUN))));
        assertFalse(state.receive(fillFrame(1L, FILL_RUN, ProgressStage.APPLY, 3), 2, 1));
        assertTrue(state.receive(moveFrame(1L, MOVE_RUN, ProgressStage.MOVE, 2), 3, 2));
        assertTrue(state.receive(moveFrame(1L, MOVE_RUN, ProgressStage.ROLLBACK, 1), 4, 3));
        // 移除又是另一次运行
        state.updateView(new View(Collections.singletonList(row(1L, ProjectionState.REMOVING, REMOVE_RUN))));
        assertTrue(state.receive(removeFrame(1L, REMOVE_RUN, ProgressStage.REMOVE, 2), 5, 4));
        // 视图里再没有这份投影：它的状态一并丢弃
        state.updateView(new View(Collections.<ProjectionReadout>emptyList()));
        assertNull(state.reading());
    }

    @Test
    public void realtimeSequenceWrapAndReconnectRemainUsable() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN));
        RunSnapshot reading = fillFrame(1L, FILL_RUN, ProgressStage.SNAPSHOT, 0);
        assertTrue(state.receive(reading, Integer.MAX_VALUE, 0));
        assertTrue(state.receive(reading, 0, 1));
        assertFalse(state.receive(reading, Integer.MAX_VALUE, 2));
        state.clear();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN));
        assertTrue(state.receive(reading, 0, 3));
    }

    /** astra 探针：旧终态帧迟到，把新运行的读数清掉（修复前 {@code old_terminal_clears_new_run}）。 */
    @Test
    public void oldTerminalFrameCannotKillTheNextRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN));
        RunSnapshot oldRun = fillFrame(1L, FILL_RUN, ProgressStage.APPLY, 5);
        assertTrue(state.receive(oldRun, 100, 0));
        RunOutcome oldOutcome = new RunOutcome(oldRun.getIdentity(), RunPhase.DONE,
            Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        // 新一轮已经受理
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN_2));
        RunSnapshot nextRun = fillFrame(1L, FILL_RUN_2, ProgressStage.PREFLIGHT, 0);
        assertTrue(state.receive(nextRun, 101, 1));
        // 上一轮的终态迟到：既不得清掉这一轮的读数，也不得把旧终态贴到这一轮上
        assertFalse(state.receipt(Receipt.settled(Operation.FILL, 1L, oldOutcome)));
        assertNull(state.outcome());
        assertSame(nextRun, state.reading());
    }

    /** astra 探针：一份过期的查询结果把身份重新绑回旧运行（修复前 {@code old_view_rebinds_old_run}）。 */
    @Test
    public void staleViewCannotRebindThePreviousRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN_2));
        RunSnapshot nextRun = fillFrame(1L, FILL_RUN_2, ProgressStage.APPLY, 1);
        assertTrue(state.receive(nextRun, 200, 0));
        // 低 attempt 不得覆盖高 attempt
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN));
        assertSame(nextRun, state.reading());
        assertTrue(state.receive(nextRun, 201, 1));
        assertFalse("旧运行的帧仍然被拒",
            state.receive(fillFrame(1L, FILL_RUN, ProgressStage.APPLY, 9), 202, 2));
    }

    /** astra 探针：切走再切回让已终态的运行复活（修复前 {@code select_revives_terminal_run}）。 */
    @Test
    public void selectingAwayAndBackDoesNotReviveATerminalRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.updateView(new View(Arrays.asList(
            row(1L, ProjectionState.BUILDING, FILL_RUN),
            row(2L, ProjectionState.BUILDING, FILL_RUN))));
        state.select(1L);
        RunSnapshot reading = fillFrame(1L, FILL_RUN, ProgressStage.NOTIFY, 9);
        assertTrue(state.receive(reading, 300, 0));
        RunOutcome outcome = new RunOutcome(reading.getIdentity(), RunPhase.DONE,
            Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        assertTrue(state.receipt(Receipt.settled(Operation.FILL, 1L, outcome)));
        assertNull(state.reading());
        assertNotNull(state.outcome());
        // 切走再切回：必须还是"已终态"——切换目标只换看谁，不重建事实
        state.select(2L);
        state.select(1L);
        assertNull(state.reading());
        assertFalse("已终态的运行不得因新序号复活", state.receive(reading, 301, 1));
    }

    /** astra 探针：新受理之后旧读数仍在（修复前 {@code accepted_new_run_keeps_old_reading}）。 */
    @Test
    public void acceptedRunDiscardsThePreviousReadingAndOutcome() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN));
        RunSnapshot reading = fillFrame(1L, FILL_RUN, ProgressStage.NOTIFY, 9);
        assertTrue(state.receive(reading, 400, 0));
        RunOutcome outcome = new RunOutcome(reading.getIdentity(), RunPhase.FAILED,
            Status.PLACEMENT_FAILED, ResultDetail.none(), RunCounters.unknown());
        assertTrue(state.receipt(Receipt.settled(Operation.FILL, 1L, outcome)));
        assertNotNull(state.outcome());
        // 新受理：旧读数与旧终态都不再属于当前事实
        RunIdentity next = new RunIdentity(EPOCH, 1L, FILL, FILL_RUN_2);
        assertTrue(state.receipt(Receipt.accepted(Operation.FILL, Status.SUCCESS, 1L, next)));
        assertNull(state.reading());
        assertNull("旧终态不得跟着新运行继续显示", state.outcome());
    }

    /** astra 探针：换代之后新世代从 0 编号的帧被旧水位挡住。 */
    @Test
    public void newEpochAcceptsSequenceZeroFromItsOwnCounter() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN));
        assertTrue(state.receive(fillFrame(1L, FILL_RUN, ProgressStage.APPLY, 1), 100, 0));
        // 服务端重启：可靠视图建立新世代，序号从 0 重新开始
        int nextEpoch = EPOCH + 1;
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN, nextEpoch));
        assertTrue("换代后新世代的序号 0 必须可用",
            state.receive(snapshot(nextEpoch, 1L, FILL, FILL_RUN, ProgressStage.PREFLIGHT, 0), 0, 1));
        assertFalse("旧世代的帧此后一律拒收",
            state.receive(fillFrame(1L, FILL_RUN, ProgressStage.APPLY, 2), 101, 2));
    }

    /**
     * 视图读不出运行信息时不得吊销整轮归属。
     *
     * <p>但"保留"只针对<b>同一次运行</b>的观测缺口；档位一旦离开在途，这次运行就结束了，读数随之作废。</p>
     */
    @Test
    public void missingRunInViewKeepsTheCurrentRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN));
        RunSnapshot reading = fillFrame(1L, FILL_RUN, ProgressStage.APPLY, 3);
        assertTrue(state.receive(reading, 500, 0));
        state.updateView(new View(Collections.singletonList(rowWithoutRun(1L, ProjectionState.BUILDING))));
        assertSame("视图缺运行信息不得清掉当前读数", reading, state.reading());
        assertTrue("视图缺运行信息不得拒收该次运行的后续帧",
            state.receive(fillFrame(1L, FILL_RUN, ProgressStage.APPLY, 4), 501, 1));
        state.updateView(view(ProjectionState.COMPLETE, FILL_RUN));
        assertNull(state.reading());
        assertFalse(state.receive(fillFrame(1L, FILL_RUN, ProgressStage.APPLY, 5), 502, 2));
    }

    /** 可靠视图带回的读数要能直接被采纳：realtime 是可丢的，查询才是可靠通道。 */
    @Test
    public void reliableViewRestoresTheReadingWithoutRealtime() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN));
        assertNotNull("可靠视图本身就是一次有效读数，HUD 不该干等 realtime", state.reading());
        assertFalse(state.isAwaiting());
        assertFalse(state.isStale(0L));
    }

    /** 同一投影连续两次同类变更必须得到不同身份（移除与移动没有批次号可退）。 */
    @Test
    public void consecutiveRunsOfTheSameChangeGetDistinctIdentities() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(new View(Collections.singletonList(row(1L, ProjectionState.MOVING, MOVE_RUN))));
        RunSnapshot first = moveFrame(1L, MOVE_RUN, ProgressStage.MOVE, 4);
        assertTrue(state.receive(first, 600, 0));
        state.updateView(new View(Collections.singletonList(row(1L, ProjectionState.MOVING, MOVE_RUN_2))));
        assertNotSame(first, state.reading());
        assertFalse("上一次移动的帧即使序号更新也必须被拒", state.receive(first, 601, 1));
        assertTrue(state.receive(moveFrame(1L, MOVE_RUN_2, ProgressStage.MOVE, 5), 602, 2));
    }

    @Test
    public void staleRunFramesCannotPaintOverTheNextRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN));
        RunSnapshot oldRun = fillFrame(1L, FILL_RUN, ProgressStage.APPLY, 5);
        assertTrue(state.receive(oldRun, 700, 0));
        // 第二次填充受理：身份换成新受理序号，旧运行的帧即使序号更大也必须被拒
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN_2));
        assertFalse(state.receive(oldRun, 701, 1));
        RunSnapshot newRun = fillFrame(1L, FILL_RUN_2, ProgressStage.PREFLIGHT, 0);
        assertTrue(state.receive(newRun, 702, 2));
        // 服务端换代：上一代的读数不得画到新一代上
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN_2, EPOCH + 1));
        assertFalse(state.receive(newRun, 703, 3));
    }

    @Test
    public void finishedRunDoesNotReviveOnNewSequence() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, FILL_RUN));
        RunSnapshot reading = fillFrame(1L, FILL_RUN, ProgressStage.NOTIFY, 9);
        assertTrue(state.receive(reading, 800, 0));
        RunIdentity identity = reading.getIdentity();
        assertTrue(state.receipt(Receipt.settled(Operation.FILL, 1L,
            new RunOutcome(identity, RunPhase.DONE, Status.SUCCESS,
                ResultDetail.none(), RunCounters.unknown()))));
        assertNull(state.reading());
        assertNotNull("终态可查询", state.outcome());
        assertFalse("终态之后的新序号不得让它复活", state.receive(reading, 801, 1));
    }

    private static RunSnapshot snapshot(int epoch, long projection, int operation, long attempt,
        ProgressStage phase, long done) {
        return new RunSnapshot(
            new RunIdentity(epoch, projection, operation, attempt),
            RunPhase.INSTALLING, phase, -1, done, 10L, RunWait.NONE, 0L,
            RunCounters.unknown(), ResultDetail.none());
    }

    private static RunSnapshot fillFrame(long projection, long attempt, ProgressStage phase, long done) {
        return snapshot(EPOCH, projection, FILL, attempt, phase, done);
    }

    private static RunSnapshot moveFrame(long projection, long attempt, ProgressStage phase, long done) {
        return snapshot(EPOCH, projection, MOVE, attempt, phase, done);
    }

    private static RunSnapshot removeFrame(long projection, long attempt, ProgressStage phase, long done) {
        return snapshot(EPOCH, projection, REMOVE, attempt, phase, done);
    }

    private static View view(ProjectionState state, long attempt) {
        return view(state, attempt, EPOCH);
    }

    private static View view(ProjectionState state, long attempt, int epoch) {
        return new View(Collections.singletonList(row(1L, state, attempt, epoch)));
    }

    private static ProjectionReadout row(long id, ProjectionState state, long attempt) {
        return row(id, state, attempt, EPOCH);
    }

    private static ProjectionReadout row(long id, ProjectionState state, long attempt, int epoch) {
        return row(id, state, attempt, epoch, runOf(id, state, attempt, epoch), null);
    }

    /** 观测缺口：视图说"在途"，但不给运行身份、也不给读数。 */
    private static ProjectionReadout rowWithoutRun(long id, ProjectionState state) {
        return row(id, state, 0L, EPOCH, null, null);
    }

    private static ProjectionReadout row(long id, ProjectionState state, long attempt, int epoch,
        RunSnapshot run, RunOutcome outcome) {
        RunIdentity identity = run != null ? run.getIdentity()
            : outcome != null ? outcome.getIdentity() : null;
        return new ProjectionReadout(id, "owner", state, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), null, 0, 0, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList(), run, outcome, identity);
    }

    /** 视图里的运行快照：身份与投影档位决定的操作类型一致。 */
    private static RunSnapshot runOf(long id, ProjectionState state, long attempt, int epoch) {
        if (state == ProjectionState.BUILDING) {
            return snapshot(epoch, id, FILL, attempt, ProgressStage.PREFLIGHT, 0);
        }
        if (state == ProjectionState.MOVING) {
            return snapshot(epoch, id, MOVE, attempt, ProgressStage.PREFLIGHT, 0);
        }
        if (state == ProjectionState.REMOVING) {
            return snapshot(epoch, id, REMOVE, attempt, ProgressStage.PREFLIGHT, 0);
        }
        return null;
    }
}
