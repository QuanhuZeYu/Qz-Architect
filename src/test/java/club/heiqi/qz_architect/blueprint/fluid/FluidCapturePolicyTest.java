package club.heiqi.qz_architect.blueprint.fluid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.CaptureCompleteness;
import club.heiqi.qz_architect.blueprint.capture.CaptureIgnoreReason;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;
import club.heiqi.qz_architect.blueprint.model.StateValue;

/** 捕获侧只接受可证明的源；流动、下落与无法判定的液体必须显式忽略而不是空气或普通方块。 */
public class FluidCapturePolicyTest {
    private static final ContentId WATER = ContentId.parse("minecraft:water");
    private static final ContentId FLUID_UNITS = ContentId.parse("qz_architect:fluid_units");

    @Test public void provenSourceKeepsTheCapturedContent() {
        BlueprintContent captured = flowingWater(0);

        assertSame(captured, FluidCapturePolicy.preserveIfProven(source(), captured));
    }

    @Test public void flowingAndFallingLiquidsBecomeExplicitIgnores() {
        BlueprintContent captured = flowingWater(3);

        BlueprintContent flowing = FluidCapturePolicy.preserveIfProven(
            FluidSourceObservation.flowing(WATER, state(3)), captured);
        assertEquals(BlueprintContent.Kind.UNKNOWN, flowing.kind());
        assertFalse(flowing.isEmpty());
        assertFalse(flowing.isObserved());
        assertEquals(CaptureIgnoreReason.Kind.UNDETERMINED_FLUID, flowing.reason().kind());
        assertEquals(captured, flowing.reason().originalContent());
        assertEquals(captured.completeness(), flowing.completeness());

        BlueprintContent falling = FluidCapturePolicy.preserveIfProven(
            FluidSourceObservation.falling(WATER, state(8)), captured);
        assertEquals(CaptureIgnoreReason.Kind.UNDETERMINED_FLUID, falling.reason().kind());
        assertTrue(falling.reason().cause().contains("下落"));
        assertEquals(captured, falling.reason().originalContent());
    }

    @Test public void unprovableLiquidKeepsItsCauseAndRawIdentity() {
        BlueprintContent captured = flowingWater(1);
        FluidSourceObservation observation = FluidSourceObservation.unknown(
            ContentId.parse("qz_architect:unknown_fluid"), "没有注册身份",
            RawContent.bytes("minecraft:mystery_fluid#1".getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        BlueprintContent ignored = FluidCapturePolicy.preserveIfProven(observation, captured);

        assertEquals("没有注册身份", ignored.reason().cause());
        assertEquals(captured, ignored.reason().originalContent());
        assertThrows("未知内容只保留忽略原因，不暴露状态", IllegalStateException.class, ignored::state);
    }

    @Test public void hostWithoutAnyFluidDeclarationIsStillAnExplicitIgnore() {
        BlueprintContent captured = flowingWater(0);

        BlueprintContent ignored = FluidCapturePolicy.preserveUnprovable(captured, "宿主没有声明流体源判定能力");

        assertEquals(BlueprintContent.Kind.UNKNOWN, ignored.kind());
        assertEquals(CaptureIgnoreReason.Kind.UNDETERMINED_FLUID, ignored.reason().kind());
        assertEquals(captured, ignored.reason().originalContent());
        assertFalse(ignored.isEmpty());
    }

    private static FluidSourceObservation source() {
        return FluidSourceObservation.source(WATER, state(0));
    }

    private static StateValue[] state(int metadata) {
        return new StateValue[] { StateValue.integer(metadata) };
    }

    private static BlueprintContent flowingWater(int metadata) {
        BlueprintState state = BlueprintState.content(
            new SchemaRef(ContentId.parse("minecraft:1.7.10/block"), 0), WATER,
            new ContentId[] { FLUID_UNITS }, state(metadata));
        Map<ContentId, ComponentData> components = new LinkedHashMap<ContentId, ComponentData>();
        return BlueprintContent.state(state, components, SourceManifest.unknown(),
            CaptureCompleteness.complete(1L));
    }

}
