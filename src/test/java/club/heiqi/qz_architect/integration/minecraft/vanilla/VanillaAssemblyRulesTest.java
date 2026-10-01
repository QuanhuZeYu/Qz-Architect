package club.heiqi.qz_architect.integration.minecraft.vanilla;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import net.minecraft.item.Item;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 替代人工摆放门铰链、床脚和六向稳定活塞的纯规则验证。 */
public class VanillaAssemblyRulesTest {
    private final PairedStructureFamily rule = new PairedStructureFamily();
    private static final OrthogonalTransform Y = OrthogonalTransform.quarterTurnY();
    @Test public void rolesAndHingesTransformWithoutDroppingPersistentBits() throws Exception {
        expect("wooden_door", 4, Y, 5);
        expect("wooden_door", 8, OrthogonalTransform.mirrorX(), 9);
        expect("iron_door", 9, OrthogonalTransform.mirrorZ(), 8);
        expect("bed", 14, Y, 15);
        expect("bed", 3, OrthogonalTransform.mirrorX(), 1);
        expect("double_plant", 5, Y, 5);
        expect("double_plant", 11, Y, 11);
        // 向日葵花盘由原版渲染固定指向东；上半低位不是可用朝向。
        reject("double_plant", 0, Y);
        reject("wooden_door", 0, OrthogonalTransform.mirrorY());
        reject("bed", 0, OrthogonalTransform.quarterTurnX());
        reject("double_plant", 6, OrthogonalTransform.identity());
        reject("piston", 6, Y);
        expect("sticky_piston", 13, Y, 11);
        expect("piston_head", 13, Y, 11);
    }
    @Test public void stablePairsRequireOppositeRolesFacingAndStickyIdentity() throws Exception {
        ContentRelations relations = rule.relations();
        assertTrue(relations.compatible(content("wooden_door", 5), content("wooden_door", 9)));
        assertFalse(relations.compatible(content("wooden_door", 5), content("iron_door", 9)));
        assertFalse(relations.compatible(content("wooden_door", 5), content("wooden_door", 4)));
        assertTrue(relations.compatible(content("bed", 2), content("bed", 14)));
        assertFalse(relations.compatible(content("bed", 2), content("bed", 11)));
        assertEquals(new RelativeOffset(0, 0, -1), relations.partner(content("bed", 2)));
        assertEquals(new RelativeOffset(0, 0, 1), relations.partner(content("bed", 14)));
        assertNull(relations.partner(content("piston", 5)));
        assertTrue(relations.canonicalAnchor(content("sticky_piston", 13)));
        assertFalse(relations.canonicalAnchor(content("piston_head", 13)));
        for (int direction = 0; direction < 6; direction++) {
            BlueprintContent base = content("sticky_piston", direction | 8);
            BlueprintContent head = content("piston_head", direction | 8);
            assertTrue(relations.compatible(base, head));
            assertTrue(relations.compatible(head, base));
            assertFalse(relations.compatible(content("piston", direction | 8), head));
            assertFalse(relations.compatible(content("sticky_piston", direction), head));
            RelativeOffset offset = relations.groupPartner(base), reverse = relations.groupPartner(head);
            assertEquals(new RelativeOffset(-offset.x(), -offset.y(), -offset.z()), reverse);
            for (OrthogonalTransform transform : new OrthogonalTransform[] { Y, OrthogonalTransform.quarterTurnX(), OrthogonalTransform.mirrorY() }) {
                BlueprintState mapped = rule.transform(base.getState(), transform).value();
                assertEquals(base.getState(), rule.transform(mapped, transform.inverse()).value());
                assertTrue(relations.compatible(new BlueprintContent(mapped, new ComponentData[0]),
                    new BlueprintContent(rule.transform(head.getState(), transform).value(), new ComponentData[0])));
            }
        }
    }
    @Test public void onlyAnchorOwnsTheCompletePairMaterial() throws Exception {
        Map<ContentId, Item> items = new HashMap<>();
        for (String name : new String[] { "wooden_door", "iron_door", "bed", "double_plant", "piston", "sticky_piston" }) items.put(id(name), new Item());
        VanillaMaterialRules materials = new VanillaMaterialRules(items);
        for (String name : new String[] { "wooden_door", "iron_door", "bed", "double_plant" }) {
            assertEquals(1, materials.price(content(name, 3), new ResolvedBlockState(null, 3)).value().items().get(0).getCount());
            assertTrue(materials.price(content(name, 9), new ResolvedBlockState(null, 9)).value().items().isEmpty());
        }
        assertTrue(materials.price(content("piston_head", 13), new ResolvedBlockState(null, 13)).value().items().isEmpty());
        assertEquals(1, materials.price(content("sticky_piston", 13), new ResolvedBlockState(null, 13)).value().items().get(0).getCount());
        assertEquals(3, materials.price(content("double_plant", 3), new ResolvedBlockState(null, 3)).value().items().get(0).getDamage());
    }
    private static ContentId id(String name) { return ContentId.parse("minecraft:" + name); }
    private static BlueprintContent content(String name, int meta) {
        return new BlueprintContent(VanillaBlockStateEncoding.encode(id(name), meta), new ComponentData[0]);
    }
    private void expect(String name, int meta, OrthogonalTransform transform, int expected) throws Exception {
        BlueprintState source = content(name, meta).getState();
        BlueprintState target = rule.transform(source, transform).value();
        assertEquals(expected, VanillaBlockStateEncoding.metadata(target));
        assertEquals(source, rule.transform(target, transform.inverse()).value());
    }
    private void reject(String name, int meta, OrthogonalTransform transform) throws Exception {
        assertEquals(ConversionResult.Kind.UNSUPPORTED, rule.transform(content(name, meta).getState(), transform).kind());
    }
}
