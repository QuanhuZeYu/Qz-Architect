package club.heiqi.qz_architect.blueprint.capture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;

public class CaptureCompletenessTest {

    private static final SourceManifest SOURCE = new SourceManifest(
        SourceManifest.CaptureOrigin.INTEGRATED_SERVER,
        EnvironmentManifest.unknown(), Collections.<SourceManifest.AdapterUse>emptyList(), 9L);

    @Test
    public void observedUnobservedAndIgnoredCellsCannotCollapseToAir() {
        BlueprintContent air = BlueprintContent.state(BlueprintState.empty(),
            Collections.<ContentId, club.heiqi.qz_architect.blueprint.model.ComponentData>emptyMap(), SOURCE,
            CaptureCompleteness.complete(1L));
        CaptureCell observed = CaptureCell.observed(3L, air);
        CaptureCell unobserved = CaptureCell.unobserved(3L, "chunk was unloaded before read");
        CaptureCell ignored = CaptureCell.ignored(3L, CaptureIgnoreReason.undeterminedFluid(air, "fluid source is not provable"));

        assertNotEquals(observed, unobserved);
        assertNotEquals(observed, ignored);
        assertNotEquals(unobserved, ignored);
        assertEquals(CaptureCell.Kind.UNOBSERVED, unobserved.kind());
        assertEquals(CaptureCell.Kind.IGNORED, ignored.kind());
        assertEquals("chunk was unloaded before read", unobserved.cause());
        assertSame(air, ignored.reason().originalContent());
    }

    @Test
    public void completenessCountsRejectLongOverflow() {
        assertThrows(IllegalArgumentException.class, () ->
            CaptureCompleteness.partial(0L, Long.MAX_VALUE, Long.MAX_VALUE, 2L));
    }

    @Test
    public void missingReadRemainsUnobservedInObservationSnapshot() {
        CaptureObservation snapshot = CaptureObservation.of(
            Collections.singletonList(CaptureCell.unobserved(17L, "read ticket expired")),
            CaptureCompleteness.partial(1L, 0L, 1L, 0L));

        assertEquals(CaptureCell.Kind.UNOBSERVED, snapshot.cell(17L).kind());
        assertEquals("read ticket expired", snapshot.cell(17L).cause());
        assertEquals(CaptureCompleteness.Status.INCOMPLETE, snapshot.completeness().status());
    }
}
