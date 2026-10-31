package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 正式库存与物品的宿主输出映射；命名身份覆盖来源数字注册值。 */
public final class ForgeInventoryCodec {

    private ForgeInventoryCodec() {}

    public static NBTTagCompound itemTag(SemanticValue item) throws IOException {
        String identity = SemanticFields.text(item, "identity");
        Object value = identity == null ? null : Item.itemRegistry.getObject(identity);
        if (!(value instanceof Item) || !identity.equals(Item.itemRegistry.getNameForObject(value)))
            throw new ForgeBlockContent.HostEncodingGap("宿主物品身份不可用：" + identity);
        int count = SemanticFields.integer(item, "count", 0), damage = SemanticFields.integer(item, "damage", -1);
        if (count <= 0 || damage < 0) throw new IOException("正式物品数量或damage非法");
        if (count > 127 || damage > 32767) throw new ForgeBlockContent.HostEncodingGap("正式物品数值超出当前宿主编码范围");
        NBTTagCompound tag = new NBTTagCompound();
        SemanticValue properties = SemanticFields.get(item, "properties");
        if (properties != null) tag = ForgeSemanticNbt.compound(properties);
        else {
            SemanticValue source = SemanticFields.get(item, "source"), raw = SemanticFields.get(source, "raw");
            if (raw != null && raw.type == SemanticValue.Type.BYTES) tag = NbtSnapshot.decode(raw.bytes());
        }
        tag.setShort("id", (short) Item.getIdFromItem((Item) value));
        tag.setByte("Count", (byte) count);
        tag.setShort("Damage", (short) damage);
        return tag;
    }

    public static NBTTagList write(SemanticValue inventory, String slotKey, boolean integerSlots) throws IOException {
        int slots = SemanticFields.integer(inventory, "slots", -1);
        SemanticValue items = SemanticFields.get(inventory, "items");
        if (slots < 0 || items == null || items.type != SemanticValue.Type.LIST) throw new IOException("正式库存结构不完整");
        NBTTagList result = new NBTTagList();
        Set<Integer> occupied = new HashSet<>();
        for (SemanticValue entry : items.list()) {
            int slot = SemanticFields.integer(entry, "slot", -1);
            if (slot < 0 || slot >= slots || !occupied.add(slot)) throw new IOException("正式库存槽位越界或重复");
            if (!integerSlots && slot > 255) throw new ForgeBlockContent.HostEncodingGap("正式槽位超出当前宿主BYTE编码范围");
            NBTTagCompound tag = itemTag(SemanticFields.get(entry, "item"));
            if (integerSlots) tag.setInteger(slotKey, slot);
            else tag.setByte(slotKey, (byte) slot);
            result.appendTag(tag);
        }
        return result;
    }
}
