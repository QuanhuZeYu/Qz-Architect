package club.heiqi.qz_architect.integration.minecraft;

import net.minecraft.block.Block;
import net.minecraft.world.IBlockAccess;

import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;

/** Minecraft 边界上的流体观察端口；适配器只解释可信的方块状态。 */
public interface MinecraftFluidSourceAdapter {
    FluidSourceObservation observe(Block block, int metadata);

    default FluidSourceObservation observe(IBlockAccess world, int x, int y, int z) {
        if (world == null) throw new IllegalArgumentException("world must not be null");
        return observe(world.getBlock(x, y, z), world.getBlockMetadata(x, y, z));
    }
}
