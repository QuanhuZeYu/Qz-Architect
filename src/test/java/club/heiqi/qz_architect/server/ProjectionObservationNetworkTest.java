package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;

/**
 * 观察读数协议的行为红：多条 readout 混合存在观察摘要时不得错位；字段越界与尾随字节必须拒收；
 * 未发布期间版本常量保持 0。
 */
public class ProjectionObservationNetworkTest {

    @Test
    public void mixedReadoutsKeepTheirOwnObservationSummary() throws Exception {
        ProjectionReadout withoutObservation = readout(11L);
        ProjectionReadout withObservation = readout(12L).withObservation(summary(12L, 3L, 1L, 0L, 0L, 0L, 1L));

        List<ProjectionReadout> readouts = new ArrayList<ProjectionReadout>();
        readouts.add(withoutObservation);
        readouts.add(withObservation);
        byte[] frame = BlueprintPlacementProtocol.encodeView(new View(readouts, 5L));
        View decoded = BlueprintPlacementProtocol.decodeView(frame);

        assertEquals(2, decoded.getProjections().size());
        assertFalse("前一条没有摘要，不能被后一条的首字节污染",
            decoded.getProjections().get(0).getObservation().isPresent());
        ProjectionReadout.ObservationSummary summary = decoded.getProjections().get(1).getObservation();
        assertTrue(summary.isPresent());
        assertEquals(12L, summary.getTargetGeneration());
        assertEquals(3L, summary.getSatisfied());
        assertEquals(1L, summary.getIgnored());
        assertTrue(summary.isComplete());
    }

    @Test
    public void observationSummaryRoundTripsEveryField() throws Exception {
        ProjectionReadout readout = readout(21L).withObservation(
            new ProjectionReadout.ObservationSummary(7L, 8L, 9L, 10L, 11L, 12L,
                1L, 2L, 3L, 4L, 5L, 6L, false, "检查中"));
        View decoded = BlueprintPlacementProtocol.decodeView(
            BlueprintPlacementProtocol.encodeView(new View(
                Collections.singletonList(readout), 1L)));
        ProjectionReadout.ObservationSummary summary = decoded.getProjections().get(0).getObservation();

        assertEquals(7L, summary.getTargetGeneration());
        assertEquals(8L, summary.getRuleGeneration());
        assertEquals(9L, summary.getObservationGeneration());
        assertEquals(10L, summary.getConnectionEpoch());
        assertEquals(11L, summary.getChunkEpoch());
        assertEquals(12L, summary.getBatch());
        assertEquals(1L, summary.getSatisfied());
        assertEquals(2L, summary.getMissing());
        assertEquals(3L, summary.getContentPending());
        assertEquals(4L, summary.getUnobserved());
        assertEquals(5L, summary.getUnsupported());
        assertEquals(6L, summary.getIgnored());
        assertFalse(summary.isComplete());
        assertEquals("检查中", summary.getDiagnostic());
    }

    @Test
    public void trailingBytesAreRejected() throws Exception {
        byte[] frame = BlueprintPlacementProtocol.encodeView(new View(
            Collections.singletonList(readout(31L)), 1L));
        byte[] extended = new byte[frame.length + 1];
        System.arraycopy(frame, 0, extended, 0, frame.length);
        extended[frame.length] = 0x7F;

        assertThrows(java.io.IOException.class, () -> BlueprintPlacementProtocol.decodeView(extended));
    }

    @Test
    public void negativeObservationCountsAreRejectedBeforeEncoding() {
        assertThrows(IllegalArgumentException.class, () -> new ProjectionReadout.ObservationSummary(
            1L, 1L, 1L, 1L, 0L, 1L, -1L, 0L, 0L, 0L, 0L, 0L, false, ""));
    }

    @Test
    public void placementProtocolVersionStaysZero() throws Exception {
        Field version = BlueprintPlacementProtocol.class.getDeclaredField("VERSION");
        version.setAccessible(true);
        assertEquals("未发布期间协议版本常量保持 0", 0, version.getInt(null));
    }

    private static ProjectionReadout readout(long id) {
        return new ProjectionReadout(id, "Tester", ProjectionState.MARKED, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), 0L, 0L, false,
            Collections.<ProjectionReadout.MaterialLine>emptyList());
    }

    private static ProjectionReadout.ObservationSummary summary(long targetGeneration, long satisfied,
        long missing, long contentPending, long unobserved, long unsupported, long ignored) {
        return new ProjectionReadout.ObservationSummary(targetGeneration, 1L, 2L, 3L, 4L, 5L,
            satisfied, missing, contentPending, unobserved, unsupported, ignored, true, "");
    }
}
