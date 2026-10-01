package club.heiqi.qz_architect.blueprint.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.CaptureCompleteness;
import club.heiqi.qz_architect.blueprint.capture.CaptureIgnoreReason;

public class BlueprintContentTest {

    private static final SourceManifest SOURCE = new SourceManifest(
        SourceManifest.CaptureOrigin.DEDICATED_SERVER,
        EnvironmentManifest.known("1.7.10", "Forge", "10.13.4.1614", Collections.singletonMap("qz_architect", "dev")),
        Collections.singletonList(new SourceManifest.AdapterUse(
            ContentId.parse("qz_architect:vanilla"), "contract-1", Collections.singletonList(ComponentData.MINECRAFT_1_7_10_NBT))),
        4L);

    @Test
    public void emptyUnknownAndIncompleteContentRemainDifferentValues() {
        CaptureCompleteness complete = CaptureCompleteness.complete(1L);
        BlueprintContent empty = BlueprintContent.state(
            BlueprintState.empty(), Collections.<ContentId, ComponentData>emptyMap(), SOURCE, complete);
        BlueprintContent unknown = BlueprintContent.unknown(
            SOURCE, CaptureIgnoreReason.unknownSchema(null, "schema is unavailable"), complete);
        BlueprintContent incomplete = BlueprintContent.state(
            BlueprintState.empty(), Collections.<ContentId, ComponentData>emptyMap(), SOURCE,
            CaptureCompleteness.partial(1L, 0L, 1L, 0L));

        assertNotEquals(empty, unknown);
        assertNotEquals(empty, incomplete);
        assertNotEquals(unknown, incomplete);
        assertTrue(unknown.isUnknown());
        assertEquals(BlueprintContent.Kind.EMPTY, empty.getKind());
        assertEquals(BlueprintContent.Kind.UNKNOWN, unknown.getKind());
    }

    @Test
    public void sourceGenerationAndComponentOwnershipArePartOfEquality() {
        Map<ContentId, ComponentData> mutable = new HashMap<ContentId, ComponentData>();
        BlueprintContent first = BlueprintContent.state(BlueprintState.empty(), mutable, SOURCE, CaptureCompleteness.complete(1L));
        mutable.put(ContentId.parse("minecraft:block_entity"),
            new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, "nbt", new byte[] { 1 }));

        assertEquals(0, first.components().size());
        assertEquals(first, BlueprintContent.state(BlueprintState.empty(), Collections.<ContentId, ComponentData>emptyMap(), SOURCE,
            CaptureCompleteness.complete(1L)));

        SourceManifest later = SOURCE.withCaptureGeneration(5L);
        assertNotEquals(first, BlueprintContent.state(BlueprintState.empty(), Collections.<ContentId, ComponentData>emptyMap(), later,
            CaptureCompleteness.complete(1L)));
    }

    @Test
    public void failedConversionRetainsOriginalValueAndCauseIdentity() {
        BlueprintContent original = BlueprintContent.unknown(
            SOURCE, CaptureIgnoreReason.undeterminedFluid(null, "fluid source cannot be proven"),
            CaptureCompleteness.complete(1L));
        IllegalStateException cause = new IllegalStateException("adapter failed");

        ConversionResult<BlueprintContent> result = ConversionResult.failed(original, cause);

        assertEquals(ConversionResult.Kind.FAILED, result.kind());
        assertSame(original, result.original());
        assertSame(cause, result.cause());
    }
}
