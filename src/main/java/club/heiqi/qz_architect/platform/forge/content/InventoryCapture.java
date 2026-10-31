package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import club.heiqi.qz_architect.core.content.SemanticValue;

/**
 * 专用适配器指定库存列表和槽范围，此处按 1.7.10 读取语义解释独立 NBT。
 * 箱子使用 TileEntityChest 的 Items/Slot；物品使用 id SHORT、Count BYTE、Damage SHORT。
 * 解释直接读取字段，ItemStack 实例与物品能力归平台运行时管理；独有 tag 与扩展字段作为来源保留。
 * 资料缺失或完整解释失败时返回 null；实际存在的空列表表示明确空库存。
 * 调用者将结果写入格位或组成位置的独立附件，可复用主体承载共有内容。
 */
public final class InventoryCapture {

    private InventoryCapture() {}

    public static SemanticValue chest(byte[] snapshot) throws IOException {
        return snapshot == null ? null : ordinary(NbtSnapshot.decode(snapshot), "Items", "Slot", 27);
    }

    public static SemanticValue ordinary(NBTTagCompound root, String listName, String slotName, int slots)
        throws IOException {
        if (slots < 0) throw new IllegalArgumentException("库存槽数不能为负");
        if (!root.hasKey(listName, 9)) return null;
        NBTTagList list = (NBTTagList) root.getTag(listName);
        if (list.tagCount() != 0 && list.func_150303_d() != 10) return null;
        ArrayList<SemanticValue> items = new ArrayList<>();
        Set<Integer> occupied = new HashSet<>();
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound stack = list.getCompoundTagAt(i);
            if (!stack.hasKey(slotName, 1)) return null;
            int slot = stack.getByte(slotName) & 255;
            if (slot >= slots || !occupied.add(slot)) return null;
            NBTTagCompound itemTag = (NBTTagCompound) stack.copy();
            itemTag.removeTag(slotName);
            SemanticValue item = item(itemTag);
            if (item == null) return null;
            items.add(
                SemanticValue.properties(
                    SemanticValue.property("slot", SemanticValue.intValue(slot)),
                    SemanticValue.property("item", item)));
        }
        return SemanticValue.properties(
            SemanticValue.property("slots", SemanticValue.intValue(slots)),
            SemanticValue.property("items", SemanticValue.list(items)));
    }

    public static SemanticValue integerSlots(NBTTagCompound root, String listName, String slotName, int slots)
        throws IOException {
        if (slots < 0 || !root.hasKey(listName, 9)) return null;
        NBTTagList list = root.getTagList(listName, 10);
        ArrayList<SemanticValue> items = new ArrayList<>();
        Set<Integer> occupied = new HashSet<>();
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound stack = (NBTTagCompound) list.getCompoundTagAt(i)
                .copy();
            if (!stack.hasKey(slotName, 3)) return null;
            int slot = stack.getInteger(slotName);
            if (slot < 0 || slot >= slots || !occupied.add(slot)) return null;
            stack.removeTag(slotName);
            SemanticValue item = item(stack);
            if (item == null) return null;
            items.add(
                SemanticValue.properties(
                    SemanticValue.property("slot", SemanticValue.intValue(slot)),
                    SemanticValue.property("item", item)));
        }
        return SemanticValue.properties(
            SemanticValue.property("slots", SemanticValue.intValue(slots)),
            SemanticValue.property("items", SemanticValue.list(items)));
    }

    /**
     * has_nbt 声明标签存在性；正式 properties 表达完整属性，source 只保留来源备份。
     * 数字注册 ID 在此边界转为命名身份，source 与显式字段共同保持完整重组依据。
     * damage 和内嵌数字引用保留来源表示，跨版本解释由所属内容适配器提供。
     */
    public static SemanticValue item(NBTTagCompound stack) throws IOException {
        if (!stack.hasKey("id", 2) || !stack.hasKey("Count", 1) || !stack.hasKey("Damage", 2)) return null;
        Item item = Item.getItemById(stack.getShort("id"));
        String identity = item == null ? null : (String) Item.itemRegistry.getNameForObject(item);
        int count = stack.getByte("Count"), damage = stack.getShort("Damage");
        if (identity == null || count <= 0 || damage < 0) return null;
        return SemanticValue.properties(
            SemanticValue.property("identity", SemanticValue.text(identity)),
            SemanticValue.property("count", SemanticValue.intValue(count)),
            SemanticValue.property("damage", SemanticValue.intValue(damage)),
            SemanticValue.property("has_nbt", SemanticValue.bool(stack.hasKey("tag"))),
            SemanticValue.property(
                "properties",
                ForgeSemanticNbt.project(
                    NbtSnapshot.decode(NbtSnapshot.remaining(NbtSnapshot.encode(stack), "id", "Count", "Damage")))),
            SemanticValue.property(
                "source",
                NbtSnapshot.raw(NbtSnapshot.remaining(NbtSnapshot.encode(stack), "id", "Count", "Damage"))));
    }
}
