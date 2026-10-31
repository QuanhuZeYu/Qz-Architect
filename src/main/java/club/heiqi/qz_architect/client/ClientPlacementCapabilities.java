package club.heiqi.qz_architect.client;

import java.io.IOException;

import net.minecraft.block.Block;
import net.minecraft.item.Item;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 玩家动作的表达能力独立注册；可编码的施工目标不自动等同于可用右键安装。 */
public final class ClientPlacementCapabilities {

    public interface Adapter {
        Plan plan(ConstructionData.Interpretation target, ForgeBlockContent content) throws IOException;
    }

    public static final class Plan {
        public final Block block;
        public final int metadata;
        public final MaterialDemand.Row material;

        public Plan(Block block, int metadata, MaterialDemand.Row material) {
            this.block = java.util.Objects.requireNonNull(block);
            this.metadata = metadata;
            this.material = java.util.Objects.requireNonNull(material);
        }
    }

    private static final ContentRegistry<Adapter> LIVE = new ContentRegistry<>("client:placement");
    static {
        // 这些原版主体不在 onBlockPlacedBy 中附加姿态、库存或跨格结构。
        String[] names = { "stone", "grass", "dirt", "cobblestone", "planks", "bedrock", "sand", "gravel",
            "gold_ore", "iron_ore", "coal_ore", "lapis_ore", "lapis_block", "sponge", "glass", "sandstone",
            "wool", "gold_block", "iron_block", "brick_block", "tnt", "bookshelf", "mossy_cobblestone", "obsidian",
            "diamond_ore", "diamond_block", "redstone_ore", "ice", "snow", "clay", "netherrack", "soul_sand",
            "glowstone", "stained_glass", "stonebrick", "melon_block", "mycelium", "nether_brick", "end_stone",
            "emerald_ore", "emerald_block", "redstone_block", "quartz_ore", "stained_hardened_clay", "hardened_clay",
            "coal_block", "packed_ice" };
        for (String name : names) LIVE.register("minecraft:" + name, "qz_architect:vanilla", null,
            ClientPlacementCapabilities::plain);
    }

    private ClientPlacementCapabilities() {}

    public static void register(String identity, String provider, String replaces, Adapter adapter) {
        LIVE.register(identity, provider, replaces, adapter);
    }

    static long revision() { return LIVE.revision(); }

    static Plan plan(ConstructionData.Interpretation target, ForgeBlockContent content) throws IOException {
        if (target == null || !target.semanticComplete || !target.components.isEmpty() || target.tileEntity || target.dependent || target.hasCompanion
            || target.problem != null && !target.problem.isEmpty()) return null;
        Adapter adapter = LIVE.snapshot().find(target.identity);
        return adapter == null ? null : adapter.plan(target, content);
    }

    private static Plan plain(ConstructionData.Interpretation target, ForgeBlockContent content) {
        if (target.materials.size() != 1 || !target.returned.isEmpty()) return null;
        ConstructionData.Material material = target.materials.get(0);
        if (material.count != 1) return null;
        String identity = content.installationIdentity(target);
        Object registered = Block.blockRegistry.getObject(identity);
        if (!(registered instanceof Block) || !identity.equals(Block.blockRegistry.getNameForObject(registered))) return null;
        Block block = (Block) registered;
        Item item = Item.getItemFromBlock(block);
        if (item == null || !material.identity.equals(Item.itemRegistry.getNameForObject(item))) return null;
        int metadata = content.encode(target);
        if (metadata < 0) return null;
        return new Plan(block, metadata, new MaterialDemand.Row(material.identity, material.damage, 1));
    }
}
