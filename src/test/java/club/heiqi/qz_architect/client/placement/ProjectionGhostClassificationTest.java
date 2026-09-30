package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;
import club.heiqi.qz_architect.network.ObservationDelta;

import static org.junit.Assert.assertEquals;

import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;

/** 模型缺失或 shader 异常只改变显示降级，不改变服务端目标分类。 */
public class ProjectionGhostClassificationTest {

    @Test
    public void missingModelFallsBackToPositionMarker() {
        ProjectionTargetView view = view(TargetRenderState.MISSING);

        assertEquals(ProjectionTargetView.RenderMode.POSITION_MARKER,
            view.renderMode(0, false, true));
        assertEquals(TargetRenderState.MISSING, view.stateAt(0));
    }

    @Test
    public void shaderFailureFallsBackWithoutShowingSatisfiedTarget() {
        ProjectionTargetView missing = view(TargetRenderState.MISSING);
        ProjectionTargetView satisfied = view(TargetRenderState.SATISFIED);

        assertEquals(ProjectionTargetView.RenderMode.POSITION_MARKER,
            missing.renderMode(0, true, false));
        assertEquals(ProjectionTargetView.RenderMode.NONE,
            satisfied.renderMode(0, false, false));
    }

    private static ProjectionTargetView view(TargetRenderState state) {
        ProjectionReadout readout = new ProjectionReadout(17L, "Tester", ProjectionState.MARKED,
            0, 0, 64, 0, new ProjectionBox(0, 64, 0, 0, 64, 0),
            OrthogonalTransform.identity(), 0L, 0L, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList())
            .withObservation(new ProjectionReadout.ObservationSummary(1L, 1L, 1L, 1L, 1L, 1L,
                0L, 0L, 0L, 1L, 0L, 0L, false, ""));
        return new ProjectionTargetView(readout).apply(readout,
            ObservationDelta.builder(17L).generation(1L, 1L, 1L, 1L, 1L, 1L)
                .invalidationSequence(0L)
                .state(0, state).build());
    }
}
