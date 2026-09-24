package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;

/** 面板阶段只由服务端投影读数派生。 */
public class PlacementPanelStateTest {

    @Test
    public void markedProjectionIsReadyAndCanStartBuild() {
        ProjectionReadout readout = readout(ProjectionState.MARKED, null, null);

        assertEquals(PlacementPanelState.Stage.READY, PlacementPanelState.stageOf(readout, false));
        assertTrue(PlacementPanelState.canStartBuild(readout));
        assertTrue(PlacementPanelState.canMoveProjection(readout, false));
    }

    @Test
    public void closingProjectionHasNoOrdinaryAction() {
        ProjectionReadout readout = readout(ProjectionState.CLOSING, null, null);

        assertEquals(PlacementPanelState.Stage.CLOSING, PlacementPanelState.stageOf(readout, false));
        assertFalse(PlacementPanelState.canStartBuild(readout));
        assertFalse(PlacementPanelState.canMoveProjection(readout, false));
    }

    @Test
    public void unknownReadoutDoesNotBecomeReady() {
        assertEquals(PlacementPanelState.Stage.UNKNOWN, PlacementPanelState.stageOf(null, false));
        assertFalse(PlacementPanelState.canStartBuild(null));
        assertFalse(PlacementPanelState.canMoveProjection(null, false));
    }

    private static ProjectionReadout readout(ProjectionState state, RunSnapshot run, Object outcome) {
        return new ProjectionReadout(
            1L, "owner", state, 0, 0, 64, 0, null, OrthogonalTransform.identity(), 0L, 1L, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList(), run, null);
    }
}
