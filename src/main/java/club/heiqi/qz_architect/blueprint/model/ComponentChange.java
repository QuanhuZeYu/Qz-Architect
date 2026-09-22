package club.heiqi.qz_architect.blueprint.model;

import java.util.Objects;

/** 明确的组件效果指令；KEEP 通过不调用表达，缺失数据绝不是 REMOVE。 */
public final class ComponentChange {
    public enum Kind { REMOVE, REPLACE }
    private final Kind kind;
    private final ContentId id;
    private final ComponentData replacement;

    private ComponentChange(Kind kind, ContentId id, ComponentData replacement) {
        this.kind = kind;
        this.id = Objects.requireNonNull(id, "id");
        this.replacement = replacement;
    }

    public static ComponentChange remove(ContentId id) { return new ComponentChange(Kind.REMOVE, id, null); }
    public static ComponentChange replace(ComponentData data) {
        Objects.requireNonNull(data, "data");
        return new ComponentChange(Kind.REPLACE, data.getId(), data);
    }
    public Kind getKind() { return kind; }
    public ContentId getId() { return id; }
    public ComponentData getReplacement() {
        if (kind != Kind.REPLACE) throw new IllegalStateException("REMOVE has no replacement");
        return replacement;
    }
}
