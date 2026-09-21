package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.projection.SupplyMode;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.SupplySnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.DemandStatus;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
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

    /** 预算换代沿用可靠视图水位：旧材料清单不得串进新前缀，删除后的迟到清单也不得复活投影。 */
    @Test
    public void lateBudgetViewsCannotMixGenerationsOrReviveDeletedProjection() throws Exception {
        ProjectionProgressState state = new ProjectionProgressState();
        View previous = budgetView(10L, BudgetStatus.VALID, 1L, 100L, "minecraft:stone", 80L);
        assertTrue(state.updateView(previous));
        View recomputing = budgetView(12L, BudgetStatus.PARTIAL, 2L, 20L, "minecraft:dirt", 7L);
        assertTrue(state.updateView(recomputing));
        assertFalse(state.updateView(previous));
        ProjectionReadout partial = state.effectiveView().getProjections().get(0);
        assertEquals(BudgetStatus.PARTIAL, partial.getBudgetStatus());
        assertEquals(2L, partial.getBudgetGeneration());
        assertEquals(20L, partial.getBudgetScannedPrefix());
        assertEquals(100L, partial.getBudgetExpectedVolume());
        assertEquals(1, partial.getMaterials().size());
        assertEquals("minecraft:dirt", partial.getMaterials().get(0).getName());
        assertEquals(7L, partial.getMaterials().get(0).getBudgetPrefix());
        assertEquals(0L, partial.getMaterials().get(0).getBudgetTotal());
        assertEquals("重算不改变已知余额", 40L, partial.getMaterials().get(0).getBufferBalance());

        View completed = budgetView(14L, BudgetStatus.VALID, 2L, 100L, "minecraft:dirt", 60L);
        assertTrue(state.updateView(completed));
        assertFalse("同代迟到前缀也不能顶掉完整结果", state.updateView(recomputing));
        ProjectionReadout valid = state.effectiveView().getProjections().get(0);
        assertEquals(BudgetStatus.VALID, valid.getBudgetStatus());
        assertEquals(2L, valid.getBudgetGeneration());
        assertEquals(1, valid.getMaterials().size());
        assertEquals("minecraft:dirt", valid.getMaterials().get(0).getName());
        assertEquals(60L, valid.getMaterials().get(0).getBudgetTotal());
        assertEquals(40L, valid.getMaterials().get(0).getBufferBalance());
        assertTrue(state.updateView(new View(Collections.<ProjectionReadout>emptyList(), 16L)));
        assertFalse(state.updateView(completed));
        assertTrue(state.effectiveView().getProjections().isEmpty());
    }

    private static View budgetView(long revision, BudgetStatus status, long generation, long prefix,
        String material, long amount) throws Exception {
        ProjectionReadout.MaterialLine line = new ProjectionReadout.MaterialLine(
            material, 0, false, 0L, 40L, amount, status == BudgetStatus.VALID ? amount : 0L, 0L, 0L, 0L);
        ProjectionReadout row = new ProjectionReadout(1L, "owner", ProjectionState.MARKED, 0, 0, 64, 0,
            null, OrthogonalTransform.identity(), 0L, 0L, false, Collections.singletonList(line),
            null, null, null, true, null, 0L, status, generation, prefix, 100L);
        return BlueprintPlacementProtocol.decodeView(BlueprintPlacementProtocol.encodeView(
            new View(Collections.singletonList(row), revision)));
    }

    /** 真实帧交错：两个供料意图各自完成，不清掉 BUILD 的身份、计数或首失败。 */
    @Test
    public void supplyFramesCannotReplaceBuildOrTheOtherSupplyMode() throws Exception {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        RunIdentity build = new RunIdentity(7, 1L, Operation.BUILD.getCode(), 1L);
        RunIdentity normal = new RunIdentity(7, 1L, Operation.FILL.getCode(), 2L, SupplyMode.NORMAL);
        RunIdentity replenish = new RunIdentity(7, 1L, Operation.FILL.getCode(), 2L, SupplyMode.REPLENISH);
        RunSnapshot building = p4Reading(build, 10L, 4L);
        RunSnapshot supplying = p4Reading(normal, 11L, 0L);
        ProjectionReadout row = new ProjectionReadout(1L, "owner", ProjectionState.BUILDING,
            0, 0, 64, 0, null, OrthogonalTransform.identity(), 4L, 10L, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList(), building, null, build,
            true, null, 0L, BudgetStatus.PARTIAL, 1L, 3L, 10L, DemandStatus.VALID,
            Arrays.asList(new SupplySnapshot(SupplyMode.NORMAL, 101L, normal, supplying, null),
                new SupplySnapshot(SupplyMode.REPLENISH, 102L, replenish, null, null)));
        assertTrue(state.updateView(BlueprintPlacementProtocol.decodeView(BlueprintPlacementProtocol.encodeView(
            new View(Collections.singletonList(row), 12L)))));
        assertTrue(state.receive(p4Reading(build, 13L, 5L), 1, 1L));
        assertTrue(state.receive(p4Reading(normal, 14L, 0L), 2, 2L));
        assertTrue(state.receive(p4Reading(replenish, 15L, 0L), 3, 3L));
        assertTrue(build.sameRun(state.reading().getIdentity()));
        assertEquals(5L, state.reading().getDone());
        RunOutcome done = new RunOutcome(replenish, RunPhase.DONE, Status.SUCCESS, ResultDetail.none(),
            new RunCounters(0L, 0L, 0L, 0L, 0L, 30L));
        Receipt settled = new Receipt(Operation.FILL, done.getStatus(), 1L, 102L, done.getDetail(),
            replenish, done, true, 16L, SupplyMode.REPLENISH);
        assertTrue(state.receipt(p4Receipt(settled)));
        assertNotNull(state.supply(SupplyMode.NORMAL).getRun());
        assertEquals(30L, state.supply(SupplyMode.REPLENISH).getOutcome().getCounters().getSupplied());
        assertFalse("供料终态不得复活", state.receive(p4Reading(replenish, 17L, 0L), 4, 4L));
        assertFalse("跨意图的伪 BUILD 不能命中当前身份", state.receive(
            p4Reading(new RunIdentity(7, 1L, Operation.MOVE.getCode(), 1L), 18L, 1L), 5, 5L));
        assertTrue(state.receive(p4Reading(build, 19L, 6L), 6, 6L));
        assertEquals(6L, state.reading().getDone());
    }

    /** 旧查询可晚于新意图，不能以旧终态、首次旧身份或缺席清掉新请求等待。 */
    @Test
    public void olderSupplyQueriesCannotSettleANewerPendingRequest() throws Exception {
        for (boolean accepted : new boolean[] { false, true }) {
            ProjectionProgressState state = new ProjectionProgressState();
            state.select(1L);
            state.updateView(budgetView(1L, BudgetStatus.PARTIAL, 1L, 2L, "minecraft:stone", 2L));
            RunIdentity old = new RunIdentity(7, 1L, Operation.FILL.getCode(), 1L, SupplyMode.NORMAL);
            if (accepted) state.receipt(new Receipt(Operation.FILL, Status.SUCCESS, 1L, 101L,
                ResultDetail.none(), old, null, false, 2L, SupplyMode.NORMAL));
            state.requested(1L, Operation.FILL, SupplyMode.NORMAL, 102L);
            RunOutcome outcome = new RunOutcome(old, RunPhase.DONE, Status.SUCCESS, ResultDetail.none(),
                new RunCounters(0L, 0L, 0L, 0L, 0L, 1L));
            ProjectionReadout row = new ProjectionReadout(1L, "owner", ProjectionState.MARKED,
                0, 0, 64, 0, null, OrthogonalTransform.identity(), 0L, 0L, false,
                Collections.<ProjectionReadout.MaterialLine>emptyList(), null, null, null,
                true, null, 0L, BudgetStatus.PARTIAL, 1L, 3L, 10L, DemandStatus.UNKNOWN,
                Collections.singletonList(new SupplySnapshot(SupplyMode.NORMAL, 101L, old, null, outcome)));
            state.updateView(new View(Collections.singletonList(row), 3L));
            assertTrue(state.isSupplyRequestPending(SupplyMode.NORMAL));
            state.updateView(budgetView(4L, BudgetStatus.PARTIAL, 1L, 2L, "minecraft:stone", 2L));
            assertTrue("没有旧供料行也不证明新请求被拒绝", state.isSupplyRequestPending(SupplyMode.NORMAL));
            state.receipt(new Receipt(Operation.FILL, Status.STATE_NOT_ALLOWED, 1L, 102L,
                ResultDetail.none(), null, null, true, 5L, SupplyMode.NORMAL));
            assertFalse("只有对应请求结论解除等待", state.isSupplyRequestPending(SupplyMode.NORMAL));
            state.updateView(new View(Collections.singletonList(row), 6L));
            assertNotNull("新请求被拒后旧运行仍应可靠收口", state.supply(SupplyMode.NORMAL).getOutcome());
            assertSame("无事件不重建面板行", state.effectiveView().getProjections().get(0),
                state.effectiveView().getProjections().get(0));
        }
    }

    /** NORMAL 与 REPLENISH 各有请求水位，旧拒绝帧不能清掉新请求，也不能碰建造 pending。 */
    @Test
    public void supplyRequestsKeepIndependentPendingAndRejectStaleReceipts() throws Exception {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(budgetView(1L, BudgetStatus.PARTIAL, 1L, 2L, "minecraft:stone", 2L));
        state.requested(1L, Operation.FILL, SupplyMode.NORMAL, 101L);
        state.requested(1L, Operation.FILL, SupplyMode.REPLENISH, 102L);
        state.requested(1L, Operation.BUILD, null, 103L);
        Receipt stale = p4Receipt(new Receipt(Operation.FILL, Status.OWNER_ONLY, 1L, 100L,
            ResultDetail.none(), null, null, true, 0L, SupplyMode.NORMAL));
        assertFalse(state.isCurrentRequest(stale));
        assertFalse(state.receipt(stale));
        assertTrue(state.isSupplyRequestPending(SupplyMode.NORMAL));
        assertTrue(state.isSupplyRequestPending(SupplyMode.REPLENISH));
        assertTrue(state.isRequestPending());
        Receipt rejected = p4Receipt(new Receipt(Operation.FILL, Status.OWNER_ONLY, 1L, 102L,
            ResultDetail.none(), null, null, true, 0L, SupplyMode.REPLENISH));
        assertTrue(state.isCurrentRequest(rejected));
        state.receipt(rejected);
        assertTrue(state.isSupplyRequestPending(SupplyMode.NORMAL));
        assertFalse(state.isSupplyRequestPending(SupplyMode.REPLENISH));
        assertTrue(state.isRequestPending());
        assertEquals(Status.OWNER_ONLY, state.supplyReceipt(SupplyMode.REPLENISH).getStatus());
    }

    private static RunSnapshot p4Reading(RunIdentity id, long revision, long done) throws Exception {
        RunSnapshot snapshot = new RunSnapshot(id, id.getOperation() == Operation.BUILD.getCode()
            ? RunPhase.INSTALLING : RunPhase.PREPARING, null, -1L, done, 10L,
            RunWait.NONE, 0L, new RunCounters(0L, 0L, 0L), ResultDetail.none(), revision);
        return BlueprintPlacementProtocol.decodeProgressPayload(BlueprintPlacementProtocol.encodeProgressPayload(snapshot));
    }

    private static Receipt p4Receipt(Receipt receipt) throws Exception {
        return BlueprintPlacementProtocol.decodeReceipt(BlueprintPlacementProtocol.encodeReceipt(receipt));
    }

    private static final int EPOCH = 7;

    /** 受理序号：每次运行唯一（服务端 {@code ++nextAttempt} 保证），三种操作共用同一个号段。 */
    private static final long BUILD_RUN = 11L;
    private static final long BUILD_RUN_2 = 12L;
    private static final long MOVE_RUN = 21L;
    private static final long MOVE_RUN_2 = 22L;
    private static final long REMOVE_RUN = 31L;

    /**
     * 观测修订号计数器。
     *
     * <p>服务端每产生一次可观测读数就发一个新序号，可靠视图与 realtime 共用它。测试里每次构造读数都取
     * 下一个号，模拟"这一次观测比上一次新"；需要构造<b>迟到的旧清单</b>时用 {@link #viewAt} 固定一个小号。</p>
     */
    private static long observationRevision;

    private static long nextRevision() {
        return ++observationRevision;
    }

    private static final int BUILD = Operation.BUILD.getCode();
    private static final int MOVE = Operation.MOVE.getCode();
    private static final int REMOVE = Operation.REMOVE.getCode();

    @Test
    public void rejectedRequestDoesNotHideActiveJobAndViewEndsIt() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.updateView(new View(Arrays.asList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN),
            row(2L, ProjectionState.BUILDING, BUILD_RUN)), nextRevision()));
        state.select(1L);
        RunSnapshot first = fillFrame(1L, BUILD_RUN, ProgressStage.FINALIZE, 2);
        assertTrue(state.receive(first, 10, 100));
        state.requested(1L, Operation.BUILD, null, 1L);
        // 拒绝回执没有运行身份：它回答"你这次请求没被接下"，不是"当前运行结束了"
        assertFalse(state.receipt(Receipt.operated(Operation.BUILD, Status.STATE_NOT_ALLOWED, 1L)));
        assertSame(first, state.reading());
        // 服务端又发布了一份读数：新的观测修订号 + 新的信封序号。重复投递同一份读数不再算新事实
        assertTrue(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.FINALIZE, 3), 11, 200));
        // 切到另一个投影：状态归投影，切走不会抹掉投影 1 的事实
        state.select(2L);
        assertNotSame(first, state.reading());
        assertTrue(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.FINALIZE, 4), 12, 300));
        state.select(1L);
        assertTrue(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.FINALIZE, 5), 13, 500));
        // 档位离开在途：读数作废，且该运行的帧不再被接受
        state.updateView(view(ProjectionState.COMPLETE, BUILD_RUN));
        assertNull(state.reading());
        assertFalse(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.FINALIZE, 6), 14, 600));
        state.clear();
        assertNull(state.reading());
        assertFalse(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.FINALIZE, 7), 16, 900));
    }

    @Test
    public void duplicateFramesCannotRefreshStaleReadingButNewHeartbeatCan() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        // 可靠视图本身就是一次有效读数：面板不该"空等 realtime"（realtime 是可丢的那一路）
        assertNotNull(state.reading());
        assertFalse(state.isAwaiting());
        RunSnapshot reading = fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 2);
        assertTrue(state.receive(reading, 100, 100));
        long expired = 100 + ProjectionProgressState.STALE_NANOS;
        assertFalse(state.isStale(expired - 1));
        assertTrue(state.isStale(expired));
        assertFalse(state.receive(reading, 100, expired));
        assertTrue(state.isStale(expired));
        assertSame(reading, state.reading());
        assertFalse(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.FINALIZE, 9), 99, expired));
        // 同一份读数（同一观测修订号）重投**不刷新时效**：它没有带来任何新信息。
        // 真正的心跳是服务端又发布了一份新读数
        assertFalse(state.receive(reading, 101, expired));
        assertTrue(state.isStale(expired));
        RunSnapshot heartbeat = fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 2);
        assertTrue(state.receive(heartbeat, 101, expired));
        assertFalse(state.isStale(expired));
        assertSame(heartbeat, state.reading());
        // 新序号才是真正的新事实；上一轮的高阶段不能永久阻塞重新开始的低阶段
        assertTrue(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.PREFLIGHT, 0), 102, expired + 1));
    }

    @Test
    public void requestAndTakeoverKeepDistinctLifecycles() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.MARKED, 0L));
        state.requested(1L, Operation.BUILD, null, 1L);
        assertTrue(state.isRequestPending());
        assertFalse(state.isAwaiting());
        assertFalse(state.receipt(new Receipt(Operation.BUILD, Status.OWNER_ONLY, 1L, 1L,
            ResultDetail.none())));
        assertFalse(state.isRequestPending());
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        assertTrue(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 2), 1, 0));
        // 接管请求回执同样没有运行身份，不能封住新作业
        assertFalse(state.receipt(Receipt.operated(Operation.BUILD, Status.STATE_NOT_ALLOWED, 1L)));
        // 搬运是另一次运行：受理序号前进，旧身份立刻失效
        state.updateView(view(ProjectionState.MOVING, MOVE_RUN));
        assertFalse(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 3), 2, 1));
        assertTrue(state.receive(moveFrame(1L, MOVE_RUN, ProgressStage.MOVE, 2), 3, 2));
        assertTrue(state.receive(moveFrame(1L, MOVE_RUN, ProgressStage.ROLLBACK, 1), 4, 3));
        // 移除又是另一次运行
        state.updateView(view(ProjectionState.REMOVING, REMOVE_RUN));
        assertTrue(state.receive(removeFrame(1L, REMOVE_RUN, ProgressStage.REMOVE, 2), 5, 4));
        // 视图里再没有这份投影：它的状态一并丢弃
        state.updateView(new View(Collections.<ProjectionReadout>emptyList(), nextRevision()));
        assertNull(state.reading());
    }

    @Test
    public void realtimeSequenceWrapAndReconnectRemainUsable() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        RunSnapshot reading = fillFrame(1L, BUILD_RUN, ProgressStage.FINALIZE, 0);
        assertTrue(state.receive(reading, Integer.MAX_VALUE, 0));
        assertTrue(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.FINALIZE, 1), 0, 1));
        assertFalse(state.receive(reading, Integer.MAX_VALUE, 2));
        state.clear();
        state.select(1L);
        // 重连之后可靠视图重建这次运行：新世代的序号水位从 0 重新开始
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        assertTrue(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.FINALIZE, 2), 0, 3));
    }

    /** astra 探针：旧终态帧迟到，把新运行的读数清掉（修复前 {@code old_terminal_clears_new_run}）。 */
    @Test
    public void oldTerminalFrameCannotKillTheNextRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        RunSnapshot oldRun = fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 5);
        assertTrue(state.receive(oldRun, 100, 0));
        RunOutcome oldOutcome = new RunOutcome(oldRun.getIdentity(), RunPhase.DONE,
            Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        // 新一轮已经受理
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN_2));
        RunSnapshot nextRun = fillFrame(1L, BUILD_RUN_2, ProgressStage.PREFLIGHT, 0);
        assertTrue(state.receive(nextRun, 101, 1));
        // 上一轮的终态迟到：既不得清掉这一轮的读数，也不得把旧终态贴到这一轮上
        assertFalse(state.receipt(Receipt.settled(Operation.BUILD, 1L, oldOutcome, nextRevision())));
        assertNull(state.outcome());
        assertSame(nextRun, state.reading());
    }

    /** astra 探针：一份过期的查询结果把身份重新绑回旧运行（修复前 {@code old_view_rebinds_old_run}）。 */
    @Test
    public void staleViewCannotRebindThePreviousRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN_2));
        RunSnapshot nextRun = fillFrame(1L, BUILD_RUN_2, ProgressStage.APPLY, 1);
        assertTrue(state.receive(nextRun, 200, 0));
        // 低 attempt 不得覆盖高 attempt
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        assertSame(nextRun, state.reading());
        assertTrue(state.receive(fillFrame(1L, BUILD_RUN_2, ProgressStage.APPLY, 2), 201, 1));
        assertFalse("旧运行的帧仍然被拒",
            state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 9), 202, 2));
    }

    /** astra 探针：切走再切回让已终态的运行复活（修复前 {@code select_revives_terminal_run}）。 */
    @Test
    public void selectingAwayAndBackDoesNotReviveATerminalRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.updateView(new View(Arrays.asList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN),
            row(2L, ProjectionState.BUILDING, BUILD_RUN)), nextRevision()));
        state.select(1L);
        RunSnapshot reading = fillFrame(1L, BUILD_RUN, ProgressStage.NOTIFY, 9);
        assertTrue(state.receive(reading, 300, 0));
        RunOutcome outcome = new RunOutcome(reading.getIdentity(), RunPhase.DONE,
            Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        assertTrue(state.receipt(Receipt.settled(Operation.BUILD, 1L, outcome, nextRevision())));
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
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        RunSnapshot reading = fillFrame(1L, BUILD_RUN, ProgressStage.NOTIFY, 9);
        assertTrue(state.receive(reading, 400, 0));
        RunOutcome outcome = new RunOutcome(reading.getIdentity(), RunPhase.FAILED,
            Status.PLACEMENT_FAILED, ResultDetail.none(), RunCounters.unknown());
        assertTrue(state.receipt(Receipt.settled(Operation.BUILD, 1L, outcome, nextRevision())));
        assertNotNull(state.outcome());
        // 新受理：旧读数与旧终态都不再属于当前事实
        RunIdentity next = new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN_2);
        assertTrue(state.receipt(
            Receipt.accepted(Operation.BUILD, Status.SUCCESS, 1L, next, nextRevision())));
        assertNull(state.reading());
        assertNull("旧终态不得跟着新运行继续显示", state.outcome());
    }

    /** astra 探针：换代之后新世代从 0 编号的帧被旧水位挡住。 */
    @Test
    public void newEpochAcceptsSequenceZeroFromItsOwnCounter() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        assertTrue(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 1), 100, 0));
        // 服务端重启：可靠视图建立新世代，序号从 0 重新开始
        int nextEpoch = EPOCH + 1;
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN, nextEpoch));
        assertTrue("换代后新世代的序号 0 必须可用",
            state.receive(snapshot(nextEpoch, 1L, BUILD, BUILD_RUN, ProgressStage.PREFLIGHT, 0), 0, 1));
        assertFalse("旧世代的帧此后一律拒收",
            state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 2), 101, 2));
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
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        RunSnapshot reading = fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 3);
        assertTrue(state.receive(reading, 500, 0));
        state.updateView(new View(
            Collections.singletonList(rowWithoutRun(1L, ProjectionState.BUILDING)), nextRevision()));
        assertSame("视图缺运行信息不得清掉当前读数", reading, state.reading());
        assertTrue("视图缺运行信息不得拒收该次运行的后续帧",
            state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 4), 501, 1));
        state.updateView(view(ProjectionState.COMPLETE, BUILD_RUN));
        assertNull(state.reading());
        assertFalse(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 5), 502, 2));
    }

    /** 可靠视图带回的读数要能直接被采纳：realtime 是可丢的，查询才是可靠通道。 */
    @Test
    public void reliableViewRestoresTheReadingWithoutRealtime() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        assertNotNull("可靠视图本身就是一次有效读数，HUD 不该干等 realtime", state.reading());
        assertFalse(state.isAwaiting());
        assertFalse(state.isStale(0L));
    }

    /** 同一投影连续两次同类变更必须得到不同身份（移除与移动没有批次号可退）。 */
    @Test
    public void consecutiveRunsOfTheSameChangeGetDistinctIdentities() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.MOVING, MOVE_RUN));
        RunSnapshot first = moveFrame(1L, MOVE_RUN, ProgressStage.MOVE, 4);
        assertTrue(state.receive(first, 600, 0));
        state.updateView(view(ProjectionState.MOVING, MOVE_RUN_2));
        assertNotSame(first, state.reading());
        assertFalse("上一次移动的帧即使序号更新也必须被拒", state.receive(first, 601, 1));
        assertTrue(state.receive(moveFrame(1L, MOVE_RUN_2, ProgressStage.MOVE, 5), 602, 2));
    }

    @Test
    public void staleRunFramesCannotPaintOverTheNextRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        RunSnapshot oldRun = fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 5);
        assertTrue(state.receive(oldRun, 700, 0));
        // 第二次填充受理：身份换成新受理序号，旧运行的帧即使序号更大也必须被拒
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN_2));
        assertFalse(state.receive(oldRun, 701, 1));
        RunSnapshot newRun = fillFrame(1L, BUILD_RUN_2, ProgressStage.PREFLIGHT, 0);
        assertTrue(state.receive(newRun, 702, 2));
        // 服务端换代：上一代的读数不得画到新一代上
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN_2, EPOCH + 1));
        assertFalse(state.receive(newRun, 703, 3));
    }

    @Test
    public void finishedRunDoesNotReviveOnNewSequence() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        RunSnapshot reading = fillFrame(1L, BUILD_RUN, ProgressStage.NOTIFY, 9);
        assertTrue(state.receive(reading, 800, 0));
        RunIdentity identity = reading.getIdentity();
        assertTrue(state.receipt(Receipt.settled(Operation.BUILD, 1L,
            new RunOutcome(identity, RunPhase.DONE, Status.SUCCESS,
                ResultDetail.none(), RunCounters.unknown()), nextRevision())));
        assertNull(state.reading());
        assertNotNull("终态可查询", state.outcome());
        assertFalse("终态之后的新序号不得让它复活", state.receive(reading, 801, 1));
    }

    /**
     * astra 探针：迟到的 realtime 帧把可靠查询给出的相位退回
     * （修复前 {@code late_realtime_regresses_reliable_view}）。
     */
    @Test
    public void lateRealtimeRegressesReliableView() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        // 先由可靠视图建立这次运行。
        // **不要反过来假设"realtime 一定晚于视图"**：实际依赖的 UILib 调度器对 realtime 与普通信封
        // 分优先级，占住一次 drain 时后入队的 realtime 可以越过先入队的视图/受理。
        // 正确表述是"可丢通道的帧可能早到而被丢弃，可靠视图随后到达时恢复读数"。
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        RunSnapshot early = fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 3);
        RunSnapshot late = fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 5);
        assertTrue(state.receive(early, 100, 0));
        assertTrue(state.receive(late, 101, 1));
        // 可靠查询先给出更新的读数（VERIFY）
        RunSnapshot reliable = fillFrame(1L, BUILD_RUN, ProgressStage.VERIFY, 8);
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN, EPOCH, reliable, null)), nextRevision()));
        assertSame(reliable, state.reading());
        // 迟到的 realtime 帧：信封序号确实更新，但观测修订号更旧 —— 不得把相位退回安装
        assertFalse("迟到的 realtime 帧不得退回可靠读数", state.receive(late, 102, 2));
        assertSame(reliable, state.reading());
    }

    /**
     * astra 探针：一份迟到的同 run 查询把 realtime 给出的新读数退回
     * （修复前 {@code old_same_run_query_regresses_realtime}）。
     */
    @Test
    public void oldSameRunQueryRegressesRealtime() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        long base = nextRevision();
        RunSnapshot atBase = fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 3);
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN, EPOCH, atBase, null)), base));
        RunSnapshot fresh = fillFrame(1L, BUILD_RUN, ProgressStage.VERIFY, 8);
        assertTrue(state.receive(fresh, 200, 1));
        assertSame(fresh, state.reading());
        // 同一份旧清单再次到达：修订号不比已采纳的更新 ⇒ 整份丢弃，读数不被退回
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN, EPOCH, atBase, null)), base));
        assertSame("旧清单不得把读数退回", fresh, state.reading());
    }

    /** astra 探针：过时的"已离开在途"清单清掉当前运行的水位（修复前 {@code old_idle_view_erases_new_run}）。 */
    @Test
    public void staleIdleViewCannotEraseTheAcceptedRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        // 先取旧号再取新号：观测修订号必须为正（0 已被构造器判为非法）
        long stale = nextRevision();
        long fresh = nextRevision();
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN)), fresh));
        RunSnapshot reading = fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 3);
        assertTrue(state.receive(reading, 300, 0));
        // 一份更旧的清单说这份投影已经回到待填充：它旧，不得清掉当前运行
        state.updateView(viewAt(stale, ProjectionState.MARKED, 0L));
        assertSame("旧清单不得清掉当前运行", reading, state.reading());
        assertTrue("旧清单之后当前运行的帧仍然可用",
            state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 4), 301, 1));
    }

    /** astra 探针：过时的空清单删掉在途 track（修复前 {@code absence_cleanup_allows_old_run_rebind}）。 */
    @Test
    public void staleAbsentViewCannotDropTheAcceptedRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        long fresh = nextRevision();
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN)), fresh));
        RunSnapshot reading = fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 3);
        assertTrue(state.receive(reading, 302, 0));
        // 更旧的空清单："看不见"只说明它旧，不等于这份投影已经不在了
        state.updateView(new View(Collections.<ProjectionReadout>emptyList(), fresh - 1));
        assertSame("旧空清单不得删掉在途运行", reading, state.reading());
        assertTrue(state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 4), 303, 1));
    }

    /** astra 探针：epoch 0 是合法取值，不得被"未初始化"哨兵吞掉（修复前 {@code legal_epoch_zero_blocks_realtime}）。 */
    @Test
    public void legalEpochZeroAcceptsRealtime() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN, 0)), nextRevision()));
        assertTrue("epoch 0 的会话必须能收到 realtime 帧",
            state.receive(snapshot(0, 1L, BUILD, BUILD_RUN, ProgressStage.APPLY, 1), 0, 0));
    }

    /** astra 探针：对不存在的投影狂发 realtime 帧不得让运行状态表无界增长。 */
    @Test
    public void unknownProjectionsDoNotCreateTracks() throws Exception {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        assertFalse(state.receive(fillFrame(999L, BUILD_RUN, ProgressStage.APPLY, 1), 1, 0));
        for (long id = 1000L; id < 1100L; id++) {
            assertFalse(state.receive(snapshot(EPOCH, id, BUILD, BUILD_RUN, ProgressStage.APPLY, 1),
                (int) (id - 900L), 0));
        }
        assertFalse("拒绝回执同样不得为未知投影建档",
            state.receipt(Receipt.operated(Operation.BUILD, Status.PROJECTION_NOT_FOUND, 2000L)));
        assertEquals("只有视图里那一条", 1, trackCount(state));
    }

    /** 反射读运行状态表的大小：有界性只能由"表没长大"来证明，行为断言看不出来。 */
    private static int trackCount(ProjectionProgressState state) throws Exception {
        java.lang.reflect.Field field = ProjectionProgressState.class.getDeclaredField("tracks");
        field.setAccessible(true);
        return ((java.util.Map<?, ?>) field.get(state)).size();
    }

    private static RunSnapshot snapshot(int epoch, long projection, int operation, long attempt,
        ProgressStage phase, long done) {
        return new RunSnapshot(
            new RunIdentity(epoch, projection, operation, attempt),
            RunPhase.INSTALLING, phase, -1, done, 10L, RunWait.NONE, 0L,
            RunCounters.unknown(), ResultDetail.none(), nextRevision());
    }

    private static RunSnapshot fillFrame(long projection, long attempt, ProgressStage phase, long done) {
        return snapshot(EPOCH, projection, BUILD, attempt, phase, done);
    }

    /**
     * 指定观测修订号的读数。
     *
     * <p><b>为什么需要它</b>：{@link #snapshot} 每次都取一个新号，于是"视图里的快照"会比同一份视图
     * 自身的修订号更新。服务端让视图与其中快照共用同一次 revision，夹具必须保持同源生成序，
     * 否则快照水位会把受理屏障整个遮蔽掉——测试看着在测受理，其实测的是快照（astra 变异实验实测：
     * 删掉受理分支的水位更新，用例仍然绿）。</p>
     */
    private static RunSnapshot snapshotAt(int epoch, long projection, int operation, long attempt,
        ProgressStage phase, long done, long revision) {
        return new RunSnapshot(
            new RunIdentity(epoch, projection, operation, attempt),
            RunPhase.INSTALLING, phase, -1, done, 10L, RunWait.NONE, 0L,
            RunCounters.unknown(), ResultDetail.none(), revision);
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
        return new View(Collections.singletonList(row(1L, state, attempt, epoch)), nextRevision());
    }

    /** 一份观测修订号**固定**的视图：用来构造"迟到的旧清单"（序号不比已采纳的更新）。 */
    private static View viewAt(long revision, ProjectionState state, long attempt) {
        return new View(Collections.singletonList(row(1L, state, attempt, EPOCH)), revision);
    }

    /**
     * 一份**世代与存在性水位都可精确指定**的视图：视图序号与其中快照序号**同源**（都等于 {@code revision}）。
     *
     * <p>换代探针要构造"新世代首份 View 的号高于上一个清单、却低于上一世代的存在性负水位"的夹缝，
     * 连号递增的 {@link #nextRevision()} 取不出来；而同源取号保证裁决不会被快照水位遮蔽——
     * 服务端本来就给视图与其中快照发同一个 revision（见 {@link #snapshotAt} 的说明）。</p>
     */
    private static View viewAtEpoch(long revision, ProjectionState state, long attempt, int epoch) {
        int operation = state == ProjectionState.REMOVING ? REMOVE
            : state == ProjectionState.MOVING ? MOVE : BUILD;
        RunSnapshot run = snapshotAt(epoch, 1L, operation, attempt, ProgressStage.PREFLIGHT, 0, revision);
        return new View(Collections.singletonList(row(1L, state, attempt, epoch, run, null)), revision);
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
            OrthogonalTransform.identity(), 0, 0, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList(), run, outcome, identity);
    }

    /** 视图里的运行快照：身份与投影档位决定的操作类型一致（修订号与视图自身无关，各自递增）。 */
    private static RunSnapshot runOf(long id, ProjectionState state, long attempt, int epoch) {
        if (state == ProjectionState.BUILDING) {
            return snapshot(epoch, id, BUILD, attempt, ProgressStage.PREFLIGHT, 0);
        }
        if (state == ProjectionState.MOVING) {
            return snapshot(epoch, id, MOVE, attempt, ProgressStage.PREFLIGHT, 0);
        }
        if (state == ProjectionState.REMOVING) {
            return snapshot(epoch, id, REMOVE, attempt, ProgressStage.PREFLIGHT, 0);
        }
        return null;
    }

    /**
     * astra 探针：一份"比上一个清单新、却比受理旧"的迟到清单，不得擦掉刚受理的运行。
     *
     * <p>序列：BUILDING 清单 rev10 →（服务端生成 MARKED 清单 rev11）→ 受理 rev12 → 迟到的 rev11。
     * 清单 11 <b>比清单 10 新</b>，所以只比上一个清单的判据会照它执行清退；但它 <b>比受理（12）旧</b>，
     * 没有资格说"这次运行已经不在途"。</p>
     *
     * <p><b>判据必须是"当前运行的读数仍然可用"</b>：只断"更小 attempt 的终态被拒"是假绿——
     * {@code maxAttempt} 本来就会拒它，即使活动身份已经被清退，那条断言也照样是绿的
     * （astra 把生产的 {@code clearActivity} 强制调进去之后实测：断言仍绿）。</p>
     */
    @Test
    public void aListNewerThanTheLastOneButOlderThanTheAcceptanceCannotEraseTheRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        long firstView = nextRevision();
        // **初始快照与 firstView 同号**：服务端让视图与其中快照共用同一次 revision。若这里让快照
        // 另取一个新号，presenceRevision 会被它抬高到受理之上，受理屏障就再也测不到了
        RunSnapshot initial = snapshotAt(EPOCH, 1L, BUILD, BUILD_RUN, ProgressStage.PREFLIGHT, 0, firstView);
        long staleView = nextRevision();
        long acceptRevision = nextRevision();
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN, EPOCH, initial, null)), firstView));
        RunIdentity acceptedRun = new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN);
        assertTrue(state.receipt(
            Receipt.accepted(Operation.BUILD, Status.SUCCESS, 1L, acceptedRun, acceptRevision)));
        // 清单 11 比清单 10 新，所以它被采纳；但它是"受理之前生成的"，那一行不得清退已受理的运行
        assertTrue("清单 11 比清单 10 新，仍是有效清单",
            state.updateView(viewAt(staleView, ProjectionState.MARKED, 0L)));
        // 真判据：当前运行的后续读数仍然可用。清退会把活动 attempt 归零，那样这里会因 attempt 不匹配被拒
        RunSnapshot frame = fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 5);
        assertTrue("受理之后当前运行的读数仍必须可用", state.receive(frame, 300, 0));
        assertSame(frame, state.reading());
        // 配套判据：比受理更旧的运行（attempt=3）的终态仍不得生效
        RunOutcome older = new RunOutcome(new RunIdentity(EPOCH, 1L, BUILD, 3L), RunPhase.FAILED,
            Status.PLACEMENT_FAILED, ResultDetail.none(), RunCounters.unknown());
        assertFalse("比受理更旧的运行的终态不得生效",
            state.receipt(Receipt.settled(Operation.BUILD, 1L, older, nextRevision())));
    }

    /**
     * 墓碑：投影被清单判定删除之后，一条迟到的受理回执不得把它重建出来；清单水位真的前进过之后才允许。
     *
     * <p><b>后半段必须让该 id 仍然缺席</b>：若把 id 重新写回清单，{@code updateView} 会先为它建好
     * Track，后续回执根本不进入墓碑分支——即使墓碑永不失效，断言也会是绿的（astra 指出的假绿）。</p>
     */
    @Test
    public void aTombstonedProjectionIsNotRebuiltByALateAcceptance() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        // "迟到"的判据是**回执自己的观测序号**：它在删除之前产生，删除之后才到
        long staleAcceptance = nextRevision();
        long deleteRevision = nextRevision();
        assertTrue(state.updateView(
            new View(Collections.<ProjectionReadout>emptyList(), deleteRevision)));
        RunIdentity late = new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN_2);
        assertFalse("删除之前产生、删除之后才到的受理不得重建运行状态",
            state.receipt(Receipt.accepted(
                Operation.BUILD, Status.SUCCESS, 1L, late, staleAcceptance)));
        // 清单水位真的前进过，而且这份清单里**仍然没有**该 id：墓碑被回收，重建不再被拦。
        // （这条窗口是已知边界：清单前进不证明该 id 重新存在，本批只保证墓碑不会无界保留）
        long later = nextRevision();
        assertTrue("空清单也是被采纳的清单", state.updateView(
            new View(Collections.<ProjectionReadout>emptyList(), later)));
        // **用同一条旧回执证明"回收"，而不是换一条更新鲜的回执**：新鲜回执的序号本来就大于墓碑，
        // 无论墓碑还在不在都会被放行——那样的断言证明不了回收（astra 指出的第二处辨识盲区）。
        // 旧回执只有在墓碑**真的被移除**之后才可能重建 track，因此它才是回收的充分判据。
        assertTrue("墓碑被回收之后，同一条删除前产生的旧受理可以重建运行状态",
            state.receipt(Receipt.accepted(
                Operation.BUILD, Status.SUCCESS, 1L, late, staleAcceptance)));
    }

    /**
     * astra 阻断 B1：墓碑必须**真的被回收**。只判"失效"而不移除，这张表就会随会话内的删除历史
     * 无界增长——真实生产类实测"删除 2000 个投影后 tracks=0 而 tombstones=2000，只有 clear 才清空"。
     *
     * <p>上界 = 最近一次清单删除掉的 id 数：每份清单只会给它这一轮删掉的那些 id 立墓碑，
     * 而这些墓碑在下一份清单被采纳时回收。</p>
     */
    @Test
    public void tombstonesAreRecycledInsteadOfAccumulating() throws Exception {
        ProjectionProgressState state = new ProjectionProgressState();
        for (long id = 1L; id <= 200L; id++) {
            state.select(id);
            state.updateView(new View(Collections.singletonList(
                row(id, ProjectionState.BUILDING, BUILD_RUN)), nextRevision()));
            state.updateView(new View(Collections.<ProjectionReadout>emptyList(), nextRevision()));
        }
        int remaining = tombstoneCount(state);
        assertTrue("墓碑必须随清单前进回收（上界＝最近一次清单删除的数量），实际=" + remaining,
            remaining <= 1);
    }

    /** 反射读墓碑表的大小：B1 的有界性只能由"表没长大"来证明，行为断言看不出来。 */
    private static int tombstoneCount(ProjectionProgressState state) throws Exception {
        java.lang.reflect.Field field = ProjectionProgressState.class.getDeclaredField("tombstones");
        field.setAccessible(true);
        return ((java.util.Map<?, ?>) field.get(state)).size();
    }

    /**
     * astra 阻断 B2：一次运行被合法清退之后，**同一个 attempt** 的旧回执不得让它复活。
     *
     * <p>清退执行 {@code clearActivity}：活动 attempt 归零而 maxAttempt 保留。旧实现的等号分支只问
     * "是不是终态"，于是清退之后（终态标记已被清掉）一条同 attempt 的旧终态回执又能通过并重新 finish。</p>
     */
    @Test
    public void aClearedRunCannotBeRevivedByAnEquallyOldTerminal() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN)), nextRevision()));
        RunOutcome done = new RunOutcome(new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN), RunPhase.DONE,
            Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        assertTrue(state.receipt(Receipt.settled(Operation.BUILD, 1L, done, nextRevision())));
        assertNotNull(state.outcome());
        // 一份**更新**的清单说它已回到待填充：这次运行被合法清退（活动身份归零，maxAttempt 保留）
        long cleared = nextRevision();
        assertTrue(state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.MARKED, 0L)), cleared)));
        assertNull("清退之后终态不再属于当前事实", state.outcome());
        // 同一次运行（attempt 相等）的旧终态回执：不得靠等号分支复活
        assertFalse("已清退的同一次运行不得靠等号分支复活",
            state.receipt(Receipt.settled(Operation.BUILD, 1L, done, nextRevision())));
        assertNull(state.outcome());
    }

    /**
     * astra 阻断 B3：一份"比上一个清单新、却比这次受理旧"的清单，不得靠改档位掐掉当前运行。
     *
     * <p>存在性屏障保住了 Track（不删、不清退），但旧实现的门控仍读**原始清单的那一行**，
     * 于是这份未被采纳的 MARKED 行把后续 realtime 帧挡在 {@code operationMatchesState} 之外。</p>
     */
    @Test
    public void anUnadoptedStateRowCannotSilenceTheCurrentRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        long firstView = nextRevision();
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN)), firstView));
        long staleView = nextRevision();
        long acceptRevision = nextRevision();
        assertTrue(state.receipt(Receipt.accepted(Operation.BUILD, Status.SUCCESS, 1L,
            new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN), acceptRevision)));
        // 迟到的清单：比上一个清单新（会被采纳），但比受理旧（那一行不得改写被采纳的档位）
        assertTrue(state.updateView(viewAt(staleView, ProjectionState.MARKED, 0L)));
        assertTrue("未被采纳的档位不得掐掉当前运行的读数",
            state.receive(fillFrame(1L, BUILD_RUN, ProgressStage.APPLY, 7), 400, 0));
    }

    /**
     * astra 阻断 B3 的原始序列：BUILDING/run3 rev10 → 受理 run4 rev12 → reading13 →
     * 迟到的 run3 COMPLETE rev11 → run4 的 reading14 仍必须可用。
     *
     * <p>旧实现里那份 COMPLETE 清单被采纳之后，门控读到的是它的档位，于是 run4 的实时帧被拒
     * （真实生产类实测 reading14 rejected）。这里同时断"旧终态不得贴到当前运行上"。</p>
     */
    @Test
    public void aStaleCompleteRowCannotSilenceTheNextRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        long firstView = nextRevision();
        long staleView = nextRevision();
        long acceptRevision = nextRevision();
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN)), firstView));
        assertTrue(state.receipt(Receipt.accepted(Operation.BUILD, Status.SUCCESS, 1L,
            new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN_2), acceptRevision)));
        RunSnapshot reading = fillFrame(1L, BUILD_RUN_2, ProgressStage.APPLY, 3);
        assertTrue(state.receive(reading, 700, 0));
        // 迟到的清单说的是**上一次运行**已经完成
        RunOutcome staleOutcome = new RunOutcome(new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN),
            RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        assertTrue("清单 11 比上一个清单新，会被采纳", state.updateView(new View(
            Collections.singletonList(
                row(1L, ProjectionState.COMPLETE, BUILD_RUN, EPOCH, null, staleOutcome)),
            staleView)));
        assertNull("旧运行的终态不得贴到当前运行上", state.outcome());
        assertSame("当前运行的读数必须保留", reading, state.reading());
        assertTrue("旧清单的档位不得掐掉当前运行的后续帧",
            state.receive(fillFrame(1L, BUILD_RUN_2, ProgressStage.APPLY, 4), 701, 1));
    }

    /**
     * astra 阻断 B4：成功 REMOVE 是"先广播删除清单、紧接着发终态回执"——那条终态**比墓碑新**，
     * 说明它产生于删除之后，不得被墓碑吞掉（旧实现只比全局清单水位，正常同序即可丢完成反馈）。
     */
    @Test
    public void aFreshTerminalSurvivesTheDeletionTombstone() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.REMOVING, REMOVE_RUN));
        long deleteRevision = nextRevision();
        assertTrue(state.updateView(
            new View(Collections.<ProjectionReadout>emptyList(), deleteRevision)));
        RunOutcome removed = new RunOutcome(new RunIdentity(EPOCH, 1L, REMOVE, REMOVE_RUN),
            RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        assertTrue("成功 REMOVE 的终态反馈不得被墓碑吞掉",
            state.receipt(Receipt.settled(Operation.REMOVE, 1L, removed, deleteRevision + 1)));
        assertNotNull("终态原因与首失败必须可查", state.outcome());
    }

    /**
     * 控制器据此判断"当前操作目标是否还在"：一份**更新、却比该投影已知事实旧**的空清单，
     * 不得把被采纳过的投影判成不存在——否则 UI 目标会被清掉，而状态类其实保留着它的运行状态。
     *
     * <p>序号按真实生成顺序取：先建立运行的清单，再生成空清单，最后才受理。于是后到的空清单
     * 虽然比上一个清单新（会被采纳），却比该投影已知的事实旧，删除因此被存在性屏障挡下。</p>
     */
    @Test
    public void existsKeepsAProjectionThatAStaleMissingListOmits() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        assertFalse("从没见过的投影不存在", state.exists(42L));
        long firstView = nextRevision();
        long staleEmptyView = nextRevision();
        long acceptRevision = nextRevision();
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN)), firstView));
        assertTrue(state.receipt(Receipt.accepted(Operation.BUILD, Status.SUCCESS, 1L,
            new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN), acceptRevision)));
        assertTrue("被采纳过的投影存在", state.exists(1L));
        // 空清单比上一个清单新（会被采纳），但比该投影已知的事实旧 ⇒ 删除被存在性屏障挡下
        assertTrue(state.updateView(
            new View(Collections.<ProjectionReadout>emptyList(), staleEmptyView)));
        assertTrue("缺项清单不得把被采纳过的投影判成不存在", state.exists(1L));
        // 一份**真的更新**的空清单：删除成立，存在性随之消失
        assertTrue(state.updateView(
            new View(Collections.<ProjectionReadout>emptyList(), nextRevision())));
        assertFalse("被合法删除之后不再存在", state.exists(1L));
    }

    /**
     * astra 阻断 C1：交给列表 / 世界框 / 移动入口的必须是**被采纳的有效清单**，不是最近收到的原始清单。
     *
     * <p>一份"更新、却比该投影已知事实旧"的清单会被整份采纳，但它那一行不得改写交付出去的档位——
     * 否则旧 COMPLETE 行会与保住的当前运行并列显示，旧的缺项清单会让列表与框消失。</p>
     */
    @Test
    public void effectiveViewOnlyCarriesAdoptedRows() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        long first = nextRevision();
        RunSnapshot actual = snapshotAt(EPOCH, 1L, BUILD, BUILD_RUN, ProgressStage.APPLY, 4, first);
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN, EPOCH, actual, null)), first));
        // **序号按真实生成顺序取**：那份 MARKED 清单是在受理之前生成的，只是后到。
        // 若让它的号比受理更大，测的就不是"旧清单被屏障挡下"了
        long stale = nextRevision();
        long acceptRevision = nextRevision();
        assertTrue(state.receipt(Receipt.accepted(Operation.BUILD, Status.SUCCESS, 1L,
            new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN), acceptRevision)));
        assertTrue("这份清单比上一个新，仍是有效清单",
            state.updateView(viewAt(stale, ProjectionState.MARKED, 0L)));
        View effective = state.effectiveView();
        assertNotNull("被采纳过就应当有有效清单", effective);
        assertEquals(1, effective.getProjections().size());
        assertEquals("被屏障挡下的旧行不得改写交付给 UI 的档位",
            ProjectionState.BUILDING, effective.getProjections().get(0).getState());
        assertEquals("目标仍在有效清单里（若用原始旧清单这里会是 -1）",
            0, club.heiqi.qz_architect.client.placement.ProjectionConsole.selectedIndex(effective, 1L));
    }

    /**
     * astra 阻断 C2：**有运行记账不等于投影存在**。
     *
     * <p>真实序列（顺序无需乱序）：REMOVING 清单 → 成功 REMOVE 的终态 → 删除清单。
     * 终态证明"这次移除完成了"，也就是该投影**已经被删掉**；若把它当成存在事实并抬高存在性屏障，
     * 随后那份删除清单就会被挡下，控制器于是长期保留一个死目标。</p>
     */
    @Test
    public void aRemovedProjectionIsNotPresentEvenWhenItsRemovalTerminalArrivesFirst() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        long removingView = nextRevision();
        long deletionView = nextRevision();
        long terminal = nextRevision();
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.REMOVING, REMOVE_RUN)), removingView));
        assertTrue("在途投影存在", state.exists(1L));
        RunOutcome removed = new RunOutcome(new RunIdentity(EPOCH, 1L, REMOVE, REMOVE_RUN),
            RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        assertTrue(state.receipt(Receipt.settled(Operation.REMOVE, 1L, removed, terminal)));
        assertFalse("成功 REMOVE 之后投影不再存在", state.exists(1L));
        // 删除清单后到：它比终态旧，存在性屏障保住了运行记账（终态与首失败仍可查）
        assertTrue(state.updateView(new View(Collections.<ProjectionReadout>emptyList(), deletionView)));
        assertFalse("删除清单之后它依然不存在", state.exists(1L));
        assertNotNull("运行结果仍要可查", state.outcome());
        assertEquals("已删除的投影不得再出现在交付给 UI 的清单里",
            0, state.effectiveView().getProjections().size());
    }

    /**
     * astra 阻断 C3：可靠视图抢先记下终态之后，**同一次运行的终态回执仍要把反馈交付一次**。
     *
     * <p>视图不产生反馈——完成 / 失败提示与失败定位只能由回执承载。防重只该挡住"重复的同一条"，
     * 不该把"第一次到达的那条"一起吞掉；而更旧的运行仍然整条不采信。</p>
     */
    @Test
    public void aTerminalReceiptStillDeliversFeedbackAfterTheViewFinishedFirst() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        RunOutcome done = new RunOutcome(new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN),
            RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        // 可靠视图先把终态记下（它不产生反馈）
        assertTrue(state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.COMPLETE, BUILD_RUN, EPOCH, null, done)), nextRevision())));
        assertNotNull(state.outcome());
        // 同一次运行的终态回执随后到达：必须交付反馈
        assertTrue("视图抢先 finish 之后，终态回执仍要交付反馈",
            state.receipt(Receipt.settled(Operation.BUILD, 1L, done, nextRevision())));
        // 但重复投递的同一条不得再交付第二遍
        assertFalse("重复的终态回执不再交付第二遍",
            state.receipt(Receipt.settled(Operation.BUILD, 1L, done, nextRevision())));
        // 更旧的运行仍然整条不采信
        RunOutcome older = new RunOutcome(new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN - 1L),
            RunPhase.FAILED, Status.PLACEMENT_FAILED, ResultDetail.none(), RunCounters.unknown());
        assertFalse("更旧的运行终态不得交付反馈",
            state.receipt(Receipt.settled(Operation.BUILD, 1L, older, nextRevision())));
    }

    /**
     * astra 建议 S1：终态回执先到之后，**同一次运行的更新清单仍要能校正档位**。
     *
     * <p>"不必再迁移"（防重）与"不该再更新档位"是两件事。绑在同一个返回值上，这次运行就会永远停在
     * 旧档位，{@code requested} 也因此再不登记——玩家按下按钮看不到"已发送请求"。</p>
     */
    @Test
    public void aLaterViewStillCorrectsTheStateAfterATerminalReceipt() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        RunOutcome done = new RunOutcome(new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN),
            RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        assertTrue(state.receipt(Receipt.settled(Operation.BUILD, 1L, done, nextRevision())));
        // 档位仍是进入前的 BUILDING：requested 会被当成"仍在途"而不登记
        state.requested(1L, Operation.BUILD, null, 1L);
        assertFalse("档位还停在 BUILDING 时不该登记请求", state.isRequestPending());
        // 一份更新的终态清单到达：它不得重复 finish，但必须校正档位
        assertTrue(state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.COMPLETE, BUILD_RUN, EPOCH, null, done)), nextRevision())));
        state.requested(1L, Operation.BUILD, null, 1L);
        assertTrue("档位被校正为 COMPLETE 之后，新的请求应当被登记", state.isRequestPending());
    }

    /**
     * astra 阻断 C2 的后半：服务端明确回答"该 id 不存在"时，本地记账与墓碑一并作废，
     * 否则控制器会停在死目标上反复失败。
     */
    @Test
    public void forgetDropsTheRunBookkeepingOfAProjectionTheServerDenies() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        RunOutcome done = new RunOutcome(new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN),
            RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        state.receipt(Receipt.settled(Operation.BUILD, 1L, done, nextRevision()));
        // **前置条件必须先证明"待清除的东西此刻确实在"**：否则后面断的只是调用前就成立的事实，
        // 把 forget 整个变成空操作也照样绿（astra 变异实验实测：原版用例正是这样失去辨识力的）。
        assertTrue("前置：该投影此刻存在", state.exists(1L));
        assertNotNull("前置：终态此刻可查", state.outcome());
        assertEquals("前置：有效清单里此刻有它", 1, state.effectiveView().getProjections().size());
        state.forget(1L);
        assertFalse("forget 之后它不再存在", state.exists(1L));
        assertNull("forget 之后终态不再可查", state.outcome());
        assertEquals("forget 之后有效清单里不再有它", 0, state.effectiveView().getProjections().size());
    }

    /**
     * forget 还必须清掉墓碑：判据用一条"比墓碑旧"的回执——**留着墓碑它必被拒**。
     *
     * <p>原版用例末尾用一条序号更大的新受理收尾，那条本来就能越过墓碑，因此证明不了墓碑被清掉。</p>
     */
    @Test
    public void forgetClearsTheTombstoneThatWouldOtherwiseRejectTheStaleReceipt() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        long firstView = nextRevision();
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN)), firstView));
        long deleteRevision = nextRevision();
        assertTrue(state.updateView(new View(Collections.<ProjectionReadout>emptyList(), deleteRevision)));
        // 一条"删除之前产生"的旧受理：序号小于墓碑，留着墓碑必被拒
        RunIdentity stale = new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN_2);
        assertFalse("墓碑仍在时，删除前产生的旧受理不得重建",
            state.receipt(Receipt.accepted(Operation.BUILD, Status.SUCCESS, 1L, stale, firstView)));
        state.forget(1L);
        assertTrue("forget 清掉墓碑之后，同一条旧受理才能重建",
            state.receipt(Receipt.accepted(Operation.BUILD, Status.SUCCESS, 1L, stale, firstView)));
    }

    /**
     * astra 阻断 D1：连续两轮运行时，**每一轮自己的终态反馈都要交付一次**。
     *
     * <p>"本运行是否已交付反馈"属于这一次运行。上一轮交付过就留着标记，会让下一轮
     * "终态清单先到、回执后到"这条正常路径被判成"已经交付过"——服务端本来就先广播终态清单再发回执，
     * 而且 COMPLETE 之后允许再次 FILL，所以这条序列不需要任何故障或乱序。</p>
     */
    @Test
    public void eachConsecutiveRunDeliversItsOwnTerminalFeedback() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        RunOutcome first = new RunOutcome(new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN),
            RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.COMPLETE, BUILD_RUN, EPOCH, null, first)), nextRevision()));
        assertTrue("第一轮：视图抢先 finish 之后回执仍交付反馈",
            state.receipt(Receipt.settled(Operation.BUILD, 1L, first, nextRevision())));
        assertFalse("第一轮：重复回执不交付第二遍",
            state.receipt(Receipt.settled(Operation.BUILD, 1L, first, nextRevision())));

        assertTrue(state.receipt(Receipt.accepted(Operation.BUILD, Status.SUCCESS, 1L,
            new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN_2), nextRevision())));
        RunOutcome second = new RunOutcome(new RunIdentity(EPOCH, 1L, BUILD, BUILD_RUN_2),
            RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.COMPLETE, BUILD_RUN_2, EPOCH, null, second)), nextRevision()));
        assertTrue("第二轮自己的终态反馈必须交付（不得继承上一轮的已交付标记）",
            state.receipt(Receipt.settled(Operation.BUILD, 1L, second, nextRevision())));
    }

    /**
     * astra 阻断 D2：成功 REMOVE 之后夹一份"较上一份清单新、却较终态旧"的含项清单，
     * 不得把"它已经不在了"翻转回来。
     *
     * <p>存在与不存在是同一事实的两面，必须共用一个水位；无条件置真会让一份旧清单
     * 把负事实翻回正事实，已删除的投影连同有效行与操作目标一起复活。</p>
     */
    @Test
    public void anOldContainingViewCannotReviveARemovedProjection() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        long removingView = nextRevision();
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.REMOVING, REMOVE_RUN)), removingView));
        assertTrue(state.exists(1L));
        nextRevision();
        nextRevision();
        long terminal = nextRevision();
        RunOutcome removed = new RunOutcome(new RunIdentity(EPOCH, 1L, REMOVE, REMOVE_RUN),
            RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        assertTrue(state.receipt(Receipt.settled(Operation.REMOVE, 1L, removed, terminal)));
        assertFalse("成功 REMOVE 之后不再存在", state.exists(1L));

        long oldContaining = terminal - 1L;
        assertTrue("它确实比上一份清单新，因此整份会被采纳",
            state.updateView(viewAt(oldContaining, ProjectionState.REMOVING, REMOVE_RUN)));
        assertFalse("较旧的含项清单不得复活已删除的投影", state.exists(1L));
        assertEquals("有效清单里也不得重新出现它", 0, state.effectiveView().getProjections().size());

        assertTrue(state.updateView(new View(Collections.<ProjectionReadout>emptyList(), nextRevision())));
        assertFalse("删除清单之后它仍然不存在", state.exists(1L));
    }

    /**
     * astra 阻断 E1：保留 Track 时，以可靠 View **首次建立新 epoch**，这第一份含项清单必须同时建立
     * 新世代运行（epoch / run / readout）与存在性（exists / effectiveView），
     * 而不是先被上一世代的负水位拒绝、再被 reset 擦掉刚写下的水位。
     *
     * <p>序列（序号固定，因为新世代的观测号本来就从自己那台服务端重新开始）：旧 epoch 的 REMOVING 清单
     * rev10 → 成功 REMOVE 的终态回执 rev100（存在性负水位 100）→ 新 epoch 的 BUILDING 清单 rev20。
     * rev20 高于上一个清单（10，因此整份被采纳），却低于旧世代的水位（100）。修复前：epoch / run /
     * readout 都已切到新世代，exists 仍为 false、有效行 0，要等第二份清单才恢复。</p>
     *
     * <p><b>边界</b>：这不是连接层已 {@code clear} 之后的正常换世界路径（那条本就通过），
     * 也不涉及"全局旧 View 水位把整份清单挡掉"的已知窗口——这里整份 View 已经返回 true。</p>
     */
    @Test
    public void aNewEpochFirstReliableContainingViewEstablishesPresenceWithItsRun() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(viewAtEpoch(10L, ProjectionState.REMOVING, REMOVE_RUN, EPOCH));
        assertTrue("前置：旧世代里它在途且存在", state.exists(1L));
        RunOutcome removed = new RunOutcome(new RunIdentity(EPOCH, 1L, REMOVE, REMOVE_RUN),
            RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        assertTrue("前置：成功 REMOVE 的终态回执形成负水位 100",
            state.receipt(Receipt.settled(Operation.REMOVE, 1L, removed, 100L)));
        assertFalse("前置：旧世代已删除", state.exists(1L));

        int nextEpoch = EPOCH + 1;
        assertTrue("新世代首份清单整份被采纳（20 > 上一个清单 10）",
            state.updateView(viewAtEpoch(20L, ProjectionState.BUILDING, BUILD_RUN, nextEpoch)));
        View effective = state.effectiveView();
        assertNotNull(effective);
        assertEquals("有效行必须与新世代运行同时建立", 1, effective.getProjections().size());
        assertEquals("交付出去的那一行必须是新世代的运行", nextEpoch,
            effective.getProjections().get(0).getRun().getIdentity().getEpoch());
        assertTrue("存在性不得被上一世代的负水位否决", state.exists(1L));
        assertNotNull("读数必须已切到新世代", state.reading());
        assertEquals(nextEpoch, state.reading().getIdentity().getEpoch());
        assertEquals(BUILD_RUN, state.reading().getIdentity().getAttempt());
    }

    /**
     * astra 阻断 E1 的另一半：**首个可靠行刚写下的存在性水位不得被同一次 epoch 初始化擦掉**。
     *
     * <p>新 track 的第一行会顺带建立 epoch。修复前 reset 在"该行的存在性已被采纳"之后才跑，把
     * presentRevision 从 10 擦回 −1，于是同一世代内一条**比该行更旧**的成功 REMOVE 终态回执（rev5）
     * 又能把存在性翻负——刚采纳的事实连一个更旧的事实都挡不住。</p>
     *
     * <p>判据落在可观察结果上：那条更旧的终态仍被采纳为这次运行的完成事实（它是同一次运行的终态），
     * 但存在性与有效行必须留在更新的清单事实一侧。</p>
     */
    @Test
    public void anOlderRemovalTerminalCannotEraseTheFirstReliableRowsPresence() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        state.updateView(viewAtEpoch(10L, ProjectionState.REMOVING, REMOVE_RUN, EPOCH));
        assertTrue("前置：首个可靠行已建立存在性", state.exists(1L));
        assertEquals("前置：有效行已在", 1, state.effectiveView().getProjections().size());

        RunOutcome staleRemoved = new RunOutcome(new RunIdentity(EPOCH, 1L, REMOVE, REMOVE_RUN),
            RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        assertTrue("同一次运行的完成事实仍被采纳",
            state.receipt(Receipt.settled(Operation.REMOVE, 1L, staleRemoved, 5L)));
        assertTrue("较旧的成功 REMOVE 回执不得翻转更晚的含项清单事实", state.exists(1L));
        assertEquals("有效行也不得因此消失", 1, state.effectiveView().getProjections().size());
    }

    /**
     * astra 建议 S1（变异 M4）：**受理回执率先换代**时，{@code adoptEpoch} 对 attempt / maxAttempt 的预置
     * 是这次运行进入新世代的唯一入口。
     *
     * <p>视图路径会被 {@code adoptRun} 的"更新的运行"分支顺手写入这两项，从而掩盖这处预置；回执路径只经
     * {@code adoptRun} 的换代分支进入 {@code adoptEpoch} 后就直接返回，没有第二次写入。</p>
     *
     * <p>删掉预置后：attempt 停在 0，新世代的 realtime 帧因
     * {@code identity.getAttempt() != track.attempt} 被全数拒收（第一条断言失败）；maxAttempt 停在 0，
     * 一条**更旧**的运行身份会被误当成"更新的运行"采纳，把已建立的读数冲掉（第二条断言失败）。</p>
     */
    @Test
    public void aReceiptFirstEpochSwitchPresetsTheAcceptedRunsAttempt() {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        // 先有旧世代的 track 与档位：受理回执必须落在已存在的 track 上，才会走 adoptRun 的换代分支
        state.updateView(view(ProjectionState.BUILDING, BUILD_RUN));
        int nextEpoch = EPOCH + 1;
        // 受理回执**率先**换代：它不是视图，adoptEpoch 是这条路径上 attempt / maxAttempt 的唯一预置点
        assertTrue("携带新世代身份的受理回执必须被采纳",
            state.receipt(Receipt.accepted(Operation.BUILD, Status.SUCCESS, 1L,
                new RunIdentity(nextEpoch, 1L, BUILD, BUILD_RUN_2), nextRevision())));

        // 判据一（钉 attempt 的预置）：这条运行的 realtime 帧必须被接受
        RunSnapshot frame = snapshot(nextEpoch, 1L, BUILD, BUILD_RUN_2, ProgressStage.APPLY, 3);
        assertTrue("受理回执率先换代后，该运行的 realtime 帧必须被接受", state.receive(frame, 0, 1));
        assertSame(frame, state.reading());

        // 判据二（钉 maxAttempt 的预置）：同世代里一条**更旧**的运行身份不得再被当成当前运行
        state.updateView(new View(Collections.singletonList(
            row(1L, ProjectionState.BUILDING, BUILD_RUN, nextEpoch)), nextRevision()));
        assertSame("更旧的运行身份不得冲掉新世代已建立的读数", frame, state.reading());
    }

    /**
     * astra 建议 S1（变异 M2）：**换代把存在性屏障归零**，新世代自己的缺项清单才有资格清退旧 track。
     *
     * <p>上一世代的 presenceRevision 可能被成功 REMOVE 的终态回执抬到 100，而新世代的观测号从自己那台
     * 服务端重新开始（这里新世代只有 rev20 的含项清单与 rev60 的缺项清单）。不归零时屏障仍停在 100，
     * 新世代 rev60 的缺项清单会被判成"比已知事实旧"，旧 track 就永远留在表里。</p>
     *
     * <p><b>为什么必须让新世代先有身份</b>：缺项清单本身不带行、不触发 {@code adoptEpoch}；若没有那份
     * rev20 的含项清单把 epoch 换过来，测的就不是"换代归零"，而是"命名空间根本没换"。</p>
     *
     * <p>判据用 {@code trackCount}（仓内既有反射先例，见其注释）：它直接断言 track **真的被移除**，
     * 而不只是"不再交付"——这正是这一行（归零 set 内的屏障）的职责，纯行为断言只能间接反映。</p>
     */
    @Test
    public void aNewEpochAbsenceViewCanRetireTheOldTrackOnceTheBarrierIsZeroed() throws Exception {
        ProjectionProgressState state = new ProjectionProgressState();
        state.select(1L);
        // 上一世代：REMOVING 清单 rev10 建立 track，成功 REMOVE 的终态回执 rev100 把屏障抬到 100
        state.updateView(viewAtEpoch(10L, ProjectionState.REMOVING, REMOVE_RUN, EPOCH));
        RunOutcome removed = new RunOutcome(new RunIdentity(EPOCH, 1L, REMOVE, REMOVE_RUN),
            RunPhase.DONE, Status.SUCCESS, ResultDetail.none(), RunCounters.unknown());
        assertTrue("前置：成功 REMOVE 的终态回执把旧世代屏障抬到 100",
            state.receipt(Receipt.settled(Operation.REMOVE, 1L, removed, 100L)));

        // 新世代首份含项清单 rev20：经 adoptEpoch 换代（reset 归零屏障）后重新声明存在
        int nextEpoch = EPOCH + 1;
        assertTrue("新世代首份清单整份被采纳",
            state.updateView(viewAtEpoch(20L, ProjectionState.BUILDING, BUILD_RUN_2, nextEpoch)));
        assertTrue("前置：存在性在换代后已重新声明", state.exists(1L));

        // 新世代自己的缺项清单 rev60：只比新世代的号新，远低于上一世代的 100。
        // 换代若不归零 presenceRevision，这份清单就会被判成"比已知事实旧"，旧 track 永远留在表里
        assertTrue("缺项清单比上一个清单新，整份会被采纳",
            state.updateView(new View(Collections.<ProjectionReadout>emptyList(), 60L)));
        assertFalse("换代归零之后，新世代自己的缺项清单必须能清退旧 track", state.exists(1L));
        assertEquals("有效清单里也不该再有它", 0, state.effectiveView().getProjections().size());
        assertEquals("旧 track 必须真的从表里移除", 0, trackCount(state));
    }
}
