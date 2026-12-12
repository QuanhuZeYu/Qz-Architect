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

    private static final String[] POSITIVE = { "east", "up", "south" };
    private static final String[] NEGATIVE = { "west", "down", "north" };

    private SpatialState() {}

    public static String direction(String name, SpatialTransform transform) {
        for (int axis = 0; axis < POSITIVE.length; axis++) {
            int world;
            if (POSITIVE[axis].equals(name)) world = transform.worldAxis(axis);
            else if (NEGATIVE[axis].equals(name)) world = -transform.worldAxis(axis);
            else continue;
            return world > 0 ? POSITIVE[world - 1] : NEGATIVE[-world - 1];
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
        // 恒等姿态也要校验方向、规范化面集合与角度；只有实际变更时才复制属性。
        Map<String, SemanticValue> fields = state.propertyValues();
        TreeMap<String, SemanticValue> changed = null;
        for (Map.Entry<String, SemanticValue> field : fields.entrySet()) {
            String key = field.getKey();
            SemanticValue value = field.getValue();
            String text = value.type == SemanticValue.Type.TEXT ? value.text() : null;
            String next;
            switch (key) {
                case "facing":
                case "up":
                case "attachment":
                case "rise":
                case "tangent":
                    if (text == null) continue;
                    next = direction(text, transform);
                    break;
                case "axis":
                case "lever_axis":
                    if (text == null) continue;
                    next = axis(text, transform);
                    break;
                case "connections":
                case "caps":
                case "stem_faces":
                    if (text == null) continue;
                    next = faces(text, transform);
                    break;
                case "half":
                    if (text == null) continue;
                    String vertical = direction("up", transform);
                    if ("up".equals(vertical)) continue;
                    if (!"down".equals(vertical)) return null;
                    next = "top".equals(text) ? "bottom" : "top";
                    break;
                case "hinge":
                    // 铰链是相对直立门面的手性；两半共享直立约束，反射时同时翻转铰链与朝向。
                    if (!"up".equals(direction("up", transform))) return null;
                    double[] x = transform.direction(1, 0, 0), z = transform.direction(0, 0, 1);
                    if (x[0] * z[2] - x[2] * z[0] >= 0) continue;
                    next = "left".equals(text) ? "right" : "left";
                    break;
                case "heading_half_degrees":
                    if (value.type != SemanticValue.Type.INT || !"up".equals(direction("up", transform))) return null;
                    double radians = value.bits() * Math.PI / 360;
                    double[] vector = transform.direction(-Math.sin(radians), 0, Math.cos(radians));
                    int angle = Math.floorMod((int) Math.round(Math.atan2(-vector[0], vector[2]) * 360 / Math.PI), 720);
                    if (angle == value.bits()) continue;
                    if (changed == null) changed = new TreeMap<>(fields);
                    changed.put(key, SemanticValue.intValue(angle));
                    continue;
                default:
                    continue;
            }
            if (next == null) return null;
            if (next.equals(text)) continue;
            if (changed == null) changed = new TreeMap<>(fields);
            changed.put(key, SemanticValue.text(next));
        }
        return changed == null ? state : SemanticFields.value(changed);
    }
}
