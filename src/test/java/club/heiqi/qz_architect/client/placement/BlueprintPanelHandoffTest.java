package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;

/** 验证面板交接使用投影快照，而不是上一屏的局部缓存。 */
public final class BlueprintPanelHandoffTest {

    @Test
    public void markedProjectionCanEnterBuildConsoleAsReadyTarget() {
        ProjectionReadout projection = projection(ProjectionState.MARKED);

        assertEquals(PlacementPanelState.Stage.READY,
            PlacementPanelState.stageOf(projection, false));
        assertTrue(PlacementPanelState.canStartBuild(projection));
    }

    @Test
    public void closingProjectionCannotEnterBuildConsoleAsAnOrdinaryTarget() {
        ProjectionReadout projection = projection(ProjectionState.CLOSING);

        assertEquals(PlacementPanelState.Stage.CLOSING,
            PlacementPanelState.stageOf(projection, false));
        assertFalse(PlacementPanelState.canStartBuild(projection));
        assertFalse(PlacementPanelState.canMoveProjection(projection, false));
    }

    private static ProjectionReadout projection(ProjectionState state) {
        return new ProjectionReadout(
            7L, "owner", state, 0, 0, 1, 0, null, OrthogonalTransform.identity(),
            0L, 1L, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList(), null, null);
    }
}
