package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;
import club.heiqi.qz_architect.network.ObservationDelta;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import club.heiqi.qz_architect.server.ObservationInvalidation;

/** 观察客户端只接受同连接/目标/规则代的有序事实，并在失效后清除旧满足状态。 */
public class ProjectionObservationClientTest {

    @Test
    public void publicMetadataDoesNotRevokeButExplicitAuthorizedAbsenceDoes() {
        ProjectionObservationClient client = new ProjectionObservationClient(8);
        ProjectionReadout authorized = readout(7L);
        client.updateView(new View(Collections.singletonList(authorized), 1L, true));
        client.apply(authorized, ObservationDelta.builder(7L).generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(0L).state(0, TargetRenderState.SATISFIED).build());
        ProjectionReadout metadata = readout(7L).withObservation(ProjectionReadout.ObservationSummary.empty());
        client.updateView(new View(Collections.singletonList(metadata), 2L));
        assertNotNull("公开投影框广播不能被当成撤权", client.view(7L));
        assertEquals(TargetRenderState.SATISFIED, client.view(7L).stateAt(0));
        client.updateView(new View(Collections.singletonList(metadata), 3L, true));
        assertNull("明确授权清单缺失观察必须立即释放", client.view(7L));
    }

    @Test
    public void rejectsOlderGenerationAndReleasesInvalidatedView() {
        ProjectionObservationClient client = new ProjectionObservationClient(8);
        ProjectionReadout readout = readout(7L);
        ObservationDelta current = ObservationDelta.builder(7L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(0L)
            .state(0, TargetRenderState.SATISFIED)
            .build();
        ObservationDelta old = ObservationDelta.builder(7L)
            .generation(1L, 1L, 0L, 1L, 1L, 0L)
            .invalidationSequence(0L)
            .state(0, TargetRenderState.MISSING)
            .build();

        client.updateView(new View(Collections.singletonList(readout), 1L, true));
        assertTrue(client.apply(readout, current));
        assertFalse("旧观察不能覆盖新满足事实", client.apply(readout, old));
        assertEquals(TargetRenderState.SATISFIED, client.view(7L).stateAt(0));

        client.enqueue(ObservationInvalidation.cell(7L,
            new ObservationInvalidation.CellKey(0, 0, 64, 0),
            ObservationInvalidation.InvalidationReason.CHUNK_UNLOAD, 9L).forConnection(1L));
        assertEquals(1, client.drain(8));
        assertEquals(TargetRenderState.UNOBSERVED, client.view(7L).stateAt(0));
        assertFalse("已经 drain 的旧 sequence 仍不能回流", client.enqueue(ObservationInvalidation.cell(7L,
            new ObservationInvalidation.CellKey(0, 0, 64, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 8L).forConnection(1L)));
    }

    @Test
    public void revokedProjectionRejectsLateDeltaInsteadOfRecreatingView() {
        ProjectionObservationClient client = new ProjectionObservationClient(8);
        ProjectionReadout readout = readout(19L);
        ObservationDelta delta = ObservationDelta.builder(19L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(0L)
            .state(0, TargetRenderState.MISSING)
            .build();

        client.updateView(new View(Collections.singletonList(readout), 1L, true));
        assertTrue(client.apply(readout, delta));
        client.updateView(new View(Collections.<ProjectionReadout>emptyList(), 2L, true));

        assertFalse("授权撤销后迟到事实不能复活投影", client.apply(readout, delta));
        assertEquals(null, client.view(19L));
    }

    @Test
    public void overflowResyncDropsAllOldSatisfiedStates() {
        ProjectionObservationClient client = new ProjectionObservationClient(1);
        ProjectionReadout readout = readout(23L);
        client.updateView(new View(Collections.singletonList(readout), 1L, true));
        ObservationDelta delta = ObservationDelta.builder(23L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(0L)
            .state(0, TargetRenderState.SATISFIED)
            .state(1, TargetRenderState.IGNORED)
            .build();
        assertTrue(client.apply(readout, delta));
        assertTrue(client.enqueue(ObservationInvalidation.cell(23L,
            new ObservationInvalidation.CellKey(0, 0, 64, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 1L).forConnection(1L)));
        assertFalse(client.enqueue(ObservationInvalidation.cell(23L,
            new ObservationInvalidation.CellKey(0, 1, 64, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 2L).forConnection(1L)));

        assertEquals(2, client.drain(8));
        assertEquals(TargetRenderState.UNOBSERVED, client.view(23L).stateAt(0));
        assertEquals(TargetRenderState.IGNORED, client.view(23L).stateAt(1));
    }

    @Test
    public void delayedOverflowCannotEraseFactsThatCoverItsSequence() {
        ProjectionObservationClient client = new ProjectionObservationClient(1);
        ProjectionReadout readout = readout(25L);
        client.updateView(new View(Collections.singletonList(readout), 1L, true));
        client.enqueue(ObservationInvalidation.cell(25L, new ObservationInvalidation.CellKey(0, 0, 64, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 1L).forConnection(1L));
        client.enqueue(ObservationInvalidation.cell(25L, new ObservationInvalidation.CellKey(0, 1, 64, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 2L).forConnection(1L));
        assertTrue(client.apply(readout, ObservationDelta.builder(25L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L).invalidationSequence(2L)
            .state(0, TargetRenderState.SATISFIED).state(1, TargetRenderState.SATISFIED).build()));
        client.drain(8);
        assertEquals(TargetRenderState.SATISFIED, client.view(25L).stateAt(0));
        assertEquals(TargetRenderState.SATISFIED, client.view(25L).stateAt(1));
    }

    @Test
    public void oldConnectionCannotEraseOrRestoreCurrentFacts() {
        ProjectionObservationClient client = new ProjectionObservationClient(8);
        ProjectionReadout old = readout(27L);
        client.updateView(new View(Collections.singletonList(old), 1L, true));
        assertTrue(client.enqueue(ObservationInvalidation.cell(27L, new ObservationInvalidation.CellKey(0, 0, 64, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 99L).forConnection(1L)));
        ProjectionReadout current = readout(27L).withObservation(new ProjectionReadout.ObservationSummary(
            1L, 1L, 1L, 2L, 1L, 1L, 0L, 0L, 0L, 2L, 0L, 0L, false, ""));
        client.updateView(new View(Collections.singletonList(current), 2L, true));
        assertTrue(client.apply(current, ObservationDelta.builder(27L).generation(1L, 1L, 1L, 2L, 1L, 1L)
            .invalidationSequence(0L).state(0, TargetRenderState.SATISFIED).build()));
        client.drain(8);
        assertEquals(TargetRenderState.SATISFIED, client.view(27L).stateAt(0));
        assertFalse(client.apply(old, ObservationDelta.builder(27L).generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(100L).state(0, TargetRenderState.MISSING).build()));
        assertFalse(client.enqueue(ObservationInvalidation.cell(27L, new ObservationInvalidation.CellKey(0, 0, 64, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 100L).forConnection(1L)));
        assertTrue(client.enqueue(ObservationInvalidation.cell(27L, new ObservationInvalidation.CellKey(0, 0, 64, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 1L).forConnection(2L)));
        client.drain(8);
        assertEquals(TargetRenderState.UNOBSERVED, client.view(27L).stateAt(0));
    }

    @Test
    public void resetKeepsInvalidationSequenceHighWaterMark() {
        ProjectionObservationClient client = new ProjectionObservationClient(8);
        ProjectionReadout readout = readout(20L);
        ObservationInvalidation invalidation = ObservationInvalidation.cell(20L,
            new ObservationInvalidation.CellKey(0, 0, 64, 0),
            ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, 9L).forConnection(1L);

        client.updateView(new View(Collections.singletonList(readout), 1L, true));
        assertTrue(client.enqueue(invalidation));
        assertEquals(1, client.drain(8));
        client.reset();

        assertFalse("重置后旧连接失效序列不能重新入队", client.enqueue(ObservationInvalidation.cell(20L,
            new ObservationInvalidation.CellKey(0, 0, 64, 0),
            ObservationInvalidation.InvalidationReason.CHUNK_UNLOAD, 8L).forConnection(1L)));
    }

    @Test
    public void summaryOnlyAuthorizationStaysUnobservedAndKeepsOtherProjections() {
        ProjectionObservationClient client = new ProjectionObservationClient(8);
        client.updateView(new View(Arrays.asList(readout(21L), readout(22L)), 3L, true));

        assertEquals(2, client.size());
        assertEquals(TargetRenderState.UNOBSERVED, client.view(21L).stateAt(0));
        assertEquals(2L, client.view(21L).stats().getUnobserved());
        client.select(21L);
        client.updateView(new View(Collections.singletonList(readout(22L)), 4L, true));

        assertEquals(1, client.size());
        assertEquals(0L, client.selectedProjectionId());
        assertEquals(null, client.view(21L));
    }

    @Test
    public void aggregateCellBudgetKeepsOnlyAllowedGridViews() {
        ProjectionObservationClient client = new ProjectionObservationClient(8);
        java.util.List<ProjectionReadout> readouts = new java.util.ArrayList<ProjectionReadout>();
        for (long id = 1L; id <= 5L; id++) {
            readouts.add(largeReadout(id));
        }

        client.updateView(new View(readouts, 1L, true));

        assertEquals(4, client.size());
        assertEquals(ProjectionObservationClient.MAX_AUTHORIZED_CELLS, client.usedCells());
    }

    @Test
    public void releaseClearsViewsQueuesAndStopsLateUpdates() {
        ProjectionObservationClient client = new ProjectionObservationClient(8);
        ProjectionReadout readout = readout(11L);
        ObservationDelta delta = ObservationDelta.builder(11L)
            .generation(1L, 1L, 1L, 1L, 1L, 1L)
            .invalidationSequence(0L)
            .state(0, TargetRenderState.MISSING)
            .build();

        client.updateView(new View(Collections.singletonList(readout), 1L, true));
        assertTrue(client.apply(readout, delta));
        client.enqueue(ObservationInvalidation.cell(11L,
            new ObservationInvalidation.CellKey(0, 0, 64, 0),
            ObservationInvalidation.InvalidationReason.SUBSCRIPTION_STOPPED, 2L).forConnection(1L));
        client.release();

        assertTrue(client.isReleased());
        assertEquals(0, client.size());
        assertFalse(client.apply(readout, delta));
    }

    private static ProjectionReadout largeReadout(long id) {
        return new ProjectionReadout(id, "Large", ProjectionState.MARKED, 0, 0, 0, 0,
            new ProjectionBox(0, 0, 0, ProjectionTargetView.MAX_CELLS - 1, 0, 0),
            OrthogonalTransform.identity(), 0L, 0L, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList())
            .withObservation(new ProjectionReadout.ObservationSummary(1L, 1L, 1L, 1L, 1L, 1L,
                0L, 0L, 0L, 0L, 0L, 0L, true, ""));
    }

    private static ProjectionReadout readout(long id) {
        return new ProjectionReadout(id, "Tester", ProjectionState.MARKED, 0, 0, 64, 0,
            new ProjectionBox(0, 64, 0, 1, 64, 0), OrthogonalTransform.identity(), 0L, 0L, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList())
            .withObservation(new ProjectionReadout.ObservationSummary(1L, 1L, 1L, 1L, 1L, 1L,
                0L, 0L, 0L, 2L, 0L, 0L, false, ""));
    }
}
