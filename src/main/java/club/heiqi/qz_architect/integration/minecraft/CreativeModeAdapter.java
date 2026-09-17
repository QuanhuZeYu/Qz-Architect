package club.heiqi.qz_architect.integration.minecraft;

import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;

/**
 * 创造模式放置：自由编辑，无物品栏预检，不消耗物品（no-op）。
 * TileEntity NBT 完整克隆进世界，包括容器物品栏内容。
 */
public final class CreativeModeAdapter implements PlacementModeAdapter {

    public static final CreativeModeAdapter INSTANCE = new CreativeModeAdapter();

    private CreativeModeAdapter() {}

    @Override
    public boolean canEditAt(EntityPlayerMP player, WorldServer world, int x, int y, int z) {
        return true;
    }

    @Override
    public InventoryVerdict preflightInventory(EntityPlayerMP player, MaterialRequirements required) {
        return InventoryVerdict.sufficient();
    }

    @Override
    public void consume(EntityPlayerMP player, MaterialRequirements required) {
        // no-op：创造模式不消耗任何物品。
    }

    @Override
    public boolean restoreTileEntityData(Block block, int metadata, TileEntityData tileEntityData) {
        // 创造模式完整克隆 TE NBT（含容器内容）：这是明文设计——创造本就能凭空生成物品，
        // 门控在创造模式下不承担防复制职责。
        return true;
    }

    @Override
    public String modeName() {
        return "creative";
    }
}
