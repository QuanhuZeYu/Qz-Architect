package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

/** 移动活塞复用自有模型选择，空内容与递归移动活塞交回上层判为缺能力。 */
final class CarriedGhostModel {

    private final VanillaBlockAppearance models;
    private final BlockAccess access;

    CarriedGhostModel(VanillaBlockAppearance models, BlockAccess access) {
        this.models = models;
        this.access = access;
    }

    boolean append(ModelContext context, AppearanceMesh.Builder output, Block block, int metadata,
        net.minecraft.nbt.NBTTagCompound fields) {
        if (block == null || block == Blocks.air || block == Blocks.piston_extension) return false;
        return models.appendModel(context, output, access.carried(context, block, metadata, fields), block, metadata);
    }

    boolean append(ModelContext context, AppearanceMesh.Builder output, Block block, int metadata) {
        if (block == null || block == Blocks.air || block == Blocks.piston_extension) return false;
        return models.appendModel(context, output, access.carried(context, block, metadata), block, metadata);
    }
}
