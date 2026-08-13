package club.heiqi.qz_architect.blueprint.model;

import java.util.Arrays;
import java.util.Objects;

/** Empty space or a typed, canonically ordered content state. */
public final class BlueprintState {

    public enum Kind {
        EMPTY,
        CONTENT
    }

    private static final BlueprintState EMPTY = new BlueprintState();

    private final Kind kind;
    private final ContentId type;
    private final ContentId[] propertyKeys;
    private final StateValue[] propertyValues;
    private final int hashCode;

    private BlueprintState() {
        kind = Kind.EMPTY;
        type = null;
        propertyKeys = new ContentId[0];
        propertyValues = new StateValue[0];
        hashCode = 1;
    }

    private BlueprintState(ContentId type, ContentId[] propertyKeys, StateValue[] propertyValues) {
        this.kind = Kind.CONTENT;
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

        int result = 31 + type.hashCode();
        result = 31 * result + Arrays.hashCode(this.propertyKeys);
        result = 31 * result + Arrays.hashCode(this.propertyValues);
        hashCode = result;
    }

    public static BlueprintState empty() {
        return EMPTY;
    }

    public static BlueprintState content(ContentId type, ContentId[] propertyKeys, StateValue[] propertyValues) {
        return new BlueprintState(type, propertyKeys, propertyValues);
    }

    public Kind getKind() {
        return kind;
    }

    public boolean isEmpty() {
        return kind == Kind.EMPTY;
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
        return isEmpty() ? "EMPTY" : "CONTENT(" + type + ", properties=" + propertyKeys.length + ')';
    }

    private void requireContent() {
        if (kind != Kind.CONTENT) {
            throw new IllegalStateException("EmptyState has no content type");
        }
    }
}
