package club.heiqi.qz_architect.integration.minecraft;

import java.util.Map;

import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.Escrow;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.InventoryVerdict;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;

/**
 * 创造 BUILD 自由编辑并免材料，完整恢复有效目标中的 TileEntity NBT，包括容器内容。
 * 源预算仍按生存口径独立计算；BUILD 不因物品不可换算而拒绝恢复，也不虚增 S/B。
 * 显式供料接口保留原契约，由调用方决定是否请求；BUILD 通过 requiresMaterials 跳过它。
 */
public final class CreativeModeAdapter implements PlacementModeAdapter {

    public static final CreativeModeAdapter INSTANCE = new CreativeModeAdapter();

    private CreativeModeAdapter() {}

    @Override
    public boolean canEditAt(EntityPlayerMP player, WorldServer world, int x, int y, int z) {
        return true;
    }

    @Override
    public Escrow escrowMaterials(EntityPlayerMP player, Map<MaterialRequirement, Long> missing) {
        // 创造同样给出实际转入向量；S/B 统一由 Projection 提交，来源没有库存可扣。
        Map<MaterialIdentity, Long> created = new java.util.LinkedHashMap<MaterialIdentity, Long>();
        for (Map.Entry<MaterialRequirement, Long> entry : missing.entrySet()) {
            MaterialIdentity identity = entry.getKey().sample();
            created.put(identity,Math.addExact(created.getOrDefault(identity,0L),entry.getValue()));
        }
        return new Escrow(InventoryVerdict.sufficient(), created, new Runnable() {
            @Override
            public void run() {
                // 创造来源无库存，目标信用由投影凭据单独撤回。
            }
        });
    }

    @Override
    public boolean restoreTileEntityData(Block block, int metadata, ComponentData tileEntityData, boolean classifiedContainer) {
        // 创造模式完整克隆 TE NBT（含容器内容）：这是明文设计——创造本就能凭空生成物品，
        // 门控在创造模式下不承担防复制职责。
        return true;
    }

    @Override
    public boolean requiresMaterials() { return false; }

    @Override
    public String modeName() {
        return "creative";
    }
}
