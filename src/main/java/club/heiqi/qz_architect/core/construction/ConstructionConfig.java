package club.heiqi.qz_architect.core.construction;

import java.util.Objects;

import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 顺序与切片在扫描、建造停止且收尾完成后修改，强制覆盖仅适用于创造实例。 */
public final class ConstructionConfig {

    public enum Tracking {
        STATIC,
        DYNAMIC
    }

    /** 新建目标可选的初装内容；配置和现场实物各沿所属职责保留。 */
    public static final class InitialContents {
        public final boolean inventory, fluids, energy;

        public InitialContents(boolean inventory, boolean fluids, boolean energy) {
            this.inventory = inventory;
            this.fluids = fluids;
            this.energy = energy;
        }

        /** 三个位固定对应库存、流体和能源，作为缓存用途身份。 */
        public int key() { return (inventory ? 1 : 0) | (fluids ? 2 : 0) | (energy ? 4 : 0); }

        @Override public boolean equals(Object other) {
            return other instanceof InitialContents && key() == ((InitialContents) other).key();
        }

        @Override public int hashCode() { return key(); }

        public static InitialContents defaults() { return new InitialContents(false, false, false); }
    }

    public final SpatialTransform.Axis axis;
    public final boolean reverse, chunkSlices, force, retainConnections;
    public final Tracking tracking;
    public final InitialContents initialContents;

    public ConstructionConfig(SpatialTransform.Axis axis, boolean reverse, boolean chunkSlices, boolean force,
        boolean retainConnections) {
        this(axis, reverse, chunkSlices, force, retainConnections, Tracking.STATIC);
    }

    public ConstructionConfig(SpatialTransform.Axis axis, boolean reverse, boolean chunkSlices, boolean force,
        boolean retainConnections, Tracking tracking) {
        this(axis, reverse, chunkSlices, force, retainConnections, tracking, InitialContents.defaults());
    }

    public ConstructionConfig(SpatialTransform.Axis axis, boolean reverse, boolean chunkSlices, boolean force,
        boolean retainConnections, Tracking tracking, InitialContents initialContents) {
        this.initialContents = Objects.requireNonNull(initialContents);
        this.tracking = Objects.requireNonNull(tracking);
        this.axis = Objects.requireNonNull(axis);
        this.reverse = reverse;
        this.chunkSlices = chunkSlices;
        this.force = force;
        this.retainConnections = retainConnections;
    }

    public ConstructionConfig withOrder(SpatialTransform.Axis axis, boolean reverse) {
        return new ConstructionConfig(axis, reverse, chunkSlices, force, retainConnections, tracking, initialContents);
    }

    public ConstructionConfig withTracking(Tracking tracking) {
        return new ConstructionConfig(axis, reverse, chunkSlices, force, retainConnections, tracking, initialContents);
    }

    /** 只投影蓝图中已验证的内部连接，不沿用原世界的频道地址。 */
    public ConstructionConfig withConnections(boolean enabled) {
        return new ConstructionConfig(axis, reverse, chunkSlices, force, enabled, tracking, initialContents);
    }

    public ConstructionConfig withInitialContents(InitialContents initialContents) {
        return new ConstructionConfig(axis, reverse, chunkSlices, force, retainConnections, tracking, initialContents);
    }

    public static ConstructionConfig defaults() {
        return new ConstructionConfig(SpatialTransform.Axis.Y, false, false, false, false);
    }
}
