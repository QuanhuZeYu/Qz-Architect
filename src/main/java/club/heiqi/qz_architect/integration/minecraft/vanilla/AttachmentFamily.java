package club.heiqi.qz_architect.integration.minecraft.vanilla;

import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue.Direction;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 附着方向只描述本格状态，不把支撑方块纳入装配组。 */
public final class AttachmentFamily extends MetadataStateFamily {
    private static final Direction[] TORCH = { null, Direction.WEST, Direction.EAST, Direction.NORTH, Direction.SOUTH, Direction.DOWN };
    private static final Direction[] TRAPDOOR = { Direction.SOUTH, Direction.NORTH, Direction.EAST, Direction.WEST };
    private static final Direction[] VINE = { Direction.SOUTH, Direction.WEST, Direction.NORTH, Direction.EAST };
    private static final Direction[] WALL = { Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST };
    private static final Direction[] LEVER_SUPPORT = { Direction.UP, Direction.WEST, Direction.EAST, Direction.NORTH,
        Direction.SOUTH, Direction.DOWN, Direction.DOWN, Direction.UP };
    // 关态手柄的有向偏转；只保留无向轴会把镜像误当成同一状态，或偷偷翻转电源位。
    private static final Direction[] LEVER_LEAN = { Direction.EAST, Direction.UP, Direction.UP, Direction.UP,
        Direction.UP, Direction.SOUTH, Direction.EAST, Direction.SOUTH };
    public static VanillaStateRule ruleFor(ContentId id) {
        switch (id.getPath()) {
            case "torch": case "redstone_torch": case "unlit_redstone_torch": case "stone_button": case "wooden_button":
            case "lever": case "trapdoor": case "vine": case "ladder": case "standing_sign": case "wall_sign": case "skull": case "tripwire":
                return new AttachmentFamily();
            default: return null;
        }
    }
    protected int map(ContentId id, int meta, OrthogonalTransform transform) {
        switch (id.getPath()) {
            case "torch": case "redstone_torch": case "unlit_redstone_torch":
                return meta >= 1 && meta <= 5 ? attachment(meta, 5, transform) : -1;
            case "stone_button": case "wooden_button":
                int button = attachment(meta & 7, 4, transform);
                return button < 0 ? -1 : (meta & 8) | button;
            case "lever":
                Direction support = transform.transformDirection(LEVER_SUPPORT[meta & 7]);
                Direction lean = transform.transformDirection(LEVER_LEAN[meta & 7]);
                for (int i = 0; i < LEVER_SUPPORT.length; i++) {
                    if (support == LEVER_SUPPORT[i] && lean == LEVER_LEAN[i]) return (meta & 8) | i;
                }
                return -1;
            case "trapdoor":
                if (!vertical(transform)) return -1;
                int side = directionIndex(TRAPDOOR, transform.transformDirection(TRAPDOOR[meta & 3]));
                return side < 0 ? -1 : side | ((meta & 12) ^ (upright(transform) ? 0 : 8));
            case "vine":
                // 零附着位依赖上方环境，不能凭空推导为竖向 metadata。
                if (meta == 0 && !upright(transform)) return -1;
                int result = 0;
                for (int i = 0; i < VINE.length; i++) if ((meta & (1 << i)) != 0) {
                    int target = directionIndex(VINE, transform.transformDirection(VINE[i]));
                    if (target < 0) return -1;
                    result |= 1 << target;
                }
                return result;
            case "ladder": case "wall_sign":
                return wall(meta, transform);
            case "tripwire":
                // 触发、悬空、连接、解除四位均为运行状态；水平丝线没有上下翻转形态。
                return upright(transform) ? meta : -1;
            case "standing_sign":
                // 原版零位朝南；核心离散角零位朝北，先后各偏移半周。
                return upright(transform) ? ((int) transform.transformDiscreteYaw(16, (meta + 8) & 15) + 8) & 15 : -1;
            case "skull":
                int facing = meta & 7;
                int mapped = facing == 1 ? (upright(transform) ? 1 : -1) : wall(facing, transform);
                return mapped < 0 ? -1 : (meta & 8) | mapped;
            default: return -1;
        }
    }
    protected String restorationProblem(ContentId id, int meta) {
        if ("tripwire".equals(id.getPath()) && (meta & 1) != 0) {
            // 检测实体时才安排复检刻；只恢复触发位无法重建释放时机。
            return "触发中的绊线缺少实体复检计划刻，无法可靠恢复: " + id;
        }
        if (("stone_button".equals(id.getPath()) || "wooden_button".equals(id.getPath())) && (meta & 8) != 0) {
            // BlockButton.onBlockActivated 才安排释放刻；仅写回按下位会让按钮保持按下。
            return "按下的按钮缺少释放计划刻，无法可靠恢复: " + id;
        }
        return null;
    }
    private static int attachment(int meta, int max, OrthogonalTransform transform) {
        if (meta < 1 || meta > max) return -1;
        int target = directionIndex(TORCH, transform.transformDirection(TORCH[meta]));
        return target >= 1 && target <= max ? target : -1;
    }
    private static int wall(int meta, OrthogonalTransform transform) {
        if (meta < 2 || meta > 5 || !upright(transform)) return -1;
        return 2 + directionIndex(WALL, transform.transformDirection(WALL[meta - 2]));
    }
}
