package club.heiqi.qz_architect.server;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;

/** 当前有界段的未消费义务；预留仍在 D 中，消费或匹配撤销立即移除。 */
final class PendingMaterialDemand {
    private final Map<Long, MaterialKey> units = new LinkedHashMap<Long, MaterialKey>();
    private final Map<MaterialKey, Long> amounts = new LinkedHashMap<MaterialKey, Long>();
    private long revision;
    private boolean complete;

    void add(long anchor, RequiredItemStack required) {
        if (required == null || units.containsKey(Long.valueOf(anchor))) return;
        MaterialKey key = MaterialIdentities.keyOf(required);
        long next = Math.addExact(amounts.getOrDefault(key, Long.valueOf(0L)).longValue(), 1L);
        units.put(Long.valueOf(anchor), key);
        amounts.put(key, Long.valueOf(next));
        revision++;
    }

    void resolve(long anchor) {
        MaterialKey key = units.remove(Long.valueOf(anchor));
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
    Map<MaterialKey, Long> amounts() { return Collections.unmodifiableMap(new LinkedHashMap<MaterialKey, Long>(amounts)); }
}
