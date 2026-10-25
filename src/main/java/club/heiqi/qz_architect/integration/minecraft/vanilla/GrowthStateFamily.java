package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/**
 * 专用生长/阶段/强度状态族；这些字段彼此独立，不能压成一个 variant。
 *
 * <p>树叶保留种类、持久位与衰减位；树苗保留种类与成长位；作物/茎/菌类/甘蔗/仙人掌/火焰保留阶段；
 * 红石线、阳光传感器与加权压力板保留 0..15 强度；耕地保留 0..7 湿度。所有字段都先校验完整键集与类型，
 * 再把 metadata 重编码一次，残余位无法往返即拒绝。</p>
 */
public final class GrowthStateFamily extends MetadataStateFamily {
    private static final String[] LEAVES = { "oak", "spruce", "birch", "jungle" };
    private static final String[] LEAVES2 = { "acacia", "big_oak" };
    private static final String[] SAPLING = { "oak", "spruce", "birch", "jungle", "acacia", "roofed_oak" };
    private static final Map<ContentId, VanillaStateRule> RULES = rules();
    private final ContentId id;

    private GrowthStateFamily(ContentId id) { this.id = id; }

    public static VanillaStateRule ruleFor(ContentId id) { return RULES.get(id); }

    @Override protected club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> captureState(
        ContentId source, int metadata) {
        if (!id.equals(source)) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                "生长状态族未声明该身份: " + source);
        }
        String path = id.getPath();
        if (path.equals("leaves") || path.equals("leaves2")) return leaves(path, metadata);
        if (path.equals("sapling")) return sapling(metadata);
        if (path.equals("brewing_stand")) return brewingStand(metadata);
        if (ageLimit(path) >= 0) return scalar("age", metadata, ageLimit(path));
        if (path.equals("farmland")) return scalar("moisture", metadata, 7);
        if (powerLimit(path) >= 0) return scalar("power", metadata, powerLimit(path));
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
            "生长状态族没有该身份的字段规则: " + source);
    }

    @Override protected int semanticMetadata(BlueprintState state) {
        if (!id.equals(state.getType())) return -1;
        String path = id.getPath();
        if (path.equals("leaves") || path.equals("leaves2")) return leavesMetadata(state, path);
        if (path.equals("sapling")) return saplingMetadata(state);
        if (path.equals("brewing_stand")) return brewingMetadata(state);
        if (ageLimit(path) >= 0) return scalarMetadata(state, "age", ageLimit(path));
        if (path.equals("farmland")) return scalarMetadata(state, "moisture", 7);
        if (powerLimit(path) >= 0) return scalarMetadata(state, "power", powerLimit(path));
        return -1;
    }

    private static int leavesMetadata(BlueprintState state, String path) {
        if (state.getPropertyCount() != 3) return -1;
        Boolean decay = bool(state, "decay");
        Boolean persistent = bool(state, "persistent");
        int code = variantCode(path.equals("leaves2") ? LEAVES2 : LEAVES, token(state, "variant"));
        if (decay == null || persistent == null || code < 0) return -1;
        return code | (persistent.booleanValue() ? 4 : 0) | (decay.booleanValue() ? 8 : 0);
    }

    private static int saplingMetadata(BlueprintState state) {
        if (state.getPropertyCount() != 2) return -1;
        Boolean growth = bool(state, "growth");
        int code = variantCode(SAPLING, token(state, "variant"));
        return growth == null || code < 0 ? -1 : code | (growth.booleanValue() ? 8 : 0);
    }

    private static int brewingMetadata(BlueprintState state) {
        if (state.getPropertyCount() != 3) return -1;
        Boolean first = bool(state, "bottle_0");
        Boolean second = bool(state, "bottle_1");
        Boolean third = bool(state, "bottle_2");
        if (first == null || second == null || third == null) return -1;
        return (first.booleanValue() ? 1 : 0) | (second.booleanValue() ? 2 : 0) | (third.booleanValue() ? 4 : 0);
    }

    @Override protected int map(ContentId source, int metadata, OrthogonalTransform transform) {
        return id.equals(source)
            && captureState(source, metadata).kind() == club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.SUPPORTED
            ? metadata : -1;
    }

    private club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> leaves(String path, int metadata) {
        int code = metadata & 3;
        String[] names = path.equals("leaves2") ? LEAVES2 : LEAVES;
        if (code >= names.length) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                "树叶种类位未声明: " + id + ":" + metadata);
        }
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
            new String[] { "decay", "persistent", "variant" }, new StateValue[] {
                StateValue.booleanValue((metadata & 8) != 0),
                StateValue.booleanValue((metadata & 4) != 0),
                StateValue.token(names[code]) }));
    }

    private club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> sapling(int metadata) {
        int code = metadata & 7;
        if (code >= SAPLING.length) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                "树苗种类位未声明: " + id + ":" + metadata);
        }
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
            new String[] { "growth", "variant" }, new StateValue[] {
                StateValue.booleanValue((metadata & 8) != 0), StateValue.token(SAPLING[code]) }));
    }

    private club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> brewingStand(int metadata) {
        // TileEntityBrewingStand.getFilledSlots 按槽位执行 1 << slot，药瓶数相同也可能有不同状态。
        if (metadata < 0 || metadata > 7) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                "炼药台药瓶槽位含未声明位: " + metadata);
        }
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
            new String[] { "bottle_0", "bottle_1", "bottle_2" }, new StateValue[] {
                StateValue.booleanValue((metadata & 1) != 0), StateValue.booleanValue((metadata & 2) != 0),
                StateValue.booleanValue((metadata & 4) != 0) }));
    }

    private club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> scalar(
        String field, int metadata, int limit) {
        if (metadata < 0 || metadata > limit) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                "生长字段超出声明域: " + id + ":" + field + "=" + metadata);
        }
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(
            semantic(id, new String[] { field }, new StateValue[] { StateValue.integer(metadata) }));
    }

    private static int scalarMetadata(BlueprintState state, String field, int limit) {
        if (state.getPropertyCount() != 1) return -1;
        Integer value = integer(state, field);
        return value == null || value.intValue() < 0 || value.intValue() > limit ? -1 : value.intValue();
    }

    private static int variantCode(String[] names, String variant) {
        if (variant == null) return -1;
        for (int i = 0; i < names.length; i++) if (names[i].equals(variant)) return i;
        return -1;
    }

    private static int ageLimit(String path) {
        if (path.equals("wheat") || path.equals("carrots") || path.equals("potatoes")
            || path.equals("pumpkin_stem") || path.equals("melon_stem")) return 7;
        if (path.equals("nether_wart")) return 3;
        if (path.equals("reeds") || path.equals("cactus") || path.equals("fire")) return 15;
        return -1;
    }

    private static int powerLimit(String path) {
        return path.equals("redstone_wire") || path.equals("daylight_detector")
            || path.equals("light_weighted_pressure_plate") || path.equals("heavy_weighted_pressure_plate")
            ? 15 : -1;
    }

    private static Map<ContentId, VanillaStateRule> rules() {
        Map<ContentId, VanillaStateRule> result = new HashMap<>();
        add(result, "leaves leaves2 sapling wheat carrots potatoes pumpkin_stem melon_stem nether_wart "
            + "reeds cactus fire redstone_wire daylight_detector light_weighted_pressure_plate "
            + "heavy_weighted_pressure_plate farmland brewing_stand");
        return Collections.unmodifiableMap(result);
    }

    private static void add(Map<ContentId, VanillaStateRule> result, String names) {
        for (String name : names.split(" ")) {
            ContentId id = ContentId.parse("minecraft:" + name);
            if (result.put(id, new GrowthStateFamily(id)) != null) {
                throw new IllegalStateException("重复生长状态定义: " + id);
            }
        }
    }
}
