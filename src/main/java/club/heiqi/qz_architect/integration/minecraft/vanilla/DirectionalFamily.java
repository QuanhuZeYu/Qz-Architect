package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.StateValue.Direction;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 原版六向和水平朝向；运行位和域内整数都以显式属性保存。 */
public final class DirectionalFamily extends MetadataStateFamily {
    private static final Set<String> NAMES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "dispenser", "dropper", "hopper", "furnace", "lit_furnace", "chest", "trapped_chest", "ender_chest",
        "pumpkin", "lit_pumpkin", "fence_gate", "unpowered_repeater", "powered_repeater", "unpowered_comparator",
        "powered_comparator", "end_portal_frame", "cocoa", "tripwire_hook")));
    static final Direction[] HORIZONTAL = { Direction.SOUTH, Direction.WEST, Direction.NORTH, Direction.EAST };
    private static final Direction[] COCOA = { Direction.SOUTH, Direction.WEST, Direction.NORTH, Direction.EAST };

    public static boolean contains(ContentId id) { return "minecraft".equals(id.getNamespace()) && NAMES.contains(id.getPath()); }

    @Override protected club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> captureState(ContentId id, int meta) {
        String name = id.getPath();
        switch (name) {
            case "dispenser": case "dropper": {
                int facing = meta & 7;
                if (facing > 5) return unsupported("发射器/投掷器朝向含未解释位: " + id + ":" + meta);
                return supported(id, new String[] { "facing", "triggered" },
                    direction(Direction.fromCode(facing)), StateValue.booleanValue((meta & 8) != 0));
            }
            case "hopper": {
                int facing = meta & 7;
                return facing != 1 && facing <= 5 ? supported(id, new String[] { "enabled", "facing" },
                    StateValue.booleanValue((meta & 8) == 0), direction(Direction.fromCode(facing)))
                    : unsupported("漏斗朝向或剩余位不可表达: " + meta);
            }
            case "furnace": case "lit_furnace": case "chest": case "trapped_chest": case "ender_chest":
                return meta >= 2 && meta <= 5 ? supported(id, new String[] { "facing" }, direction(Direction.fromCode(meta)))
                    : unsupported("容器朝向含未解释位: " + id + ":" + meta);
            case "pumpkin": case "lit_pumpkin":
                return meta <= 3 ? supported(id, new String[] { "facing" }, direction(HORIZONTAL[meta]))
                    : unsupported("南瓜朝向含未解释位: " + meta);
            case "fence_gate":
                // BlockFenceGate 只使用 facing(0..1) 与 open(bit 2)，没有独立 powered 位。
                if (meta > 7) return unsupported("栅栏门含未解释 metadata 位: " + meta);
                return supported(id, new String[] { "facing", "open" }, direction(HORIZONTAL[meta & 3]),
                    StateValue.booleanValue((meta & 4) != 0));
            case "unpowered_repeater": case "powered_repeater":
                return supported(id, new String[] { "delay", "facing" }, StateValue.integer(((meta >> 2) & 3) + 1),
                    direction(HORIZONTAL[meta & 3]));
            case "unpowered_comparator": case "powered_comparator":
                return supported(id, new String[] { "facing", "mode", "powered" }, direction(HORIZONTAL[meta & 3]),
                    StateValue.token((meta & 4) == 0 ? "compare" : "subtract"), StateValue.booleanValue((meta & 8) != 0));
            case "end_portal_frame":
                return (meta & 8) == 0 ? supported(id, new String[] { "eye", "facing" },
                    StateValue.booleanValue((meta & 4) != 0), direction(HORIZONTAL[meta & 3]))
                    : unsupported("末地传送门框架含未解释位: " + meta);
            case "cocoa": {
                int age = (meta >> 2) & 3;
                return age <= 2 ? supported(id, new String[] { "age", "facing" }, StateValue.integer(age),
                    direction(COCOA[meta & 3])) : unsupported("可可果年龄含未解释位: " + meta);
            }
            case "tripwire_hook":
                return supported(id, new String[] { "attached", "facing", "powered" },
                    StateValue.booleanValue((meta & 4) != 0), direction(HORIZONTAL[meta & 3]),
                    StateValue.booleanValue((meta & 8) != 0));
            default: return unsupported("方向状态族未声明身份: " + id);
        }
    }

    @Override protected int semanticMetadata(BlueprintState state) {
        if (state == null || !contains(state.getType())) return -1;
        String name = state.getType().getPath();
        Direction facing = direction(state, "facing");
        switch (name) {
            case "dispenser": case "dropper": {
                Boolean triggered = bool(state, "triggered");
                return facing == null || triggered == null || facing.getCode() > 5 ? -1
                    : facing.getCode() | (triggered.booleanValue() ? 8 : 0);
            }
            case "hopper": {
                if (facing == null || facing == Direction.UP) return -1;
                Boolean enabled = bool(state, "enabled");
                return enabled == null ? -1 : facing.getCode() | (enabled.booleanValue() ? 0 : 8);
            }
            case "furnace": case "lit_furnace": case "chest": case "trapped_chest": case "ender_chest":
                return facing == null || facing.getCode() < 2 ? -1 : facing.getCode();
            case "pumpkin": case "lit_pumpkin":
                return horizontal(facing);
            case "fence_gate": {
                int value = horizontal(facing);
                Boolean open = bool(state, "open");
                return value < 0 || open == null ? -1 : value | (open.booleanValue() ? 4 : 0);
            }
            case "unpowered_repeater": case "powered_repeater": {
                int value = horizontal(facing);
                Integer delay = integer(state, "delay");
                return value < 0 || delay == null || delay.intValue() < 1 || delay.intValue() > 4 ? -1
                    : value | ((delay.intValue() - 1) << 2);
            }
            case "unpowered_comparator": case "powered_comparator": {
                int value = horizontal(facing);
                String mode = token(state, "mode");
                Boolean powered = bool(state, "powered");
                return value < 0 || mode == null || powered == null || !(mode.equals("compare") || mode.equals("subtract"))
                    ? -1 : value | (mode.equals("subtract") ? 4 : 0) | (powered.booleanValue() ? 8 : 0);
            }
            case "end_portal_frame": {
                int value = horizontal(facing); Boolean eye = bool(state, "eye");
                return value < 0 || eye == null ? -1 : value | (eye.booleanValue() ? 4 : 0);
            }
            case "cocoa": {
                int value = horizontal(facing); Integer age = integer(state, "age");
                return value < 0 || age == null || age.intValue() < 0 || age.intValue() > 2 ? -1
                    : value | (age.intValue() << 2);
            }
            case "tripwire_hook": {
                int value = horizontal(facing); Boolean attached = bool(state, "attached"), powered = bool(state, "powered");
                return value < 0 || attached == null || powered == null ? -1 : value | (attached.booleanValue() ? 4 : 0)
                    | (powered.booleanValue() ? 8 : 0);
            }
            default: return -1;
        }
    }

    protected int map(ContentId id, int meta, OrthogonalTransform transform) {
        if (!contains(id)) return -1;
        String name = id.getPath();
        switch (name) {
            case "dispenser": case "dropper": case "hopper": {
                int facing = meta & 7;
                if (facing > 5 || name.equals("hopper") && facing == 1) return -1;
                int mapped = transform.transformDirection(Direction.fromCode(facing)).getCode();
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
                // 只改朝向低两位；bit 3 还承载中继器延迟、可可果年龄和触发状态，恒等变换也不能丢失。
                return facing < 0 ? -1 : (meta & ~3) | facing;
        }
    }

    @Override protected String restorationProblem(ContentId id, int meta) {
        if ((id.getPath().equals("dispenser") || id.getPath().equals("dropper")) && (meta & 8) != 0) {
            return "触发中的发射器/投掷器缺少计划刻上下文，无法判断是否仍需执行发射: " + id;
        }
        if (id.getPath().equals("tripwire_hook") && (meta & 8) != 0) {
            return "触发中的绊线钩缺少完整丝线与实体复检上下文，无法可靠恢复: " + id;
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
    private static StateValue direction(Direction value) { return StateValue.direction(value); }
    private static Direction direction(BlueprintState state, String name) {
        StateValue value = property(state, name);
        return value != null && value.getKind() == StateValue.Kind.DIRECTION ? value.getDirection() : null;
    }
    private static int horizontal(Direction value) { return value == null ? -1 : directionIndex(HORIZONTAL, value); }
}
