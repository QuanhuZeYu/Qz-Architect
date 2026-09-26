package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertNull;

import java.lang.reflect.Constructor;

import org.junit.Test;

import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;

/** 宿主缺少物品形态必须明确拒绝；需求数量与物品根标签保持独立语义。 */
public class PlacementItemCostResolverTest {

    @Test
    public void quantityDoesNotChangeMatchingAndItemTagIsDefensivelyCopied() {
        net.minecraft.item.Item item = new net.minecraft.item.Item();
        net.minecraft.nbt.NBTTagCompound tag = new net.minecraft.nbt.NBTTagCompound();
        tag.setInteger("variant", 7);
        RequiredItemStack required = RequiredItemStack.ofItemTag(item, 0, 2, tag);
        net.minecraft.item.ItemStack stack = new net.minecraft.item.ItemStack(item, 1, 0);
        stack.setTagCompound((net.minecraft.nbt.NBTTagCompound) tag.copy());
        tag.setInteger("variant", 9);
        org.junit.Assert.assertEquals(2, required.getCount());
        org.junit.Assert.assertTrue(required.matches(stack));
        required.getItemTag().setInteger("variant", 10);
        org.junit.Assert.assertTrue(required.matches(stack));
        stack.getTagCompound().setInteger("variant", 8);
        org.junit.Assert.assertFalse(required.matches(stack));
    }

    private final PlacementItemCostResolver resolver = CostSeamTestBridge.resolverWithLookup((block, metadata) -> null);

    @Test
    public void unregisteredBlocksWithoutItemFormsAreUnsupported() throws Exception {
        Block modBlock = new Block(Material.rock) {};
        Constructor<ResolvedBlockState> constructor =
            ResolvedBlockState.class.getDeclaredConstructor(Block.class, int.class);
        constructor.setAccessible(true);
        ResolvedBlockState modState = constructor.newInstance(modBlock, Integer.valueOf(0));

        org.junit.Assert.assertEquals(club.heiqi.qz_architect.blueprint.adapter.ConversionResult.Kind.UNSUPPORTED, resolver.resolve(new club.heiqi.qz_architect.blueprint.model.BlueprintContent(
            club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding.opaque(
                club.heiqi.qz_architect.blueprint.model.ContentId.parse("test:block"), 0),
            new club.heiqi.qz_architect.blueprint.model.ComponentData[0]), modState).kind());
    }
}
