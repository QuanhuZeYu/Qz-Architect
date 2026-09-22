package club.heiqi.qz_architect.blueprint.projection;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 精确资产身份，复用规范状态属性与组件；没有任何忽略字段或通配相等分支。 */
public final class MaterialIdentity implements Comparable<MaterialIdentity> {
    private final BlueprintContent content;
    public MaterialIdentity(BlueprintContent content) {
        this.content = Objects.requireNonNull(content, "content");
        if (content.getState().isEmpty()) throw new IllegalArgumentException("Material identity cannot be empty");
    }
    public BlueprintContent getContent() { return content; }
    public byte[] encode() { return MaterialValueCodec.bytes(this); }
    public ContentId getType() { return content.getState().getType(); }
    @Override public boolean equals(Object other) {
        return other instanceof MaterialIdentity && content.equals(((MaterialIdentity) other).content);
    }
    @Override public int hashCode() { return content.hashCode(); }
    @Override public int compareTo(MaterialIdentity other) {
        byte[] left = MaterialValueCodec.bytes(this), right = MaterialValueCodec.bytes(other);
        for (int i = 0; i < Math.min(left.length, right.length); i++) {
            int order = Integer.compare(left[i] & 255, right[i] & 255);
            if (order != 0) return order;
        }
        return Integer.compare(left.length, right.length);
    }
    @Override public String toString() { return "MaterialIdentity[" + getType() + "]"; }
}
