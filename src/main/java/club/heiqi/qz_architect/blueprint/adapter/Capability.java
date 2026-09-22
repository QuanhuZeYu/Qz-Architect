package club.heiqi.qz_architect.blueprint.adapter;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 带 Java 类型证明的能力身份；宿主 SPI 的类令牌只由宿主装配提供。 */
public final class Capability<T> {
    private final ContentId id;
    private final Class<T> type;

    public Capability(ContentId id, Class<T> type) {
        this.id = Objects.requireNonNull(id, "id");
        this.type = Objects.requireNonNull(type, "type");
    }

    public ContentId id() { return id; }
    public Class<T> type() { return type; }

    @Override public boolean equals(Object other) {
        return other instanceof Capability && id.equals(((Capability<?>) other).id)
            && type.equals(((Capability<?>) other).type);
    }
    @Override public int hashCode() { return 31 * id.hashCode() + type.hashCode(); }
}
