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
 * 创造模式放置：自由编辑，材料不受物品栏约束——<b>填充一次到位</b>（用户 2026-09-18 裁定）。
 * TileEntity NBT 完整克隆进世界，包括容器物品栏内容。
 *
 * <p><b>为什么创造也走容器</b>：容器是"这次建造的材料账"，与材料从哪来无关。创造模式若绕过容器，
 * 建造就要分叉出第二条扣减路径（一条从容器、一条什么都不做）。凭空生成的实际量同样记入 S/B，
 * 之后与生存使用同一条收费和退款路径；建造结束不主动清余额。</p>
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
    public String modeName() {
        return "creative";
    }
}
