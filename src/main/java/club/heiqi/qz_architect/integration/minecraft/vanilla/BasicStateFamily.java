package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 逐项确认不含可变方向位的身份；环境生长和邻接状态在恢复后继续自然演化。 */
public final class BasicStateFamily extends MetadataStateFamily {
    private static final Map<ContentId, BasicStateFamily> RULES = rules();
    private final ContentId id;
    private final int allowed;
    private BasicStateFamily(ContentId id, int allowed) { this.id = id; this.allowed = allowed; }
    public static VanillaStateRule ruleFor(ContentId id) { return RULES.get(id); }
    protected int map(ContentId source, int meta, OrthogonalTransform transform) {
        return id.equals(source) && (allowed & (1 << meta)) != 0 ? meta : -1;
    }
    @Override protected String restorationProblem(ContentId source, int meta) {
        // 压力板仅在实体检测时续排释放刻；直接写入非零信号不会重新建立该计划。
        if (id.getPath().endsWith("pressure_plate") && meta != 0) {
            return "触发中的压力板缺少实体复检计划刻，无法可靠恢复: " + id;
        }
        return null;
    }
    private static Map<ContentId, BasicStateFamily> rules() {
        Map<ContentId, BasicStateFamily> result = new HashMap<>();
        // 无运行位的方块只接受原版实际使用的零值，捕获仍保存其他值供诊断。
        add(result, 0x0001, "air stone grass cobblestone bedrock gravel gold_ore iron_ore coal_ore sponge glass "
            + "lapis_ore lapis_block web deadbush yellow_flower brown_mushroom red_mushroom gold_block iron_block "
            + "brick_block bookshelf mossy_cobblestone obsidian mob_spawner diamond_ore diamond_block crafting_table "
            + "ice snow clay fence netherrack soul_sand glowstone iron_bars glass_pane melon_block "
            + "mycelium waterlily nether_brick nether_brick_fence enchanting_table end_portal end_stone dragon_egg "
            + "redstone_lamp lit_redstone_lamp emerald_ore emerald_block beacon redstone_block "
            + "quartz_ore hardened_clay coal_block packed_ice redstone_ore lit_redstone_ore noteblock");
        add(result, 0xFFFF, "wool stained_glass stained_glass_pane stained_hardened_clay carpet flowing_water water "
            + "flowing_lava lava fire redstone_wire leaves light_weighted_pressure_plate heavy_weighted_pressure_plate reeds cactus daylight_detector flower_pot");
        add(result, 0x00FF, "wheat carrots potatoes pumpkin_stem melon_stem farmland snow_layer brewing_stand");
        add(result, 0x003F, "planks monster_egg");
        add(result, 0x3F3F, "sapling");
        add(result, 0x3333, "leaves2");
        add(result, 0x0007, "dirt sandstone tallgrass");
        add(result, 0x0003, "sand stone_pressure_plate wooden_pressure_plate cobblestone_wall tnt jukebox command_block");
        add(result, 0x000F, "stonebrick nether_wart cauldron");
        add(result, 0x01FF, "red_flower");
        add(result, 0x007F, "cake");
        return Collections.unmodifiableMap(result);
    }
    private static void add(Map<ContentId, BasicStateFamily> rules, int allowed, String names) {
        for (String name : names.split(" ")) {
            ContentId id = ContentId.parse("minecraft:" + name);
            if (rules.put(id, new BasicStateFamily(id, allowed)) != null) throw new IllegalStateException("重复基础族定义: " + id);
        }
    }
}
