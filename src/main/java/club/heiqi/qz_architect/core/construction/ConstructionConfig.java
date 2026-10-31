package club.heiqi.qz_architect.core.construction;

import java.util.Objects;

import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 顺序与切片在扫描、建造停止且收尾完成后修改，强制覆盖仅适用于创造实例。 */
public final class ConstructionConfig {

    public enum Tracking {
        STATIC,
        DYNAMIC
    }

    public final SpatialTransform.Axis axis;
    public final boolean reverse, chunkSlices, force, retainConnections;
    public final Tracking tracking;

    public ConstructionConfig(SpatialTransform.Axis axis, boolean reverse, boolean chunkSlices, boolean force,
        boolean retainConnections) {
        this(axis, reverse, chunkSlices, force, retainConnections, Tracking.STATIC);
    }

    public ConstructionConfig(SpatialTransform.Axis axis, boolean reverse, boolean chunkSlices, boolean force,
        boolean retainConnections, Tracking tracking) {
        this.tracking = Objects.requireNonNull(tracking);
        this.axis = Objects.requireNonNull(axis);
        this.reverse = reverse;
        this.chunkSlices = chunkSlices;
        this.force = force;
        this.retainConnections = retainConnections;
    }

    public ConstructionConfig withTracking(Tracking tracking) {
        return new ConstructionConfig(axis, reverse, chunkSlices, force, retainConnections, tracking);
    }

    public static ConstructionConfig defaults() {
        return new ConstructionConfig(SpatialTransform.Axis.Y, false, false, false, false);
    }
}
