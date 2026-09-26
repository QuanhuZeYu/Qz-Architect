package club.heiqi.qz_architect.integration.minecraft.vanilla;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 独立方向预期验证编码，闭包逆变换验证完整 metadata 无损；不模拟世界支撑和回调。 */
public class VanillaAttachmentRulesTest {
    private static final OrthogonalTransform Y = OrthogonalTransform.quarterTurnY();
    private static final OrthogonalTransform X = OrthogonalTransform.quarterTurnX();
    private static final OrthogonalTransform MX = OrthogonalTransform.mirrorX();
    private static final OrthogonalTransform MY = OrthogonalTransform.mirrorY();
    @Test public void attachmentsPreserveFacesAndRuntimeBits() throws Exception {
        VanillaStateRule rule = new AttachmentFamily();
        expect(rule, "torch", 1, Y, 3);
        expect(rule, "redstone_torch", 5, X, 4);
        reject(rule, "torch", 5, MY);
        reject(rule, "torch", 0, Y);
        expect(rule, "stone_button", 9, Y, 11);
        reject(rule, "wooden_button", 11, X);
        expect(rule, "trapdoor", 4, Y, 7);
        expect(rule, "trapdoor", 4, MY, 12);
        reject(rule, "trapdoor", 4, X);
        expect(rule, "vine", 5, Y, 10);
        expect(rule, "vine", 1, MX, 1);
        reject(rule, "vine", 1, X);
        expect(rule, "ladder", 2, Y, 5);
        reject(rule, "ladder", 2, MY);
        expect(rule, "standing_sign", 0, Y, 4);
        expect(rule, "standing_sign", 1, MX, 15);
        expect(rule, "wall_sign", 2, Y, 5);
        expect(rule, "tripwire", 14, Y, 14);
        expect(rule, "tripwire", 15, MX, 15);
        reject(rule, "tripwire", 0, X);
        reject(rule, "tripwire", 0, MY);
        assertEquals(ConversionResult.Kind.UNSUPPORTED, rule.resolve(state("tripwire", 15), null).kind());
        assertEquals(ConversionResult.Kind.SUPPORTED, rule.resolve(state("tripwire", 14), null).kind());
        expect(rule, "skull", 10, Y, 13);
        reject(rule, "skull", 1, MY);
        assertEquals(ConversionResult.Kind.UNSUPPORTED, rule.resolve(state("stone_button", 9), null).kind());
        assertEquals(ConversionResult.Kind.SUPPORTED, rule.resolve(state("stone_button", 1), null).kind());
    }
    @Test public void leverRequiresBothSupportAndSignedHandleLean() throws Exception {
        VanillaStateRule rule = new AttachmentFamily();
        expect(rule, "lever", 1, Y, 3);
        expect(rule, "lever", 14, Y, 13);
        expect(rule, "lever", 5, MY, 7);
        reject(rule, "lever", 6, MX);
        reject(rule, "lever", 1, MY);
    }
    @Test public void railsKeepSlopeCornerAndPoweredBitWithDistinctDomains() throws Exception {
        VanillaStateRule rule = new RailFamily();
        expect(rule, "rail", 2, Y, 5);
        expect(rule, "rail", 2, MX, 3);
        expect(rule, "rail", 6, Y, 7);
        expect(rule, "rail", 9, MX, 8);
        expect(rule, "golden_rail", 10, Y, 13);
        expect(rule, "activator_rail", 8, Y, 9);
        expect(rule, "detector_rail", 12, MX, 12);
        reject(rule, "rail", 2, X);
        reject(rule, "rail", 1, MY);
        reject(rule, "rail", 10, Y);
        reject(rule, "golden_rail", 6, Y);
        reject(rule, "detector_rail", 14, Y);
    }
    @Test public void supportedClosureResultsInvertWithoutCreatingAssemblyMembers() throws Exception {
        OrthogonalTransform[] generators = { X, Y, OrthogonalTransform.quarterTurnZ(), MX, MY, OrthogonalTransform.mirrorZ() };
        Set<OrthogonalTransform> closure = new LinkedHashSet<>();
        ArrayDeque<OrthogonalTransform> queue = new ArrayDeque<>();
        closure.add(OrthogonalTransform.identity()); queue.add(OrthogonalTransform.identity());
        while (!queue.isEmpty()) {
            OrthogonalTransform current = queue.remove();
            for (OrthogonalTransform generator : generators) {
                OrthogonalTransform next = current.then(generator);
                if (closure.add(next)) queue.add(next);
            }
        }
        int supported = 0;
        for (String name : new String[] { "torch", "redstone_torch", "unlit_redstone_torch", "stone_button", "wooden_button",
            "lever", "trapdoor", "vine", "ladder", "standing_sign", "wall_sign", "skull", "rail", "golden_rail", "detector_rail", "activator_rail" }) {
            VanillaStateRule rule = name.endsWith("rail") ? new RailFamily() : new AttachmentFamily();
            for (int meta = 0; meta < 16; meta++) {
                BlueprintState source = state(name, meta);
                BlueprintContent content = new BlueprintContent(source, new ComponentData[0]);
                assertNull(rule.relations().partner(content));
                assertNull(rule.relations().groupPartner(content));
                for (OrthogonalTransform transform : closure) {
                    ConversionResult<BlueprintState> result = rule.transform(source, transform);
                    if (result.kind() == ConversionResult.Kind.SUPPORTED) {
                        assertEquals(name + ":" + meta, source, rule.transform(result.value(), transform.inverse()).value());
                        supported++;
                    } else assertEquals(ConversionResult.Kind.UNSUPPORTED, result.kind());
                }
            }
        }
        assertTrue(supported > 0);
        System.out.println("附着/轨道矩阵闭包=" + closure.size() + "，可逆状态案例=" + supported);
    }
    private static BlueprintState state(String name, int meta) {
        return VanillaBlockStateEncoding.encode(ContentId.parse("minecraft:" + name), meta);
    }
    private static void expect(VanillaStateRule rule, String name, int meta, OrthogonalTransform transform, int want) throws Exception {
        ConversionResult<BlueprintState> result = rule.transform(state(name, meta), transform);
        assertEquals(name + ":" + meta, ConversionResult.Kind.SUPPORTED, result.kind());
        assertEquals(want, VanillaBlockStateEncoding.metadata(result.value()));
        assertEquals(state(name, meta), rule.transform(result.value(), transform.inverse()).value());
    }
    private static void reject(VanillaStateRule rule, String name, int meta, OrthogonalTransform transform) throws Exception {
        assertEquals(ConversionResult.Kind.UNSUPPORTED, rule.transform(state(name, meta), transform).kind());
    }
}
