package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

/**
 * 容器 NBT 策略：生存/冒险模式放置从不克隆容器 TileEntity NBT
 *（世界保留刚创建的空容器），而创造模式保留完整 NBT 克隆。
 * 镜像 FINALIZE 调用点的 {@code modeAdapter.restoreTileEntityData} 把关。
 */
public class PlacementContainerNbtPolicyTest {

    private static final Block[] CONTAINERS = {
        Blocks.chest,
        Blocks.trapped_chest,
        Blocks.furnace,
        Blocks.lit_furnace,
        Blocks.dispenser,
        Blocks.dropper,
        Blocks.hopper,
        Blocks.brewing_stand,
        Blocks.ender_chest,
        Blocks.flower_pot,
        Blocks.jukebox,
    };

    private static final Block[] NON_CONTAINERS = {
        Blocks.stone,
        Blocks.standing_sign,
        Blocks.skull,
        Blocks.command_block,
    };

    @Test
    public void containerListCoversExactlyTheVanillaInventoryBlocks() {
        for (Block container : CONTAINERS) {
            assertTrue(VanillaContainerBlocks.isContainer(container));
        }
        for (Block nonContainer : NON_CONTAINERS) {
            assertFalse(VanillaContainerBlocks.isContainer(nonContainer));
        }
    }

    @Test
    public void survivalSkipsNbtRestoreOnlyForContainerBlocks() {
        for (Block container : CONTAINERS) {
            assertFalse("survival must not clone NBT into " + container,
                SurvivalModeAdapter.INSTANCE.restoreTileEntityData(container, null));
        }
        for (Block nonContainer : NON_CONTAINERS) {
            assertTrue("survival keeps NBT for " + nonContainer,
                SurvivalModeAdapter.INSTANCE.restoreTileEntityData(nonContainer, null));
        }
    }

    @Test
    public void creativeAlwaysRestoresTheBlueprintNbt() {
        for (Block container : CONTAINERS) {
            assertTrue("creative keeps the NBT clone for " + container,
                CreativeModeAdapter.INSTANCE.restoreTileEntityData(container, null));
        }
        assertTrue(CreativeModeAdapter.INSTANCE.restoreTileEntityData(Blocks.stone, null));
    }

    @Test
    public void adventureUsesTheSurvivalContainerNbtPolicy() {
        for (Block container : CONTAINERS) {
            assertEquals(SurvivalModeAdapter.INSTANCE.restoreTileEntityData(container, null),
                AdventureModeAdapter.INSTANCE.restoreTileEntityData(container, null));
        }
        for (Block nonContainer : NON_CONTAINERS) {
            assertEquals(SurvivalModeAdapter.INSTANCE.restoreTileEntityData(nonContainer, null),
                AdventureModeAdapter.INSTANCE.restoreTileEntityData(nonContainer, null));
        }
    }
}
