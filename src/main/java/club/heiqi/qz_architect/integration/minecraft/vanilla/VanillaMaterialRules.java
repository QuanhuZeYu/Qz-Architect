package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.item.Item;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 安装物品表达变体和数量；世界中的方向、阶段与运行位不进入物品 damage。 */
public final class VanillaMaterialRules {
    private final Map<ContentId, Item> items;
    public VanillaMaterialRules(Map<ContentId, Item> items) {
        this.items = Collections.unmodifiableMap(new LinkedHashMap<>(items));
    }
    public ConversionResult<MaterialPrice> price(BlueprintContent content, ResolvedBlockState resolved) throws IOException {
        ContentId id = content.getState().getType();
        int meta = VanillaBlockStateEncoding.metadata(content.getState());
        if (!"minecraft".equals(id.getNamespace()) || meta != resolved.getMetadata()) {
            return ConversionResult.unsupported("原版材料与有效目标状态不一致: " + id);
        }
        // 组件的物品字段由专门规则解码，不能把整包 TE 冒充物品 NBT。
        if (content.getComponentCount() != 0) return ConversionResult.unsupported("该组件尚无安装物品数据规则: " + id);
        String name = id.getPath();
        String itemName = itemName(name);
        if (itemName == null) return ConversionResult.unsupported("没有普通安装物品: " + id);
        Item item = items.get(ContentId.parse("minecraft:" + itemName));
        if (item == null) return ConversionResult.unsupported("安装物品未注册: minecraft:" + itemName);
        int count = name.equals("double_stone_slab") || name.equals("double_wooden_slab") ? 2
            : name.equals("snow_layer") ? meta + 1 : 1;
        return ConversionResult.supported(MaterialPrice.of(item, damage(name, meta), count, null));
    }
    private static String itemName(String name) {
        switch (name) {
            case "air": case "water": case "flowing_water": case "lava": case "flowing_lava": case "fire":
            case "portal": case "end_portal": case "piston_extension": case "piston_head": return null;
            case "double_stone_slab": return "stone_slab";
            case "double_wooden_slab": return "wooden_slab";
            case "wheat": return "wheat_seeds";
            case "carrots": return "carrot";
            case "potatoes": return "potato";
            case "pumpkin_stem": return "pumpkin_seeds";
            case "melon_stem": return "melon_seeds";
            case "cocoa": return "dye";
            case "lit_furnace": return "furnace";
            case "lit_redstone_lamp": return "redstone_lamp";
            case "unlit_redstone_torch": return "redstone_torch";
            case "lit_redstone_ore": return "redstone_ore";
            case "powered_repeater": case "unpowered_repeater": return "repeater";
            case "powered_comparator": case "unpowered_comparator": return "comparator";
            case "standing_sign": case "wall_sign": return "sign";
            case "redstone_wire": return "redstone";
            case "tripwire": return "string";
            default: return name;
        }
    }
    private static int damage(String name, int meta) {
        switch (name) {
            case "dirt": return meta == 1 ? 0 : meta;
            case "log": case "log2": case "leaves": case "leaves2": return meta & 3;
            case "sapling": case "stone_slab": case "double_stone_slab": case "wooden_slab":
            case "double_wooden_slab": return meta & 7;
            case "quartz_block": return meta > 2 ? 2 : meta;
            case "anvil": return meta >> 2;
            case "cocoa": return 3;
            case "planks": case "sand": case "sandstone": case "tallgrass": case "red_flower":
            case "wool": case "stonebrick": case "monster_egg": case "cobblestone_wall": case "carpet":
            case "stained_glass": case "stained_glass_pane": case "stained_hardened_clay": return meta;
            default: return 0;
        }
    }
}
