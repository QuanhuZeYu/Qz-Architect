package club.heiqi.qz_architect.content.vanilla;

/** 首轮只声明明确理解的完整方块和空气，其他内容由来源对象保存。 */
public final class VanillaContracts {
    public static final String[] FULL_BLOCKS = { "minecraft:stone", "minecraft:cobblestone", "minecraft:dirt",
        "minecraft:bedrock", "minecraft:sand", "minecraft:gravel", "minecraft:glass", "minecraft:obsidian",
        "minecraft:gold_block", "minecraft:iron_block", "minecraft:diamond_block", "minecraft:emerald_block",
        "minecraft:coal_block", "minecraft:redstone_block", "minecraft:lapis_block", "minecraft:netherrack",
        "minecraft:end_stone", "minecraft:brick_block", "minecraft:clay", "minecraft:air" };
    private VanillaContracts() {}
}
