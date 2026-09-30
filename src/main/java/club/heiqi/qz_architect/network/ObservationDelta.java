package club.heiqi.qz_architect.network;

import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 客户端消费的逐格观察增量。
 *
 * <p>它只承载服务端已经确认的状态位，不读取客户端世界，也不推断库存或组件状态。
 * 传输层可将已解码的增量适配到此值对象；没有增量时目标保持 {@link TargetRenderState#UNOBSERVED}。</p>
 */
public final class ObservationDelta {

    /** 单份授权 readout 的硬性位置限额；生产者按订阅游标轮转，不传整个大投影。 */
    public static final int MAX_STATES = 256;

    public static final class CellState {
        private final int index;
        private final TargetRenderState state;

        private CellState(int index, TargetRenderState state) {
            if (index < 0) {
                throw new IllegalArgumentException("Observation cell index must not be negative");
            }
            this.index = index;
            this.state = Objects.requireNonNull(state, "state");
        }

        public int getIndex() { return index; }
        public int index() { return index; }
        public TargetRenderState getState() { return state; }
        public TargetRenderState state() { return state; }
    }

    private final long projectionId;
    private final long targetGeneration;
    private final long ruleGeneration;
    private final long observationGeneration;
    private final long connectionEpoch;
    private final long chunkEpoch;
    private final long batch;
    private final long invalidationSequence;
    private final boolean complete;
    private final Map<Integer, CellState> states;

    private ObservationDelta(Builder builder) {
        if (builder.projectionId <= 0L) {
            throw new IllegalArgumentException("Observation projection id must be positive");
        }
        if (builder.targetGeneration < 0L || builder.ruleGeneration < 0L
            || builder.observationGeneration < 0L || builder.connectionEpoch < 0L
            || builder.chunkEpoch < 0L || builder.batch < 0L) {
            throw new IllegalArgumentException("Observation generations must not be negative");
        }
        projectionId = builder.projectionId;
        targetGeneration = builder.targetGeneration;
        ruleGeneration = builder.ruleGeneration;
        observationGeneration = builder.observationGeneration;
        connectionEpoch = builder.connectionEpoch;
        chunkEpoch = builder.chunkEpoch;
        batch = builder.batch;
        invalidationSequence = builder.invalidationSequence;
        complete = builder.complete;
        states = Collections.unmodifiableMap(new LinkedHashMap<Integer, CellState>(builder.states));
    }

    public static Builder builder(long projectionId) { return new Builder(projectionId); }

    public boolean matches(BlueprintPlacementProtocol.ProjectionReadout.ObservationSummary summary) {
        return summary.isPresent() && targetGeneration == summary.getTargetGeneration()
            && ruleGeneration == summary.getRuleGeneration() && observationGeneration == summary.getObservationGeneration()
            && connectionEpoch == summary.getConnectionEpoch() && chunkEpoch == summary.getChunkEpoch()
            && batch == summary.getBatch();
    }

    public long getProjectionId() { return projectionId; }
    public long getTargetGeneration() { return targetGeneration; }
    public long getRuleGeneration() { return ruleGeneration; }
    public long getObservationGeneration() { return observationGeneration; }
    public long getConnectionEpoch() { return connectionEpoch; }
    public long getChunkEpoch() { return chunkEpoch; }
    public long getBatch() { return batch; }
    public long getInvalidationSequence() { return invalidationSequence; }
    public boolean isComplete() { return complete; }
    public Map<Integer, CellState> getStates() { return states; }
    public boolean hasGeneration() {
        return targetGeneration != 0L || ruleGeneration != 0L || observationGeneration != 0L
            || connectionEpoch != 0L || chunkEpoch != 0L || batch != 0L;
    }

    public static final class Builder {
        private final long projectionId;
        private long targetGeneration;
        private long ruleGeneration;
        private long observationGeneration;
        private long connectionEpoch;
        private long chunkEpoch;
        private long batch;
        private long invalidationSequence = -1L;
        private boolean complete;
        private final Map<Integer, CellState> states = new LinkedHashMap<Integer, CellState>();

        private Builder(long projectionId) { this.projectionId = projectionId; }
        public Builder generation(long targetGeneration, long ruleGeneration, long observationGeneration,
            long connectionEpoch, long chunkEpoch, long batch) {
            this.targetGeneration = targetGeneration;
            this.ruleGeneration = ruleGeneration;
            this.observationGeneration = observationGeneration;
            this.connectionEpoch = connectionEpoch;
            this.chunkEpoch = chunkEpoch;
            this.batch = batch;
            return this;
        }
        public Builder state(int index, TargetRenderState state) {
            if (!states.containsKey(index) && states.size() >= MAX_STATES) {
                throw new IllegalArgumentException("逐格观察页超过协议限额");
            }
            if (index < 0) { throw new IllegalArgumentException("Observation cell index must not be negative"); }
            states.put(index, new CellState(index, state));
            return this;
        }
        public Builder invalidationSequence(long sequence) {
            if (sequence < 0L) { throw new IllegalArgumentException("失效序列不得为负"); }
            invalidationSequence = sequence;
            return this;
        }
        public Builder complete(boolean complete) { this.complete = complete; return this; }
        public ObservationDelta build() { return new ObservationDelta(this); }
    }
}
