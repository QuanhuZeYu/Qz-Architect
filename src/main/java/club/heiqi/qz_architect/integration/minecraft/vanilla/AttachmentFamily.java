package club.heiqi.qz_architect.integration.minecraft.vanilla;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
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
    private static final String[] LEVER_MOUNTS = { "floor_east", "wall_west", "wall_east", "wall_north",
        "wall_south", "ceiling_south", "ceiling_east", "floor_south" };

    public static boolean contains(ContentId id) { return id != null && "minecraft".equals(id.getNamespace()) && ruleFor(id) != null; }
    public static VanillaStateRule ruleFor(ContentId id) {
        if (id == null) return null;
        switch (id.getPath()) {
            case "torch": case "redstone_torch": case "unlit_redstone_torch": case "stone_button": case "wooden_button":
            case "lever": case "trapdoor": case "vine": case "ladder": case "standing_sign": case "wall_sign": case "skull": case "tripwire":
                return new AttachmentFamily();
            default: return null;
        }
    }

    @Override protected club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> captureState(ContentId id, int meta) {
        String name = id.getPath();
        switch (name) {
            case "torch": case "redstone_torch": case "unlit_redstone_torch":
                return meta >= 1 && meta <= 5 ? supported(id, new String[] { "facing" }, StateValue.direction(TORCH[meta]))
                    : unsupported("火把附着面含未解释 metadata 位: " + meta);
            case "stone_button": case "wooden_button": {
                int side = meta & 7;
                return side >= 1 && side <= 4 ? supported(id, new String[] { "facing", "powered" },
                    StateValue.direction(TORCH[side]), StateValue.booleanValue((meta & 8) != 0))
                    : unsupported("按钮附着面含未解释 metadata 位: " + meta);
            }
            case "lever": {
                int mount = meta & 7;
                return mount < LEVER_MOUNTS.length ? supported(id, new String[] { "mount", "powered" },
                    StateValue.token(LEVER_MOUNTS[mount]), StateValue.booleanValue((meta & 8) != 0))
                    : unsupported("拉杆安装姿态含未解释 metadata 位: " + meta);
            }
            case "trapdoor":
                return supported(id, new String[] { "facing", "half", "open" }, StateValue.direction(TRAPDOOR[meta & 3]),
                    StateValue.token((meta & 8) == 0 ? "bottom" : "top"), StateValue.booleanValue((meta & 4) != 0));
            case "vine":
                return supported(id, new String[] { "faces" }, StateValue.directionSet(vineMask(meta)));
            case "ladder": case "wall_sign":
                return meta >= 2 && meta <= 5 ? supported(id, new String[] { "facing" }, StateValue.direction(WALL[meta - 2]))
                    : unsupported("墙面附着方向含未解释 metadata 位: " + meta);
            case "standing_sign":
                return StateValue.discreteYaw(16, meta) == null ? unsupported("告示牌旋转不可表达: " + meta)
                    : supported(id, new String[] { "rotation" }, StateValue.discreteYaw(16, meta));
            case "skull": {
                int base = meta & 7;
                Direction facing = base == 1 ? Direction.UP : base >= 2 && base <= 5 ? WALL[base - 2] : null;
                return facing == null ? unsupported("头颅附着方向含未解释 metadata 位: " + meta)
                    : supported(id, new String[] { "facing", "no_drop" }, StateValue.direction(facing),
                        StateValue.booleanValue((meta & 8) != 0));
            }
            case "tripwire":
                return supported(id, new String[] { "attached", "disarmed", "powered", "suspended" },
                    StateValue.booleanValue((meta & 2) != 0), StateValue.booleanValue((meta & 4) != 0),
                    StateValue.booleanValue((meta & 8) != 0), StateValue.booleanValue((meta & 1) != 0));
            default: return unsupported("附着状态族未声明身份: " + id);
        }
    }

    @Override protected int semanticMetadata(BlueprintState state) {
        if (state == null || !contains(state.getType())) return -1;
        String name = state.getType().getPath();
        switch (name) {
            case "torch": case "redstone_torch": case "unlit_redstone_torch":
                return attachment(direction(state, "facing"), 5);
            case "stone_button": case "wooden_button": {
                int side = attachment(direction(state, "facing"), 4); Boolean powered = bool(state, "powered");
                return side < 0 || powered == null ? -1 : side | (powered.booleanValue() ? 8 : 0);
            }
            case "lever": {
                String mount = token(state, "mount"); Boolean powered = bool(state, "powered");
                int value = index(LEVER_MOUNTS, mount);
                return value < 0 || powered == null ? -1 : value | (powered.booleanValue() ? 8 : 0);
            }
            case "trapdoor": {
                int side = directionIndex(TRAPDOOR, direction(state, "facing"));
                String half = token(state, "half"); Boolean open = bool(state, "open");
                return side < 0 || open == null || !("bottom".equals(half) || "top".equals(half)) ? -1
                    : side | (open.booleanValue() ? 4 : 0) | ("top".equals(half) ? 8 : 0);
            }
            case "vine": {
                StateValue faces = property(state, "faces");
                if (faces == null || faces.getKind() != StateValue.Kind.DIRECTION_SET) return -1;
                int value = 0;
                for (int i = 0; i < VINE.length; i++) if (faces.containsDirection(VINE[i])) value |= 1 << i;
                return value;
            }
            case "ladder": case "wall_sign":
                return wall(direction(state, "facing"));
            case "standing_sign": {
                StateValue rotation = property(state, "rotation");
                return rotation != null && rotation.getKind() == StateValue.Kind.DISCRETE_YAW
                    && rotation.getDiscreteYawStepCount() == 16 ? (int) rotation.getDiscreteYawIndex() : -1;
            }
            case "skull": {
                Direction facing = direction(state, "facing");
                Boolean noDrop = bool(state, "no_drop");
                if (facing == null || noDrop == null) return -1;
                int base;
                if (facing == Direction.UP) {
                    base = 1;
                } else {
                    int wall = directionIndex(WALL, facing);
                    if (wall < 0) return -1;
                    base = wall + 2;
                }
                return base | (noDrop.booleanValue() ? 8 : 0);
            }
            case "tripwire": {
                Boolean attached = bool(state, "attached"), disarmed = bool(state, "disarmed"),
                    powered = bool(state, "powered"), suspended = bool(state, "suspended");
                return attached == null || disarmed == null || powered == null || suspended == null ? -1
                    : (suspended.booleanValue() ? 1 : 0) | (attached.booleanValue() ? 2 : 0)
                    | (disarmed.booleanValue() ? 4 : 0) | (powered.booleanValue() ? 8 : 0);
            }
            default: return -1;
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

    private static club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> supported(ContentId id,
        String[] names, StateValue... values) {
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id, names, values));
    }
    private static club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> unsupported(String reason) {
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(reason);
    }
    private static int vineMask(int meta) {
        int value = 0;
        for (int i = 0; i < VINE.length; i++) if ((meta & (1 << i)) != 0) value |= 1 << VINE[i].getCode();
        return value;
    }
    private static int attachment(Direction value, int max) {
        if (value == null) return -1;
        for (int i = 1; i <= max; i++) if (TORCH[i] == value) return i;
        return -1;
    }
    private static int attachment(int meta, int max, OrthogonalTransform transform) {
        if (meta < 1 || meta > max) return -1;
        return attachment(transform.transformDirection(TORCH[meta]), max);
    }
    private static int wall(Direction value) {
        int index = directionIndex(WALL, value);
        return index < 0 ? -1 : index + 2;
    }
    private static int wall(int meta, OrthogonalTransform transform) {
        if (meta < 2 || meta > 5 || !upright(transform)) return -1;
        return wall(transform.transformDirection(WALL[meta - 2]));
    }
    private static int index(String[] values, String value) {
        if (value == null) return -1;
        for (int i = 0; i < values.length; i++) if (values[i].equals(value)) return i;
        return -1;
    }
    private static Direction direction(BlueprintState state, String name) {
        StateValue value = property(state, name);
        return value != null && value.getKind() == StateValue.Kind.DIRECTION ? value.getDirection() : null;
    }
}
