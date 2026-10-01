package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertTrue;
import org.junit.Test;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout.ObservationSummary;

/** 控制台不能吞掉服务端观察的原因，也不能把未知读数当作完成。 */
public class DiagnosticEvidenceTest {
    @Test public void acceptedEvidenceRetainsItsCauseAndObservationIdentity() throws Exception {
        ObservationSummary summary = new ObservationSummary(11L, 12L, 13L, 14L, 15L, 16L,
            0L, 2L, 3L, 4L, 5L, 6L, false, "fluid source capability unavailable");
        String text = PlacementFailureText.observation(summary);
        assertTrue(text.contains(summary.getDiagnostic()));
        for (long value : new long[] { 11L, 12L, 13L, 14L, 15L, 16L }) {
            assertTrue("观察身份必须可追踪", text.contains(Long.toString(value)));
        }
        assertTrue(PlacementFailureText.observation(ObservationSummary.empty()).length() > 0);
    }
}
