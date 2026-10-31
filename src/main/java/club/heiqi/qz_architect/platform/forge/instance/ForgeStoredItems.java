package club.heiqi.qz_architect.platform.forge.instance;

import java.io.IOException;
import java.util.Arrays;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.platform.forge.content.ForgeInventoryMaterialItems;
import club.heiqi.qz_architect.platform.forge.content.InventoryCapture;
import club.heiqi.qz_architect.platform.forge.content.NbtSnapshot;

/**
 * 玩家物品与实例库存共用完整来源身份；标签和未知根字段在独立资料中保留。
 * 当前宿主在编码边界转换数字物品 ID，持久库存以注册名保存身份。
 */
public final class ForgeStoredItems {

    private ForgeStoredItems() {}

    public static MaterialContainer.Key key(ItemStack stack) throws IOException {
        if (stack == null || stack.stackSize <= 0) return null;
        NBTTagCompound root = new NBTTagCompound();
        stack.writeToNBT(root);
        MaterialDemand.Row item = ForgeInventoryMaterialItems.resolve(InventoryCapture.item(root));
        if (item == null) return null;
        byte[] data = item.data();
        return new MaterialContainer.Key(
            ForgeMaterialItems.key(item.identity, item.damage, data),
            item.identity,
            item.damage,
            data);
    }

    /** 展示沿用库存的完整根资料恢复；数量归页面读数，宿主图像始终取单件快照。 */
    public static ItemStack restore(MaterialDemand.Row item) throws IOException {
        byte[] data = item.data();
        return restoreExact(
            new MaterialContainer.Key(
                ForgeMaterialItems.key(item.identity, item.damage, data),
                item.identity,
                item.damage,
                data),
            1);
    }

    public static ItemStack restore(MaterialContainer.Key item, int count) throws IOException {
        try {
            return restoreExact(item, count);
        } catch (Unavailable unavailable) {
            return null;
        }
    }

    private static ItemStack restoreExact(MaterialContainer.Key item, int count) throws IOException {
        Object found = Item.itemRegistry.getObject(item.identity);
        if (!(found instanceof Item) || !item.identity.equals(Item.itemRegistry.getNameForObject(found)))
            throw new Unavailable("物品注册身份当前不可用：" + item.identity);
        byte[] data = item.tag();
        NBTTagCompound root = data == null ? new NBTTagCompound() : NbtSnapshot.decode(data);
        // data 是剔除 id/Count/Damage 后的完整根；不能作为 tag 再包一层。
        root.setShort("id", (short) Item.getIdFromItem((Item) found));
        root.setShort("Damage", (short) item.damage);
        root.setByte("Count", (byte) count);
        ItemStack stack = ItemStack.loadItemStackFromNBT(root);
        MaterialContainer.Key roundtrip = key(stack);
        // 平台或第三方读取器省略扩展字段时，重建失败并保留库存。
        if (roundtrip == null) throw new Unavailable("当前物品读取器无法恢复完整物品资料");
        if (!item.key.equals(roundtrip.key) || !Arrays.equals(data, roundtrip.tag()))
            throw new Unavailable("当前物品读取器未保留精确身份或完整根资料");
        if (stack.stackSize != count) throw new Unavailable("当前物品读取器未保留物品数量");
        return stack;
    }

    private static final class Unavailable extends IOException {

        private static final long serialVersionUID = 1L;

        Unavailable(String reason) {
            super(reason);
        }
    }
}
