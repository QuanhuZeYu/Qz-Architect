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
    @Override protected club.heiqi.qz_architect.blueprint.model.ConversionResult<club.heiqi.qz_architect.blueprint.model.BlueprintState> captureState(ContentId source, int metadata) {
        if (!id.equals(source) || (allowed & (1 << metadata)) == 0) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("基础状态含未解释 metadata 位: " + source + ":" + metadata);
        }
        if (id.getPath().endsWith("pressure_plate")) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "powered" }, new club.heiqi.qz_architect.blueprint.model.StateValue[] {
                    club.heiqi.qz_architect.blueprint.model.StateValue.booleanValue(metadata != 0) }));
        }
        if (id.getPath().equals("tallgrass")) {
            // 普通草和蕨分别是合法的非零变体，不能只承诺零态或将它们忽略为空气。
            String variant = metadata == 0 ? "dead_bush" : metadata == 1 ? "grass" : "fern";
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "variant" }, new club.heiqi.qz_architect.blueprint.model.StateValue[] {
                    club.heiqi.qz_architect.blueprint.model.StateValue.token(variant) }));
        }
        if (metadata == 0) {
            // 无额外状态位的合法零态由内容身份本身完整表达；其它 metadata 仍须进入专门状态族。
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[0], new club.heiqi.qz_architect.blueprint.model.StateValue[0]));
        }
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("基础状态没有逐字段语义声明: " + id);
    }

    @Override protected int semanticMetadata(club.heiqi.qz_architect.blueprint.model.BlueprintState state) {
        if (!id.equals(state.getType())) return -1;
        if (id.getPath().equals("tallgrass")) {
            // 已捕获的旧零态没有属性，仍按枯灌木读取；新捕获对所有变体显式声明。
            if (state.getPropertyCount() == 0) return 0;
            if (state.getPropertyCount() != 1) return -1;
            String variant = token(state, "variant");
            return "dead_bush".equals(variant) ? 0 : "grass".equals(variant) ? 1 : "fern".equals(variant) ? 2 : -1;
        }
        if (!id.getPath().endsWith("pressure_plate")) return state.getPropertyCount() == 0 ? 0 : -1;
        Boolean powered = bool(state, "powered");
        return powered == null ? -1 : powered.booleanValue() ? 1 : 0;
    }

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
        // 液体由 LiquidStateFamily 声明 level/falling，不再归入「只接受零值」的基础族。
        add(result, 0xFFFF, "wool stained_glass stained_glass_pane stained_hardened_clay carpet fire redstone_wire leaves light_weighted_pressure_plate heavy_weighted_pressure_plate reeds cactus daylight_detector flower_pot");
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
