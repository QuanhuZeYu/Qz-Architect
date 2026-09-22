package club.heiqi.qz_architect.blueprint.model;

import java.util.Objects;

/** 不可变的内容格式身份与非负语义版本；不承载宿主对象或编解码器。 */
public final class SchemaRef {

    private final ContentId formatId;
    private final int version;

    public SchemaRef(ContentId formatId, int version) {
        this.formatId = Objects.requireNonNull(formatId, "formatId");
        if (version < 0) {
            throw new IllegalArgumentException("Schema version must be non-negative");
        }
        this.version = version;
    }

    public ContentId getFormatId() {
        return formatId;
    }

    public int getVersion() {
        return version;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof SchemaRef)) return false;
        SchemaRef that = (SchemaRef) other;
        return version == that.version && formatId.equals(that.formatId);
    }

    @Override
    public int hashCode() {
        return 31 * formatId.hashCode() + version;
    }

    @Override
    public String toString() {
        return formatId + "@" + version;
    }
}
