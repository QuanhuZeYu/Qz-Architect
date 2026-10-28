package club.heiqi.qz_architect.platform.forge.instance;

import java.io.IOException;
import java.util.Arrays;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.platform.forge.content.InventoryCapture;
import club.heiqi.qz_architect.platform.forge.content.ForgeInventoryMaterialItems;
import club.heiqi.qz_architect.platform.forge.content.NbtSnapshot;

/** 玩家物品与实例库存共用完整来源身份；标签和未知根字段在独立资料中保留。
 * 数字物品 ID 仅在当前宿主编码边界使用，持久库存只保存注册名。 */
public final class ForgeStoredItems {
    private ForgeStoredItems(){}
    public static MaterialContainer.Key key(ItemStack stack)throws IOException {
        if(stack==null||stack.stackSize<=0)return null;
        NBTTagCompound root=new NBTTagCompound();stack.writeToNBT(root);
        MaterialDemand.Row item=ForgeInventoryMaterialItems.resolve(InventoryCapture.item(root));
        if(item==null)return null;
        byte[] data=item.data();return new MaterialContainer.Key(ForgeMaterialItems.key(item.identity,item.damage,data),item.identity,item.damage,data);
    }
    public static ItemStack restore(MaterialContainer.Key item,int count)throws IOException {
        Object found=Item.itemRegistry.getObject(item.identity);
        if(!(found instanceof Item)||!item.identity.equals(Item.itemRegistry.getNameForObject(found)))return null;
        byte[] data=item.tag();NBTTagCompound root=data==null?new NBTTagCompound():NbtSnapshot.decode(data);
        root.setShort("id",(short)Item.getIdFromItem((Item)found));root.setShort("Damage",(short)item.damage);root.setByte("Count",(byte)count);
        ItemStack stack=ItemStack.loadItemStackFromNBT(root);
        MaterialContainer.Key roundtrip=key(stack);
        // 平台或第三方读取器省略扩展字段时保留库存，不能把有损栈交给玩家。
        if(roundtrip==null||!item.key.equals(roundtrip.key)||!Arrays.equals(item.tag(),roundtrip.tag())||stack.stackSize!=count)return null;
        return stack;
    }
}
