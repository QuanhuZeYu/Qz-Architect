package club.heiqi.qz_architect.blueprint.model;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Objects;

/** 一次转换的完整不可变值；状态格式只从 state 派生，cell 仍独立保存调色板和稀疏组件。 */
public final class BlueprintContent {
    private final BlueprintState state;
    private final ComponentData[] components;

    public BlueprintContent(BlueprintState state, ComponentData[] components) {
        this.state = Objects.requireNonNull(state, "state");
        this.components = canonicalComponents(components);
        if (state.isEmpty() && this.components.length != 0) {
            throw new IllegalArgumentException("Empty state cannot carry components");
        }
    }

    /** 防御复制、规范排序并拒绝重复身份；不会合并或覆盖调用方数据。 */
    public static ComponentData[] canonicalComponents(ComponentData[] components) {
        ComponentData[] result = Objects.requireNonNull(components, "components").clone();
        for (ComponentData component : result) Objects.requireNonNull(component, "component");
        Arrays.sort(result, Comparator.comparing(ComponentData::getId));
        for (int i = 1; i < result.length; i++) {
            if (result[i - 1].getId().equals(result[i].getId())) {
                throw new IllegalArgumentException("Duplicate component identity: " + result[i].getId());
            }
        }
        return result;
    }

    public BlueprintState getState() { return state; }
    public SchemaRef getSchema() { return state.getSchema(); }
    public ComponentData[] getComponents() { return components.clone(); }
    public int getComponentCount() { return components.length; }
    public ComponentData getComponentAt(int index) { return components[index]; }
    public ComponentData getComponent(ContentId id) {
        Objects.requireNonNull(id, "id");
        for (ComponentData component : components) if (component.getId().equals(id)) return component;
        return null;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof BlueprintContent)) return false;
        BlueprintContent that = (BlueprintContent) other;
        return state.equals(that.state) && Arrays.equals(components, that.components);
    }

    @Override
    public int hashCode() { return 31 * state.hashCode() + Arrays.hashCode(components); }
}
