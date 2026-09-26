package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertNull;

import java.lang.reflect.Constructor;

import org.junit.Test;

import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;

/**
 * {@link PlacementItemCostResolver} 中不依赖原版注册表的那一条语义：方块没有已注册的物品形态时免费放置。
 *
 * <p>其余用例（草方块→泥土、台阶/原木/门/床/重映射表、容器 NBT 剥离、隐藏 ItemBlock 计费等）都要求
 * 原版方块与物品注册表已初始化：纯 JUnit JVM 里注册表可访问但为空（注册要经 FML {@code GameData}，
 * 而测试 JVM 没有 LaunchClassLoader），这些用例已删除；相关映射表当前只能由实机或带注册表的构建
 * 验证，见 {@link PlacementItemCostResolver} 类注释。</p>
 *
 * <p><b>容器 NBT 剥离那一支的承重用例在 {@code ...minecraft.gate.ContainerGateAdaptersTest}</b>：
 * 它经 {@link CostSeamTestBridge} 压包内可见的判据（本类在纯 JVM 里到不了门控那一行——
 * {@code resolve} 会因"无物品形态即免费"更早 return）。</p>
 */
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

    private final PlacementItemCostResolver resolver = new PlacementItemCostResolver((block, metadata) -> null);

    @Test
    public void unregisteredBlocksWithoutItemFormsAreFree() throws Exception {
        Block modBlock = new Block(Material.rock) {};
        Constructor<ResolvedBlockState> constructor =
            ResolvedBlockState.class.getDeclaredConstructor(Block.class, int.class);
        constructor.setAccessible(true);
        ResolvedBlockState modState = constructor.newInstance(modBlock, Integer.valueOf(0));

        // 没有已注册的物品形态（getItemFromBlock 为 null）：免费放置，不抛异常。
        org.junit.Assert.assertTrue(resolver.resolve(new club.heiqi.qz_architect.blueprint.model.BlueprintContent(
            club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding.opaque(
                club.heiqi.qz_architect.blueprint.model.ContentId.parse("test:block"), 0),
            new club.heiqi.qz_architect.blueprint.model.ComponentData[0]), modState).value().isFree());
    }
}
