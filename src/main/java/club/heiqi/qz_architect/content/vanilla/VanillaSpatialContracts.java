package club.heiqi.qz_architect.content.vanilla;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 原版身份的显式姿态分类。身份集合按 1.7.10 Block.registerBlocks 逐项核对。
 * ISOTROPIC 的空间状态各向一致；UPRIGHT/CONNECTED 保留固有上方。
 * 栏杆、墙、玻璃片等的连接由目标邻格重新计算。
 * FIXED 的蛋糕缺口、酿造台三角瓶位保持来源姿态。
 * 本契约覆盖方块状态的编码变换；资源包 UV、文字和坐标随机外观归渲染层解释。
 */
public final class VanillaSpatialContracts {

    public enum Kind {
        ISOTROPIC,
        UPRIGHT,
        CONNECTED,
        STAIRS,
        HORIZONTAL,
        SIX_WAY,
        FOUR_WAY,
        TORCH,
        BUTTON,
        PILLAR,
        SLAB,
        DOOR,
        BED,
        RAIL,
        SIGN,
        LEVER,
        PORTAL,
        TRAPDOOR,
        MUSHROOM,
        VINE,
        SKULL,
        ANVIL,
        HOPPER,
        QUARTZ,
        PLANT,
        FIXED,
        MOVING
    }

    private static final Map<String, Kind> KINDS = createIdentities();

    /** 数据承载体属于内容声明，不以当前宿主实现类决定。 */
    public static boolean blockEntity(String identity) {
        switch (identity) {
            case "minecraft:chest":
            case "minecraft:trapped_chest":
            case "minecraft:furnace":
            case "minecraft:lit_furnace":
            case "minecraft:noteblock":
            case "minecraft:standing_sign":
            case "minecraft:wall_sign":
            case "minecraft:skull":
            case "minecraft:flower_pot":
            case "minecraft:enchanting_table":
            case "minecraft:piston_extension":
            case "minecraft:hopper":
            case "minecraft:brewing_stand":
            case "minecraft:dispenser":
            case "minecraft:dropper":
            case "minecraft:unpowered_comparator":
            case "minecraft:powered_comparator":
            case "minecraft:beacon":
            case "minecraft:command_block":
            case "minecraft:daylight_detector":
            case "minecraft:jukebox":
            case "minecraft:ender_chest":
            case "gregtech:basic_machine":
                return true;
            default:
                return false;
        }
    }

    private VanillaSpatialContracts() {}

    private static Map<String, Kind> createIdentities() {
        Map<String, Kind> result = new LinkedHashMap<>();
        add(
            result,
            Kind.ISOTROPIC,
            "air stone dirt cobblestone bedrock sand gravel gold_ore iron_ore coal_ore leaves sponge glass lapis_ore lapis_block wool gold_block iron_block brick_block mossy_cobblestone obsidian mob_spawner diamond_ore diamond_block redstone_ore lit_redstone_ore ice snow clay netherrack glowstone stained_glass monster_egg stonebrick nether_brick end_stone redstone_lamp lit_redstone_lamp emerald_ore emerald_block command_block redstone_block quartz_ore stained_hardened_clay leaves2 hardened_clay coal_block packed_ice");
        add(
            result,
            Kind.UPRIGHT,
            "yellow_flower red_flower brown_mushroom red_mushroom grass planks sapling flowing_water water flowing_lava lava sandstone noteblock web tallgrass deadbush double_stone_slab tnt bookshelf fire redstone_wire crafting_table wheat farmland stone_pressure_plate wooden_pressure_plate snow_layer cactus reeds jukebox soul_sand melon_block pumpkin_stem melon_stem mycelium waterlily nether_wart enchanting_table cauldron end_portal dragon_egg double_wooden_slab tripwire beacon flower_pot carrots potatoes light_weighted_pressure_plate heavy_weighted_pressure_plate daylight_detector carpet");
        add(
            result,
            Kind.CONNECTED,
            "fence nether_brick_fence iron_bars glass_pane stained_glass_pane cobblestone_wall");
        add(
            result,
            Kind.STAIRS,
            "oak_stairs stone_stairs brick_stairs stone_brick_stairs nether_brick_stairs sandstone_stairs spruce_stairs birch_stairs jungle_stairs quartz_stairs acacia_stairs dark_oak_stairs");
        add(result, Kind.HORIZONTAL, "chest trapped_chest furnace lit_furnace ender_chest ladder wall_sign");
        add(result, Kind.SIX_WAY, "dispenser dropper piston sticky_piston piston_head");
        add(
            result,
            Kind.FOUR_WAY,
            "pumpkin lit_pumpkin fence_gate cocoa tripwire_hook end_portal_frame unpowered_repeater powered_repeater unpowered_comparator powered_comparator");
        add(result, Kind.TORCH, "torch redstone_torch unlit_redstone_torch");
        add(result, Kind.BUTTON, "stone_button wooden_button");
        add(result, Kind.PILLAR, "log log2 hay_block");
        add(result, Kind.SLAB, "stone_slab wooden_slab");
        add(result, Kind.DOOR, "wooden_door iron_door");
        add(result, Kind.BED, "bed");
        add(result, Kind.RAIL, "rail golden_rail detector_rail activator_rail");
        add(result, Kind.SIGN, "standing_sign");
        add(result, Kind.LEVER, "lever");
        add(result, Kind.PORTAL, "portal");
        add(result, Kind.TRAPDOOR, "trapdoor");
        add(result, Kind.MUSHROOM, "brown_mushroom_block red_mushroom_block");
        add(result, Kind.VINE, "vine");
        add(result, Kind.SKULL, "skull");
        add(result, Kind.ANVIL, "anvil");
        add(result, Kind.HOPPER, "hopper");
        add(result, Kind.QUARTZ, "quartz_block");
        add(result, Kind.PLANT, "double_plant");
        add(result, Kind.FIXED, "cake brewing_stand");
        add(result, Kind.MOVING, "piston_extension");
        return Collections.unmodifiableMap(result);
    }

    private static void add(Map<String, Kind> result, Kind kind, String names) {
        for (String name : names.split(" "))
            if (result.put("minecraft:" + name, kind) != null) throw new IllegalStateException("原版身份重复：" + name);
    }

    public static Map<String, Kind> identities() {
        return KINDS;
    }

    public static Kind kind(String identity) {
        return KINDS.get(identity);
    }
}
