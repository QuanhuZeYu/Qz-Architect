package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.StateValue.Direction;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 只声明稳定的两成员闭包；从不读取世界补件，不接纳运动活塞。 */
public final class PairedStructureFamily extends MetadataStateFamily {
    private static final Direction[] DOOR = { Direction.WEST, Direction.NORTH, Direction.EAST, Direction.SOUTH };
    private static final Direction[] BED = { Direction.SOUTH, Direction.WEST, Direction.NORTH, Direction.EAST };
    public static VanillaStateRule ruleFor(ContentId id) {
        if (!"minecraft".equals(id.getNamespace())) return null;
        switch (id.getPath()) {
            case "piston_extension": return new MetadataStateFamily() {
                // BlockPistonBase 写入的是被搬运方块的 metadata，并非活塞朝向；不能按低三位旋转。
                protected club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> captureState(
                    ContentId source, int metadata) {
                    return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(source,
                        new String[] { "carried_metadata" }, new club.heiqi.qz_architect.blueprint.model.StateValue[] {
                            club.heiqi.qz_architect.blueprint.model.StateValue.integer(metadata) }));
                }
                protected int semanticMetadata(BlueprintState state) {
                    Integer value = integer(state, "carried_metadata");
                    return value == null ? -1 : value.intValue();
                }
                protected int map(ContentId source, int meta, OrthogonalTransform transform) {
                    return id.equals(source) && transform.isIdentity() ? meta : -1;
                }
                protected String restorationProblem(ContentId source, int meta) {
                    return "运动活塞缺少完整搬运链与更新上下文，无法可靠恢复: " + source;
                }
            };
            case "wooden_door": case "iron_door": case "bed": case "double_plant":
            case "piston": case "sticky_piston": case "piston_head": return new PairedStructureFamily();
            default: return null;
        }
    }
    @Override protected club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> captureState(ContentId id, int metadata) {
        String name = id.getPath();
        if (!valid(name, metadata)) return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
            "成对结构 metadata 含未解释位: " + id + ":" + metadata);
        if (door(name)) {
            // BlockDoor.func_150012_g 从下半取朝向/开合，从上半 bit 0 取门轴；不能把门轴命名成朝向。
            if ((metadata & 8) != 0) {
                return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                    new String[] { "half", "hinge" }, new StateValue[] {
                        StateValue.token("upper"), StateValue.token((metadata & 1) == 0 ? "left" : "right") }));
            }
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "facing", "half", "open" }, new StateValue[] {
                    StateValue.direction(DOOR[metadata & 3]), StateValue.token("lower"),
                    StateValue.booleanValue((metadata & 4) != 0) }));
        }
        if (name.equals("bed")) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "facing", "half", "occupied" }, new StateValue[] {
                    StateValue.direction(BED[metadata & 3]), StateValue.token((metadata & 8) == 0 ? "foot" : "head"),
                    StateValue.booleanValue((metadata & 4) != 0) }));
        }
        if (name.equals("double_plant")) {
            // 上半的低位来自 onBlockPlacedBy 的放置朝向，种类由下半读取。
            if ((metadata & 8) != 0) {
                return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                    new String[] { "half", "placement_facing" }, new StateValue[] { StateValue.token("upper"),
                        StateValue.direction(DirectionalFamily.HORIZONTAL[metadata & 3]) }));
            }
            String[] variants = { "sunflower", "lilac", "double_grass", "double_fern", "rose", "paeonia" };
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "half", "variant" }, new StateValue[] {
                    StateValue.token("lower"), StateValue.token(variants[metadata & 7]) }));
        }
        if (name.equals("piston") || name.equals("sticky_piston")) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "extended", "facing" }, new StateValue[] {
                    StateValue.booleanValue((metadata & 8) != 0), StateValue.direction(Direction.fromCode(metadata & 7)) }));
        }
        if (name.equals("piston_head")) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(semantic(id,
                new String[] { "facing", "sticky" }, new StateValue[] {
                    StateValue.direction(Direction.fromCode(metadata & 7)), StateValue.booleanValue((metadata & 8) != 0) }));
        }
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("成对结构尚未声明持久语义: " + id);
    }

    @Override protected int semanticMetadata(BlueprintState state) {
        String name = state.getType().getPath();
        if (door(name)) return doorMetadata(state);
        if (name.equals("bed")) return bedMetadata(state);
        if (name.equals("double_plant")) return plantMetadata(state);
        if (base(name)) return pistonMetadata(state, "extended");
        if (name.equals("piston_head")) return pistonMetadata(state, "sticky");
        return -1;
    }

    private static int doorMetadata(BlueprintState state) {
        String half = token(state, "half");
        if ("upper".equals(half)) {
            String hinge = token(state, "hinge");
            return "left".equals(hinge) ? 8 : "right".equals(hinge) ? 9 : -1;
        }
        StateValue facing = property(state, "facing");
        Boolean open = bool(state, "open");
        if (!"lower".equals(half) || open == null || facing == null
            || facing.getKind() != StateValue.Kind.DIRECTION) return -1;
        int index = directionIndex(DOOR, facing.getDirection());
        return index < 0 ? -1 : index | (open.booleanValue() ? 4 : 0);
    }

    private static int bedMetadata(BlueprintState state) {
        String half = token(state, "half");
        if (!("foot".equals(half) || "head".equals(half))) return -1;
        StateValue facing = property(state, "facing");
        Boolean occupied = bool(state, "occupied");
        if (facing == null || facing.getKind() != StateValue.Kind.DIRECTION || occupied == null) return -1;
        int index = directionIndex(BED, facing.getDirection());
        return index < 0 ? -1 : index | (occupied.booleanValue() ? 4 : 0) | (half.equals("head") ? 8 : 0);
    }

    private static int plantMetadata(BlueprintState state) {
        String half = token(state, "half");
        if ("upper".equals(half)) {
            StateValue placement = property(state, "placement_facing");
            if (placement == null || placement.getKind() != StateValue.Kind.DIRECTION) return -1;
            int index = directionIndex(DirectionalFamily.HORIZONTAL, placement.getDirection());
            return index < 0 ? -1 : 8 | index;
        }
        String variant = token(state, "variant");
        String[] variants = { "sunflower", "lilac", "double_grass", "double_fern", "rose", "paeonia" };
        if (!"lower".equals(half) || variant == null) return -1;
        for (int i = 0; i < variants.length; i++) if (variants[i].equals(variant)) return i;
        return -1;
    }

    private static int pistonMetadata(BlueprintState state, String flagName) {
        StateValue facing = property(state, "facing");
        Boolean flag = bool(state, flagName);
        if (facing == null || facing.getKind() != StateValue.Kind.DIRECTION || flag == null) return -1;
        int code = facing.getDirection().getCode();
        return code < 0 || code > 5 ? -1 : code | (flag.booleanValue() ? 8 : 0);
    }

    @Override protected int map(ContentId id, int meta, OrthogonalTransform transform) {
        String name = id.getPath();
        if (!valid(name, meta)) return -1;
        if (base(name) || name.equals("piston_head")) {
            return meta & 8 | transform.transformDirection(Direction.fromCode(meta & 7)).getCode();
        }
        if (!upright(transform)) return -1;
        if (door(name)) {
            return (meta & 8) != 0 ? meta ^ (transform.determinant() < 0 ? 1 : 0)
                : meta & 4 | directionIndex(DOOR, transform.transformDirection(DOOR[meta & 3]));
        }
        if (name.equals("bed")) return meta & 12 | directionIndex(BED, transform.transformDirection(BED[meta & 3]));
        if (name.equals("double_plant")) {
            if ((meta & 8) != 0) return 8 | directionIndex(DirectionalFamily.HORIZONTAL,
                transform.transformDirection(DirectionalFamily.HORIZONTAL[meta & 3]));
            // 向日葵花盘固定朝东，metadata 不能表达旋转后的其它朝向。
            return meta == 0 && transform.transformDirection(Direction.EAST) != Direction.EAST ? -1 : meta;
        }
        return -1;
    }
    private static boolean door(String name) { return name.equals("wooden_door") || name.equals("iron_door"); }
    private static boolean base(String name) { return name.equals("piston") || name.equals("sticky_piston"); }
    private static boolean valid(String name, int meta) {
        if (door(name)) return meta <= 9;
        // BlockBed 使用 facing(0..1)、occupied(bit 2) 与 head(bit 3)，16 个 metadata 都是实际可出现的组合。
        if (name.equals("bed")) return meta >= 0 && meta <= 15;
        if (name.equals("double_plant")) return meta <= 5 || meta >= 8 && meta <= 11;
        return (base(name) || name.equals("piston_head")) && (meta & 7) < 6;
    }
    private static String name(BlueprintContent content) { return content.getState().getType().getPath(); }
    private static int metadata(BlueprintContent content) throws IOException {
        VanillaStateRule rule = ruleFor(content.getState().getType());
        if (rule == null) throw new IOException("成对结构缺少状态规则，拒绝按裸 metadata 解释: "
            + content.getState().getType());
        return rule.metadata(content.getState());
    }
    private static boolean recognized(BlueprintContent content) throws IOException {
        return !content.getState().isEmpty() && ruleFor(content.getState().getType()) != null
            && valid(name(content), metadata(content));
    }
    @Override public ContentRelations relations() { return RELATIONS; }
    private static final ContentRelations RELATIONS = new ContentRelations() {
        public RelativeOffset partner(BlueprintContent content) throws IOException { return groupPartner(content); }
        public RelativeOffset groupPartner(BlueprintContent content) throws IOException {
            if (!recognized(content)) return null;
            String name = name(content);
            int meta = metadata(content);
            if (door(name) || name.equals("double_plant")) return new RelativeOffset(0, (meta & 8) == 0 ? 1 : -1, 0);
            if (name.equals("bed")) return offset(BED[meta & 3], (meta & 8) == 0 ? 1 : -1);
            if (base(name)) return (meta & 8) == 0 ? null : offset(Direction.fromCode(meta & 7), 1);
            return offset(Direction.fromCode(meta & 7), -1);
        }
        public boolean canonicalAnchor(BlueprintContent content) throws IOException {
            return recognized(content) && !name(content).equals("piston_head") && (base(name(content)) || (metadata(content) & 8) == 0);
        }
        public boolean compatible(BlueprintContent first, BlueprintContent second) throws IOException {
            if (!recognized(first) || !recognized(second)) return false;
            String a = name(first), b = name(second);
            int x = metadata(first), y = metadata(second);
            if (door(a) || a.equals("double_plant")) return a.equals(b) && (x & 8) != (y & 8);
            if (a.equals("bed")) return b.equals(a) && (x & 8) != (y & 8) && (x & 3) == (y & 3);
            boolean firstBase = base(a);
            if (firstBase ? !b.equals("piston_head") : !a.equals("piston_head") || !base(b)) return false;
            int baseMeta = firstBase ? x : y, headMeta = firstBase ? y : x;
            String baseName = firstBase ? a : b;
            return (baseMeta & 8) != 0 && (baseMeta & 7) == (headMeta & 7)
                && ((headMeta & 8) != 0) == baseName.equals("sticky_piston");
        }
    };
    private static RelativeOffset offset(Direction direction, int sign) {
        switch (direction) {
            case DOWN: return new RelativeOffset(0, -sign, 0);
            case UP: return new RelativeOffset(0, sign, 0);
            case NORTH: return new RelativeOffset(0, 0, -sign);
            case SOUTH: return new RelativeOffset(0, 0, sign);
            case WEST: return new RelativeOffset(-sign, 0, 0);
            case EAST: return new RelativeOffset(sign, 0, 0);
            default: throw new AssertionError(direction);
        }
    }
}
