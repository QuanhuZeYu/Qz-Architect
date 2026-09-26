package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import club.heiqi.qz_architect.blueprint.model.ContentId;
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
    private static int capFaces(int meta) {
        int mask = 1 << Direction.UP.getCode();
        if (meta <= 3) mask |= 1 << Direction.NORTH.getCode();
        if (meta >= 7) mask |= 1 << Direction.SOUTH.getCode();
        if ((meta - 1) % 3 == 0) mask |= 1 << Direction.WEST.getCode();
        if (meta % 3 == 0) mask |= 1 << Direction.EAST.getCode();
        return mask;
    }
}
