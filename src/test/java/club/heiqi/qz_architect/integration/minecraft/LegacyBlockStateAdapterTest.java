package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;

/**
 * 非注册表方块的目录分类与透传语义。
 *
 * <p>其余用例（原版方块的语义变换、复合配对、resolve 元数据往返、TileEntity NBT 旋转等）都要求
 * 原版方块注册表已初始化：纯 JUnit JVM 里 {@code Block.blockRegistry} 可访问但为空（方块注册要经
 * FML {@code GameData}，而测试 JVM 没有 LaunchClassLoader），这些用例已删除；相关行为当前只能由
 * 实机或带注册表的构建验证，见 {@link LegacyBlockStateAdapter} 与 {@link VanillaBlockCatalog} 类注释。
 */
public class LegacyBlockStateAdapterTest {

    @Test
    public void exactCatalogDoesNotTreatArbitraryBlocksAsVanillaSubtypes() {
        Block unregisteredModBlock = new Block(Material.rock) {};
        assertEquals(VanillaBlockCatalog.Kind.MOD_PASSTHROUGH,
            VanillaBlockCatalog.kindOf(unregisteredModBlock));
        assertTrue(VanillaBlockCatalog.canPassOpaque(unregisteredModBlock, 15));
    }
}
