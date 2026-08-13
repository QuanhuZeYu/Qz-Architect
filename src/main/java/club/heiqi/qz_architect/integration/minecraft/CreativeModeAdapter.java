package club.heiqi.qz_architect.integration.minecraft;

import java.util.List;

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
    public InventoryVerdict preflightInventory(EntityPlayerMP player, List<RequiredItemStack> required) {
        return InventoryVerdict.sufficient();
    }

    @Override
    public void consume(EntityPlayerMP player, List<RequiredItemStack> required) {
        // no-op：创造模式不消耗任何物品。
    }

    @Override
    public boolean restoreTileEntityData(Block block, TileEntityData tileEntityData) {
        return true;
    }

    @Override
    public String modeName() {
        return "creative";
    }
}
