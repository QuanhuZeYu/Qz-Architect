package club.heiqi.qz_architect.server;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;

/** 当前有界段的未消费义务；预留仍在 D 中，消费或匹配撤销立即移除。 */
final class PendingMaterialDemand {
    private final Map<Long, MaterialRequirement> units = new LinkedHashMap<Long, MaterialRequirement>();
    private final Map<MaterialRequirement, Long> amounts = new LinkedHashMap<MaterialRequirement, Long>();
    private long revision;
    private boolean complete;

    void add(long anchor, RequiredItemStack required) {
        if (required == null || units.containsKey(Long.valueOf(anchor))) return;
        MaterialRequirement key = MaterialIdentities.requirementOf(required);
        long next = Math.addExact(amounts.getOrDefault(key, Long.valueOf(0L)).longValue(), 1L);
        units.put(Long.valueOf(anchor), key);
        amounts.put(key, Long.valueOf(next));
        revision++;
    }

    void resolve(long anchor) {
        MaterialRequirement key = units.remove(Long.valueOf(anchor));
        if (key == null) return;
        long next = amounts.get(key).longValue() - 1L;
        if (next == 0L) amounts.remove(key); else amounts.put(key, Long.valueOf(next));
        revision++;
    }

    void clear() {
        units.clear();
        amounts.clear();
        complete = false;
        revision++;
    }

    void complete() { complete = true; revision++; }
    boolean isComplete() { return complete; }
    long revision() { return revision; }
    Map<MaterialRequirement, Long> amounts() { return Collections.unmodifiableMap(new LinkedHashMap<MaterialRequirement, Long>(amounts)); }
}
