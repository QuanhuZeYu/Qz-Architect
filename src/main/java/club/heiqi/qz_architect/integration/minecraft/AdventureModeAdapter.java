package club.heiqi.qz_architect.integration.minecraft;

import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;

/**
 * 冒险模式放置：每个位置由原版 {@code canPlayerEdit} 规则把关
 *（capabilities.allowEdit 或手持物品允许方块编辑）；物品消耗与容器
 * NBT 策略与生存模式完全一致（空容器、不克隆蓝图物品栏）。
 */
public final class AdventureModeAdapter implements PlacementModeAdapter {

    public static final AdventureModeAdapter INSTANCE =
        new AdventureModeAdapter(SurvivalModeAdapter.INSTANCE);

    private final SurvivalModeAdapter inventoryDelegate;

    public AdventureModeAdapter(SurvivalModeAdapter inventoryDelegate) {
        this.inventoryDelegate = inventoryDelegate;
    }

    @Override
    public boolean canEditAt(EntityPlayerMP player, WorldServer world, int x, int y, int z) {
        return player.canPlayerEdit(x, y, z, 1, player.getHeldItem());
    }

    @Override
    public InventoryVerdict preflightInventory(EntityPlayerMP player, MaterialRequirements required) {
        return inventoryDelegate.preflightInventory(player, required);
    }

    @Override
    public void consume(EntityPlayerMP player, MaterialRequirements required) {
        inventoryDelegate.consume(player, required);
    }

    @Override
    public boolean restoreTileEntityData(Block block, int metadata, TileEntityData tileEntityData) {
        // 委托给生存实现：容器门控与生存一致（问扩展点，含第三方模组容器）
        return inventoryDelegate.restoreTileEntityData(block, metadata, tileEntityData);
    }

    @Override
    public String modeName() {
        return "adventure";
    }
}
