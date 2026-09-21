package club.heiqi.qz_architect.server;

import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;

/**
 * 只交付最终 B，不读建筑、不清扫世界、不按 consumed/lost 追加退款。
 * 世界落物与磁盘不具备跨介质原子性；先保存责任，成功发出才扣账，随后保存结果。
 * 保存结果失败保持 CLOSING 与内存扣账，主动重试只付剩余 B；重启不自动发物。
 */
final class BalanceSettlement {
    private BalanceSettlement() {}

    static Status deliver(EntityPlayerMP player, Projection projection, ServerProjectionRegistry.PersistSink persist) {
        if (projection.getState() != ProjectionState.CLOSING
            || !projection.getClosingRecipient().equals(player.getUniqueID().toString())) {
            return Status.STATE_NOT_ALLOWED;
        }
        if (!persist.persist(projection)) return Status.SERVER_STORAGE_UNAVAILABLE;
        MaterialBuffer buffer = projection.getBuffer();
        for (MaterialBuffer.Entry entry : buffer.entries()) {
            ItemStack stack = MaterialIdentities.toStack(entry.getKey(), entry.getAmount());
            if (stack == null) continue;
            // 每个完整身份只尝试一个堆、一次落物；拒收保留责任，不换落点再发。
            boolean delivered = false;
            try {
                EntityItem entity = new EntityItem(player.worldObj, player.posX, player.posY, player.posZ, stack);
                entity.delayBeforeCanPickup = 40;
                delivered = player.worldObj.spawnEntityInWorld(entity);
            } catch (RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("终结余料交付失败，保留该身份责任 " + projection.getId(), failure);
            }
            if (delivered && !buffer.withdraw(entry.getKey(), entry.getAmount())) {
                throw new IllegalStateException("交付期间余额责任发生变化");
            }
        }
        if (!persist.persist(projection)) return Status.SERVER_STORAGE_UNAVAILABLE;
        return buffer.entries().isEmpty() ? Status.SUCCESS : Status.SERVER_STORAGE_UNAVAILABLE;
    }
}
