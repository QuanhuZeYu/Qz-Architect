package club.heiqi.qz_architect.blueprint.ghost;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;

/** 一个非空蓝图状态及其纯数据局部邻域。 */
public final class GhostModelContext {

    private final GhostStateView states;
    private final BlueprintState state;
    private final long localX;
    private final long localY;
    private final long localZ;

    public GhostModelContext(
        GhostStateView states,
        BlueprintState state,
        long localX,
        long localY,
        long localZ) {
        this.states = Objects.requireNonNull(states, "states");
        this.state = Objects.requireNonNull(state, "state");
        if (state.isEmpty()) {
            throw new IllegalArgumentException("EmptyState has no ghost model");
        }
        this.localX = localX;
        this.localY = localY;
        this.localZ = localZ;
    }

    public GhostStateView getStates() {
        return states;
    }

    public BlueprintState getState() {
        return state;
    }

    public long getLocalX() {
        return localX;
    }

    public long getLocalY() {
        return localY;
    }

    public long getLocalZ() {
        return localZ;
    }
}
