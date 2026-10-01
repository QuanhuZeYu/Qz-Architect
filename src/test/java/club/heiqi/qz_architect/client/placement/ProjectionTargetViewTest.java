package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;
import club.heiqi.qz_architect.network.ObservationDelta;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.server.ObservationInvalidation;

/** 逐格目标分类的生产行为：服务端事实决定显示，不由客户端方块扫描猜测。 */
public class ProjectionTargetViewTest {

    @Test
    public void oversizedProjectionUsesExplicitCoarseFallback() {
        ProjectionReadout readout = new ProjectionReadout(35L, "Tester", ProjectionState.MARKED, 0,
            0, 64, 0, new ProjectionBox(0, 64, 0, 2048, 64, 2048),
            OrthogonalTransform.identity(), 0L, 0L, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList())
            .withObservation(new ProjectionReadout.ObservationSummary(1L, 1L, 1L, 1L, 1L, 1L,
                0L, 0L, 0L, 0L, 0L, 0L, false, "目标面超过客户端逐格资源上限，已降级为范围标记"));

        ProjectionTargetView view = new ProjectionTargetView(readout);

        assertTrue(view.isCoarseFallback());
        assertEquals(0, view.cellCount());
        assertTrue(view.getReadout().getObservation().getDiagnostic().contains("资源上限"));
    }


    @Test
    public void projectionWideResetIsNotDisguisedAsOneCell() {
        ProjectionReadout readout = readout(34L);
        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout, ObservationDelta.builder(34L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L).invalidationSequence(1L)
            .state(0, TargetRenderState.SATISFIED).state(1, TargetRenderState.IGNORED).build());
        ObservationInvalidation reset = ObservationInvalidation.projection(34L, 0,
            ObservationInvalidation.InvalidationReason.RULE_GENERATION, 2L);
        assertTrue(reset != null && reset.isProjectionInvalidation());
        assertEquals(2, view.invalidate(reset.forConnection(1L)));
        assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(0));
        assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(1));
    }

    @Test
    public void largeProjectionInvalidationUsesPausableMaintenance() {
        ProjectionReadout readout = largeReadout(35L, 20, 20);
        ObservationDelta.Builder facts = ObservationDelta.builder(35L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L).invalidationSequence(1L);
        for (int index = 0; index < ObservationDelta.MAX_STATES; index++) {
            facts.state(index, TargetRenderState.SATISFIED);
        }
        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout, facts.build());
        view.apply(readout, ObservationDelta.builder(35L).generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(1L).state(300, TargetRenderState.SATISFIED).build());
        ObservationInvalidation reset = ObservationInvalidation.projection(35L, 0,
            ObservationInvalidation.InvalidationReason.RULE_GENERATION, 2L).forConnection(1L);

        assertEquals(0, view.invalidate(reset));
        assertFalse("摘要失效不能等待大投影逐格维护完成", view.observationSummary().isPresent());
        assertEquals(ProjectionTargetView.MAX_RESYNC_CELLS_PER_MAINTENANCE,
            view.maintainInvalidation(ProjectionTargetView.MAX_RESYNC_CELLS_PER_MAINTENANCE));
        assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(0));
        assertEquals(TargetRenderState.SATISFIED, view.stateAt(300));
    }

    @Test
    public void productionMarkerSelectorUsesPerPositionDrawReadinessAndHonorsWorkLimit() {
        ProjectionReadout readout = readout(32L);
        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout, ObservationDelta.builder(32L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L).invalidationSequence(0L)
            .state(0, TargetRenderState.MISSING).state(1, TargetRenderState.MISSING).build());
        int[] probes = { 0 };
        assertEquals(-1, view.nextMarkerCell(index -> { probes[0]++; return true; }, 1));
        assertEquals("一帧不能为找 marker 扫完所有模型位置", 1, probes[0]);
        assertEquals("几何已编译但本帧不可画时必须回退位置 marker", 1, view.nextMarkerCell(index -> false, 1));
    }

    @Test
    public void watermarkOnlyResyncCannotLeaveUnpagedSatisfiedTargetsHidden() {
        ProjectionReadout readout = readout(33L);
        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout, ObservationDelta.builder(33L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L).invalidationSequence(1L)
            .state(0, TargetRenderState.SATISFIED).state(1, TargetRenderState.SATISFIED).build());
        view.apply(readout, ObservationDelta.builder(33L).generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(2L).state(0, TargetRenderState.SATISFIED).build());
        assertEquals(TargetRenderState.SATISFIED, view.stateAt(0));
        assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(1));
    }

    @Test
    public void sameBatchFactPagesAccumulateWithoutReapplyingDuplicatePositions() {
        ProjectionReadout readout = readout(30L);
        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout, ObservationDelta.builder(30L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L).invalidationSequence(0L).state(0, TargetRenderState.SATISFIED).build());
        view.apply(readout, ObservationDelta.builder(30L).generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(0L).state(1, TargetRenderState.IGNORED).build());
        assertTrue(view.wasLastApplyAccepted());
        assertEquals(TargetRenderState.SATISFIED, view.stateAt(0));
        assertEquals(TargetRenderState.IGNORED, view.stateAt(1));
        view.apply(readout, ObservationDelta.builder(30L).generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(0L).state(0, TargetRenderState.MISSING).build());
        assertFalse(view.wasLastApplyAccepted());
        assertEquals(TargetRenderState.SATISFIED, view.stateAt(0));
    }

    @Test
    public void laterSummaryDoesNotEraseFactsAndDelayedSummaryCannotRollBackGeneration() {
        ProjectionReadout readout = readout(31L);
        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout, ObservationDelta.builder(31L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L).invalidationSequence(0L).state(0, TargetRenderState.SATISFIED).build());
        ProjectionReadout later = readout(31L).withObservation(new ProjectionReadout.ObservationSummary(
            1L, 1L, 1L, 1L, 1L, 2L, 0L, 0L, 0L, 2L, 0L, 0L, false, ""));
        view.observeReadout(later);
        assertEquals(TargetRenderState.SATISFIED, view.stateAt(0));
        view.apply(later, ObservationDelta.builder(31L).generation(1L, 1L, 1L, 1L, 1L, 2L)
            .invalidationSequence(0L).state(1, TargetRenderState.MISSING).build());
        view.observeReadout(readout);
        assertEquals(2L, view.getReadout().getObservation().getBatch());
        assertEquals(TargetRenderState.SATISFIED, view.stateAt(0));
    }

    @Test
    public void appliesAuthoritativeStatesAndKeepsSatisfiedHidden() {
        ProjectionReadout readout = readout(7L);
        ObservationDelta delta = ObservationDelta.builder(7L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(0L)
            .state(0, TargetRenderState.MISSING)
            .state(1, TargetRenderState.SATISFIED)
            .build();

        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout, delta);

        assertEquals(TargetRenderState.MISSING, view.stateAt(0));
        assertEquals(TargetRenderState.SATISFIED, view.stateAt(1));
        assertTrue(view.renderMode(0, true, true) == ProjectionTargetView.RenderMode.MODEL);
        assertEquals(ProjectionTargetView.RenderMode.NONE, view.renderMode(1, true, true));
        assertEquals(1L, view.stats().getMissing());
        assertEquals(1L, view.stats().getSatisfied());
    }

    @Test
    public void deltaWithoutExplicitInvalidationWatermarkDoesNotHideTargets() {
        ProjectionReadout readout = readout(26L);
        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout,
            ObservationDelta.builder(26L).generation(1L, 1L, 1L, 1L, 1L, 1L)
                .state(0, TargetRenderState.SATISFIED).build());
        assertFalse(view.wasLastApplyAccepted());
        assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(0));
    }

    @Test
    public void acceptedDeltaAdvancesRevisionForMeshConsumers() {
        ProjectionReadout readout = readout(16L);
        ProjectionTargetView view = new ProjectionTargetView(readout);
        long initial = view.getRevision();

        view.apply(readout, ObservationDelta.builder(16L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(0L)
            .state(0, TargetRenderState.MISSING)
            .build());

        assertTrue(view.getRevision() > initial);
    }

    @Test
    public void modelCellsDoNotConsumeMarkerQueueWhenModelIsAvailable() {
        ProjectionReadout readout = readout(17L);
        ObservationDelta delta = ObservationDelta.builder(17L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(0L)
            .state(0, TargetRenderState.MISSING)
            .state(1, TargetRenderState.CONTENT_PENDING)
            .build();
        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout, delta);

        assertEquals(1, view.nextMarkerCell(index -> true, 256));
        assertEquals(1, view.nextMarkerCell(index -> true, 256));
    }

    @Test
    public void lateCellAndChunkInvalidationsCannotOverrideNewerDeltaWatermark() {
        ProjectionReadout readout = readout(18L);
        ObservationDelta delta = ObservationDelta.builder(18L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(10L)
            .state(0, TargetRenderState.SATISFIED)
            .state(1, TargetRenderState.SATISFIED)
            .build();
        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout, delta);

        ObservationInvalidation lateChunk = ObservationInvalidation.chunk(18L,
            new ObservationInvalidation.ChunkPos(0, 0, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 9L).forConnection(1L);
        assertEquals(0, view.invalidate(lateChunk));
        assertEquals(TargetRenderState.SATISFIED, view.stateAt(0));
        assertEquals(TargetRenderState.SATISFIED, view.stateAt(1));

        ObservationInvalidation currentCell = ObservationInvalidation.cell(18L,
            new ObservationInvalidation.CellKey(0, 0, 64, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 11L).forConnection(1L);
        assertEquals(1, view.invalidate(currentCell));
        assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(0));
        assertEquals(TargetRenderState.SATISFIED, view.stateAt(1));
    }

    @Test
    public void invalidationsAreOrderedPerCellAndBlockStaleFacts() {
        ProjectionReadout readout = readout(24L);
        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout,
            ObservationDelta.builder(24L).generation(1L, 1L, 1L, 1L, 1L, 1L)
                .invalidationSequence(10L).state(0, TargetRenderState.SATISFIED)
                .state(1, TargetRenderState.SATISFIED).build());
        view.invalidate(ObservationInvalidation.cell(24L, new ObservationInvalidation.CellKey(0, 0, 64, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 12L).forConnection(1L));
        view.invalidate(ObservationInvalidation.cell(24L, new ObservationInvalidation.CellKey(0, 1, 64, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 11L).forConnection(1L));
        assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(0));
        assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(1));
        ProjectionReadout newer = readout.withObservation(new ProjectionReadout.ObservationSummary(
            1L, 1L, 1L, 1L, 1L, 2L, 2L, 0L, 0L, 0L, 0L, 0L, true, ""));
        view.apply(newer, ObservationDelta.builder(24L).generation(1L, 1L, 1L, 1L, 1L, 2L)
            .invalidationSequence(11L).state(0, TargetRenderState.SATISFIED)
            .state(1, TargetRenderState.SATISFIED).build());
        assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(0));
        assertEquals(TargetRenderState.SATISFIED, view.stateAt(1));
    }

    @Test
    public void contentPendingAndUnobservedUseLightweightConfirmationMarkers() {
        ProjectionReadout readout = readout(8L);
        ObservationDelta delta = ObservationDelta.builder(8L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(0L)
            .state(0, TargetRenderState.CONTENT_PENDING)
            .state(1, TargetRenderState.UNOBSERVED)
            .build();

        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout, delta);

        assertEquals(ProjectionTargetView.RenderMode.LIGHTWEIGHT_MARKER,
            view.renderMode(0, true, true));
        assertEquals(ProjectionTargetView.RenderMode.PENDING_MARKER,
            view.renderMode(1, true, true));
        assertFalse(view.isTargetModelVisible(1));
    }

    @Test
    public void summaryDoesNotFillCellsAndReleaseLeavesNoEffectiveTargets() {
        ProjectionTargetView view = new ProjectionTargetView(readout(10L));

        assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(0));
        assertEquals(2L, view.stats().getUnobserved());
        view.release();

        assertEquals(TargetRenderState.IGNORED, view.stateAt(0));
        assertEquals(0L, view.stats().getEffectiveTotal());
        assertEquals(0, view.worldX(-1));
    }

    @Test
    public void unsupportedAndIgnoredNeverPretendToBeSatisfied() {
        ProjectionReadout readout = readout(9L);
        ObservationDelta delta = ObservationDelta.builder(9L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(0L)
            .state(0, TargetRenderState.UNSUPPORTED)
            .state(1, TargetRenderState.IGNORED)
            .build();

        ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout, delta);

        assertEquals(ProjectionTargetView.RenderMode.POSITION_MARKER,
            view.renderMode(0, true, true));
        assertEquals(ProjectionTargetView.RenderMode.NONE, view.renderMode(1, true, true));
        assertEquals(1L, view.stats().getUnsupported());
        assertEquals(1L, view.stats().getIgnored());
    }

    @Test
    public void directInvalidationEntrypointsCannotBypassSummaryInvalidation() {
        ObservationInvalidation[] invalidations = {
            ObservationInvalidation.cell(40L, new ObservationInvalidation.CellKey(0, 0, 64, 0),
                ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 11L).forConnection(1L),
            ObservationInvalidation.chunk(40L, new ObservationInvalidation.ChunkPos(0, 0, 0),
                ObservationInvalidation.InvalidationReason.CHUNK_UNLOAD, 11L).forConnection(1L),
            ObservationInvalidation.projection(40L, 0,
                ObservationInvalidation.InvalidationReason.RULE_GENERATION, 11L).forConnection(1L)
        };
        for (ObservationInvalidation invalidation : invalidations) {
            for (boolean overflow : new boolean[] { false, true }) {
                ProjectionReadout readout = readout(40L);
                ProjectionTargetView view = new ProjectionTargetView(readout).apply(readout,
                    ObservationDelta.builder(40L).generation(1L, 1L, 1L, 1L, 1L, 1L)
                        .invalidationSequence(10L).state(0, TargetRenderState.SATISFIED).build());
                assertTrue(view.observationSummary().isPresent());
                if (overflow) { view.markUnobservedThrough(invalidation); } else { view.invalidate(invalidation); }
                assertFalse("直接失效和溢出重同步不能绕过全域摘要水位", view.observationSummary().isPresent());
                assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(0));
            }
        }
    }

    @Test
    public void summaryOnlyAndCoarseFallbackNeedConfirmedWatermarkOrNewConnection() {
        for (boolean coarse : new boolean[] { false, true }) {
            ProjectionReadout readout = coarse ? largeReadout(41L, 2049, 2049) : readout(41L);
            long unobserved = coarse ? 4_198_401L : 2L;
            ProjectionTargetView view = new ProjectionTargetView(readout).observeReadout(readout);
            assertEquals(coarse, view.isCoarseFallback());
            assertTrue("无逐格页仍可显示服务端全域摘要", view.observationSummary().isPresent());
            assertEquals(unobserved, view.observationSummary().getUnobserved());
            assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(0));
            view.invalidate(ObservationInvalidation.projection(41L, 0,
                ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 9L).forConnection(1L));
            assertFalse(view.observationSummary().isPresent());
            ProjectionReadout later = (coarse ? largeReadout(41L, 2049, 2049) : readout(41L))
                .withObservation(new ProjectionReadout.ObservationSummary(
                    1L, 1L, 1L, 1L, 1L, 2L, 0L, 0L, 0L, unobserved, 0L, 0L, false, ""));
            view.observeReadout(later);
            assertFalse("仅摘要没有失效流水位，不能自行恢复", view.observationSummary().isPresent());
            view.apply(later, ObservationDelta.builder(41L).generation(1L, 1L, 1L, 1L, 1L, 1L)
                .invalidationSequence(9L).state(0, TargetRenderState.SATISFIED).build());
            assertFalse(view.wasLastApplyAccepted());
            assertFalse(view.observationSummary().isPresent());
            view.apply(later, ObservationDelta.builder(41L).generation(1L, 1L, 1L, 1L, 1L, 2L)
                .invalidationSequence(9L).build());
            assertTrue("合法空事实页仍可确认全域摘要水位", view.wasLastApplyAccepted());
            assertTrue(view.observationSummary().isPresent());
            assertEquals(TargetRenderState.UNOBSERVED, view.stateAt(0));
            view.invalidateSummary(ObservationInvalidation.projection(41L, 0,
                ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 10L).forConnection(1L));
            assertFalse(view.observationSummary().isPresent());
            ProjectionReadout reconnected = (coarse ? largeReadout(41L, 2049, 2049) : readout(41L))
                .withObservation(new ProjectionReadout.ObservationSummary(
                    1L, 1L, 1L, 2L, 1L, 1L, 0L, 0L, 0L, unobserved, 0L, 0L, false, ""));
            view.observeReadout(reconnected);
            assertTrue("新连接不能继承旧连接的失效水位", view.observationSummary().isPresent());
            view.invalidateSummary(ObservationInvalidation.projection(41L, 0,
                ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 100L).forConnection(1L));
            assertTrue(view.observationSummary().isPresent());
        }
    }

    private static ProjectionReadout largeReadout(long id, int sizeX, int sizeZ) {
        return new ProjectionReadout(id, "Tester", ProjectionState.MARKED, 0, 0, 64, 0,
            new ProjectionBox(0, 64, 0, sizeX - 1, 64, sizeZ - 1), OrthogonalTransform.identity(), 0L, 0L, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList())
            .withObservation(new ProjectionReadout.ObservationSummary(1L, 1L, 1L, 1L, 1L, 1L,
                0L, 0L, 0L, sizeX * sizeZ, 0L, 0L, false, ""));
    }

    private static ProjectionReadout readout(long id) {
        return new ProjectionReadout(id, "Tester", ProjectionState.MARKED, 0, 0, 64, 0,
            new ProjectionBox(0, 64, 0, 1, 64, 0), OrthogonalTransform.identity(), 0L, 0L, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList())
            .withObservation(new ProjectionReadout.ObservationSummary(1L, 1L, 1L, 1L, 1L, 1L,
                0L, 0L, 0L, 2L, 0L, 0L, false, ""));
    }
}
