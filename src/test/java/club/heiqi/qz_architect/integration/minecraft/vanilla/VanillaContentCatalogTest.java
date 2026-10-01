package club.heiqi.qz_architect.integration.minecraft.vanilla;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 绑定只消费传入的观察；空观察不会永久缓存，也不污染 JVM 的全局原版注册表。 */
public class VanillaContentCatalogTest {
    private static final ContentId STONE = ContentId.parse("minecraft:stone");
    private static VanillaContentDefinition definition(ContentId id, Block block) {
        return VanillaContentDefinition.withStates(id, block, BasicStateFamily.ruleFor(STONE),
            new VanillaMaterialRules(Collections.emptyMap(), new club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter()),
            new club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter());
    }
    private static final class Stone extends Block { Stone() { super(Material.rock); } }
    @Test public void missingRegistryCanBeRetriedAndSameNameOrSubclassDoesNotClaimIdentity() throws Exception {
        Block block = new Stone();
        Map<ContentId, Block> vanilla = Collections.singletonMap(STONE, block);
        VanillaContentDefinition definition = definition(STONE, block);
        assertThrows(IllegalStateException.class, () -> new VanillaContentCatalog(vanilla, Collections.emptyMap(), Arrays.asList(definition)));
        assertThrows(IllegalStateException.class, () -> new VanillaContentCatalog(vanilla, Collections.singletonMap(STONE, new Stone()), Arrays.asList(definition)));
        VanillaContentCatalog ready = new VanillaContentCatalog(vanilla, vanilla, Arrays.asList(definition));
        assertSame(definition, ready.definition(STONE));
        assertSame(block, ready.definition(STONE).block());
        club.heiqi.qz_architect.blueprint.model.ConversionResult<club.heiqi.qz_architect.blueprint.model.BlueprintContent> captured =
            definition.capture(new ResolvedBlockState(block, 11), new ComponentData[0]);
        assertEquals(club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.UNSUPPORTED, captured.kind());
        assertEquals(true, !captured.diagnostic().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> definition.capture(new ResolvedBlockState(new Stone(), 0), new ComponentData[0]));
        assertEquals(ConversionResult.Kind.UNSUPPORTED, definition.resolve(VanillaBlockStateEncoding.encode(STONE, 11)).kind());
    }
    @Test public void boundCatalogInstallsExplicitFamiliesAndRetainsUnknownRejection() throws Exception {
        Map<ContentId, Block> vanilla = new LinkedHashMap<>();
        for (String name : new String[] { "stone", "log", "furnace", "torch", "rail" }) vanilla.put(ContentId.parse("minecraft:" + name), new Stone());
        VanillaContentCatalog catalog = new VanillaContentCatalog(vanilla, vanilla, Collections.<ContentId, net.minecraft.item.Item>emptyMap());
        for (String name : new String[] { "stone", "log", "furnace", "torch", "rail" }) {
            ContentId id = ContentId.parse("minecraft:" + name);
            int meta = name.equals("stone") ? 0 : name.equals("log") ? 5 : 2;
            assertEquals(ConversionResult.Kind.SUPPORTED, catalog.definition(id).resolve(VanillaBlockStateEncoding.encode(id, meta)).kind());
        }
        ContentId unknown = ContentId.parse("minecraft:future_block");
        vanilla.put(unknown, new Stone());
        assertThrows(IllegalStateException.class, () -> new VanillaContentCatalog(vanilla, vanilla, Collections.emptyMap()));
        assertEquals(ConversionResult.Kind.UNSUPPORTED, catalog.definition(STONE).resolve(VanillaBlockStateEncoding.encode(STONE, 11)).kind());
    }
    @Test public void catalogSeparatesInventoriesFromPayloadsAndUsesBoundLimits() throws Exception {
        Map<ContentId, Block> vanilla = new LinkedHashMap<>();
        for (String name : new String[] { "chest", "ender_chest", "standing_sign", "flower_pot", "jukebox", "noteblock", "command_block" }) {
            vanilla.put(ContentId.parse("minecraft:" + name), new Stone());
        }
        VanillaContentCatalog catalog = new VanillaContentCatalog(vanilla, vanilla, Collections.emptyMap(),
            new club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter(16, 4096));
        for (String name : new String[] { "chest", "ender_chest", "standing_sign", "flower_pot", "jukebox", "noteblock", "command_block" }) {
            ContentId id = ContentId.parse("minecraft:" + name);
            int meta = name.endsWith("chest") ? 2 : 0;
            VanillaContentDefinition definition = catalog.definition(id);
            club.heiqi.qz_architect.blueprint.model.BlueprintContent content = VanillaTileEntityRulesTest.content(name, meta,
                VanillaTileEntityRulesTest.tag(VanillaTileEntityRules.entityIdFor(id)));
            assertEquals(ConversionResult.Kind.SUPPORTED, definition.resolve(content.getState()).kind());
            assertEquals(name.endsWith("chest"), definition.classify().isContainer(content, new ResolvedBlockState(vanilla.get(id), meta)));
            assertEquals(ConversionResult.Kind.SUPPORTED, definition.components().transform(content, content.getState(),
                club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform.identity()).kind());
        }
        ContentId signId = ContentId.parse("minecraft:standing_sign");
        net.minecraft.nbt.NBTTagCompound sign = VanillaTileEntityRulesTest.tag("Sign");
        sign.setString("Text1", String.join("", Collections.nCopies(100, "文字")));
        club.heiqi.qz_architect.blueprint.model.BlueprintContent content = VanillaTileEntityRulesTest.content("standing_sign", 0, sign);
        VanillaContentCatalog limited = new VanillaContentCatalog(vanilla, vanilla, Collections.emptyMap(),
            new club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter(16, 64));
        assertThrows(java.io.IOException.class, () -> limited.definition(signId).components().transform(content, content.getState(),
            club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform.identity()));
        assertThrows(java.io.IOException.class, () -> limited.definition(signId).cost().cost(content, new ResolvedBlockState(vanilla.get(signId), 0)));
    }
    @Test public void definitionsAreCompleteUniqueAndBoundToOneExactIdentity() {
        Block block = new Stone();
        Map<ContentId, Block> vanilla = Collections.singletonMap(STONE, block);
        VanillaContentDefinition definition = definition(STONE, block);
        assertThrows(IllegalStateException.class, () -> new VanillaContentCatalog(vanilla, vanilla, Collections.emptyList()));
        assertThrows(IllegalStateException.class, () -> new VanillaContentCatalog(vanilla, vanilla, Arrays.asList(definition, definition)));
        assertThrows(IllegalStateException.class, () -> new VanillaContentCatalog(vanilla, vanilla,
            Arrays.asList(definition(STONE, new Stone()))));
        Map<ContentId, Block> aliases = new LinkedHashMap<ContentId, Block>(vanilla);
        ContentId alias = ContentId.parse("minecraft:alias");
        aliases.put(alias, block);
        assertThrows(IllegalStateException.class, () -> new VanillaContentCatalog(aliases, aliases,
            Arrays.asList(definition, definition(alias, block))));
    }
}
