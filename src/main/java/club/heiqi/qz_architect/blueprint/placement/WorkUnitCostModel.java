package club.heiqi.qz_architect.blueprint.placement;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/** WorkUnit 成本的有界滑动估计；只影响准入和切分，不改变动作顺序。 */
public final class WorkUnitCostModel {
    private final long conservativeDefault;
    private final int historyLimit;
    private final Map<String, Deque<Long>> history = new HashMap<String, Deque<Long>>();

    public WorkUnitCostModel(long conservativeDefault, int historyLimit) {
        if (conservativeDefault < 0L) throw new IllegalArgumentException("Negative default cost");
        if (historyLimit <= 0) throw new IllegalArgumentException("History limit must be positive");
        this.conservativeDefault = conservativeDefault;
        this.historyLimit = historyLimit;
    }

    public long estimate(WorkUnitPlan plan) {
        Deque<Long> samples = history.get(key(plan));
        if (samples == null || samples.isEmpty()) return conservativeDefault;
        long sum = 0L;
        for (Long sample : samples) sum = Math.addExact(sum, sample.longValue());
        return sum / samples.size();
    }

    public void observe(WorkUnitPlan plan, long elapsedNanos) {
        if (elapsedNanos < 0L) throw new IllegalArgumentException("Negative elapsed time");
        String key = key(plan);
        Deque<Long> samples = history.get(key);
        if (samples == null) {
            samples = new ArrayDeque<Long>();
            history.put(key, samples);
        }
        if (samples.size() == historyLimit) samples.removeFirst();
        samples.addLast(Long.valueOf(elapsedNanos));
    }

    public int historySize() {
        int size = 0;
        for (Deque<Long> samples : history.values()) size += samples.size();
        return size;
    }

    private String key(WorkUnitPlan plan) {
        StringBuilder result = new StringBuilder();
        result.append(plan.segment().cellCount()).append('|');
        for (PlacementActionPlan.Action action : plan.actions()) {
            result.append(action.kind()).append(':').append(action.memberIndices().size()).append(';');
        }
        return result.toString();
    }
}
