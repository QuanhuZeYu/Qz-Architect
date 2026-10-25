package club.heiqi.qz_architect.integration.minecraft;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** owner 绑定时复制注册映射与基础物品映射；对象当前是否仍注册在应用边界另查。 */
public final class MinecraftRegistryView {
    private final Map<ContentId, Block> blocks;
    private final Map<ContentId, Item> registeredItems;
    private final Map<Block, ContentId> names;
    private final Map<Block, Item> placementItems;

    public MinecraftRegistryView() {
        Map<ContentId, Block> byId = new LinkedHashMap<ContentId, Block>();
        Map<Block, ContentId> byBlock = new IdentityHashMap<Block, ContentId>();
        Map<Block, Item> items = new IdentityHashMap<Block, Item>();
        for (Object name : Block.blockRegistry.getKeys()) {
            Object value = Block.blockRegistry.getObject(name);
            if (!(value instanceof Block)) continue;
            Block block = (Block) value;
            ContentId id = ContentId.parse(name.toString());
            byId.put(id, block);
            byBlock.put(block, id);
            items.put(block, Item.getItemFromBlock(block));
        }
        Map<ContentId, Item> byItemId = new LinkedHashMap<>();
        for (Object name : Item.itemRegistry.getKeys()) {
            Object value = Item.itemRegistry.getObject(name);
            if (value instanceof Item) byItemId.put(ContentId.parse(name.toString()), (Item) value);
        }
        registeredItems = Collections.unmodifiableMap(byItemId);
        blocks = Collections.unmodifiableMap(byId);
        names = Collections.unmodifiableMap(byBlock);
        placementItems = Collections.unmodifiableMap(items);
    }
    public Map<ContentId, Block> blocks() { return blocks; }
    public Map<ContentId, Item> items() { return registeredItems; }
    public Block block(ContentId id) { return blocks.get(id); }
    ContentId name(Block block) { return names.get(block); }
    public Item placementItem(Block block) { return placementItems.get(block); }
    public java.util.Set<ContentId> ids() { return blocks.keySet(); }
    public String signature() {
        java.util.List<String> facts = new java.util.ArrayList<String>();
        for (Map.Entry<ContentId, Block> entry : blocks.entrySet()) {
            Item item = placementItems.get(entry.getValue());
            facts.add(entry.getKey() + ":" + entry.getValue().getClass().getName() + ":"
                + (item == null ? "unsupported" : String.valueOf(Item.itemRegistry.getNameForObject(item))));
        }
        for (Map.Entry<ContentId, Item> entry : registeredItems.entrySet()) {
            facts.add("item=" + entry.getKey() + ":" + entry.getValue().getClass().getName());
        }
        Collections.sort(facts);
        return club.heiqi.qz_architect.blueprint.projection.BudgetIdentity.fingerprint(facts);
    }
}
