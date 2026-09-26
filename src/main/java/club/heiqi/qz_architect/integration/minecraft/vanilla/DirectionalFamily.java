package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue.Direction;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 原版六向和水平朝向；非方向位按各身份的合法域保留。 */
public final class DirectionalFamily extends MetadataStateFamily {
    private static final Set<String> NAMES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "dispenser", "dropper", "hopper", "furnace", "lit_furnace", "chest", "trapped_chest", "ender_chest",
        "pumpkin", "lit_pumpkin", "fence_gate", "unpowered_repeater", "powered_repeater", "unpowered_comparator",
        "powered_comparator", "end_portal_frame", "cocoa", "tripwire_hook")));
    static final Direction[] HORIZONTAL = { Direction.SOUTH, Direction.WEST, Direction.NORTH, Direction.EAST };
    public static boolean contains(ContentId id) { return "minecraft".equals(id.getNamespace()) && NAMES.contains(id.getPath()); }
    @Override protected String restorationProblem(ContentId id, int meta) {
        // 同一触发位既表示待执行的计划刻，又表示已经发射后的保持态；蓝图不保存计划刻队列。
        if ((id.getPath().equals("dispenser") || id.getPath().equals("dropper")) && (meta & 8) != 0) {
            return "触发中的发射器/投掷器缺少计划刻上下文，无法判断是否仍需执行发射: " + id;
        }
        if (id.getPath().equals("tripwire_hook") && (meta & 8) != 0) {
            return "触发中的绊线钩缺少完整丝线与实体复检上下文，无法可靠恢复: " + id;
        }
        return null;
    }
    protected int map(ContentId id, int meta, OrthogonalTransform transform) {
        if (!contains(id)) return -1;
        String name = id.getPath();
        switch (name) {
            case "dispenser": case "dropper": case "hopper": {
                int facing = meta & 7;
                if (facing > 5 || name.equals("hopper") && facing == 1) return -1;
                int mapped = transform.transformDirection(Direction.fromCode(facing)).getCode();
                // 漏斗的入口固定朝上；仅出口方向合法并不足以表达整个形态。
                if (name.equals("hopper") && (!upright(transform) || mapped == 1)) return -1;
                return (meta & 8) | mapped;
            }
            case "furnace": case "lit_furnace": case "chest": case "trapped_chest": case "ender_chest": {
                if (meta < 2 || meta > 5 || !upright(transform)) return -1;
                int mapped = transform.transformDirection(Direction.fromCode(meta)).getCode();
                return mapped >= 2 ? mapped : -1;
            }
            default:
                if (!upright(transform)) return -1;
                if ((name.equals("pumpkin") || name.equals("lit_pumpkin")) && meta > 3) return -1;
                if (name.equals("fence_gate") && meta > 7) return -1;
                if (name.equals("end_portal_frame") && meta > 7) return -1;
                if (name.equals("cocoa") && meta > 11) return -1;
                int facing = directionIndex(HORIZONTAL, transform.transformDirection(HORIZONTAL[meta & 3]));
                return facing < 0 ? -1 : (meta & 12) | facing;
        }
    }
}
