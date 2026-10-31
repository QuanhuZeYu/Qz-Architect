package club.heiqi.qz_architect.core.construction;

import java.util.Objects;

import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 顺序与切片在扫描、建造停止且收尾完成后修改，强制覆盖仅适用于创造实例。 */
public final class ConstructionConfig {

    public final SpatialTransform.Axis axis;
    public final boolean reverse, chunkSlices, force, retainConnections;

    public ConstructionConfig(SpatialTransform.Axis axis, boolean reverse, boolean chunkSlices, boolean force,
        boolean retainConnections) {
        this.axis = Objects.requireNonNull(axis);
        this.reverse = reverse;
        this.chunkSlices = chunkSlices;
        this.force = force;
        this.retainConnections = retainConnections;
    }

    public static ConstructionConfig defaults() {
        return new ConstructionConfig(SpatialTransform.Axis.Y, false, false, false, false);
    }
}
