package club.heiqi.qz_architect.network;

import java.util.Objects;

/** 投影订阅：一次授权的生命周期载体；失效后不得再接受任何回包。 */
public final class ProjectionSubscription {
    public enum InvalidationReason { RULE_GENERATION, DIMENSION, PERMISSION, RECONNECT, POLICY }

    private final long projectionId;
    private final int dimension;
    private final ConnectionEpoch epoch;
    private boolean active = true;
    private InvalidationReason reason;

    private ProjectionSubscription(long projectionId, int dimension, ConnectionEpoch epoch) {
        this.projectionId = projectionId;
        this.dimension = dimension;
        this.epoch = Objects.requireNonNull(epoch, "epoch");
    }

    public static ProjectionSubscription active(long projectionId, int dimension, ConnectionEpoch epoch) {
        return new ProjectionSubscription(projectionId, dimension, epoch);
    }

    public long projectionId() { return projectionId; }
    public int dimension() { return dimension; }
    public ConnectionEpoch epoch() { return epoch; }
    public boolean isActive() { return active; }
    public InvalidationReason invalidationReason() { return reason; }

    /** 首个失效原因即终局；后续失效不得改写原因，也不得复活订阅。 */
    public void invalidate(InvalidationReason reason) {
        Objects.requireNonNull(reason, "reason");
        if (!active) return;
        active = false;
        this.reason = reason;
    }

    /** 失效订阅不接受任何回包；未失效时仍受连接代约束。 */
    public boolean accepts(ConnectionEpoch responseEpoch) {
        return active && epoch.accepts(responseEpoch);
    }
}
