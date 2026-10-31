package club.heiqi.qz_architect.core.content;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;

/** 正式语义字段的不可变更新；来源格式解析留在输入适配器。 */
public final class SemanticFields {

    private SemanticFields() {}

    public static SemanticValue get(SemanticValue value, String key) {
        return value != null && value.type == SemanticValue.Type.PROPERTIES ? value.propertyValues()
            .get(key) : null;
    }

    public static String text(SemanticValue value, String key) {
        SemanticValue field = get(value, key);
        return field != null && field.type == SemanticValue.Type.TEXT ? field.text() : null;
    }

    public static int integer(SemanticValue value, String key, int fallback) {
        SemanticValue field = get(value, key);
        return field != null && field.type == SemanticValue.Type.INT ? (int) field.bits() : fallback;
    }

    public static boolean flag(SemanticValue value, String key) {
        SemanticValue field = get(value, key);
        return field != null && field.type == SemanticValue.Type.BOOLEAN && field.bits() != 0;
    }

    public static SemanticValue with(SemanticValue value, String key, SemanticValue field) {
        Map<String, SemanticValue> fields = new TreeMap<>();
        if (value != null && value.type == SemanticValue.Type.PROPERTIES) fields.putAll(value.propertyValues());
        fields.put(key, field);
        return value(fields);
    }

    public static SemanticValue without(SemanticValue value, String... names) {
        Map<String, SemanticValue> fields = new TreeMap<>(value.propertyValues());
        for (String name : names) fields.remove(name);
        return value(fields);
    }

    public static SemanticValue value(Map<String, SemanticValue> fields) {
        ArrayList<SemanticValue.Property> values = new ArrayList<>();
        for (Map.Entry<String, SemanticValue> field : fields.entrySet())
            values.add(SemanticValue.property(field.getKey(), field.getValue()));
        return SemanticValue.properties(values.toArray(new SemanticValue.Property[0]));
    }
}
