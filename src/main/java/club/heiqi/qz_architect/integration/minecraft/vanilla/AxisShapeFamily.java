package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.StateValue.Axis;
import club.heiqi.qz_architect.blueprint.model.StateValue.Direction;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 柱轴、上下形态和蘑菇面纹理；不可表达的变换明确拒绝。 */
public final class AxisShapeFamily extends MetadataStateFamily {
    private static final Set<String> STAIRS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "oak_stairs", "stone_stairs", "brick_stairs", "stone_brick_stairs", "nether_brick_stairs", "sandstone_stairs",
        "spruce_stairs", "birch_stairs", "jungle_stairs", "quartz_stairs", "acacia_stairs", "dark_oak_stairs")));
    private static final Set<String> OTHER = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "log", "log2", "hay_block", "quartz_block", "stone_slab", "wooden_slab", "double_stone_slab",
        "double_wooden_slab", "anvil", "brown_mushroom_block", "red_mushroom_block", "portal")));
    private static final Direction[] STEPS = { Direction.EAST, Direction.WEST, Direction.SOUTH, Direction.NORTH };
    public static boolean contains(ContentId id) {
        return "minecraft".equals(id.getNamespace()) && (STAIRS.contains(id.getPath()) || OTHER.contains(id.getPath()));
    }
    @Override protected club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> captureState(ContentId id, int metadata) {
        String name = id.getPath();
        if (STAIRS.contains(name)) {
            if (metadata > 7) return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("楼梯 metadata 含未解释位: " + metadata);
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "facing", "half" }, new StateValue[] {
                    StateValue.direction(STEPS[metadata & 3]), StateValue.token((metadata & 4) == 0 ? "bottom" : "top") }));
        }
        if (name.equals("log") || name.equals("log2")) {
            if (name.equals("log2") && (metadata & 3) > 1) return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("log2 品种未解释: " + metadata);
            String variant = name.equals("log") ? new String[] { "oak", "spruce", "birch", "jungle" }[metadata & 3]
                : new String[] { "acacia", "dark_oak" }[metadata & 3];
            String axis = (metadata & 12) == 0 ? "y" : (metadata & 12) == 4 ? "x" : (metadata & 12) == 8 ? "z" : "none";
            StateValue axisValue = axis.equals("x") ? StateValue.axis(Axis.X) : axis.equals("y") ? StateValue.axis(Axis.Y)
                : axis.equals("z") ? StateValue.axis(Axis.Z) : StateValue.token("none");
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "axis", "variant" }, new StateValue[] { axisValue, StateValue.token(variant) }));
        }
        if (name.equals("hay_block")) {
            if ((metadata & 3) != 0 || metadata == 12) return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("干草块轴状态未解释: " + metadata);
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "axis" }, new StateValue[] { axis(metadata & 12) }));
        }
        if (name.equals("quartz_block")) {
            if (metadata > 4) return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("石英块形态未解释: " + metadata);
            if (metadata < 2) return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "variant" }, new StateValue[] { StateValue.token(metadata == 0 ? "default" : "chiseled") }));
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "axis", "variant" }, new StateValue[] { axis(metadata == 2 ? 0 : metadata == 3 ? 4 : 8), StateValue.token("pillar") }));
        }
        if (name.equals("stone_slab") || name.equals("wooden_slab") || name.equals("double_stone_slab") || name.equals("double_wooden_slab")) {
            int variant = metadata & 7;
            int limit = name.equals("wooden_slab") || name.equals("double_wooden_slab") ? 5 : 7;
            if (variant > limit || name.startsWith("double_") && metadata != variant) {
                return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("台阶形态未解释: " + metadata);
            }
            if (name.startsWith("double_")) return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "variant" }, new StateValue[] { StateValue.integer(variant) }));
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "half", "variant" }, new StateValue[] {
                    StateValue.token((metadata & 8) == 0 ? "lower" : "upper"), StateValue.integer(variant) }));
        }
        if (name.equals("anvil")) {
            if (metadata > 11) return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("铁砧形态未解释: " + metadata);
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "damage", "facing" }, new StateValue[] {
                    StateValue.integer((metadata >> 2) & 3), StateValue.direction(DirectionalFamily.HORIZONTAL[metadata & 3]) }));
        }
        if (name.equals("brown_mushroom_block") || name.equals("red_mushroom_block")) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "faces", "pattern" }, new StateValue[] {
                    StateValue.directionSet(capFaces(metadata)), StateValue.integer(metadata) }));
        }
        if (name.equals("portal")) {
            if (metadata != 1 && metadata != 2) return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("传送门轴状态未解释: " + metadata);
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "axis" }, new StateValue[] { axis(metadata == 1 ? 4 : 8) }));
        }
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("轴状态族未声明完整语义: " + id);
    }

    @Override protected int semanticMetadata(BlueprintState state) {
        String name = state.getType().getPath();
        if (STAIRS.contains(name)) {
            StateValue facing = property(state, "facing");
            String half = token(state, "half");
            if (facing == null || facing.getKind() != StateValue.Kind.DIRECTION || half == null) return -1;
            int index = directionIndex(STEPS, facing.getDirection());
            return index < 0 || !(half.equals("bottom") || half.equals("top")) ? -1 : index | (half.equals("top") ? 4 : 0);
        }
        if (name.equals("log") || name.equals("log2")) {
            String variant = token(state, "variant");
            StateValue axisValue = property(state, "axis");
            String[] variants = name.equals("log") ? new String[] { "oak", "spruce", "birch", "jungle" }
                : new String[] { "acacia", "dark_oak" };
            int variantCode = -1;
            for (int i = 0; i < variants.length; i++) if (variants[i].equals(variant)) variantCode = i;
            if (variantCode < 0 || axisValue == null) return -1;
            if (axisValue.getKind() == StateValue.Kind.TOKEN && axisValue.getToken().equals("none")) return variantCode | 12;
            if (axisValue.getKind() != StateValue.Kind.AXIS) return -1;
            return variantCode | (axisValue.getAxis() == Axis.Y ? 0 : axisValue.getAxis() == Axis.X ? 4 : 8);
        }
        if (name.equals("hay_block")) {
            StateValue value = property(state, "axis");
            return value == null ? -1 : axisMetadata(value);
        }
        if (name.equals("quartz_block")) {
            String variant = token(state, "variant");
            if (variant == null) return -1;
            if (variant.equals("default")) return 0;
            if (variant.equals("chiseled")) return 1;
            StateValue value = property(state, "axis");
            int axisMeta = value == null ? -1 : axisMetadata(value);
            return variant.equals("pillar") && (axisMeta == 0 || axisMeta == 4 || axisMeta == 8) ? axisMeta == 0 ? 2 : axisMeta == 4 ? 3 : 4 : -1;
        }
        if (name.equals("stone_slab") || name.equals("wooden_slab") || name.equals("double_stone_slab") || name.equals("double_wooden_slab")) {
            Integer variant = integer(state, "variant");
            if (variant == null || variant.intValue() < 0 || variant.intValue() > 7) return -1;
            if (name.startsWith("double_")) return variant.intValue();
            String half = token(state, "half");
            return half == null || !(half.equals("lower") || half.equals("upper")) ? -1 : variant.intValue() | (half.equals("upper") ? 8 : 0);
        }
        if (name.equals("anvil")) {
            Integer damage = integer(state, "damage");
            StateValue facing = property(state, "facing");
            int index = facing == null || facing.getKind() != StateValue.Kind.DIRECTION ? -1
                : directionIndex(DirectionalFamily.HORIZONTAL, facing.getDirection());
            return damage == null || damage.intValue() < 0 || damage.intValue() > 2 || index < 0 ? -1 : (damage.intValue() << 2) | index;
        }
        if (name.equals("brown_mushroom_block") || name.equals("red_mushroom_block")) {
            StateValue faces = property(state, "faces");
            Integer pattern = integer(state, "pattern");
            if (faces == null || faces.getKind() != StateValue.Kind.DIRECTION_SET || pattern == null) return -1;
            return pattern.intValue() >= 0 && pattern.intValue() < 16 && capFaces(pattern.intValue()) == faces.getDirectionMask()
                ? pattern.intValue() : -1;
        }
        if (name.equals("portal")) {
            StateValue value = property(state, "axis");
            int meta = value == null ? -1 : axisMetadata(value);
            return meta == 4 ? 1 : meta == 8 ? 2 : -1;
        }
        return -1;
    }

    protected int map(ContentId id, int meta, OrthogonalTransform transform) {
        if (!contains(id)) return -1;
        String name = id.getPath();
        if (STAIRS.contains(name)) {
            if (meta > 7 || !vertical(transform)) return -1;
            int facing = directionIndex(STEPS, transform.transformDirection(STEPS[meta & 3]));
            return facing < 0 ? -1 : facing | ((meta & 4) ^ (upright(transform) ? 0 : 4));
        }
        switch (name) {
            case "log": case "log2": case "hay_block":
                if (name.equals("log2") && (meta & 3) > 1) return -1;
                if (name.equals("hay_block") && ((meta & 3) != 0 || meta == 12)) return -1;
                if ((meta & 12) == 12) return meta; // 全树皮没有轴向。
                Axis axis = transform.transformAxis((meta & 12) == 0 ? Axis.Y : (meta & 12) == 4 ? Axis.X : Axis.Z);
                return (meta & 3) | (axis == Axis.Y ? 0 : axis == Axis.X ? 4 : 8);
            case "quartz_block":
                if (meta > 4) return -1;
                if (meta < 2) return meta;
                Axis quartz = transform.transformAxis(meta == 2 ? Axis.Y : meta == 3 ? Axis.X : Axis.Z);
                return quartz == Axis.Y ? 2 : quartz == Axis.X ? 3 : 4;
            case "stone_slab": case "wooden_slab":
                if (!vertical(transform) || name.equals("wooden_slab") && (meta & 7) > 5) return -1;
                return meta ^ (upright(transform) ? 0 : 8);
            case "double_stone_slab":
                return meta;
            case "double_wooden_slab":
                return meta < 6 ? meta : -1;
            case "anvil":
                if (meta > 11 || !upright(transform)) return -1;
                int facing = directionIndex(DirectionalFamily.HORIZONTAL,
                    transform.transformDirection(DirectionalFamily.HORIZONTAL[meta & 3]));
                return facing < 0 ? -1 : (meta & 12) | facing;
            case "brown_mushroom_block": case "red_mushroom_block":
                return mushroom(meta, transform);
            case "portal":
                if ((meta != 1 && meta != 2) || !vertical(transform)) return -1;
                Axis portal = transform.transformAxis(meta == 1 ? Axis.X : Axis.Z);
                return portal == Axis.X ? 1 : portal == Axis.Z ? 2 : -1;
            default: return -1;
        }
    }
    private static int mushroom(int meta, OrthogonalTransform transform) {
        if (meta == 0 || meta == 14 || meta == 15) return meta;
        if (meta == 10) return vertical(transform) ? 10 : -1;
        if (meta < 1 || meta > 9) return -1;
        int mapped = transform.transformDirectionMask(capFaces(meta));
        for (int candidate = 1; candidate <= 9; candidate++) if (capFaces(candidate) == mapped) return candidate;
        return -1;
    }
    private static StateValue axis(int metadata) {
        return metadata == 0 ? StateValue.axis(Axis.Y) : metadata == 4 ? StateValue.axis(Axis.X) : StateValue.axis(Axis.Z);
    }
    private static int axisMetadata(StateValue value) {
        if (value.getKind() != StateValue.Kind.AXIS) return -1;
        return value.getAxis() == Axis.Y ? 0 : value.getAxis() == Axis.X ? 4 : 8;
    }
    private static int capFaces(int meta) {
        int mask = 1 << Direction.UP.getCode();
        if (meta <= 3) mask |= 1 << Direction.NORTH.getCode();
        if (meta >= 7) mask |= 1 << Direction.SOUTH.getCode();
        if ((meta - 1) % 3 == 0) mask |= 1 << Direction.WEST.getCode();
        if (meta % 3 == 0) mask |= 1 << Direction.EAST.getCode();
        return mask;
    }
}
