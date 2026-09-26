package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;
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
        // 原版上半低位会写入放置者 yaw，但读回/渲染并不用它；保留原值，不虚构方向。
        // 向日葵花盘固定朝东，metadata 不能表达旋转后的其它朝向。
        if (name.equals("double_plant")) return meta == 0 && transform.transformDirection(Direction.EAST) != Direction.EAST ? -1 : meta;
        return -1;
    }
    private static boolean door(String name) { return name.equals("wooden_door") || name.equals("iron_door"); }
    private static boolean base(String name) { return name.equals("piston") || name.equals("sticky_piston"); }
    private static boolean valid(String name, int meta) {
        if (door(name)) return meta <= 9;
        if (name.equals("bed")) return meta < 4 || meta >= 8;
        if (name.equals("double_plant")) return meta <= 5 || meta >= 8 && meta <= 11;
        return (base(name) || name.equals("piston_head")) && (meta & 7) < 6;
    }
    private static String name(BlueprintContent content) { return content.getState().getType().getPath(); }
    private static int metadata(BlueprintContent content) throws IOException { return VanillaBlockStateEncoding.metadata(content.getState()); }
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
