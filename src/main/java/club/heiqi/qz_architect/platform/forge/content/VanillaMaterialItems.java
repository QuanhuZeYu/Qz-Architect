package club.heiqi.qz_architect.platform.forge.content;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.material.MaterialDemand;

/** 宿主注册表的安装物品快照，材料总需求与施工共同复用；不调用掉落或读取世界。 */
public final class VanillaMaterialItems {
    private VanillaMaterialItems() {}
    public static Map<String, MaterialDemand.Row> snapshot() {
        Map<String, MaterialDemand.Row> materials = new HashMap<>();
        java.util.List<String> identities = new java.util.ArrayList<>();
        Collections.addAll(identities, VanillaContracts.FULL_BLOCKS);
        Collections.addAll(identities, VanillaContracts.STAIRS);
        identities.add(VanillaContracts.CHEST); identities.add("minecraft:trapped_chest");
        for (String identity : identities) {
            if (identity.equals("minecraft:air")) continue;
            Block block = (Block) Block.blockRegistry.getObject(identity);
            if (block == null || !identity.equals(Block.blockRegistry.getNameForObject(block))) continue;
            Item item = Item.getItemFromBlock(block);
            if (item == null) continue;
            String name = (String) Item.itemRegistry.getNameForObject(item);
            if (name != null) materials.put(identity, new MaterialDemand.Row(name, 0, 1));
        }
        Object bed = Item.itemRegistry.getObject("minecraft:bed");
        if (bed instanceof Item && "minecraft:bed".equals(Item.itemRegistry.getNameForObject(bed)))
            materials.put(VanillaContracts.BED, new MaterialDemand.Row("minecraft:bed", 0, 1));
        return Collections.unmodifiableMap(materials);
    }
}
