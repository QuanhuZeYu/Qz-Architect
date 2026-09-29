package club.heiqi.qz_architect.integration.minecraft.vanilla;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.item.Item;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerOffer;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerPolicy;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerReturn;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.fluid.RawContent;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 用冻结物品观察检验纯映射；不将局部物品对象冒称为完整原版注册表集成。 */
public class VanillaMaterialRulesTest {
    @Test public void sourceFluidUsesUnitsAndNonSourceNeverBecomesFree() {
        VanillaMaterialRules rules = new VanillaMaterialRules(new HashMap<ContentId, Item>());
        ConversionResult<MaterialPrice> source = rules.fluidPrice(
            FluidSourceObservation.source(id("water"), new StateValue[] { StateValue.integer(0) }), 2000L);
        assertEquals(ConversionResult.Kind.SUPPORTED, source.kind());
        assertEquals(2000L, source.value().fluidRequirements().get(0).units());
        assertEquals(ConversionResult.Kind.UNSUPPORTED, rules.fluidPrice(
            FluidSourceObservation.flowing(id("water"), new StateValue[] { StateValue.integer(1) }), 1000L).kind());
        assertEquals(ConversionResult.Kind.UNSUPPORTED, rules.fluidPrice(
            FluidSourceObservation.unknown(id("water"), "无法证明为源流体", RawContent.bytes(new byte[] { 1 })), 1000L).kind());
        assertEquals(ConversionResult.Kind.UNSUPPORTED, rules.fluidPrice(
            FluidSourceObservation.source(id("water"), new StateValue[0]), 0L).kind());
    }
    /** 单位契约：一个源方块恰好是一桶；计价与桶适配器必须同口径，否则每个源都会被拒为"部分需求"。 */
    @Test public void sourceFluidBlocksPriceExactlyOneBucketPerBlock() throws Exception {
        VanillaMaterialRules rules = new VanillaMaterialRules(new HashMap<ContentId, Item>());
        for (String fluid : new String[] { "water", "lava" }) {
            ConversionResult<MaterialPrice> price = price(rules, fluid, 0);
            assertEquals(ConversionResult.Kind.SUPPORTED, price.kind());
            assertFalse(price.value().isFree());
            assertEquals(1, price.value().fluidRequirements().size());
            FluidRequirement requirement = price.value().fluidRequirements().get(0);
            assertEquals(id(fluid), requirement.fluid());
            assertEquals(0L, FluidContainerPolicy.consume(FluidContainerOffer.consumable(id("bucket"), id(fluid),
                VanillaFluidContainerAdapter.BUCKET_UNITS, FluidContainerReturn.empty(id("bucket"))), requirement)
                .remainingUnits());
        }
    }
    /** 捕获不规范化 flowing_* 的 0 级源；计价与匹配同一源语义，按静止流体 id 收一桶。 */
    @Test public void levelZeroFlowingBlocksPriceAsTheirStillSource() throws Exception {
        VanillaMaterialRules rules = new VanillaMaterialRules(new HashMap<ContentId, Item>());
        for (String fluid : new String[] { "water", "lava" }) {
            ConversionResult<MaterialPrice> price = price(rules, "flowing_" + fluid, 0);
            assertEquals(price.diagnostic(), ConversionResult.Kind.SUPPORTED, price.kind());
            FluidRequirement requirement = price.value().fluidRequirements().get(0);
            assertEquals(id(fluid), requirement.fluid());
            assertEquals(1000L, requirement.units());
            assertEquals(ConversionResult.Kind.UNSUPPORTED, price(rules, "flowing_" + fluid, 3).kind());
        }
    }
    @Test public void flowingAndFallingFluidBlocksAreRejectedWithKindAndMetadata() throws Exception {
        VanillaMaterialRules rules = new VanillaMaterialRules(new HashMap<ContentId, Item>());
        for (int meta : new int[] { 1, 7, 8, 9, 15 }) {
            ConversionResult<MaterialPrice> rejected = price(rules, "water", meta);
            assertEquals("metadata " + meta, ConversionResult.Kind.UNSUPPORTED, rejected.kind());
            assertTrue(rejected.diagnostic(), rejected.diagnostic().contains(VanillaFluidSourceAdapter.classify(meta).name()));
            assertTrue(rejected.diagnostic(), rejected.diagnostic().contains("metadata " + meta));
        }
    }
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
        // 源水/岩浆已按流体单位供给（见 fluidPrice 与容器增量），故不在本名单：名单保留既无物品、
        // 也无流体路径的原版身份，证明「没有供给路径就必须拒绝、绝不回落 free」这条原意没有搬走。
        for (String name : new String[] { "stone", "fire", "portal" }) {
            assertEquals(ConversionResult.Kind.UNSUPPORTED, price(rules, name, 0).kind());
        }
        assertEquals(ConversionResult.Kind.UNSUPPORTED, rules.price(content("log", 5), new ResolvedBlockState(null, 9)).kind());
    }
    @Test public void skullUsesItemOwnerAndNeverWholeWorldPayload() throws Exception {
        Item skull = new Item(); Map<ContentId, Item> items = new HashMap<>(); items.put(id("skull"), skull);
        VanillaMaterialRules rules = new VanillaMaterialRules(items);
        net.minecraft.nbt.NBTTagCompound nbt = VanillaTileEntityRulesTest.tag("Skull");
        nbt.setByte("SkullType", (byte)3); nbt.setByte("Rot", (byte)9); nbt.setInteger("x", 123);
        net.minecraft.nbt.NBTTagCompound owner = new net.minecraft.nbt.NBTTagCompound(); owner.setString("Name", "Builder"); nbt.setTag("Owner", owner);
        BlueprintContent content = VanillaTileEntityRulesTest.content("skull", 1, nbt);
        MaterialPrice price = rules.price(content, new ResolvedBlockState(null, 1)).value();
        RequiredItemStack required = price.items().get(0);
        net.minecraft.nbt.NBTTagCompound expected = new net.minecraft.nbt.NBTTagCompound(); expected.setTag("SkullOwner", owner);
        assertSame(skull, required.getItem()); assertEquals(3, required.getDamage()); assertEquals(1, required.getCount());
        assertEquals(expected, required.getItemTag());
        nbt.setByte("SkullType", (byte)5);
        assertEquals(ConversionResult.Kind.UNSUPPORTED, rules.price(VanillaTileEntityRulesTest.content("skull", 1, nbt), new ResolvedBlockState(null, 1)).kind());
    }
    @Test public void potAndRecordRequireBasePlusPayloadButEmptyOnlyBase() throws Exception {
        try (club.heiqi.qz_architect.integration.minecraft.RegisteredPriceFixture fixture = new club.heiqi.qz_architect.integration.minecraft.RegisteredPriceFixture()) {
            Map<ContentId, Item> items = new HashMap<>();
            Item pot = new Item(), jukebox = new Item(); items.put(id("flower_pot"), pot); items.put(id("jukebox"), jukebox);
            items.put(ContentId.parse("price_test:first"), fixture.first); items.put(ContentId.parse("price_test:second"), fixture.second);
            VanillaMaterialRules rules = new VanillaMaterialRules(items);
            net.minecraft.nbt.NBTTagCompound nbt = VanillaTileEntityRulesTest.tag("FlowerPot");
            nbt.setInteger("Item", 4096); nbt.setInteger("Data", 2);
            MaterialPrice filled = rules.price(VanillaTileEntityRulesTest.content("flower_pot", 0, nbt), new ResolvedBlockState(null, 0)).value();
            assertEquals(2, filled.items().size()); assertSame(pot, filled.items().get(0).getItem());
            assertSame(fixture.first, filled.items().get(1).getItem()); assertEquals(2, filled.items().get(1).getDamage());
            assertEquals(1, filled.items().get(1).getCount());
            nbt.setInteger("Item", 0);
            assertEquals(1, rules.price(VanillaTileEntityRulesTest.content("flower_pot", 0, nbt), new ResolvedBlockState(null, 0)).value().items().size());
            nbt.setInteger("Item", 7777);
            assertEquals(ConversionResult.Kind.UNSUPPORTED, rules.price(VanillaTileEntityRulesTest.content("flower_pot", 0, nbt), new ResolvedBlockState(null, 0)).kind());
            net.minecraft.nbt.NBTTagCompound record = VanillaTileEntityRulesTest.tag("RecordPlayer");
            net.minecraft.item.ItemStack stack = new net.minecraft.item.ItemStack(fixture.second, 1, 0);
            net.minecraft.nbt.NBTTagCompound custom = new net.minecraft.nbt.NBTTagCompound(); custom.setString("displayName", "唱片"); stack.setTagCompound(custom);
            record.setTag("RecordItem", stack.writeToNBT(new net.minecraft.nbt.NBTTagCompound()));
            MaterialPrice disc = rules.price(VanillaTileEntityRulesTest.content("jukebox", 1, record), new ResolvedBlockState(null, 1)).value();
            assertEquals(2, disc.items().size()); assertSame(jukebox, disc.items().get(0).getItem());
            assertSame(fixture.second, disc.items().get(1).getItem()); assertEquals(custom, disc.items().get(1).getItemTag());
            record.removeTag("RecordItem");
            assertEquals(1, rules.price(VanillaTileEntityRulesTest.content("jukebox", 0, record), new ResolvedBlockState(null, 0)).value().items().size());
        }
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
