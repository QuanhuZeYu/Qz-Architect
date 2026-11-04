package club.heiqi.qz_architect.core.space;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/**
 * 共同姿态表达方向、无向轴、附着面、半部、连接面与铰链；宿主适配器负责数值编码。
 * up 是内容固有的上方；变换后的 up 编码失败时，恢复入口保留完整来源。
 * connections 是以逗号分隔并排序的面集合；heading_half_degrees 是从南向西递增的半度角。
 */
public final class SpatialState {

    private static final String[] DIRECTIONS = { "down", "up", "north", "south", "west", "east" };
    private static final int[][] VECTORS = { { 0, -1, 0 }, { 0, 1, 0 }, { 0, 0, -1 }, { 0, 0, 1 }, { -1, 0, 0 },
        { 1, 0, 0 } };

    private SpatialState() {}

    public static String direction(String name, SpatialTransform transform) {
        for (int i = 0; i < DIRECTIONS.length; i++) if (DIRECTIONS[i].equals(name)) {
            int[] v = VECTORS[i];
            double[] next = transform.direction(v[0], v[1], v[2]);
            for (int j = 0; j < VECTORS.length; j++)
                if (next[0] == VECTORS[j][0] && next[1] == VECTORS[j][1] && next[2] == VECTORS[j][2])
                    return DIRECTIONS[j];
        }
        return null;
    }

    public static String axis(String name, SpatialTransform transform) {
        String next = direction(
            "x".equals(name) ? "east" : "y".equals(name) ? "up" : "z".equals(name) ? "south" : "",
            transform);
        return next == null ? null
            : ("east".equals(next) || "west".equals(next) ? "x" : "up".equals(next) || "down".equals(next) ? "y" : "z");
    }

    public static String faces(String names, SpatialTransform transform) {
        if (names.isEmpty()) return names;
        ArrayList<String> result = new ArrayList<>();
        for (String name : names.split(",")) {
            String next = direction(name, transform);
            if (next == null) return null;
            result.add(next);
        }
        Collections.sort(result);
        return String.join(",", result);
    }

    public static String faces(String... names) {
        ArrayList<String> sorted = new ArrayList<>();
        Collections.addAll(sorted, names);
        Collections.sort(sorted);
        return String.join(",", sorted);
    }

    public static SemanticValue transform(SemanticValue state, SpatialTransform transform) {
        if (state == null || state.type != SemanticValue.Type.PROPERTIES) return null;
        TreeMap<String, SemanticValue> fields = new TreeMap<>(state.propertyValues());
        for (String key : new String[] { "facing", "up", "attachment", "rise", "tangent" }) {
            String value = SemanticFields.text(state, key);
            if (value != null) {
                String next = direction(value, transform);
                if (next == null) return null;
                fields.put(key, SemanticValue.text(next));
            }
        }
        for (String key : new String[] { "axis", "lever_axis" }) {
            String value = SemanticFields.text(state, key);
            if (value != null) {
                String next = axis(value, transform);
                if (next == null) return null;
                fields.put(key, SemanticValue.text(next));
            }
        }
        for (String key : new String[] { "connections", "caps", "stem_faces" }) {
            String value = SemanticFields.text(state, key);
            if (value != null) {
                String next = faces(value, transform);
                if (next == null) return null;
                fields.put(key, SemanticValue.text(next));
            }
        }
        String half = SemanticFields.text(state, "half");
        if (half != null) {
            String vertical = direction("up", transform);
            if (!"up".equals(vertical) && !"down".equals(vertical)) return null;
            if ("down".equals(vertical)) fields.put("half", SemanticValue.text("top".equals(half) ? "bottom" : "top"));
        }
        if (fields.containsKey("hinge")) {
            // 铰链是相对直立门面的手性；两半共享直立约束，反射时同时翻转铰链与朝向。
            if (!"up".equals(direction("up", transform))) return null;
            double[] x = transform.direction(1, 0, 0), z = transform.direction(0, 0, 1);
            if (x[0] * z[2] - x[2] * z[0] < 0) fields.put(
                "hinge",
                SemanticValue.text("left".equals(SemanticFields.text(state, "hinge")) ? "right" : "left"));
        }
        SemanticValue heading = fields.get("heading_half_degrees");
        if (heading != null) {
            if (heading.type != SemanticValue.Type.INT || !"up".equals(direction("up", transform))) return null;
            double radians = heading.bits() * Math.PI / 360;
            double[] vector = transform.direction(-Math.sin(radians), 0, Math.cos(radians));
            int angle = Math.floorMod((int) Math.round(Math.atan2(-vector[0], vector[2]) * 360 / Math.PI), 720);
            fields.put("heading_half_degrees", SemanticValue.intValue(angle));
        }
        ArrayList<SemanticValue.Property> result = new ArrayList<>();
        for (Map.Entry<String, SemanticValue> field : fields.entrySet())
            result.add(SemanticValue.property(field.getKey(), field.getValue()));
        return SemanticValue.properties(result.toArray(new SemanticValue.Property[0]));
    }
}
