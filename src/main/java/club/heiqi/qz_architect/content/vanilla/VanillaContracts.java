package club.heiqi.qz_architect.content.vanilla;

/**
 * 原版内容的共同语义；各版本适配器负责 metadata 与 NBT 转换。
 * facing TEXT 使用 north/south/west/east，沿蓝图 +X=east、+Z=south；楼梯 facing 指台阶上升方向，
 * half TEXT 为 bottom/top。床组成 role TEXT 为 foot/head，分别保留实际捕获的 facing 与 occupied BOOLEAN。
 * 床尾是放置源，组合关联实际捕获的成员。箱子主体表达 facing，库存独立归属每个格位。
 * qz:inventory 的 slots INT 和 items LIST 表达完整普通库存；记录缺省时保留目标库存。
 * items 每项为 slot INT + item PROPERTIES；物品含 identity TEXT、count INT、damage INT、has_nbt BOOLEAN。
 * properties 以独立值树保存完整物品属性；命名 identity/count/damage 为正式事实，source 仅保留来源备份。
 * 掉落物位置使用 DOUBLE，yaw/pitch 使用 FLOAT；每个实体独立保存所属物品。
 */
public final class VanillaContracts {

    public static final String[] FULL_BLOCKS = { "minecraft:stone", "minecraft:cobblestone", "minecraft:dirt",
        "minecraft:bedrock", "minecraft:sand", "minecraft:gravel", "minecraft:glass", "minecraft:obsidian",
        "minecraft:gold_block", "minecraft:iron_block", "minecraft:diamond_block", "minecraft:emerald_block",
        "minecraft:coal_block", "minecraft:redstone_block", "minecraft:lapis_block", "minecraft:netherrack",
        "minecraft:end_stone", "minecraft:brick_block", "minecraft:clay", "minecraft:air" };
    public static final String INVENTORY = "qz:inventory";
    public static final String BED = "minecraft:bed";
    public static final String CHEST = "minecraft:chest";
    public static final String DROPPED_ITEM = "minecraft:item";
    public static final String FOOT = "foot", HEAD = "head";
    public static final String[] STAIRS = { "minecraft:oak_stairs", "minecraft:stone_stairs", "minecraft:brick_stairs",
        "minecraft:stone_brick_stairs", "minecraft:nether_brick_stairs", "minecraft:sandstone_stairs",
        "minecraft:spruce_stairs", "minecraft:birch_stairs", "minecraft:jungle_stairs", "minecraft:quartz_stairs",
        "minecraft:acacia_stairs", "minecraft:dark_oak_stairs" };

    private VanillaContracts() {}
}
