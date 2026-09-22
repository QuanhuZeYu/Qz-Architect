package club.heiqi.qz_architect.blueprint.projection;

import java.util.Arrays;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 需求谓词与可创建样本；相等比较谓词本身，matches 才执行匹配，不改变资产相等。 */
public final class MaterialRequirement implements Comparable<MaterialRequirement> {
    private final MaterialIdentity sample;
    private final ContentId[] components;
    private final boolean exact;
    private MaterialRequirement(MaterialIdentity sample, ContentId[] components, boolean exact) {
        this.sample = Objects.requireNonNull(sample, "sample");
        this.components = Objects.requireNonNull(components, "components").clone();
        this.exact = exact;
        Arrays.sort(this.components);
        for (int i = 0; i < this.components.length; i++) {
            if (sample.getContent().getComponent(this.components[i]) == null
                || i > 0 && this.components[i].equals(this.components[i - 1])) {
                throw new IllegalArgumentException("Invalid required component");
            }
        }
    }
    public static MaterialRequirement exact(MaterialIdentity identity) {
        return new MaterialRequirement(identity, new ContentId[0], true);
    }
    /** 状态属性精确相等，仅要求所列组件相等；其余组件可自由携带。 */
    public static MaterialRequirement matching(MaterialIdentity sample, ContentId... components) {
        return new MaterialRequirement(sample, components, false);
    }
    public MaterialIdentity sample() { return sample; }
    public boolean isExact() { return exact; }
    public ContentId[] requiredComponents() { return components.clone(); }
    public boolean matches(MaterialIdentity identity) {
        if (exact) return sample.equals(identity);
        if (!sample.getContent().getState().equals(identity.getContent().getState())) return false;
        for (ContentId id : components) {
            ComponentData expected = sample.getContent().getComponent(id);
            if (!expected.equals(identity.getContent().getComponent(id))) return false;
        }
        return true;
    }
    @Override public boolean equals(Object other) {
        if (!(other instanceof MaterialRequirement)) return false;
        MaterialRequirement that = (MaterialRequirement) other;
        return exact == that.exact && sample.equals(that.sample) && Arrays.equals(components, that.components);
    }
    @Override public int hashCode() { return 31 * (31 * sample.hashCode() + Boolean.hashCode(exact)) + Arrays.hashCode(components); }
    /** 分配时优先约束更强的需求，防止宽需求先吃掉唯一能满足精确需求的资产。 */
    @Override public int compareTo(MaterialRequirement other) {
        int order = Boolean.compare(other.exact, exact);
        if (order == 0) order = Integer.compare(other.components.length, components.length);
        if (order == 0) order = sample.compareTo(other.sample);
        if (order == 0) {
            for (int i = 0; i < components.length; i++) {
                order = components[i].compareTo(other.components[i]);
                if (order != 0) break;
            }
        }
        return order;
    }
    @Override public String toString() { return "MaterialRequirement[" + sample.getType() + (exact ? ",exact" : ",matching") + "]"; }
}
