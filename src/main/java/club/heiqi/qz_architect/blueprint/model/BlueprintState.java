package club.heiqi.qz_architect.blueprint.model;

import java.util.Arrays;
import java.util.Objects;

/** 明确空状态或带格式身份、属性规范排序的不可变内容状态。 */
public final class BlueprintState {

    public enum Kind {
        EMPTY,
        CONTENT
    }

    private static final BlueprintState EMPTY = new BlueprintState();

    private final Kind kind;
    // 状态是内容格式的唯一真源；未来内容外壳应从状态派生，不再复制 schema。
    private final SchemaRef schema;
    private final ContentId type;
    private final ContentId[] propertyKeys;
    private final StateValue[] propertyValues;
    private final int hashCode;

    private BlueprintState() {
        kind = Kind.EMPTY;
        schema = null;
        type = null;
        propertyKeys = new ContentId[0];
        propertyValues = new StateValue[0];
        hashCode = 1;
    }

    private BlueprintState(SchemaRef schema, ContentId type, ContentId[] propertyKeys, StateValue[] propertyValues) {
        this.kind = Kind.CONTENT;
        this.schema = Objects.requireNonNull(schema, "schema");
        this.type = Objects.requireNonNull(type, "type");
        Objects.requireNonNull(propertyKeys, "propertyKeys");
        Objects.requireNonNull(propertyValues, "propertyValues");
        if (propertyKeys.length != propertyValues.length) {
            throw new IllegalArgumentException("Property key and value counts must match");
        }

        this.propertyKeys = propertyKeys.clone();
        this.propertyValues = propertyValues.clone();
        ContentId previous = null;
        for (int index = 0; index < this.propertyKeys.length; index++) {
            ContentId key = Objects.requireNonNull(this.propertyKeys[index], "property key");
            Objects.requireNonNull(this.propertyValues[index], "property value");
            if (previous != null && previous.compareTo(key) >= 0) {
                throw new IllegalArgumentException("Property keys must be strictly increasing");
            }
            previous = key;
        }

        int result = 31 + schema.hashCode();
        result = 31 * result + type.hashCode();
        result = 31 * result + Arrays.hashCode(this.propertyKeys);
        result = 31 * result + Arrays.hashCode(this.propertyValues);
        hashCode = result;
    }

    public static BlueprintState empty() {
        return EMPTY;
    }

    public static BlueprintState content(SchemaRef schema, ContentId type, ContentId[] propertyKeys, StateValue[] propertyValues) {
        return new BlueprintState(schema, type, propertyKeys, propertyValues);
    }

    public Kind getKind() {
        return kind;
    }

    public boolean isEmpty() {
        return kind == Kind.EMPTY;
    }

    public SchemaRef getSchema() {
        requireContent();
        return schema;
    }

    public ContentId getType() {
        requireContent();
        return type;
    }

    public int getPropertyCount() {
        return propertyKeys.length;
    }

    public ContentId getPropertyKey(int index) {
        return propertyKeys[index];
    }

    public StateValue getPropertyValue(int index) {
        return propertyValues[index];
    }

    public ContentId[] getPropertyKeys() {
        return propertyKeys.clone();
    }

    public StateValue[] getPropertyValues() {
        return propertyValues.clone();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof BlueprintState)) {
            return false;
        }
        BlueprintState that = (BlueprintState) other;
        return kind == that.kind
            && Objects.equals(schema, that.schema)
            && Objects.equals(type, that.type)
            && Arrays.equals(propertyKeys, that.propertyKeys)
            && Arrays.equals(propertyValues, that.propertyValues);
    }

    @Override
    public int hashCode() {
        return hashCode;
    }

    @Override
    public String toString() {
        return isEmpty() ? "EMPTY" : "CONTENT(" + type + ", schema=" + schema + ", properties=" + propertyKeys.length + ')';
    }

    private void requireContent() {
        if (kind != Kind.CONTENT) {
            throw new IllegalStateException("EmptyState has no content type");
        }
    }
}
