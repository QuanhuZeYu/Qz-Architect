package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Constructor;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

public class PlacementItemCostResolverTest {

    private final LegacyBlockStateAdapter stateAdapter = new LegacyBlockStateAdapter();
    private final PlacementItemCostResolver resolver = new PlacementItemCostResolver();

    @Test
    public void plainBlocksResolveToTheirRegisteredItem() throws Exception {
        RequiredItemStack stone = resolver.resolve(resolved("minecraft:stone", 0), null);
        assertEquals(Item.getItemFromBlock(Blocks.stone), stone.getItem());
        assertEquals(0, stone.getDamage());
    }

    @Test
    public void grassCostsDirtAndDirtPassesItsMetadata() throws Exception {
        RequiredItemStack grass = resolver.resolve(resolved("minecraft:grass", 0), null);
        assertEquals(Item.getItemFromBlock(Blocks.dirt), grass.getItem());
        assertEquals(0, grass.getDamage());

        RequiredItemStack podzol = resolver.resolve(resolved("minecraft:dirt", 2), null);
        assertEquals(Item.getItemFromBlock(Blocks.dirt), podzol.getItem());
        assertEquals(2, podzol.getDamage());
    }

    @Test
    public void slabsMapMetadataToItemDamageForSingleAndDouble() throws Exception {
        RequiredItemStack bottom = resolver.resolve(resolved("minecraft:stone_slab", 3), null);
        assertEquals(Item.getItemFromBlock(Blocks.stone_slab), bottom.getItem());
        assertEquals(3, bottom.getDamage());

        RequiredItemStack top = resolver.resolve(resolved("minecraft:stone_slab", 11), null);
        assertEquals(3, top.getDamage());

        RequiredItemStack doubleSlab = resolver.resolve(resolved("minecraft:double_stone_slab", 5), null);
        assertEquals(Item.getItemFromBlock(Blocks.stone_slab), doubleSlab.getItem());
        assertEquals(5, doubleSlab.getDamage());
    }

    @Test
    public void logDamageFollowsWoodSpeciesMetadata() throws Exception {
        RequiredItemStack bark = resolver.resolve(resolved("minecraft:log", 7), null);
        assertEquals(Item.getItemFromBlock(Blocks.log), bark.getItem());
        assertEquals(3, bark.getDamage());
    }

    @Test
    public void compositePartnerUpperHalvesAreFreeAndLowerHalvesCostOneItem() throws Exception {
        RequiredItemStack doorLower = resolver.resolve(resolved("minecraft:wooden_door", 2), null);
        assertEquals(Items.wooden_door, doorLower.getItem());
        assertEquals(0, doorLower.getDamage());
        assertNull(resolver.resolve(resolved("minecraft:wooden_door", 10), null));
        assertNull(resolver.resolve(resolved("minecraft:iron_door", 9), null));

        RequiredItemStack bedFoot = resolver.resolve(resolved("minecraft:bed", 1), null);
        assertEquals(Items.bed, bedFoot.getItem());
        assertEquals(0, bedFoot.getDamage());
        assertNull(resolver.resolve(resolved("minecraft:bed", 9), null));

        RequiredItemStack plantLower = resolver.resolve(resolved("minecraft:double_plant", 2), null);
        assertEquals(Item.getItemFromBlock(Blocks.double_plant), plantLower.getItem());
        assertEquals(2, plantLower.getDamage());
        assertNull(resolver.resolve(resolved("minecraft:double_plant", 10), null));
    }

    @Test
    public void doubleSlabsCostTheSingleSlabItem() throws Exception {
        RequiredItemStack doubleSlab = resolver.resolve(resolved("minecraft:double_stone_slab", 5), null);
        assertEquals(Item.getItemFromBlock(Blocks.stone_slab), doubleSlab.getItem());
        assertEquals(5, doubleSlab.getDamage());

        RequiredItemStack doubleWood = resolver.resolve(resolved("minecraft:double_wooden_slab", 1), null);
        assertEquals(Item.getItemFromBlock(Blocks.wooden_slab), doubleWood.getItem());
        assertEquals(1, doubleWood.getDamage());
    }

    @Test
    public void blocksWhoseItemLivesOutsideTheBlockIdRangeAreRemapped() throws Exception {
        assertEquals(Items.redstone, resolver.resolve(
            resolved("minecraft:redstone_wire", 0), null).getItem());
        assertEquals(Item.getItemFromBlock(Blocks.redstone_torch), resolver.resolve(
            resolved("minecraft:unlit_redstone_torch", 1), null).getItem());
        assertEquals(Item.getItemFromBlock(Blocks.furnace), resolver.resolve(
            resolved("minecraft:lit_furnace", 2), null).getItem());
        assertEquals(Items.repeater, resolver.resolve(
            resolved("minecraft:unpowered_repeater", 5), null).getItem());
        assertEquals(Items.repeater, resolver.resolve(
            resolved("minecraft:powered_repeater", 5), null).getItem());
        assertEquals(Items.comparator, resolver.resolve(
            resolved("minecraft:unpowered_comparator", 0), null).getItem());
        assertEquals(Items.sign, resolver.resolve(
            resolved("minecraft:standing_sign", 0), null).getItem());
        assertEquals(Items.reeds, resolver.resolve(
            resolved("minecraft:reeds", 0), null).getItem());
        assertEquals(Items.cake, resolver.resolve(
            resolved("minecraft:cake", 0), null).getItem());
        assertEquals(Items.brewing_stand, resolver.resolve(
            resolved("minecraft:brewing_stand", 0), null).getItem());
        assertEquals(Items.cauldron, resolver.resolve(
            resolved("minecraft:cauldron", 0), null).getItem());
        assertEquals(Items.flower_pot, resolver.resolve(
            resolved("minecraft:flower_pot", 0), null).getItem());
        assertEquals(Items.wheat_seeds, resolver.resolve(
            resolved("minecraft:wheat", 7), null).getItem());
        assertEquals(Items.carrot, resolver.resolve(
            resolved("minecraft:carrots", 0), null).getItem());
    }

    @Test
    public void blocksWithoutAnyItemFormAreFree() throws Exception {
        // 1.7.10 中 piston_head / piston_extension 没有注册的 ItemBlock。
        assertNull(resolver.resolve(resolved("minecraft:piston_head", 1), null));
        assertNull(resolver.resolve(airState(), null));
    }

    @Test
    public void itemDrivenChargingAppliesEvenToNormallyUnobtainableBlocks() throws Exception {
        // 这些方块在 1.7.10 物品注册表中有隐藏的 ItemBlock（不出现在创造模式 GUI 中）。
        // 解析器不做合法性判断：只要有物品形态就计费。
        RequiredItemStack bedrock = resolver.resolve(resolved("minecraft:bedrock", 0), null);
        assertEquals(Item.getItemFromBlock(Blocks.bedrock), bedrock.getItem());
        assertEquals(0, bedrock.getDamage());

        RequiredItemStack fire = resolver.resolve(resolved("minecraft:fire", 0), null);
        assertEquals(Item.getItemFromBlock(Blocks.fire), fire.getItem());

        RequiredItemStack water = resolver.resolve(resolved("minecraft:water", 0), null);
        assertEquals(Item.getItemFromBlock(Blocks.water), water.getItem());

        RequiredItemStack spawner = resolver.resolve(resolved("minecraft:mob_spawner", 0), null);
        assertEquals(Item.getItemFromBlock(Blocks.mob_spawner), spawner.getItem());

        RequiredItemStack portal = resolver.resolve(resolved("minecraft:portal", 1), null);
        assertEquals(Item.getItemFromBlock(Blocks.portal), portal.getItem());

        RequiredItemStack farmland = resolver.resolve(resolved("minecraft:farmland", 0), null);
        assertEquals(Item.getItemFromBlock(Blocks.farmland), farmland.getItem());
    }

    @Test
    public void containerTileEntityNbtIsStrippedFromTheRequirement() throws Exception {
        NBTTagCompound chest = new NBTTagCompound();
        chest.setString("id", "Chest");
        chest.setString("CustomName", "Vault");
        TileEntityData data = encodeTileEntity(chest);

        RequiredItemStack required = resolver.resolve(resolved("minecraft:chest", 2), data);
        assertEquals(Item.getItemFromBlock(Blocks.chest), required.getItem());
        assertEquals(0, required.getDamage());
        assertNull("container requirements must match empty-container items only",
            required.getTileEntityNbt());
    }

    @Test
    public void everyVanillaContainerResolvesWithoutNbt() throws Exception {
        NBTTagCompound chest = new NBTTagCompound();
        chest.setString("id", "Chest");
        TileEntityData data = encodeTileEntity(chest);

        String[] containers = {
            "minecraft:chest",
            "minecraft:trapped_chest",
            "minecraft:furnace",
            "minecraft:lit_furnace",
            "minecraft:dispenser",
            "minecraft:dropper",
            "minecraft:hopper",
            "minecraft:brewing_stand",
            "minecraft:ender_chest",
            "minecraft:flower_pot",
            "minecraft:jukebox",
        };
        for (String container : containers) {
            RequiredItemStack required = resolver.resolve(resolved(container, 0), data);
            assertTrue("expected a required item for " + container, required != null);
            assertNull("container NBT must not leak into the requirement for " + container,
                required.getTileEntityNbt());
        }
    }

    @Test
    public void nonContainerTileEntityNbtIsStillCarriedOnTheRequirement() throws Exception {
        NBTTagCompound sign = new NBTTagCompound();
        sign.setString("id", "Sign");
        TileEntityData data = encodeTileEntity(sign);

        RequiredItemStack required = resolver.resolve(resolved("minecraft:standing_sign", 0), data);
        assertEquals(Items.sign, required.getItem());
        assertEquals(0, required.getDamage());
        assertEquals(sign, required.getTileEntityNbt());
    }

    @Test
    public void unregisteredBlocksWithoutItemFormsAreFree() throws Exception {
        Block modBlock = new Block(Material.rock) {};
        Constructor<ResolvedState> constructor =
            ResolvedState.class.getDeclaredConstructor(Block.class, int.class);
        constructor.setAccessible(true);
        ResolvedState modState = constructor.newInstance(modBlock, Integer.valueOf(0));

        // 没有已注册的物品形态（getItemFromBlock 为 null）：免费放置，不抛异常。
        assertNull(resolver.resolve(modState, null));
    }

    private ResolvedState resolved(String registryName, int metadata) throws Exception {
        BlueprintState state =
            LegacyBlockStateEncoding.opaque(ContentId.parse(registryName), metadata);
        return stateAdapter.resolve(state);
    }

    private static ResolvedState airState() throws Exception {
        LegacyBlockStateAdapter adapter = new LegacyBlockStateAdapter();
        return adapter.resolve(BlueprintState.empty());
    }

    private static TileEntityData encodeTileEntity(NBTTagCompound nbt) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        CompressedStreamTools.write(nbt, output);
        output.flush();
        return new TileEntityData(bytes.toByteArray());
    }
}
