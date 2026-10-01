package club.heiqi.qz_architect.blueprint.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.capture.CaptureCompleteness;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;

/** 证明显式语义迁移区分未认领、拒绝、有损和故障，且不修改来源值。 */
public class ContentMigrationTest {
    private static final ContentId FORMAT = ContentId.parse("test:format");
    private static final ContentId LOSS = ContentId.parse("test:loss");

    @Test public void onlyUnclaimedCandidateAllowsTheNextCandidate() throws IOException {
        BlueprintContent source = source();
        ContentMigration unclaimed = (value, origin, target) -> ConversionResult.unclaimed();
        ContentMigration selected = (value, origin, target) -> ConversionResult.supported(value);
        ConversionResult<BlueprintContent> result = ContentMigration.firstClaimed(source, source.source(),
            EnvironmentManifest.unknown(), Arrays.asList(unclaimed, selected));
        assertEquals(ConversionResult.Kind.SUPPORTED, result.kind());
        assertEquals(source, result.value());
        assertEquals(source, source());
    }

    @Test public void unsupportedBindingStopsCandidateChainAndIsExplicit() throws IOException {
        BlueprintContent source = source();
        ContentMigration missingBinding = (value, origin, target) ->
            ConversionResult.unsupported(value, "声明匹配但没有注册绑定");
        ContentMigration fallback = (value, origin, target) -> ConversionResult.supported(value);
        ConversionResult<BlueprintContent> result = ContentMigration.firstClaimed(source, source.source(),
            EnvironmentManifest.unknown(), Arrays.asList(missingBinding, fallback));
        assertEquals(ConversionResult.Kind.UNSUPPORTED, result.kind());
        assertEquals(source, result.original());
    }

    @Test public void lossyNeedsExplicitPermissionAndFailedKeepsCauseIdentity() {
        BlueprintContent source = source();
        ConversionResult<BlueprintContent> lossy = ConversionResult.lossy(source,
            Collections.singletonList(LOSS), "丢失一个语义字段");
        assertFalse(ContentMigration.isExecutable(lossy, false));
        assertTrue(ContentMigration.isExecutable(lossy, true));

        IllegalStateException cause = new IllegalStateException("native decoder failed");
        ConversionResult<BlueprintContent> failed = ConversionResult.failed(source, cause);
        assertEquals(ConversionResult.Kind.FAILED, failed.kind());
        assertSame(cause, failed.cause());
    }

    @Test public void allConversionKindsRemainDistinct() {
        BlueprintContent source = source();
        List<ConversionResult.Kind> kinds = Arrays.asList(
            ConversionResult.<BlueprintContent>unclaimed().kind(),
            ConversionResult.supported(source).kind(),
            ConversionResult.unsupported(source, "不支持").kind(),
            ConversionResult.lossy(source, Collections.singletonList(LOSS), "有损").kind(),
            ConversionResult.failed(source, new IOException("失败")).kind());
        assertEquals(Arrays.asList(ConversionResult.Kind.UNCLAIMED, ConversionResult.Kind.SUPPORTED,
            ConversionResult.Kind.UNSUPPORTED, ConversionResult.Kind.LOSSY, ConversionResult.Kind.FAILED), kinds);
    }

    private static BlueprintContent source() {
        return new BlueprintContent(BlueprintState.empty(), new club.heiqi.qz_architect.blueprint.model.ComponentData[0]);
    }
}
