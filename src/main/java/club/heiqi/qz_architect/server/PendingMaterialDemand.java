package club.heiqi.qz_architect.server;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;

/** 当前有界段的未消费义务；单元的所有物品一起增加和撤销。 */
final class PendingMaterialDemand {
    private final Map<Long, Map<MaterialRequirement, Long>> units = new LinkedHashMap<Long, Map<MaterialRequirement, Long>>();
    private final Map<MaterialRequirement, Long> amounts = new LinkedHashMap<MaterialRequirement, Long>();
    private long revision;
    private boolean complete;

    void add(long anchor, MaterialPrice price) {
        if (price.isFree() || units.containsKey(anchor)) return;
        Map<MaterialRequirement, Long> required = price.requirements();
        Map<MaterialRequirement, Long> updated = new LinkedHashMap<MaterialRequirement, Long>();
        // 所有溢出检查完成后才提交，不能留下部分义务。
        for (Map.Entry<MaterialRequirement, Long> item : required.entrySet()) {
            updated.put(item.getKey(), Math.addExact(amounts.getOrDefault(item.getKey(), 0L), item.getValue()));
        }
        units.put(anchor, required);
        amounts.putAll(updated);
        revision++;
    }

    void resolve(long anchor) {
        Map<MaterialRequirement, Long> required = units.remove(anchor);
        if (required == null) return;
        for (Map.Entry<MaterialRequirement, Long> item : required.entrySet()) {
            long next = amounts.get(item.getKey()) - item.getValue();
            if (next == 0L) amounts.remove(item.getKey()); else amounts.put(item.getKey(), next);
        }
        revision++;
    }
    void clear() { units.clear(); amounts.clear(); complete = false; revision++; }
    void complete() { complete = true; revision++; }
    boolean isComplete() { return complete; }
    long revision() { return revision; }
    Map<MaterialRequirement, Long> amounts() { return Collections.unmodifiableMap(new LinkedHashMap<MaterialRequirement, Long>(amounts)); }
}
