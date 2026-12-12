package club.heiqi.qz_architect.core.content;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** 平台无关的不可变值，属性缺席表示缺省，NULL 表示明确空值，浮点保存原始位。 */
public final class SemanticValue {

    public enum Type {
        NULL,
        BOOLEAN,
        BYTE,
        SHORT,
        INT,
        LONG,
        FLOAT,
        DOUBLE,
        TEXT,
        BYTES,
        LIST,
        PROPERTIES
    }

    public final Type type;
    private final long bits;
    private final String text;
    private final byte[] bytes;
    private final List<SemanticValue> list;
    private final Map<String, SemanticValue> properties;

    private SemanticValue(Type type, long bits, String text, byte[] bytes, List<SemanticValue> list,
        Map<String, SemanticValue> properties) {
        this.type = type;
        this.bits = bits;
        this.text = text;
        this.bytes = bytes;
        this.list = list;
        this.properties = properties;
    }

    public static SemanticValue nullValue() {
        return number(Type.NULL, 0);
    }

    public static SemanticValue bool(boolean value) {
        return number(Type.BOOLEAN, value ? 1 : 0);
    }

    public static SemanticValue byteValue(byte value) {
        return number(Type.BYTE, value);
    }

    public static SemanticValue shortValue(short value) {
        return number(Type.SHORT, value);
    }

    public static SemanticValue intValue(int value) {
        return number(Type.INT, value);
    }

    public static SemanticValue longValue(long value) {
        return number(Type.LONG, value);
    }

    public static SemanticValue floatBits(int bits) {
        return number(Type.FLOAT, bits);
    }

    public static SemanticValue doubleBits(long bits) {
        return number(Type.DOUBLE, bits);
    }

    private static SemanticValue number(Type type, long bits) {
        return new SemanticValue(type, bits, null, null, null, null);
    }

    public static SemanticValue text(String value) {
        return new SemanticValue(Type.TEXT, 0, Objects.requireNonNull(value), null, null, null);
    }

    public static SemanticValue bytes(byte[] value) {
        return new SemanticValue(Type.BYTES, 0, null, value.clone(), null, null);
    }

    public static SemanticValue list(List<SemanticValue> values) {
        ArrayList<SemanticValue> copy = new ArrayList<>(values);
        for (SemanticValue value : copy) Objects.requireNonNull(value);
        return new SemanticValue(Type.LIST, 0, null, null, Collections.unmodifiableList(copy), null);
    }

    public static Property property(String name, SemanticValue value) {
        return new Property(name, value);
    }

    public static SemanticValue properties(Property... values) {
        if (values.length == 0) return emptyProperties();
        TreeMap<String, SemanticValue> copy = new TreeMap<>();
        for (Property value : values) {
            if (copy.put(value.name, value.value) != null) throw new IllegalArgumentException("重复属性：" + value.name);
        }
        return ownedProperties(copy);
    }

    /** 仅接收包内新建且已校验的属性表，交付后不得再持有可写引用。 */
    static SemanticValue ownedProperties(TreeMap<String, SemanticValue> fields) {
        if (fields.isEmpty()) return emptyProperties();
        return new SemanticValue(Type.PROPERTIES, 0, null, null, null, Collections.unmodifiableMap(fields));
    }

    // 允许共享空表；值对象仍是独立快照，扩展可据此区分新建与沿用的配置。
    private static SemanticValue emptyProperties() {
        return new SemanticValue(Type.PROPERTIES, 0, null, null, null, Collections.emptyMap());
    }

    public long bits() {
        requireNumeric();
        return bits;
    }

    private void requireNumeric() {
        if (type.ordinal() > Type.DOUBLE.ordinal()) throw new IllegalStateException("不是数值：" + type);
    }

    public String text() {
        require(Type.TEXT);
        return text;
    }

    public byte[] bytes() {
        require(Type.BYTES);
        return bytes.clone();
    }

    public List<SemanticValue> list() {
        require(Type.LIST);
        return list;
    }

    public Map<String, SemanticValue> propertyValues() {
        require(Type.PROPERTIES);
        return properties;
    }

    private void require(Type expected) {
        if (type != expected) throw new IllegalStateException("值类型：" + type + "，需要：" + expected);
    }

    /** 快照预算的保守结构估算，包含容器、属性键及子值；BYTES 按正文长度计入。 */
    public long memoryBytes() {
        long size = 80;
        if (type == Type.TEXT) return Math.addExact(size, 48L + Math.multiplyExact(text.length(), 2L));
        if (type == Type.BYTES) return Math.addExact(size, 32L + bytes.length);
        if (type == Type.LIST) {
            size = Math.addExact(size, 48L + Math.multiplyExact(list.size(), 8L));
            for (SemanticValue value : list) size = Math.addExact(size, value.memoryBytes());
        }
        if (type == Type.PROPERTIES) {
            size = Math.addExact(size, 96);
            for (Map.Entry<String, SemanticValue> property : properties.entrySet()) size = Math.addExact(
                size,
                Math.addExact(
                    128L + Math.multiplyExact(
                        property.getKey()
                            .length(),
                        2L),
                    property.getValue()
                        .memoryBytes()));
        }
        return size;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof SemanticValue)) return false;
        SemanticValue value = (SemanticValue) other;
        return type == value.type && bits == value.bits
            && Objects.equals(text, value.text)
            && Arrays.equals(bytes, value.bytes)
            && Objects.equals(list, value.list)
            && Objects.equals(properties, value.properties);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, bits, text, Arrays.hashCode(bytes), list, properties);
    }

    @Override
    public String toString() {
        switch (type) {
            case TEXT:
                return text;
            case BYTES:
                return "bytes[" + bytes.length + "]";
            case LIST:
                return list.toString();
            case PROPERTIES:
                return properties.toString();
            default:
                return type + "(" + bits + ")";
        }
    }

    public static final class Property {

        public final String name;
        public final SemanticValue value;

        private Property(String name, SemanticValue value) {
            this.name = Objects.requireNonNull(name);
            this.value = Objects.requireNonNull(value);
        }
    }
}
