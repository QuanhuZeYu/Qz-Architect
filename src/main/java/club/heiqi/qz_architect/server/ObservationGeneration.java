package club.heiqi.qz_architect.server;

import java.util.Objects;

import club.heiqi.qz_architect.network.ConnectionEpoch;

/** 持久观察事实的代；任何一段旧代事实都不能覆盖新代读数。 */
public final class ObservationGeneration implements Comparable<ObservationGeneration> {
    private final long targetGeneration;
    private final long ruleGeneration;
    private final long observationGeneration;
    private final ConnectionEpoch connectionEpoch;
    private final long chunkEpoch;
    private final long batch;

    public ObservationGeneration(long targetGeneration, long ruleGeneration, long observationGeneration,
        ConnectionEpoch connectionEpoch, long chunkEpoch, long batch) {
        if (targetGeneration <= 0L || ruleGeneration <= 0L || observationGeneration <= 0L
            || chunkEpoch < 0L || batch <= 0L) throw new IllegalArgumentException("观察代字段越界");
        this.targetGeneration = targetGeneration;
        this.ruleGeneration = ruleGeneration;
        this.observationGeneration = observationGeneration;
        this.connectionEpoch = Objects.requireNonNull(connectionEpoch, "connectionEpoch");
        this.chunkEpoch = chunkEpoch;
        this.batch = batch;
    }

    public static ObservationGeneration initial() {
        return new ObservationGeneration(1L, 1L, 1L, ConnectionEpoch.of(1L), 0L, 1L);
    }
    public static ObservationGeneration initial(long targetGeneration, long ruleGeneration, ConnectionEpoch connectionEpoch) {
        return new ObservationGeneration(targetGeneration, ruleGeneration, 1L, connectionEpoch, 0L, 1L);
    }
    public long targetGeneration() { return targetGeneration; }
    public long getTargetGeneration() { return targetGeneration; }
    public long ruleGeneration() { return ruleGeneration; }
    public long getRuleGeneration() { return ruleGeneration; }
    public long observationGeneration() { return observationGeneration; }
    public long getObservationGeneration() { return observationGeneration; }
    public ConnectionEpoch connectionEpoch() { return connectionEpoch; }
    public ConnectionEpoch getConnectionEpoch() { return connectionEpoch; }
    public long chunkEpoch() { return chunkEpoch; }
    public long getChunkEpoch() { return chunkEpoch; }
    public long batch() { return batch; }
    public long getBatch() { return batch; }

    public ObservationGeneration nextObservation() {
        return new ObservationGeneration(targetGeneration, ruleGeneration, increment(observationGeneration),
            connectionEpoch, chunkEpoch, increment(batch));
    }
    public ObservationGeneration nextTarget() {
        return new ObservationGeneration(increment(targetGeneration), ruleGeneration, increment(observationGeneration),
            connectionEpoch, increment(chunkEpoch), increment(batch));
    }
    public ObservationGeneration nextRules() {
        return nextRules(ruleGeneration + 1L);
    }

    /**
     * 规则代变化：把规则代对齐到内容快照的实际修订号，而不是简单 +1。
     *
     * <p>观察面比较的是 {@code rules.snapshot().revision()}；若一次修订号跳到 7 而规则代只 +1，
     * 客户端与服务端就永远对不上同一份解释。水位只前进不回退：修订号不大于当前规则代时取当前 +1。</p>
     */
    public ObservationGeneration nextRules(long ruleRevision) {
        long nextRule = Math.max(increment(ruleGeneration), Math.max(1L, ruleRevision));
        return new ObservationGeneration(targetGeneration, nextRule, increment(observationGeneration),
            connectionEpoch, increment(chunkEpoch), increment(batch));
    }
    public ObservationGeneration nextConnection(ConnectionEpoch next) {
        return new ObservationGeneration(targetGeneration, ruleGeneration, increment(observationGeneration),
            Objects.requireNonNull(next, "next"), increment(chunkEpoch), increment(batch));
    }
    public ObservationGeneration nextChunk() {
        return new ObservationGeneration(targetGeneration, ruleGeneration, increment(observationGeneration),
            connectionEpoch, increment(chunkEpoch), increment(batch));
    }

    /** 读数只能接受同一目标/规则/连接/chunk 代，并且不能比当前观察代更旧。 */
    public boolean accepts(ObservationGeneration response) {
        return response != null && targetGeneration == response.targetGeneration
            && ruleGeneration == response.ruleGeneration && connectionEpoch.equals(response.connectionEpoch)
            && chunkEpoch == response.chunkEpoch && response.observationGeneration >= observationGeneration;
    }

    @Override public int compareTo(ObservationGeneration other) {
        int result = Long.compare(observationGeneration, other.observationGeneration);
        if (result != 0) return result;
        return Long.compare(batch, other.batch);
    }
    @Override public boolean equals(Object other) {
        if (!(other instanceof ObservationGeneration)) return false;
        ObservationGeneration that = (ObservationGeneration) other;
        return targetGeneration == that.targetGeneration && ruleGeneration == that.ruleGeneration
            && observationGeneration == that.observationGeneration && connectionEpoch.equals(that.connectionEpoch)
            && chunkEpoch == that.chunkEpoch && batch == that.batch;
    }
    @Override public int hashCode() {
        int result = Long.valueOf(targetGeneration).hashCode();
        result = 31 * result + Long.valueOf(ruleGeneration).hashCode();
        result = 31 * result + Long.valueOf(observationGeneration).hashCode();
        result = 31 * result + connectionEpoch.hashCode();
        result = 31 * result + Long.valueOf(chunkEpoch).hashCode();
        return 31 * result + Long.valueOf(batch).hashCode();
    }
    @Override public String toString() {
        return "ObservationGeneration(" + targetGeneration + "," + ruleGeneration + ","
            + observationGeneration + "," + connectionEpoch.value() + "," + chunkEpoch + "," + batch + ")";
    }
    private static long increment(long value) {
        if (value == Long.MAX_VALUE) throw new IllegalStateException("观察代溢出");
        return value + 1L;
    }
}
