package club.heiqi.qz_architect.core.content;

import java.util.Map;
import java.util.Objects;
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
        TreeMap<String, SemanticValue> fields = new TreeMap<>();
        if (value != null && value.type == SemanticValue.Type.PROPERTIES) fields.putAll(value.propertyValues());
        fields.put(key, Objects.requireNonNull(field));
        return SemanticValue.ownedProperties(fields);
    }

    public static SemanticValue without(SemanticValue value, String... names) {
        TreeMap<String, SemanticValue> fields = new TreeMap<>(value.propertyValues());
        for (String name : names) fields.remove(name);
        return SemanticValue.ownedProperties(fields);
    }

    public static SemanticValue value(Map<String, SemanticValue> fields) {
        TreeMap<String, SemanticValue> copy = new TreeMap<>();
        for (Map.Entry<String, SemanticValue> field : fields.entrySet()) {
            String name = Objects.requireNonNull(field.getKey());
            if (copy.put(name, Objects.requireNonNull(field.getValue())) != null)
                throw new IllegalArgumentException("重复属性：" + name);
        }
        return SemanticValue.ownedProperties(copy);
    }
}
