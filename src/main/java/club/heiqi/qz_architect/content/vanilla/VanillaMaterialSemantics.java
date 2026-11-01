package club.heiqi.qz_architect.content.vanilla;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 安装业务成本由正式状态决定；物品在某个宿主是否存在由安装边界反馈。 */
public final class VanillaMaterialSemantics {

    public static final class Requirements {

        public final List<Material> materials, returned;
        public final boolean dependent;
        public final String problem;

        Requirements(List<Material> materials, List<Material> returned, boolean dependent, String problem) {
            this.materials = Collections.unmodifiableList(materials);
            this.returned = Collections.unmodifiableList(returned);
            this.dependent = dependent;
            this.problem = problem;
        }
    }

    private VanillaMaterialSemantics() {}

    public static Requirements resolve(String identity, SemanticValue state) {
        List<Material> materials = new ArrayList<>(), returned = new ArrayList<>();
        boolean dependent = false;
        String problem = "";
        if ("minecraft:air".equals(identity)) return new Requirements(materials, returned, false, problem);
        String name = identity.substring("minecraft:".length()), item = identity;
        int variant = SemanticFields.integer(state, "variant", 0), damage = 0;
        long count = 1;
        if (name.equals("water") || name.equals("flowing_water")
            || name.equals("lava")
            || name.equals("flowing_lava")) {
            if (variant != 0) return new Requirements(materials, returned, true, problem);
            materials
                .add(new Material(name.contains("water") ? "minecraft:water_bucket" : "minecraft:lava_bucket", 0, 1));
            returned.add(new Material("minecraft:bucket", 0, 1));
            return new Requirements(materials, returned, false, problem);
        }
        String role = SemanticFields.text(state, "role");
        if ("upper".equals(role) || "head".equals(role)) return new Requirements(materials, returned, false, problem);
        switch (name) {
            case "piston_head":
            case "portal":
            case "end_portal":
                return new Requirements(materials, returned, true, problem);
            case "piston_extension":
            case "mob_spawner":
            case "command_block":
                return new Requirements(materials, returned, false, "该内容的生存安装需要专用能力");
            case "double_stone_slab":
                item = "minecraft:stone_slab";
                damage = variant & 7;
                count = 2;
                break;
            case "double_wooden_slab":
                item = "minecraft:wooden_slab";
                damage = variant & 7;
                count = 2;
                break;
            case "redstone_wire":
                item = "minecraft:redstone";
                break;
            case "tripwire":
                item = "minecraft:string";
                break;
            case "unpowered_repeater":
            case "powered_repeater":
                item = "minecraft:repeater";
                break;
            case "unpowered_comparator":
            case "powered_comparator":
                item = "minecraft:comparator";
                break;
            case "lit_furnace":
                item = "minecraft:furnace";
                break;
            case "lit_redstone_ore":
                item = "minecraft:redstone_ore";
                break;
            case "lit_redstone_lamp":
                item = "minecraft:redstone_lamp";
                break;
            case "unlit_redstone_torch":
                item = "minecraft:redstone_torch";
                break;
            case "standing_sign":
            case "wall_sign":
                item = "minecraft:sign";
                break;
            case "wheat":
                item = "minecraft:wheat_seeds";
                break;
            case "carrots":
                item = "minecraft:carrot";
                break;
            case "potatoes":
                item = "minecraft:potato";
                break;
            case "pumpkin_stem":
                item = "minecraft:pumpkin_seeds";
                break;
            case "melon_stem":
                item = "minecraft:melon_seeds";
                break;
            case "cocoa":
                item = "minecraft:dye";
                damage = 3;
                break;
            case "farmland":
                item = "minecraft:dirt";
                break;
            case "fire":
                item = "minecraft:fire_charge";
                break;
            case "anvil":
                damage = variant >> 2;
                break;
            case "snow_layer":
                count = (variant & 7) + 1;
                break;
            case "skull":
                damage = SemanticFields.integer(state, "skull_type", 0);
                break;
            case "log":
            case "log2":
            case "leaves":
            case "leaves2":
                damage = variant & 3;
                break;
            case "quartz_block":
                damage = "pillar".equals(SemanticFields.text(state, "surface")) ? 2 : variant;
                break;
            case "stone_slab":
            case "wooden_slab":
                damage = variant & 7;
                break;
            case "sapling":
                // 生长检查位属于方块状态，背包树苗只携带树种。
                damage = variant & 7;
                break;
            case "planks":
            case "sand":
            case "wool":
            case "stained_glass":
            case "stained_glass_pane":
            case "monster_egg":
            case "stonebrick":
            case "stained_hardened_clay":
            case "carpet":
            case "tallgrass":
            case "red_flower":
            case "double_plant":
            case "dirt":
            case "sandstone":
            case "cobblestone_wall":
                damage = variant;
                break;
            default:
                break;
        }
        materials.add(new Material(item, damage, count));
        if (name.equals("flower_pot")) {
            String plant = SemanticFields.text(state, "pot_item");
            if (plant != null && !plant.isEmpty())
                materials.add(new Material(plant, SemanticFields.integer(state, "pot_damage", 0), 1));
        }
        String primary = SemanticFields.text(state, "beacon_primary"), secondary = SemanticFields.text(state, "beacon_secondary");
        if (name.equals("beacon") && (primary != null && !primary.isEmpty() || secondary != null && !secondary.isEmpty()))
            // 捕获不保存已消费的支付物；配置使用一种明确、可取得的原版支付材料。
            materials.add(new Material("minecraft:iron_ingot", 0, 1));
        if (name.equals("cauldron") && variant > 0) {
            materials.add(new Material("minecraft:water_bucket", 0, 1));
            returned.add(new Material("minecraft:bucket", 0, 1));
        }
        return new Requirements(materials, returned, dependent, problem);
    }
}
