package club.heiqi.qz_architect.blueprint.adapter;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;

/** 同一格式下闭区间语义版本范围。 */
public final class SchemaRange {
    private final ContentId format;
    private final int first;
    private final int last;

    public SchemaRange(ContentId format, int first, int last) {
        this.format = Objects.requireNonNull(format, "format");
        if (first < 0 || last < first) throw new IllegalArgumentException("Invalid schema version range");
        this.first = first;
        this.last = last;
    }

    public static SchemaRange exactly(SchemaRef schema) {
        return new SchemaRange(schema.getFormatId(), schema.getVersion(), schema.getVersion());
    }
    public ContentId format() { return format; }
    public int first() { return first; }
    public int last() { return last; }
    public boolean contains(SchemaRef schema) {
        return format.equals(schema.getFormatId()) && schema.getVersion() >= first && schema.getVersion() <= last;
    }
    public boolean overlaps(SchemaRange other) {
        return format.equals(other.format) && first <= other.last && other.first <= last;
    }
    @Override public String toString() { return format + "@" + first + ".." + last; }
}
