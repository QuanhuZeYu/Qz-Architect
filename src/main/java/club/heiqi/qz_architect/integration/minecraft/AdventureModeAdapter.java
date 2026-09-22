package club.heiqi.qz_architect.integration.minecraft;

import java.util.Map;

import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.Escrow;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;

/**
 * 冒险模式放置：每个位置由原版 {@code canPlayerEdit} 规则把关
 *（capabilities.allowEdit 或手持物品允许方块编辑）；材料托管与容器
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
    public Escrow escrowMaterials(
        EntityPlayerMP player, Map<MaterialRequirement, Long> missing) {
        return inventoryDelegate.escrowMaterials(player, missing);
    }

    @Override
    public boolean restoreTileEntityData(Block block, int metadata, ComponentData tileEntityData, boolean classifiedContainer) {
        // 委托给生存实现：容器门控与生存一致（问扩展点，含第三方模组容器）
        return inventoryDelegate.restoreTileEntityData(block, metadata, tileEntityData, classifiedContainer);
    }

    @Override
    public String modeName() {
        return "adventure";
    }
}
