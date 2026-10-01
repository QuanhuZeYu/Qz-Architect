package club.heiqi.qz_architect.integration.minecraft;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 单格已保存观察；不暴露 World 或可变 TileEntity，贡献者只能解释同一份状态与组件。 */
public final class MinecraftContentObservation {
    private final ContentId id;
    private final ResolvedBlockState state;
    private final ComponentData[] components;
    private final int x, y, z;

    public MinecraftContentObservation(ContentId id, ResolvedBlockState state, ComponentData[] components,
        int x, int y, int z) {
        this.id = Objects.requireNonNull(id, "id");
        this.state = Objects.requireNonNull(state, "state");
        this.components = Objects.requireNonNull(components, "components").clone();
        for (ComponentData component : this.components) Objects.requireNonNull(component, "component");
        this.x = x; this.y = y; this.z = z;
    }
    public ContentId id() { return id; }
    public ResolvedBlockState state() { return state; }
    public ComponentData[] components() { return components.clone(); }
    public int x() { return x; }
    public int y() { return y; }
    public int z() { return z; }
}
