package club.heiqi.qz_architect.integration.minecraft.vanilla;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.item.Item;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 用冻结物品观察检验纯映射；不将局部物品对象冒称为完整原版注册表集成。 */
public class VanillaMaterialRulesTest {
    @Test public void doubleSlabsRequireTwoItemsOfTheirVariant() throws Exception {
        Item stone = new Item();
        Item wood = new Item();
        Map<ContentId, Item> items = new HashMap<>();
        items.put(id("stone_slab"), stone);
        items.put(id("wooden_slab"), wood);
        VanillaMaterialRules rules = new VanillaMaterialRules(items);
        expect(rules, "double_stone_slab", 9, stone, 1, 2);
        expect(rules, "stone_slab", 11, stone, 3, 1);
        expect(rules, "double_wooden_slab", 5, wood, 5, 2);
        expect(rules, "wooden_slab", 13, wood, 5, 1);
        items.clear(); // 绑定后的规则不会热读可变注册观察。
        expect(rules, "double_stone_slab", 3, stone, 3, 2);
    }
    @Test public void runtimeStateDoesNotBecomeItemDamageOrChangeLitMaterial() throws Exception {
        Map<ContentId, Item> items = new HashMap<>();
        for (String name : new String[] { "wheat_seeds", "carrot", "potato", "pumpkin_seeds", "melon_seeds",
            "furnace", "redstone_lamp", "redstone_torch", "repeater", "comparator", "dye", "lit_pumpkin" }) items.put(id(name), new Item());
        VanillaMaterialRules rules = new VanillaMaterialRules(items);
        expect(rules, "wheat", 7, items.get(id("wheat_seeds")), 0, 1);
        expect(rules, "wheat", 0, items.get(id("wheat_seeds")), 0, 1);
        expect(rules, "carrots", 7, items.get(id("carrot")), 0, 1);
        expect(rules, "potatoes", 6, items.get(id("potato")), 0, 1);
        expect(rules, "pumpkin_stem", 7, items.get(id("pumpkin_seeds")), 0, 1);
        expect(rules, "melon_stem", 3, items.get(id("melon_seeds")), 0, 1);
        expect(rules, "lit_furnace", 5, items.get(id("furnace")), 0, 1);
        expect(rules, "lit_redstone_lamp", 0, items.get(id("redstone_lamp")), 0, 1);
        expect(rules, "unlit_redstone_torch", 5, items.get(id("redstone_torch")), 0, 1);
        expect(rules, "powered_repeater", 15, items.get(id("repeater")), 0, 1);
        expect(rules, "powered_comparator", 12, items.get(id("comparator")), 0, 1);
        expect(rules, "cocoa", 11, items.get(id("dye")), 3, 1);
        expect(rules, "lit_pumpkin", 3, items.get(id("lit_pumpkin")), 0, 1);
    }
    @Test public void itemVariantsAreExplicitAndAbsentItemsNeverMeanFree() throws Exception {
        Map<ContentId, Item> items = new HashMap<>();
        for (String name : new String[] { "log", "anvil", "quartz_block", "dirt", "water", "fire", "portal" }) items.put(id(name), new Item());
        VanillaMaterialRules rules = new VanillaMaterialRules(items);
        expect(rules, "log", 9, items.get(id("log")), 1, 1);
        expect(rules, "anvil", 11, items.get(id("anvil")), 2, 1);
        expect(rules, "quartz_block", 4, items.get(id("quartz_block")), 2, 1);
        expect(rules, "dirt", 2, items.get(id("dirt")), 2, 1);
        expect(rules, "dirt", 1, items.get(id("dirt")), 0, 1);
        for (String name : new String[] { "stone", "water", "fire", "portal" }) {
            assertEquals(ConversionResult.Kind.UNSUPPORTED, price(rules, name, 0).kind());
        }
        assertEquals(ConversionResult.Kind.UNSUPPORTED, rules.price(content("log", 5), new ResolvedBlockState(null, 9)).kind());
    }
    private static ContentId id(String name) { return ContentId.parse("minecraft:" + name); }
    private static BlueprintContent content(String name, int meta) {
        return new BlueprintContent(VanillaBlockStateEncoding.encode(id(name), meta), new ComponentData[0]);
    }
    private static ConversionResult<MaterialPrice> price(VanillaMaterialRules rules, String name, int meta) throws Exception {
        return rules.price(content(name, meta), new ResolvedBlockState(null, meta));
    }
    private static void expect(VanillaMaterialRules rules, String name, int meta, Item item, int damage, int count) throws Exception {
        ConversionResult<MaterialPrice> result = price(rules, name, meta);
        assertEquals(ConversionResult.Kind.SUPPORTED, result.kind());
        assertFalse(result.value().isFree());
        assertEquals(1, result.value().items().size());
        RequiredItemStack required = result.value().items().get(0);
        assertSame(item, required.getItem());
        assertEquals(damage, required.getDamage());
        assertEquals(count, required.getCount());
    }
}
