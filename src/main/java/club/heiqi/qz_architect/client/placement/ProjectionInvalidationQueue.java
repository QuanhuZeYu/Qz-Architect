package club.heiqi.qz_architect.client.placement;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;

import club.heiqi.qz_architect.server.ObservationInvalidation;

/** 有界、按投影与位置合并的客户端观察失效队列。 */
public final class ProjectionInvalidationQueue {

    private static final int DEFAULT_CAPACITY = 512;
    private final int capacity;
    private final Queue<Key> order = new ArrayDeque<Key>();
    private final Map<Key, ObservationInvalidation> entries = new HashMap<Key, ObservationInvalidation>();
    private final Map<Key, Long> latestSequences = new LinkedHashMap<Key, Long>();
    private final Map<Long, ObservationInvalidation> overflowedProjectionSequences = new HashMap<Long, ObservationInvalidation>();
    private boolean released;

    public ProjectionInvalidationQueue() { this(DEFAULT_CAPACITY); }

    public ProjectionInvalidationQueue(int capacity) {
        if (capacity < 1) { throw new IllegalArgumentException("Invalidation queue capacity must be positive"); }
        this.capacity = capacity;
    }

    /** @return 是否采纳了事件；旧序号和队列满时不扩大缓存。 */
    public boolean enqueue(ObservationInvalidation invalidation) {
        if (released || invalidation == null) { return false; }
        Key key = new Key(invalidation);
        ObservationInvalidation previous = entries.get(key);
        Long latest = latestSequences.get(key);
        if (previous != null && previous.getSequence() >= invalidation.getSequence()
            || latest != null && latest.longValue() >= invalidation.getSequence()) { return false; }
        if (previous == null && entries.size() >= capacity) {
            Long projectionId = Long.valueOf(invalidation.getProjectionId());
            ObservationInvalidation previousOverflow = overflowedProjectionSequences.get(projectionId);
            if (previousOverflow == null || previousOverflow.getConnectionEpoch() != invalidation.getConnectionEpoch()
                || previousOverflow.getSequence() < invalidation.getSequence()) {
                overflowedProjectionSequences.put(projectionId, invalidation);
            }
            rememberSequence(key, invalidation.getSequence());
            return false;
        }
        if (previous == null) { order.add(key); }
        entries.put(key, invalidation);
        rememberSequence(key, invalidation.getSequence());
        return true;
    }

    private void rememberSequence(Key key, long sequence) {
        latestSequences.remove(key);
        latestSequences.put(key, Long.valueOf(sequence));
        if (latestSequences.size() > capacity) { latestSequences.remove(latestSequences.keySet().iterator().next()); }
    }

    public void removeProjection(long projectionId) {
        entries.keySet().removeIf(key -> key.projectionId == projectionId);
        order.removeIf(key -> key.projectionId == projectionId);
        latestSequences.keySet().removeIf(key -> key.projectionId == projectionId);
        overflowedProjectionSequences.remove(Long.valueOf(projectionId));
    }

    public ObservationInvalidation poll() {
        while (!order.isEmpty()) {
            Key key = order.remove();
            ObservationInvalidation value = entries.remove(key);
            if (value != null) { return value; }
        }
        return null;
    }

    public List<ObservationInvalidation> drain(int limit) {
        if (limit < 0) { throw new IllegalArgumentException("Drain limit must not be negative"); }
        List<ObservationInvalidation> drained = new ArrayList<ObservationInvalidation>();
        while (drained.size() < limit) {
            ObservationInvalidation value = poll();
            if (value == null) { break; }
            drained.add(value);
        }
        return drained;
    }

    public Map<Long, ObservationInvalidation> drainOverflowedInvalidations() {
        Map<Long, ObservationInvalidation> sequences = new HashMap<Long, ObservationInvalidation>(overflowedProjectionSequences);
        overflowedProjectionSequences.clear();
        return sequences;
    }

    public int size() { return entries.size(); }
    public boolean isEmpty() { return entries.isEmpty(); }
    public boolean isReleased() { return released; }

    public void clear() {
        entries.clear();
        order.clear();
        latestSequences.clear();
        overflowedProjectionSequences.clear();
    }

    /** 丢弃旧连接的待处理事件，但保留服务端单调序列的已消费高水位。 */
    public void reset() {
        released = false;
        entries.clear();
        order.clear();
        overflowedProjectionSequences.clear();
    }

    public void release() {
        released = true;
        clear();
    }

    private static final class Key {
        private final long projectionId;
        private final long connectionEpoch;
        private final Object location;
        private Key(ObservationInvalidation invalidation) {
            projectionId = invalidation.getProjectionId();
            connectionEpoch = invalidation.getConnectionEpoch();
            location = invalidation.coalescingKey();
        }
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key)) { return false; }
            Key that = (Key) other;
            return projectionId == that.projectionId && connectionEpoch == that.connectionEpoch && location.equals(that.location);
        }
        @Override public int hashCode() {
            int result = (int) (projectionId ^ (projectionId >>> 32));
            result = 31 * result + (int) (connectionEpoch ^ (connectionEpoch >>> 32));
            return 31 * result + location.hashCode();
        }
    }
}
