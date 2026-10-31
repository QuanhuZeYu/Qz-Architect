package club.heiqi.qz_architect.client;

import java.io.IOException;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;

import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialItems;

/** 原版玩家交互适配：只读世界、选择真实背包槽，再委托原版控制器。 */
final class ClientPlacementInteraction {

    private ClientPlacementInteraction() {}

    static String place(Minecraft mc, ClientPlacementCapabilities.Plan plan, PreviewPicking.Hit target) throws IOException {
        int x = Math.toIntExact(target.x), y = Math.toIntExact(target.y), z = Math.toIntExact(target.z);
        if (!mc.theWorld.blockExists(x, y, z)) return "assist_unloaded";
        Block actual = mc.theWorld.getBlock(x, y, z);
        if (actual == plan.block && mc.theWorld.getBlockMetadata(x, y, z) == plan.metadata) return "assist_observed";
        if (!actual.isReplaceable(mc.theWorld, x, y, z) || mc.theWorld.getTileEntity(x, y, z) != null)
            return "assist_conflict";
        double reach = mc.playerController.getBlockReachDistance();
        Vec3 eye = mc.thePlayer.getPosition(1);
        MovingObjectPosition hit = mc.thePlayer.rayTrace(reach, 1);
        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK
            || eye.distanceTo(hit.hitVec) > reach || eye.distanceTo(hit.hitVec) + 1e-6 < target.distance)
            return "assist_support";
        if (mc.objectMouseOver != null && mc.objectMouseOver.typeOfHit == MovingObjectPosition.MovingObjectType.ENTITY)
            return "assist_obstructed";
        Block support = mc.theWorld.getBlock(hit.blockX, hit.blockY, hit.blockZ);
        // 薄雪的特殊面规则属于原版 ItemBlock 规格；其余可替换格不偏移。
        int side = hit.sideHit;
        boolean snow = support == net.minecraft.init.Blocks.snow_layer
            && (mc.theWorld.getBlockMetadata(hit.blockX, hit.blockY, hit.blockZ) & 7) < 1;
        if (snow) side = 1;
        boolean replace = support.isReplaceable(mc.theWorld, hit.blockX, hit.blockY, hit.blockZ);
        ForgeDirection direction = ForgeDirection.getOrientation(side);
        int dx = hit.blockX + (snow || replace ? 0 : direction.offsetX);
        int dy = hit.blockY + (snow || replace ? 0 : direction.offsetY);
        int dz = hit.blockZ + (snow || replace ? 0 : direction.offsetZ);
        if (dx != x || dy != y || dz != z) return "assist_support";
        if (mc.thePlayer.openContainer != mc.thePlayer.inventoryContainer || mc.thePlayer.inventory.getItemStack() != null)
            return "assist_inventory_busy";
        int source = source(mc, plan);
        if (source < 0) return "assist_material";
        ItemStack candidate = mc.thePlayer.inventory.mainInventory[source];
        if (!(candidate.getItem() instanceof ItemBlock)) return "assist_unsupported";
        ItemBlock item = (ItemBlock) candidate.getItem();
        if (Block.getBlockFromItem(item) != plan.block) return "assist_unsupported";
        float hx = (float) (hit.hitVec.xCoord - hit.blockX), hy = (float) (hit.hitVec.yCoord - hit.blockY),
            hz = (float) (hit.hitVec.zCoord - hit.blockZ);
        int predicted = plan.block.onBlockPlaced(mc.theWorld, x, y, z, side, hx, hy, hz,
            item.getMetadata(candidate.getItemDamage()));
        if (predicted != plan.metadata) return "assist_orientation";
        if (!mc.thePlayer.canPlayerEdit(x, y, z, side, candidate)
            || !mc.theWorld.canPlaceEntityOnSide(plan.block, x, y, z, false, side, mc.thePlayer, candidate))
            return "assist_rejected";
        if (source < 9) mc.thePlayer.inventory.currentItem = source;
        else {
            net.minecraft.inventory.Slot slot = mc.thePlayer.inventoryContainer
                .getSlotFromInventory(mc.thePlayer.inventory, source);
            if (slot == null) return "assist_inventory_busy";
            // 数字键交换复用普通容器事务；客户端不搬写背包数组或伪造物品。
            mc.playerController.windowClick(mc.thePlayer.inventoryContainer.windowId, slot.slotNumber,
                mc.thePlayer.inventory.currentItem, 2, mc.thePlayer);
        }
        ItemStack held = mc.thePlayer.inventory.getCurrentItem();
        if (!matches(held, plan)) return "assist_inventory_busy";
        if (ForgeEventFactory.onPlayerInteract(mc.thePlayer, PlayerInteractEvent.Action.RIGHT_CLICK_BLOCK,
            hit.blockX, hit.blockY, hit.blockZ, hit.sideHit, mc.theWorld).isCanceled()) return "assist_rejected";
        boolean used = mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
            hit.blockX, hit.blockY, hit.blockZ, hit.sideHit, hit.hitVec);
        if (used) {
            mc.thePlayer.swingItem();
            mc.entityRenderer.itemRenderer.resetEquippedProgress();
        }
        // 控制器会作客户端预测，此处只报告已发送；不能据本地状态宣称服务器确认。
        return "assist_sent";
    }

    private static int source(Minecraft mc, ClientPlacementCapabilities.Plan plan) throws IOException {
        int selected = mc.thePlayer.inventory.currentItem;
        if (matches(mc.thePlayer.inventory.mainInventory[selected], plan)) return selected;
        for (int index = 0; index < mc.thePlayer.inventory.mainInventory.length; index++)
            if (matches(mc.thePlayer.inventory.mainInventory[index], plan)) return index;
        return -1;
    }

    private static boolean matches(ItemStack stack, ClientPlacementCapabilities.Plan plan) throws IOException {
        return stack != null && stack.stackSize > 0 && ForgeMaterialItems.matches(stack, plan.material.identity,
            plan.material.damage, plan.material.data());
    }
}
