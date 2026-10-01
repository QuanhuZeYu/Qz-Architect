package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget;
import club.heiqi.qz_architect.blueprint.placement.ObservedWorldCell;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.placement.TargetProbePort;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import club.heiqi.qz_architect.network.ConnectionEpoch;
import club.heiqi.qz_architect.network.ObservationDelta;
import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;
import club.heiqi.qz_architect.network.ProjectionSubscription;

/**
 * 持久观察服务的行为红：五桶互斥、进度可下降、内容未完成、待确认、明确忽略不入分母、
 * 局部扫描不宣称全局完成、区块失效隔离与授权读数。观察世界用可控端口替身，
 * 匹配语义本身由放置世界桥用例覆盖；这里证明的是观察服务自身的分桶、失效与授权边界。
 */
public class ProjectionObservationServiceTest {

    @Test
    public void projectionCountAdmissionStopsBeforeViewEncodingLimit() {
        assertTrue(ServerProjectionRegistry.acceptsProjectionCount(256));
        assertFalse(ServerProjectionRegistry.acceptsProjectionCount(257));
    }

    @Test
    public void observationBoundsAreClippedToServerChunkViewDistance() {
        RegionBounds projection = RegionBounds.at(-128, 0, -128, 257, 256, 257);

        RegionBounds clipped = ServerProjectionRegistry.clipToServerView(projection, 0, 0, 2);

        assertEquals(-32, clipped.minX());
        assertEquals(32, clipped.maxX());
        assertEquals(-32, clipped.minZ());
        assertEquals(32, clipped.maxZ());
        assertEquals(256L, clipped.sizeY());
    }


    @Test
    public void invalidationPollingIsIsolatedPerConnection() {
        ProjectionObservationService service = new ProjectionObservationService();
        install(service, new TestPlane(1, 1, 1).target(0), new FakeWorld().load(0, 0).satisfied(cell(0)));
        RegionBounds bounds = RegionBounds.at(0, 64, 0, 1, 1, 1);
        ConnectionEpoch first = ConnectionEpoch.of(11L);
        ConnectionEpoch second = ConnectionEpoch.of(12L);
        service.ensureSubscribed(PROJECTION, 0, first, bounds);
        service.ensureSubscribed(PROJECTION, 0, second, bounds);

        service.invalidateCell(PROJECTION, 0, 0, 64, 0, ObservationInvalidation.InvalidationReason.BLOCK_CHANGE);

        java.util.List<ObservationInvalidation> firstEvents =
            service.pollInvalidations(PROJECTION, first, 8);
        java.util.List<ObservationInvalidation> secondEvents =
            service.pollInvalidations(PROJECTION, second, 8);
        assertEquals(1, firstEvents.size());
        assertEquals(1, secondEvents.size());
        assertEquals(11L, firstEvents.get(0).getConnectionEpoch());
        assertEquals(12L, secondEvents.get(0).getConnectionEpoch());
    }


    private static final long PROJECTION = 7L;

    @Test
    public void mergedInvalidationsRetainTheLatestRealWatermark() {
        ProjectionObservationService service = new ProjectionObservationService();
        install(service, new TestPlane(1, 1, 1).target(0), new FakeWorld().load(0, 0).satisfied(cell(0)));
        service.drainInvalidations(PROJECTION);
        service.invalidateCell(PROJECTION, 0, 0, 64, 0, ObservationInvalidation.InvalidationReason.BLOCK_CHANGE);
        service.invalidateCell(PROJECTION, 0, 0, 64, 0, ObservationInvalidation.InvalidationReason.BLOCK_CHANGE);
        java.util.List<ObservationInvalidation> events = service.drainInvalidations(PROJECTION);
        assertEquals(1, events.size());
        assertEquals(service.snapshot(PROJECTION).getInvalidationSequence(), events.get(0).getSequence());
    }

    @Test
    public void stoppedSubscriptionRetainsOneEpochBoundInvalidation() {
        ProjectionObservationService service = new ProjectionObservationService();
        install(service, new TestPlane(1, 1, 1).target(0), new FakeWorld().load(0, 0).satisfied(cell(0)));
        RegionBounds bounds = RegionBounds.at(0, 64, 0, 1, 1, 1);
        ConnectionEpoch recipient = ConnectionEpoch.of(13L);
        service.ensureSubscribed(PROJECTION, 0, recipient, bounds);

        service.subscriptionStopped(PROJECTION, recipient, ProjectionSubscription.InvalidationReason.PERMISSION);

        java.util.List<ObservationInvalidation> events = service.pollInvalidations(PROJECTION, recipient, 8);
        assertEquals(1, events.size());
        assertEquals(ObservationInvalidation.InvalidationReason.SUBSCRIPTION_STOPPED,
            events.get(0).getReason());
        assertEquals(13L, events.get(0).getConnectionEpoch());
        assertNull(service.authorizedView(PROJECTION, recipient));
    }

    @Test
    public void authorizedSummaryCountsOnlyCellsInsideRequestedView() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(3, 1, 1).target(0).target(1).excluded(2);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0)).missing(cell(1));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(64));

        RegionBounds full = RegionBounds.at(0, 64, 0, 3, 1, 1);
        RegionBounds narrow = RegionBounds.at(0, 64, 0, 1, 1, 1);
        ConnectionEpoch recipient = ConnectionEpoch.of(6L);
        service.ensureSubscribed(PROJECTION, 0, recipient, full);

        ProjectionObservationService.Readout readout = service.readout(PROJECTION, narrow, recipient);

        assertTrue(readout.isAuthorized());
        assertEquals(1, readout.state().candidateCount());
        assertEquals(1, readout.state().getSatisfiedCount());
        assertEquals(0, readout.state().getMissingCount());
        assertEquals(0, readout.state().excludedCount());
    }

    @Test
    public void authorizedFactPagesContainPositionsAndBindTheRecipientConnection() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(3, 1, 1).target(0).target(1).excluded(2);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0)).missing(cell(1));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(64));
        RegionBounds bounds = RegionBounds.at(0, 64, 0, 3, 1, 1);
        ConnectionEpoch recipient = ConnectionEpoch.of(5L);
        service.ensureSubscribed(PROJECTION, 0, recipient, bounds);

        ObservationDelta first = service.delta(PROJECTION, bounds, recipient, 1);
        assertNotNull(first);
        assertEquals(1, first.getStates().size());
        assertEquals(0, first.getStates().get(0).getIndex());
        assertEquals(TargetRenderState.SATISFIED, first.getStates().get(0).getState());
        assertEquals(5L, first.getConnectionEpoch());
        assertEquals(TargetRenderState.MISSING, service.delta(PROJECTION, bounds, recipient, 1)
            .getStates().get(1).getState());
        assertEquals(TargetRenderState.IGNORED, service.delta(PROJECTION, bounds, recipient, 1)
            .getStates().get(2).getState());
        assertNull("未授权收件连接不能获得位置与排除状态",
            service.delta(PROJECTION, bounds, ConnectionEpoch.of(99L), 1));
    }

    @Test
    public void fiveBucketsAreExclusiveAndSumToCandidateCount() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(3, 1, 1).target(0).target(1).excluded(2);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0)).missing(cell(1));
        install(service, plane, world);

        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(64));

        ObservedTargetState state = service.snapshot(PROJECTION);
        assertEquals(2, state.candidateCount());
        assertEquals(1, state.excludedCount());
        assertEquals(1, state.getSatisfiedCount());
        assertEquals(1, state.getMissingCount());
        assertEquals(0, state.getContentPendingCount());
        assertEquals(2, state.bucketedCount());
        assertTrue(state.isComplete());
        assertFalse("局部满足不等于全局完成", state.isGloballyComplete());
    }

    @Test
    public void removingASatisfiedCellLowersProgressAfterInvalidation() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(1, 1, 1).target(0);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));
        assertTrue(service.snapshot(PROJECTION).isGloballyComplete());

        // 已建方块被拆除：世界事实变化，局部失效后进度必须下降而不是停留在满足。
        world.missing(cell(0));
        service.invalidateCell(PROJECTION, 0, 0, 64, 0,
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));

        ObservedTargetState state = service.snapshot(PROJECTION);
        assertEquals(0, state.getSatisfiedCount());
        assertEquals(1, state.getMissingCount());
        assertFalse(state.isGloballyComplete());
        assertEquals(service.drainInvalidations(PROJECTION).get(0).getSequence(), state.getInvalidationSequence());
    }

    @Test
    public void loadedTargetChangesConvergeWithoutHostEventsWithinTheBudget() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(2, 1, 1).target(0).target(1);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0)).satisfied(cell(1));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(2));
        ObservedTargetState before = service.snapshot(PROJECTION);
        world.missing(cell(0)).missing(cell(1));
        for (int tick = 0; tick < 39; tick++) {
            service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(0));
        }
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(1));
        ObservedTargetState first = service.snapshot(PROJECTION);
        assertEquals("每次复查仍只消费给定格预算", 1, first.getSatisfiedCount());
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(1));
        ObservedTargetState after = service.snapshot(PROJECTION);
        assertEquals("宿主漏通知时也必须收敛", 0, after.getSatisfiedCount());
        assertEquals(2, after.getMissingCount());
        assertTrue(after.generation().observationGeneration() > before.generation().observationGeneration());
        assertFalse(service.drainInvalidations(PROJECTION).isEmpty());

        world.loaded.clear();
        for (int tick = 0; tick < 40; tick++) {
            service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(2));
        }
        assertEquals(2, service.snapshot(PROJECTION).getUnobservedCount());
        world.load(0, 0);
        // 同 tick 恢复两格会同步推进失效；消费队列不能被事实回调破坏迭代器。
        for (int tick = 0; tick < 40; tick++) {
            service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(2));
        }
        assertEquals(2, service.snapshot(PROJECTION).getMissingCount());
    }

    /**
     * BUILD_WRITE 是逐格世界写，不是目标定义变化：只失效该格，不推进 targetGeneration，
     * 也不得借整面 reset 清空无关事实（整面失效只属于 MOVE / 删除 / 目标重新定义）。
     */
    @Test
    public void buildWriteCellInvalidationKeepsTargetGenerationAndUnrelatedFacts() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(2, 1, 1).target(0).target(1);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0)).satisfied(cell(1));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));
        assertEquals(2, service.snapshot(PROJECTION).getSatisfiedCount());
        long targetGeneration = service.generation(PROJECTION).targetGeneration();

        world.missing(cell(1));
        service.invalidateCell(PROJECTION, 0, 1, 64, 0,
            ObservationInvalidation.InvalidationReason.BUILD_WRITE);

        ObservedTargetState invalidated = service.snapshot(PROJECTION);
        assertEquals("BUILD_WRITE 不得推进 targetGeneration", targetGeneration,
            service.generation(PROJECTION).targetGeneration());
        assertEquals("无关事实不得被清空", 1, invalidated.cells().size());
        assertEquals(ObservedTargetState.Status.SATISFIED, cellAt(invalidated, 0, 64, 0).status());

        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));
        ObservedTargetState converged = service.snapshot(PROJECTION);
        assertEquals(ObservedTargetState.Status.MISSING, cellAt(converged, 1, 64, 0).status());
        assertEquals(ObservedTargetState.Status.SATISFIED, cellAt(converged, 0, 64, 0).status());
        assertEquals(targetGeneration, service.generation(PROJECTION).targetGeneration());
    }

    @Test
    public void correctBlockWithMissingComponentsIsContentPending() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(1, 1, 1).target(0);
        FakeWorld world = new FakeWorld().load(0, 0).stateOnly(cell(0));
        install(service, plane, world);

        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));

        ObservedTargetState state = service.snapshot(PROJECTION);
        assertEquals(1, state.getContentPendingCount());
        assertEquals(0, state.getSatisfiedCount());
        assertEquals(0, state.getMissingCount());
        assertEquals("component", cellAt(state, 0, 64, 0).source());
    }

    @Test
    public void captureUnobservedAndUnloadedChunkStayUnobserved() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(2, 1, 1).target(0).pending(1);
        FakeWorld world = new FakeWorld().load(0, 0); // 0 号格所在区块已加载但世界未确认；1 号格为捕获缺失
        install(service, plane, world);

        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));

        ObservedTargetState state = service.snapshot(PROJECTION);
        assertEquals(2, state.getUnobservedCount());
        assertFalse("待确认不能推断完成", state.isGloballyComplete());
        RegionBounds bounds = RegionBounds.at(0, 64, 0, 2, 1, 1);
        ConnectionEpoch epoch = ConnectionEpoch.of(5L);
        service.ensureSubscribed(PROJECTION, 0, epoch, bounds);
        ProjectionReadout.ObservationSummary summary =
            ServerProjectionRegistry.observationSummaryFor(service, PROJECTION, bounds, epoch);
        String evidence = club.heiqi.qz_architect.client.placement.PlacementFailureText.observation(summary);
        assertTrue("生产事实的原因必须到达控制台", evidence.contains("捕获缺失"));
        assertTrue(evidence.contains("capture"));
        assertTrue(evidence.contains("1,64,0"));
    }

    @Test
    public void unloadedChunkIsNotForcedAndConvergesAfterChunkLoadInvalidation() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(1, 1, 1).target(0);
        FakeWorld world = new FakeWorld().satisfied(cell(0)); // 区块未加载
        install(service, plane, world);

        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));
        assertEquals(1, service.snapshot(PROJECTION).getUnobservedCount());

        world.load(0, 0);
        service.invalidateChunk(PROJECTION, 0, 0, 0,
            ObservationInvalidation.InvalidationReason.CHUNK_LOAD);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));
        assertEquals(1, service.snapshot(PROJECTION).getSatisfiedCount());
    }

    @Test
    public void ignoredAndModeExcludedCellsNeverEnterTheDenominator() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(3, 1, 1).target(0).excluded(1).excluded(2);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0)).satisfied(cell(1)).satisfied(cell(2));
        install(service, plane, world);

        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));

        ObservedTargetState state = service.snapshot(PROJECTION);
        assertEquals(1, state.candidateCount());
        assertEquals(2, state.excludedCount());
        assertEquals(1, state.bucketedCount());
        assertTrue(state.isGloballyComplete());
    }

    @Test
    public void partialBudgetNeverClaimsGlobalCompletion() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(4, 1, 1).target(0).target(1).target(2).target(3);
        FakeWorld world = new FakeWorld().load(0, 0)
            .satisfied(cell(0)).satisfied(cell(1)).satisfied(cell(2)).satisfied(cell(3));
        install(service, plane, world);

        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(2));
        ObservedTargetState partial = service.snapshot(PROJECTION);
        assertFalse(partial.isComplete());
        assertFalse(partial.isGloballyComplete());
        // 只推进体积 4 中的前 2 格：分母必须仍是完整目标面 4（不是已扫描子集 2），
        // 未扫到的 2 格计入 UNOBSERVED，五桶之和恒等于分母，且这里没有明确忽略格。
        assertEquals(4, partial.candidateCount());
        assertEquals(2, partial.getSatisfiedCount());
        assertEquals(2, partial.getUnobservedCount());
        assertEquals(4, partial.bucketedCount());
        assertEquals(0, partial.excludedCount());

        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(64));
        ObservedTargetState full = service.snapshot(PROJECTION);
        assertTrue(full.isComplete());
        assertTrue(full.isGloballyComplete());
        assertEquals(4, full.getSatisfiedCount());
    }

    @Test
    public void chunkInvalidationOnlyTouchesThatChunkAndItsNeighbors() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(64, 1, 1).target(0).target(48);
        FakeWorld world = new FakeWorld().load(0, 0).load(3, 0).satisfied(cell(0)).satisfied(cell(48));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(256));
        assertEquals(2, service.snapshot(PROJECTION).getSatisfiedCount());

        // 远处区块（chunk 3）的世界事实也变了，但它没有被失效；只有 chunk 0 与其相邻 chunk 1 被重查。
        world.missing(cell(0)).missing(cell(48));
        service.invalidateChunk(PROJECTION, 0, 0, 0,
            ObservationInvalidation.InvalidationReason.CHUNK_UNLOAD);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(256));

        ObservedTargetState state = service.snapshot(PROJECTION);
        assertEquals(ObservedTargetState.Status.MISSING, cellAt(state, 0, 64, 0).status());
        assertEquals("无关区块不得被重扫", ObservedTargetState.Status.SATISFIED,
            cellAt(state, 48, 64, 0).status());
    }

    /**
     * I5：登录 / 广播读数可重复调用；无变化的重复 snapshot 必须复用同一份不可变快照，不重复复制 facts。
     * 一旦事实 / 代次 / 待办变化，缓存必须失效并给出反映新事实的新快照。
     */
    @Test
    public void repeatedSnapshotWithoutChangesReusesTheSameImmutableState() {
        ProjectionObservationService service = new ProjectionObservationService();
        RegionBounds bounds = RegionBounds.at(0, 64, 0, 2, 1, 1);
        TestPlane plane = new TestPlane(2, 1, 1).target(0).target(1);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0)).satisfied(cell(1));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));

        ObservedTargetState first = service.snapshot(PROJECTION);
        assertSame("无变化的重复 snapshot 必须复用同一份快照",
            first, service.snapshot(PROJECTION));

        // 授权读数与公开读数共用同一份快照：登录 / 广播重复调用不重新物化。
        service.subscribe(PROJECTION,
            ProjectionSubscription.active(PROJECTION, 0, ConnectionEpoch.of(5L)), bounds);
        ProjectionObservationService.Readout authorized =
            service.readout(PROJECTION, bounds, ConnectionEpoch.of(5L));
        assertTrue(authorized.isAuthorized());
        assertSame(first, authorized.state());
        assertSame(first, service.readout(PROJECTION, bounds, ConnectionEpoch.of(5L)).state());

        // 事实变化（拆除已建方块）后旧快照必须失效。
        world.missing(cell(0));
        service.invalidateCell(PROJECTION, 0, 0, 64, 0,
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE);
        assertNotSame(first, service.snapshot(PROJECTION));

        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));
        ObservedTargetState converged = service.snapshot(PROJECTION);
        assertSame("收敛后的重复读数同样复用快照", converged, service.snapshot(PROJECTION));
        assertEquals(ObservedTargetState.Status.MISSING, cellAt(converged, 0, 64, 0).status());
        assertEquals(ObservedTargetState.Status.SATISFIED, cellAt(converged, 1, 64, 0).status());
    }

    /**
     * I5：推进与快照解耦——服务端每 tick 的零预算 {@code advance} 不产生任何事实 / 代次 / 待办变化，
     * 必须继续命中同一份缓存快照，不得每 tick 全量物化；只有实际失效或实际推进才换新实例。
     */
    @Test
    public void zeroBudgetAdvanceKeepsTheCachedSnapshotUntilFactsActuallyChange() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(2, 1, 1).target(0).target(1);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0)).satisfied(cell(1));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));

        ObservedTargetState settled = service.snapshot(PROJECTION);
        assertTrue(settled.isComplete());

        for (int tick = 0; tick < 3; tick++) {
            assertFalse("零预算推进没有产生新事实",
                service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(0)));
            assertSame("每 tick 的零预算推进不得让快照缓存失效",
                settled, service.snapshot(PROJECTION));
            service.tick(new ProjectionObservationService.ObservationBudget(1));
            assertSame("服务端 tick 轮转的空转同样不得丢弃快照",
                settled, service.snapshot(PROJECTION));
        }

        // 实际失效改变快照内容（事实与 observation 代），必须立即换新实例。
        world.missing(cell(1));
        service.invalidateCell(PROJECTION, 0, 1, 64, 0,
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE);
        assertNotSame("失效必须丢弃旧快照", settled, service.snapshot(PROJECTION));

        // 实际推进改变事实（SATISFIED -> MISSING），必须给出反映新事实的新实例。
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));
        ObservedTargetState converged = service.snapshot(PROJECTION);
        assertNotSame(settled, converged);
        assertEquals(ObservedTargetState.Status.MISSING, cellAt(converged, 1, 64, 0).status());
        assertSame("收敛后重复读数继续复用快照", converged, service.snapshot(PROJECTION));
    }

    /**
     * I5：dirty 出队但事实未变时，dirty 清空仍改变完成判定——出队的若是没有事实的 EXCLUDED 格，
     * removeFact 是空操作，必须按 dirty 集合的可见变化置脏，否则快照会停在"存在待复查位置"。
     */
    @Test
    public void drainingDirtyWithoutFactChangeStillUpdatesTheCachedSnapshot() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(1, 1, 1).excluded(0);
        FakeWorld world = new FakeWorld();
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));

        ObservedTargetState complete = service.snapshot(PROJECTION);
        assertTrue(complete.isComplete());
        assertEquals(1, complete.excludedCount());

        service.invalidateCell(PROJECTION, 0, 0, 64, 0,
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE);
        assertFalse("dirty 非空时不得宣称完成", service.snapshot(PROJECTION).isComplete());

        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));
        ObservedTargetState converged = service.snapshot(PROJECTION);
        assertNotSame(complete, converged);
        assertTrue("dirty 出队未改事实也必须反映完成判定", converged.isComplete());
        assertEquals(1, converged.excludedCount());
    }

    /**
     * I6：区块索引让局部失效只覆盖目标区块与相邻 8 个区块。三个事实分属 chunk (0,0)、(3,0)、(6,0)，
     * 只失效 chunk (0,0) 时，远端 chunk 的事实必须原样保留，不因别处失效被重扫或清空。
     */
    @Test
    public void chunkIndexedInvalidationLeavesRemoteChunkFactsIntact() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(112, 1, 1).target(0).target(48).target(96);
        FakeWorld world = new FakeWorld().load(0, 0).load(3, 0).load(6, 0)
            .satisfied(cell(0)).satisfied(cell(48)).satisfied(cell(96));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(512));
        assertEquals(3, service.snapshot(PROJECTION).getSatisfiedCount());

        // 世界同时变化，但只失效 chunk (0,0)：chunk 3 / 6 不是它的相邻区块。
        world.missing(cell(0)).missing(cell(48)).missing(cell(96));
        service.invalidateChunk(PROJECTION, 0, 0, 0,
            ObservationInvalidation.InvalidationReason.CHUNK_UNLOAD);

        ObservedTargetState partial = service.snapshot(PROJECTION);
        assertEquals("只应丢弃目标区块的事实", 2, partial.getSatisfiedCount());
        assertEquals(1, partial.getUnobservedCount());

        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(512));
        ObservedTargetState state = service.snapshot(PROJECTION);
        assertEquals(ObservedTargetState.Status.MISSING, cellAt(state, 0, 64, 0).status());
        assertEquals("远端 chunk 未被失效，仍保留旧事实",
            ObservedTargetState.Status.SATISFIED, cellAt(state, 48, 64, 0).status());
        assertEquals("更远 chunk 不得被连带失效",
            ObservedTargetState.Status.SATISFIED, cellAt(state, 96, 64, 0).status());
        assertEquals(2, state.getSatisfiedCount());
        assertEquals(1, state.getMissingCount());
    }

    /** I6：索引容量随 facts 释放；对没有任何事实的区块失效不得假装清理或推进区块代。 */
    @Test
    public void invalidatingAChunkWithoutFactsIsANoOp() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(1, 1, 1).target(0);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));
        ObservationGeneration before = service.generation(PROJECTION);

        service.invalidateChunk(PROJECTION, 0, 100, 100,
            ObservationInvalidation.InvalidationReason.CHUNK_UNLOAD);

        assertEquals("无关区块不得推进区块代", before.chunkEpoch(),
            service.generation(PROJECTION).chunkEpoch());
        assertEquals(1, service.snapshot(PROJECTION).getSatisfiedCount());
        assertTrue(service.drainInvalidations(PROJECTION).isEmpty());
    }

    @Test
    public void unauthorizedReadoutReleasesNoTargetFacts() {
        ProjectionObservationService service = new ProjectionObservationService();
        RegionBounds bounds = RegionBounds.at(0, 64, 0, 1, 1, 1);
        TestPlane plane = new TestPlane(1, 1, 1).target(0);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));

        ProjectionObservationService.Readout anonymous =
            service.readout(PROJECTION, bounds, ConnectionEpoch.of(1L));
        assertFalse(anonymous.isAuthorized());
        assertEquals(0, anonymous.state().candidateCount());
        assertTrue(anonymous.state().cells().isEmpty());

        ProjectionSubscription subscription = ProjectionSubscription.active(PROJECTION, 0, ConnectionEpoch.of(5L));
        service.subscribe(PROJECTION, subscription, bounds);
        assertFalse("旧连接代不得读取",
            service.readout(PROJECTION, bounds, ConnectionEpoch.of(4L)).isAuthorized());
        assertFalse("视距外请求不得读取",
            service.readout(PROJECTION, RegionBounds.at(200, 64, 200, 1, 1, 1), ConnectionEpoch.of(5L))
                .isAuthorized());
        ProjectionObservationService.Readout authorized =
            service.readout(PROJECTION, bounds, ConnectionEpoch.of(5L));
        assertTrue(authorized.isAuthorized());
        assertEquals(1, authorized.state().getSatisfiedCount());
    }

    @Test
    public void staleObservationGenerationCannotOverwriteNewFacts() {
        ProjectionObservationService service = new ProjectionObservationService();
        TestPlane plane = new TestPlane(1, 1, 1).target(0);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));
        ObservationGeneration stale = service.generation(PROJECTION);

        service.invalidateChunk(PROJECTION, 0, 0, 0,
            ObservationInvalidation.InvalidationReason.CHUNK_UNLOAD);
        ObservedTargetState state = service.observe(PROJECTION, stale,
            new ProjectionObservationService.ObservationBudget(16));

        assertEquals("已丢弃旧代观察请求", state.diagnostic());
        assertNotNull(service.generation(PROJECTION));
        assertFalse(stale.accepts(service.generation(PROJECTION)));
    }

    @Test
    public void subscriptionStopInvalidatesSatisfiedFacts() {
        ProjectionObservationService service = new ProjectionObservationService();
        RegionBounds bounds = RegionBounds.at(0, 64, 0, 1, 1, 1);
        TestPlane plane = new TestPlane(1, 1, 1).target(0);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0));
        install(service, plane, world);
        service.subscribe(PROJECTION, ProjectionSubscription.active(PROJECTION, 0, ConnectionEpoch.of(5L)),
            bounds);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));
        assertTrue(service.snapshot(PROJECTION).isGloballyComplete());

        service.subscriptionStopped(PROJECTION, ProjectionSubscription.InvalidationReason.RECONNECT);

        ObservedTargetState state = service.snapshot(PROJECTION);
        assertEquals(0, state.getSatisfiedCount());
        assertFalse(state.isComplete());
    }

    /**
     * 多连接授权：epoch5 走懒安装补授权、epoch6 走正常 subscribe，两个在线连接都能读。
     * 登出按连接代精确停止（注册表登出 / 顶号用的重载）只能废掉被停的那一代——
     * 若误用"停止全部"重载，另一在线连接会被连带清空，这条用例正是防它。
     */
    @Test
    public void 精确停止一代订阅不影响另一在线连接() {
        ProjectionObservationService service = new ProjectionObservationService();
        RegionBounds bounds = RegionBounds.at(0, 64, 0, 1, 1, 1);
        TestPlane plane = new TestPlane(1, 1, 1).target(0);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));

        ConnectionEpoch first = ConnectionEpoch.of(5L);
        ConnectionEpoch second = ConnectionEpoch.of(6L);
        assertTrue("安装后补授权必须补出先登录者的订阅",
            service.ensureSubscribed(PROJECTION, 0, first, bounds));
        // 补授权只补缺不覆盖，后登录的在线连接必须走自身订阅入口增加授权。
        service.subscribe(PROJECTION, ProjectionSubscription.active(PROJECTION, 0, second), bounds);

        assertTrue("epoch5 必须可读", service.readout(PROJECTION, bounds, first).isAuthorized());
        ProjectionObservationService.Readout both =
            service.readout(PROJECTION, bounds, second);
        assertTrue("epoch6 必须可读", both.isAuthorized());
        assertEquals(1, both.state().getSatisfiedCount());

        service.subscriptionStopped(PROJECTION, first, ProjectionSubscription.InvalidationReason.RECONNECT);

        assertFalse("被精确停掉的那一代不得再读",
            service.readout(PROJECTION, bounds, first).isAuthorized());
        ProjectionObservationService.Readout survivor =
            service.readout(PROJECTION, bounds, second);
        assertTrue("另一在线连接必须保持授权", survivor.isAuthorized());
        assertEquals("另一连接仍有效时不得清全局事实", 1, survivor.state().getSatisfiedCount());
        assertEquals(1, service.snapshot(PROJECTION).getSatisfiedCount());
    }

    /**
     * 懒安装补授权：玩家登录早于装配时 {@code subscribe} 会被静默丢弃，安装成功后的
     * {@code ensureSubscribed} 必须按登录时冻结的连接代补上；不同连接代各自新增，不得互相覆盖。
     */
    @Test
    public void installThenEnsureSubscribedAuthorizesTheConnectionThatPrecededIt() {
        ProjectionObservationService service = new ProjectionObservationService();
        RegionBounds bounds = RegionBounds.at(0, 64, 0, 1, 1, 1);
        TestPlane plane = new TestPlane(1, 1, 1).target(0);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));

        ConnectionEpoch epoch = ConnectionEpoch.of(5L);
        assertFalse("安装前登录的连接没有订阅，读数必须为空",
            service.readout(PROJECTION, bounds, epoch).isAuthorized());

        assertTrue("安装成功后必须补出订阅", service.ensureSubscribed(PROJECTION, 0, epoch, bounds));
        ProjectionObservationService.Readout authorized =
            service.readout(PROJECTION, bounds, epoch);
        assertTrue(authorized.isAuthorized());
        assertEquals(1, authorized.state().getSatisfiedCount());
        assertFalse("视距外请求仍不得读取",
            service.readout(PROJECTION, RegionBounds.at(200, 64, 200, 1, 1, 1), epoch).isAuthorized());

        // 补授权按连接代逐一代进行：epoch6 同样补出授权，但不得覆盖 epoch5。
        assertTrue("同 tick 的其他在线连接同样必须补出订阅",
            service.ensureSubscribed(PROJECTION, 0, ConnectionEpoch.of(6L), bounds));
        assertTrue("后补的连接代不得覆盖先登录者",
            service.readout(PROJECTION, bounds, epoch).isAuthorized());
        assertEquals(ConnectionEpoch.of(5L), service.subscribedEpoch(PROJECTION));
        assertFalse("维度不符不得补授权",
            service.ensureSubscribed(PROJECTION, 1, ConnectionEpoch.of(6L), bounds));
    }

    /**
     * I4：懒安装的同一 tick 会为每个在线玩家各补一次授权。{@code ensureSubscribed} 的判据必须只落在
     * "这一连接代自己"——不同连接代各自新增，不能被"该会话已有任一有效授权"挡在门外；只有同一代已
     * active 才返回 false。否则同 tick 补多个在线玩家时只有第一个能读，其余连接代永久无授权。
     */
    @Test
    public void 懒安装补授权逐一代进行且精确停止不牵连其他代() {
        ProjectionObservationService service = new ProjectionObservationService();
        RegionBounds bounds = RegionBounds.at(0, 64, 0, 1, 1, 1);
        TestPlane plane = new TestPlane(1, 1, 1).target(0);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));

        ConnectionEpoch first = ConnectionEpoch.of(5L);
        ConnectionEpoch second = ConnectionEpoch.of(6L);
        assertTrue("同 tick 补出的第一个在线玩家必须获得授权",
            service.ensureSubscribed(PROJECTION, 0, first, bounds));
        assertTrue("同 tick 补出的第二个在线玩家同样必须获得授权",
            service.ensureSubscribed(PROJECTION, 0, second, bounds));
        assertTrue("epoch5 必须可读", service.readout(PROJECTION, bounds, first).isAuthorized());
        ProjectionObservationService.Readout both = service.readout(PROJECTION, bounds, second);
        assertTrue("epoch6 必须可读", both.isAuthorized());
        assertEquals(1, both.state().getSatisfiedCount());

        assertFalse("同一代已有有效授权不再重复补",
            service.ensureSubscribed(PROJECTION, 0, first, bounds));

        service.subscriptionStopped(PROJECTION, first, ProjectionSubscription.InvalidationReason.RECONNECT);
        assertFalse("被精确停掉的那一代不得再读",
            service.readout(PROJECTION, bounds, first).isAuthorized());
        ProjectionObservationService.Readout survivor = service.readout(PROJECTION, bounds, second);
        assertTrue("epoch6 是新增授权而非覆盖，停止 epoch5 不得牵连它", survivor.isAuthorized());
        assertEquals("另一连接仍有效时不得清全局事实", 1, survivor.state().getSatisfiedCount());

        // 该代记录仍在但已失效时必须替换为 active 订阅，而不是被"已有记录"挡住。
        ProjectionSubscription stale = ProjectionSubscription.active(PROJECTION, 0, first);
        service.subscribe(PROJECTION, stale, bounds);
        stale.invalidate(ProjectionSubscription.InvalidationReason.RECONNECT);
        assertTrue("同代已失效的订阅必须被替换",
            service.ensureSubscribed(PROJECTION, 0, first, bounds));
        assertTrue(service.readout(PROJECTION, bounds, first).isAuthorized());
    }

    /**
     * C3 口径：授权读数必须能喂给登录一对一视图的观察摘要；无参公开视图（广播）同时保留，
     * 登录改走 per-player 不得收窄公开投影数量。
     */
    @Test
    public void authorizedReadoutFeedsThePerPlayerObservationSummaryAndPublicViewRemains() {
        ProjectionObservationService service = new ProjectionObservationService();
        RegionBounds bounds = RegionBounds.at(0, 64, 0, 1, 1, 1);
        TestPlane plane = new TestPlane(1, 1, 1).target(0);
        FakeWorld world = new FakeWorld().load(0, 0).satisfied(cell(0));
        install(service, plane, world);
        service.advance(PROJECTION, new ProjectionObservationService.ObservationBudget(16));

        ConnectionEpoch epoch = ConnectionEpoch.of(5L);
        assertFalse("未授权不得携带观察摘要",
            ServerProjectionRegistry.observationSummaryFor(service, PROJECTION, bounds, epoch).isPresent());

        service.ensureSubscribed(PROJECTION, 0, epoch, bounds);
        ProjectionReadout.ObservationSummary summary =
            ServerProjectionRegistry.observationSummaryFor(service, PROJECTION, bounds, epoch);
        assertTrue("授权后一对一视图必须携带观察摘要", summary.isPresent());
        assertEquals(1L, summary.getSatisfied());
        assertTrue(summary.isComplete());

        ServerProjectionRegistry registry = ServerProjectionRegistry.getInstance();
        View broadcast = registry.buildView();
        View perPlayer = registry.buildView(null);
        assertNotNull(broadcast);
        assertNotNull(perPlayer);
        assertEquals("无参公开视图与 per-player 视图必须覆盖同一批投影",
            broadcast.getProjections().size(), perPlayer.getProjections().size());
    }

    private static void install(ProjectionObservationService service, TestPlane plane, FakeWorld world) {
        service.install(PROJECTION, 0, plane.bounds(), plane, world,
            ObservationGeneration.initial(1L, 1L, ConnectionEpoch.of(1L)));
    }

    private static ObservedWorldCell cell(int x) {
        return new ObservedWorldCell(x, 64, 0);
    }

    private static ObservedTargetState.CellState cellAt(ObservedTargetState state, int x, int y, int z) {
        for (ObservedTargetState.CellState cell : state.cells()) {
            if (cell.cell().x() == x && cell.cell().y() == y && cell.cell().z() == z) {
                return cell;
            }
        }
        throw new AssertionError("缺少位置事实 " + x + "," + y + "," + z);
    }

    private static EffectivePlacementTarget target() {
        BlueprintContent content = new BlueprintContent(
            BlueprintState.content(LegacyBlockStateEncoding.SCHEMA, ContentId.parse("qz_architect:probe"),
                new ContentId[0], new StateValue[0]),
            new ComponentData[0]);
        return new EffectivePlacementTarget(content, new ContentId[0],
            TargetProbePort.Comparison.EXACT_COMPONENT);
    }

    /** 完整目标面替身：体积、坐标映射与逐格规划；不读世界。 */
    private static final class TestPlane implements ProjectionObservationService.TargetPlane {

        private final RegionBounds bounds;
        private final Map<Long, ProjectionObservationService.PlannedCell> plans =
            new HashMap<Long, ProjectionObservationService.PlannedCell>();

        private TestPlane(int sizeX, int sizeY, int sizeZ) {
            bounds = RegionBounds.at(0, 64, 0, sizeX, sizeY, sizeZ);
        }

        private RegionBounds bounds() { return bounds; }

        private TestPlane target(long index) {
            plans.put(Long.valueOf(index),
                ProjectionObservationService.PlannedCell.target(ProjectionObservationServiceTest.target(), "target"));
            return this;
        }

        private TestPlane pending(long index) {
            plans.put(Long.valueOf(index),
                ProjectionObservationService.PlannedCell.pending("capture", "捕获缺失"));
            return this;
        }

        private TestPlane excluded(long index) {
            plans.put(Long.valueOf(index),
                ProjectionObservationService.PlannedCell.excluded("capture", "明确忽略"));
            return this;
        }

        @Override public long volume() { return bounds.sizeX() * bounds.sizeY() * bounds.sizeZ(); }

        @Override public int worldX(long index) { return bounds.minX() + (int) (index % bounds.sizeX()); }

        @Override public int worldZ(long index) { return bounds.minZ() + (int) (index / bounds.sizeX() % bounds.sizeZ()); }

        @Override public int worldY(long index) {
            return bounds.minY() + (int) (index / bounds.sizeX() / bounds.sizeZ());
        }

        @Override public long indexOf(int x, int y, int z) {
            long dx = x - bounds.minX();
            long dy = y - bounds.minY();
            long dz = z - bounds.minZ();
            if (dx < 0 || dy < 0 || dz < 0 || dx >= bounds.sizeX() || dy >= bounds.sizeY() || dz >= bounds.sizeZ()) {
                return -1L;
            }
            return (dy * bounds.sizeZ() + dz) * bounds.sizeX() + dx;
        }

        @Override public ProjectionObservationService.PlannedCell plan(long index) {
            ProjectionObservationService.PlannedCell plan = plans.get(Long.valueOf(index));
            return plan == null
                ? ProjectionObservationService.PlannedCell.excluded("mode", "模式外")
                : plan;
        }
    }

    /** 只读世界替身：区块加载与状态/组件匹配都由用例显式给定。 */
    private static final class FakeWorld implements ProjectionObservationService.ObservationWorld {

        private final Set<Long> loaded = new HashSet<Long>();
        private final Map<Long, Boolean> state = new HashMap<Long, Boolean>();
        private final Map<Long, Boolean> content = new HashMap<Long, Boolean>();

        private FakeWorld load(int chunkX, int chunkZ) {
            loaded.add(Long.valueOf(chunkKey(chunkX, chunkZ)));
            return this;
        }

        private FakeWorld satisfied(ObservedWorldCell cell) {
            state.put(Long.valueOf(cellKey(cell)), Boolean.TRUE);
            content.put(Long.valueOf(cellKey(cell)), Boolean.TRUE);
            return this;
        }

        private FakeWorld stateOnly(ObservedWorldCell cell) {
            state.put(Long.valueOf(cellKey(cell)), Boolean.TRUE);
            content.put(Long.valueOf(cellKey(cell)), Boolean.FALSE);
            return this;
        }

        private FakeWorld missing(ObservedWorldCell cell) {
            state.put(Long.valueOf(cellKey(cell)), Boolean.FALSE);
            content.put(Long.valueOf(cellKey(cell)), Boolean.FALSE);
            return this;
        }

        @Override public boolean chunkLoaded(int x, int z) {
            return loaded.contains(Long.valueOf(chunkKey(x >> 4, z >> 4)));
        }

        // 只有用例显式写入过状态的格才算"世界有事实"；未写入的格是未知，不是缺失。
        @Override public boolean observationAvailable(ObservedWorldCell cell, EffectivePlacementTarget target) {
            return state.containsKey(Long.valueOf(cellKey(cell))) || content.containsKey(Long.valueOf(cellKey(cell)));
        }

        @Override public boolean stateMatches(ObservedWorldCell cell, EffectivePlacementTarget target) {
            return Boolean.TRUE.equals(state.get(Long.valueOf(cellKey(cell))));
        }

        @Override public boolean contentMatches(ObservedWorldCell cell, EffectivePlacementTarget target) {
            return Boolean.TRUE.equals(content.get(Long.valueOf(cellKey(cell))));
        }

        private static long chunkKey(int chunkX, int chunkZ) {
            return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
        }

        private static long cellKey(ObservedWorldCell cell) {
            return ((long) cell.x() * 31L + cell.y()) * 31L + cell.z();
        }
    }
}
