package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/**
 * 零态原版方块：除 metadata 0 外没有任何可命名状态位。
 *
 * <p>这里只放真正只有单一原版状态的注册身份；变体、生长、方向、形态、液体与成对结构分别由
 * {@link VariantStateFamily}、{@link GrowthStateFamily} 和既有专门族声明。声明域与可命名域同源：
 * 非零 metadata 在捕获阶段就被拒绝，不再用“先声明 0xFFFF、捕获时退回裸 metadata”掩盖缺实现。</p>
 */
public final class BasicStateFamily extends MetadataStateFamily {
    private static final Map<ContentId, BasicStateFamily> RULES = rules();
    private final ContentId id;

    private BasicStateFamily(ContentId id) { this.id = id; }

    public static VanillaStateRule ruleFor(ContentId id) { return RULES.get(id); }

    @Override protected club.heiqi.qz_architect.blueprint.model.ConversionResult<club.heiqi.qz_architect.blueprint.model.BlueprintState> captureState(
        ContentId source, int metadata) {
        if (!id.equals(source)) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                "基础零态族未声明该身份: " + source);
        }
        if (metadata != 0) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                "基础零态方块只有 metadata 0: " + source + ":" + metadata);
        }
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(
            semantic(id, new String[0], new StateValue[0]));
    }

    @Override protected int semanticMetadata(club.heiqi.qz_architect.blueprint.model.BlueprintState state) {
        return id.equals(state.getType()) && state.getPropertyCount() == 0 ? 0 : -1;
    }

    @Override protected int map(ContentId source, int metadata, OrthogonalTransform transform) {
        return id.equals(source) && metadata == 0 ? 0 : -1;
    }

    private static Map<ContentId, BasicStateFamily> rules() {
        Map<ContentId, BasicStateFamily> result = new HashMap<>();
        // 1.7.10 这些身份的 Block 类没有子类型/运行位分支；只接受原版实际使用的零值。
        add(result, "air stone grass cobblestone bedrock gravel gold_ore iron_ore coal_ore sponge glass "
            + "lapis_ore lapis_block web deadbush brown_mushroom red_mushroom gold_block iron_block brick_block "
            + "bookshelf mossy_cobblestone obsidian mob_spawner diamond_ore diamond_block crafting_table ice snow "
            + "clay fence netherrack soul_sand glowstone iron_bars glass_pane melon_block mycelium waterlily "
            + "nether_brick nether_brick_fence enchanting_table end_portal end_stone dragon_egg redstone_lamp "
            + "lit_redstone_lamp emerald_ore emerald_block beacon redstone_block quartz_ore hardened_clay "
            + "coal_block packed_ice redstone_ore lit_redstone_ore noteblock tnt");
        return Collections.unmodifiableMap(result);
    }

    private static void add(Map<ContentId, BasicStateFamily> rules, String names) {
        for (String name : names.split(" ")) {
            ContentId id = ContentId.parse("minecraft:" + name);
            if (rules.put(id, new BasicStateFamily(id)) != null) {
                throw new IllegalStateException("重复基础零态定义: " + id);
            }
        }
    }
}
