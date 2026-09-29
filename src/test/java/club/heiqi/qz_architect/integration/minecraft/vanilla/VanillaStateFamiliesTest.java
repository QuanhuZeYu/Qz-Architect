package club.heiqi.qz_architect.integration.minecraft.vanilla;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 独立预期来自原版 metadata 的方向、变体和面纹理定义，逆变换仅作补充。 */
public class VanillaStateFamiliesTest {
    private static final OrthogonalTransform Y = OrthogonalTransform.quarterTurnY();
    private static final OrthogonalTransform X = OrthogonalTransform.quarterTurnX();
    private static final OrthogonalTransform FLIP = OrthogonalTransform.mirrorY();
    @Test public void pillarsKeepSpeciesAndBarkWhileAxesRotate() throws Exception {
        VanillaStateRule rule = new AxisShapeFamily();
        expect(rule, "log", 5, Y, 9);
        expect(rule, "log", 13, X, 13);
        expect(rule, "log2", 5, Y, 9);
        expect(rule, "hay_block", 0, X, 8);
        reject(rule, "log2", 2, OrthogonalTransform.identity());
        reject(rule, "hay_block", 12, OrthogonalTransform.identity());
    }
    @Test public void stairsSlabsAndQuartzHaveIndependentShapeCases() throws Exception {
        VanillaStateRule rule = new AxisShapeFamily();
        expect(rule, "oak_stairs", 0, Y, 2);
        expect(rule, "oak_stairs", 2, FLIP, 6);
        expect(rule, "stone_slab", 3, FLIP, 11);
        expect(rule, "wooden_slab", 13, FLIP, 5);
        expect(rule, "double_stone_slab", 9, Y, 9);
        expect(rule, "quartz_block", 3, Y, 4);
        expect(rule, "quartz_block", 2, X, 4);
        reject(rule, "oak_stairs", 0, X);
        reject(rule, "wooden_slab", 6, Y);
        reject(rule, "quartz_block", 5, Y);
    }
    @Test public void anvilDamageAndMushroomFacesSurviveSupportedTransforms() throws Exception {
        VanillaStateRule rule = new AxisShapeFamily();
        expect(rule, "anvil", 8, Y, 9);
        expect(rule, "anvil", 11, OrthogonalTransform.mirrorX(), 9);
        reject(rule, "anvil", 12, OrthogonalTransform.identity());
        reject(rule, "anvil", 8, FLIP);
        expect(rule, "brown_mushroom_block", 1, Y, 3);
        expect(rule, "red_mushroom_block", 1, OrthogonalTransform.mirrorX(), 3);
        expect(rule, "red_mushroom_block", 14, X, 14);
        expect(rule, "red_mushroom_block", 15, X, 15);
        reject(rule, "brown_mushroom_block", 5, FLIP);
        reject(rule, "brown_mushroom_block", 10, X);
        reject(rule, "brown_mushroom_block", 11, OrthogonalTransform.identity());
        expect(rule, "portal", 1, Y, 2);
        reject(rule, "portal", 1, OrthogonalTransform.quarterTurnZ());
        reject(rule, "portal", 0, OrthogonalTransform.identity());
    }
    @Test public void facingChangesPreserveRuntimeBitsAndRejectUnrepresentableUp() throws Exception {
        VanillaStateRule rule = new DirectionalFamily();
        expect(rule, "dispenser", 10, Y, 13);
        expect(rule, "dropper", 9, X, 10);
        expect(rule, "lit_furnace", 2, Y, 5);
        expect(rule, "powered_repeater", 12, Y, 13);
        expect(rule, "powered_comparator", 12, Y, 13);
        expect(rule, "cocoa", 8, Y, 9);
        expect(rule, "hopper", 10, Y, 13);
        reject(rule, "hopper", 8, X);
        reject(rule, "hopper", 10, FLIP);
        reject(rule, "hopper", 0, FLIP);
        reject(rule, "chest", 2, X);
        reject(rule, "furnace", 10, OrthogonalTransform.identity());
        reject(rule, "dispenser", 6, OrthogonalTransform.identity());
        reject(rule, "cocoa", 12, OrthogonalTransform.identity());
    }
    @Test public void basicRulesKeepStageLevelAndVariantAndNeverClaimUnknownContent() throws Exception {
        for (String name : new String[] { "wool", "fire", "redstone_wire", "leaves" }) {
            VanillaStateRule rule = BasicStateFamily.ruleFor(id(name));
            assertNotNull(rule);
            expect(rule, name, 13, Y, 13);
        }
        expect(BasicStateFamily.ruleFor(id("wheat")), "wheat", 7, Y, 7);
        expect(BasicStateFamily.ruleFor(id("sapling")), "sapling", 13, Y, 13);
        reject(BasicStateFamily.ruleFor(id("sapling")), "sapling", 14, Y);
        reject(BasicStateFamily.ruleFor(id("wheat")), "wheat", 8, OrthogonalTransform.identity());
        assertNull(BasicStateFamily.ruleFor(id("unknown")));
        assertNull(BasicStateFamily.ruleFor(ContentId.parse("mod:stone")));
    }
    @Test public void triggeredEntitySensorsRequireTheirMissingReleaseContext() throws Exception {
        for (String name : new String[] { "stone_pressure_plate", "wooden_pressure_plate",
            "light_weighted_pressure_plate", "heavy_weighted_pressure_plate", "tripwire_hook", "detector_rail" }) {
            VanillaStateRule rule = BasicStateFamily.ruleFor(id(name));
            if (rule == null) rule = name.equals("tripwire_hook") ? new DirectionalFamily() : new RailFamily();
            int active = name.endsWith("pressure_plate") ? 1 : 8;
            BlueprintState input = VanillaBlockStateEncoding.encode(id(name), active);
            assertEquals(name, input, rule.transform(input, OrthogonalTransform.identity()).value());
            assertEquals(name, ConversionResult.Kind.UNSUPPORTED, rule.resolve(input, null).kind());
            assertEquals(name, ConversionResult.Kind.SUPPORTED,
                rule.resolve(VanillaBlockStateEncoding.encode(id(name), 0), null).kind());
        }
    }
    @Test public void liquidRulesDeclareLevelAndFallingRatherThanRejectingNonZeroMetadata() throws Exception {
        LiquidStateFamily rule = new LiquidStateFamily();
        assertTrue(LiquidStateFamily.contains(id("water")));
        assertTrue(LiquidStateFamily.contains(id("flowing_lava")));
        assertFalse(LiquidStateFamily.contains(ContentId.parse("mod:acid")));
        expect(rule, "flowing_water", 13, Y, 13);
        expect(rule, "lava", 8, Y, 8);
        BlueprintState flowing = rule.capture(id("water"), 3).value();
        assertEquals(Integer.valueOf(3), MetadataStateFamily.integer(flowing, "level"));
        assertEquals(Boolean.FALSE, MetadataStateFamily.bool(flowing, "falling"));
        assertEquals(3, rule.metadata(flowing));
        BlueprintState falling = rule.capture(id("flowing_lava"), 11).value();
        assertEquals(Integer.valueOf(3), MetadataStateFamily.integer(falling, "level"));
        assertEquals(Boolean.TRUE, MetadataStateFamily.bool(falling, "falling"));
        assertEquals(11, rule.metadata(falling));
        assertEquals(club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.UNSUPPORTED,
            rule.capture(ContentId.parse("mod:acid"), 0).kind());
        assertNull(BasicStateFamily.ruleFor(id("water")));
    }
    private static ContentId id(String name) { return ContentId.parse("minecraft:" + name); }
    @Test public void latchedDispenseCannotRecoverItsMissingScheduledAction() throws Exception {
        VanillaStateRule rule = new DirectionalFamily();
        for (String name : new String[] { "dispenser", "dropper" }) {
            assertEquals(2, rule.resolve(VanillaBlockStateEncoding.encode(id(name), 2), null).value().getMetadata());
            assertEquals(ConversionResult.Kind.UNSUPPORTED, rule.resolve(VanillaBlockStateEncoding.encode(id(name), 10), null).kind());
        }
        assertEquals(ConversionResult.Kind.UNSUPPORTED,
            new AxisShapeFamily().resolve(VanillaBlockStateEncoding.encode(id("anvil"), 12), null).kind());
    }
    private static void expect(VanillaStateRule rule, String name, int meta, OrthogonalTransform transform, int want)
        throws Exception {
        BlueprintState input = VanillaBlockStateEncoding.encode(id(name), meta);
        ConversionResult<BlueprintState> result = rule.transform(input, transform);
        assertEquals(name + ":" + meta, ConversionResult.Kind.SUPPORTED, result.kind());
        assertEquals(want, VanillaBlockStateEncoding.metadata(result.value()));
        assertEquals(input, rule.transform(result.value(), transform.inverse()).value());

    }
    private static void reject(VanillaStateRule rule, String name, int meta, OrthogonalTransform transform)
        throws Exception {
        assertEquals(name + ":" + meta, ConversionResult.Kind.UNSUPPORTED,
            rule.transform(VanillaBlockStateEncoding.encode(id(name), meta), transform).kind());
    }
    @Test public void captureStoresStairHalfAndFacingAsNamedSemantics() throws Exception {
        club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> result =
            new AxisShapeFamily().capture(id("oak_stairs"), 6);
        assertEquals(club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.SUPPORTED, result.kind());
        BlueprintState state = result.value();
        assertEquals("qz_architect:facing", propertyKey(state, "qz_architect:facing"));
        assertEquals(club.heiqi.qz_architect.blueprint.model.StateValue.Direction.SOUTH,
            property(state, "qz_architect:facing").getDirection());
        assertEquals("top", property(state, "qz_architect:half").getToken());
        assertEquals(ConversionResult.Kind.SUPPORTED,
            new AxisShapeFamily().transform(state, Y).kind());
    }

    @Test public void captureStoresLogAxisAndSpeciesWithoutMetadataResidue() throws Exception {
        club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> result =
            new AxisShapeFamily().capture(id("log"), 5);
        assertEquals(club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.SUPPORTED, result.kind());
        BlueprintState state = result.value();
        assertEquals("spruce", property(state, "qz_architect:variant").getToken());
        assertEquals(club.heiqi.qz_architect.blueprint.model.StateValue.Axis.X,
            property(state, "qz_architect:axis").getAxis());
        for (int i = 0; i < state.getPropertyCount(); i++) {
            if (VanillaBlockStateEncoding.METADATA.equals(state.getPropertyKey(i))) {
                throw new AssertionError("持久状态不应残留 metadata 属性");
            }
        }
    }

    @Test public void captureRejectsIllegalRailShapeAndUnexplainedPressureBits() throws Exception {
        club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> rail =
            new RailFamily().capture(id("rail"), 10);
        assertEquals(club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.UNSUPPORTED, rail.kind());
        club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> plate =
            BasicStateFamily.ruleFor(id("stone_pressure_plate")).capture(id("stone_pressure_plate"), 2);
        assertEquals(club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.UNSUPPORTED, plate.kind());
    }

    private static String propertyKey(BlueprintState state, String expected) {
        for (int i = 0; i < state.getPropertyCount(); i++) {
            if (expected.equals(state.getPropertyKey(i).toString())) return expected;
        }
        throw new AssertionError("缺少属性: " + expected);
    }
    private static club.heiqi.qz_architect.blueprint.model.StateValue property(BlueprintState state, String key) {
        for (int i = 0; i < state.getPropertyCount(); i++) {
            if (key.equals(state.getPropertyKey(i).toString())) return state.getPropertyValue(i);
        }
        throw new AssertionError("缺少属性: " + key);
    }

}
