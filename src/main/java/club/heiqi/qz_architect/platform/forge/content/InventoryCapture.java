package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 专用适配明确指定列表及槽范围，普通库存能力不猜测任意 TileEntity 的字段。
 * 箱子的 Items/Slot 来自 1.7.10 TileEntityChest；ItemStack 的 id SHORT、Count BYTE、Damage SHORT
 * 按该版本实际读取语义解释，不创建 ItemStack，不执行物品能力。独有 tag 与扩展字段仍为来源资料。
 * 返回 null 表示未取得或不能完整解释；只有实际存在的空列表才表达明确空库存。
 * 调用者必须把结果写成格位/组成位置的独立附加记录，不能放入可复用主体条目。 */
public final class InventoryCapture {
    private InventoryCapture() {}

    public static SemanticValue chest(byte[] snapshot) throws IOException {
        return snapshot == null ? null : ordinary(NbtSnapshot.decode(snapshot), "Items", "Slot", 27);
    }

    public static SemanticValue ordinary(NBTTagCompound root, String listName, String slotName, int slots) throws IOException {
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
            NBTTagCompound itemTag = (NBTTagCompound) stack.copy(); itemTag.removeTag(slotName);
            SemanticValue item = item(itemTag);
            if (item == null) return null;
            items.add(SemanticValue.properties(
                SemanticValue.property("slot", SemanticValue.intValue(slot)),
                SemanticValue.property("item", item)));
        }
        return SemanticValue.properties(
            SemanticValue.property("slots", SemanticValue.intValue(slots)),
            SemanticValue.property("items", SemanticValue.list(items)));
    }

    /** identity/count/damage 是明确的物品目标；plain BOOLEAN 只在没有 tag 或扩展字段时为 true。
     * plain 缺省表示物品精度未知；false 表示还有额外数据，不能降级为无标签材料。
     * source 原样保留未解释属性，材料解算不解析该来源资料。 */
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
            SemanticValue.property("plain", SemanticValue.bool(stack.func_150296_c().size() == 3)),
            SemanticValue.property("source", NbtSnapshot.raw(NbtSnapshot.remaining(NbtSnapshot.encode(stack), "id", "Count", "Damage"))));
    }
}
