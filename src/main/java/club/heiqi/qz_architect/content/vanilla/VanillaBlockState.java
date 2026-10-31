package club.heiqi.qz_architect.content.vanilla;

import java.util.Map;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 原版共同状态及其空间语义。变换输出正式属性；宿主数值编码由各版本适配器解释。 */
public final class VanillaBlockState {

    public enum Kind {
        FULL,
        STAIRS,
        CHEST,
        BED
    }

    public enum Facing {

        NORTH("north", 0, -1),
        SOUTH("south", 0, 1),
        WEST("west", -1, 0),
        EAST("east", 1, 0);

        private static final Facing[] ALL = values();
        public final String value;
        public final int x, z;

        Facing(String value, int x, int z) {
            this.value = value;
            this.x = x;
            this.z = z;
        }

        public static Facing read(String value) {
            for (Facing facing : ALL) if (facing.value.equals(value)) return facing;
            return null;
        }

        Facing transform(SpatialTransform transform) {
            double[] direction = transform.direction(x, 0, z);
            if (direction[1] != 0) return null;
            for (Facing facing : ALL) if (direction[0] == facing.x && direction[2] == facing.z) return facing;
            return null;
        }
    }

    private VanillaBlockState() {}

    public static Kind kind(String identity) {
        for (String full : VanillaContracts.FULL_BLOCKS) if (full.equals(identity)) return Kind.FULL;
        for (String stairs : VanillaContracts.STAIRS) if (stairs.equals(identity)) return Kind.STAIRS;
        if (VanillaContracts.CHEST.equals(identity) || "minecraft:trapped_chest".equals(identity)) return Kind.CHEST;
        return VanillaContracts.BED.equals(identity) ? Kind.BED : null;
    }

    public static String text(SemanticValue state, String key) {
        if (state == null || state.type != SemanticValue.Type.PROPERTIES) return null;
        SemanticValue value = state.propertyValues()
            .get(key);
        return value != null && value.type == SemanticValue.Type.TEXT ? value.text() : null;
    }

    public static String text(ContentRecord record, String key) {
        return record == null ? null : text(record.value, key);
    }

    /** 按完整字段及类型校验状态；occupied=true 是有效来源事实。 */
    public static boolean valid(String identity, SemanticValue state) {
        Kind kind = kind(identity);
        if (kind == null || state == null || state.type != SemanticValue.Type.PROPERTIES) return false;
        Map<String, SemanticValue> fields = state.propertyValues();
        if (kind == Kind.FULL) return fields.isEmpty();
        if (Facing.read(text(state, "facing")) == null) return false;
        if (kind == Kind.CHEST) return fields.size() == 1;
        if (kind == Kind.STAIRS)
            return fields.size() == 2 && ("top".equals(text(state, "half")) || "bottom".equals(text(state, "half")));
        SemanticValue occupied = fields.get("occupied");
        String role = text(state, "role");
        return fields.size() == 3 && occupied != null
            && occupied.type == SemanticValue.Type.BOOLEAN
            && (VanillaContracts.HEAD.equals(role) || VanillaContracts.FOOT.equals(role));
    }

    public static SemanticValue transform(ContentRecord record, SpatialTransform transform) {
        if (record == null || !ContentRecord.ENTRY.equals(record.ref.partition)) return null;
        return transform(record.contract, record.value, transform);
    }

    /** 姿态表达失败时返回 null，调用者据此保留 unsupported 结果。 */
    public static SemanticValue transform(String identity, SemanticValue state, SpatialTransform transform) {
        if (!valid(identity, state)) return null;
        Kind kind = kind(identity);
        if (kind == Kind.FULL) return state;
        Facing facing = Facing.read(text(state, "facing"))
            .transform(transform);
        double[] up = transform.direction(0, 1, 0);
        if (facing == null || up[0] != 0 || up[2] != 0) return null;
        if (kind != Kind.STAIRS && up[1] != 1) return null;
        if (transform.isTranslation()) return state;
        if (kind == Kind.CHEST)
            return SemanticValue.properties(SemanticValue.property("facing", SemanticValue.text(facing.value)));
        if (kind == Kind.STAIRS) {
            boolean top = "top".equals(text(state, "half"));
            if (up[1] < 0) top = !top;
            return SemanticValue.properties(
                SemanticValue.property("facing", SemanticValue.text(facing.value)),
                SemanticValue.property("half", SemanticValue.text(top ? "top" : "bottom")));
        }
        return SemanticValue.properties(
            SemanticValue.property("facing", SemanticValue.text(facing.value)),
            SemanticValue.property(
                "role",
                state.propertyValues()
                    .get("role")),
            SemanticValue.property(
                "occupied",
                state.propertyValues()
                    .get("occupied")));
    }
}
