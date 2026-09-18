package club.heiqi.qz_architect.integration.minecraft;

import java.util.ArrayList;
import java.util.List;

import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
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
 * 建造收口就要分叉出第二条扣减路径（一条从容器、一条什么都不做），而"建造成功后材料账归零"
 * 这个不变量也就只对生存成立。凭空生成的部分由填充方一次性补齐，之后与生存完全同构。</p>
 */
public final class CreativeModeAdapter implements PlacementModeAdapter {

    public static final CreativeModeAdapter INSTANCE = new CreativeModeAdapter();

    private CreativeModeAdapter() {}

    @Override
    public boolean canEditAt(EntityPlayerMP player, WorldServer world, int x, int y, int z) {
        return true;
    }

    @Override
    public Escrow escrowMaterials(
        EntityPlayerMP player, MaterialRequirements required, MaterialBuffer buffer) {
        final List<MaterialKey> filled = new ArrayList<MaterialKey>();
        final List<Long> amounts = new ArrayList<Long>();
        for (MaterialRequirements.Entry entry : required.entries()) {
            MaterialKey key = MaterialIdentities.keyOf(entry.getRequirement());
            long missing = (long) entry.getCount() - buffer.amountOf(key);
            if (missing > 0L) {
                buffer.deposit(key, missing);
                filled.add(key);
                amounts.add(Long.valueOf(missing));
            }
        }
        return new Escrow(InventoryVerdict.sufficient(), new Runnable() {

            @Override
            public void run() {
                // 撤销凭空补齐的部分（玩家物品栏本来就没动过）
                for (int index = filled.size() - 1; index >= 0; index--) {
                    buffer.withdraw(filled.get(index), amounts.get(index).longValue());
                }
            }
        });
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
