package club.heiqi.qz_architect.server;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;

/** 当前有界段的未消费义务；单元的所有物品与流体一起增加和撤销。 */
final class PendingMaterialDemand {
    private final Map<Long, Map<MaterialRequirement, Long>> units = new LinkedHashMap<Long, Map<MaterialRequirement, Long>>();
    /**
     * 流体义务自成一表：物品的分配、预留与凭据都是 MaterialIdentity（物品）口径，流体单位没有身份映射，
     * 混进物品账会造出无凭据的半账。只含流体的单元也必须登记在这里，否则 resolve 没有撤销依据。
     */
    private final Map<Long, Map<FluidRequirement, Long>> fluidUnits = new LinkedHashMap<Long, Map<FluidRequirement, Long>>();
    private final Map<MaterialRequirement, Long> amounts = new LinkedHashMap<MaterialRequirement, Long>();
    private final Map<FluidRequirement, Long> fluidAmounts = new LinkedHashMap<FluidRequirement, Long>();
    private long revision;
    private boolean complete;

    void add(long anchor, MaterialPrice price) {
        if (price.isFree() || units.containsKey(anchor) || fluidUnits.containsKey(anchor)) return;
        Map<MaterialRequirement, Long> required = price.requirements();
        Map<FluidRequirement, Long> requiredFluids = fluidsOf(price);
        Map<MaterialRequirement, Long> updated = new LinkedHashMap<MaterialRequirement, Long>();
        // 所有溢出检查完成后才提交，不能留下部分义务；流体与物品在同一次提交里落账。
        for (Map.Entry<MaterialRequirement, Long> item : required.entrySet()) {
            updated.put(item.getKey(), Math.addExact(amounts.getOrDefault(item.getKey(), 0L), item.getValue()));
        }
        Map<FluidRequirement, Long> updatedFluids = new LinkedHashMap<FluidRequirement, Long>();
        for (Map.Entry<FluidRequirement, Long> fluid : requiredFluids.entrySet()) {
            updatedFluids.put(fluid.getKey(), Math.addExact(fluidAmounts.getOrDefault(fluid.getKey(), 0L), fluid.getValue()));
        }
        units.put(anchor, required);
        fluidUnits.put(anchor, requiredFluids);
        amounts.putAll(updated);
        fluidAmounts.putAll(updatedFluids);
        revision++;
    }

    /** 同一单元内同身份流体的单位合并；只在 add 的预检阶段使用，不改任何账。 */
    private static Map<FluidRequirement, Long> fluidsOf(MaterialPrice price) {
        Map<FluidRequirement, Long> required = new LinkedHashMap<FluidRequirement, Long>();
        for (FluidRequirement fluid : price.fluidRequirements()) {
            required.put(fluid, Math.addExact(required.getOrDefault(fluid, 0L), fluid.units()));
        }
        return required;
    }

    void resolve(long anchor) {
        Map<MaterialRequirement, Long> required = units.remove(anchor);
        Map<FluidRequirement, Long> requiredFluids = fluidUnits.remove(anchor);
        if (required == null && requiredFluids == null) return;
        if (required != null) {
            for (Map.Entry<MaterialRequirement, Long> item : required.entrySet()) {
                long next = amounts.get(item.getKey()) - item.getValue();
                if (next == 0L) amounts.remove(item.getKey()); else amounts.put(item.getKey(), next);
            }
        }
        if (requiredFluids != null) {
            for (Map.Entry<FluidRequirement, Long> fluid : requiredFluids.entrySet()) {
                long next = fluidAmounts.get(fluid.getKey()) - fluid.getValue();
                if (next == 0L) fluidAmounts.remove(fluid.getKey()); else fluidAmounts.put(fluid.getKey(), next);
            }
        }
        revision++;
    }
    void clear() { units.clear(); fluidUnits.clear(); amounts.clear(); fluidAmounts.clear(); complete = false; revision++; }
    void complete() { complete = true; revision++; }
    boolean isComplete() { return complete; }
    boolean contains(long anchor) { return units.containsKey(anchor) || fluidUnits.containsKey(anchor); }
    long revision() { return revision; }
    Map<MaterialRequirement, Long> amounts() { return Collections.unmodifiableMap(new LinkedHashMap<MaterialRequirement, Long>(amounts)); }
    /** 只读流体义务快照：供真实动态供料、BUILD 容器规划和缺料读数消费；此表不记资产账。 */
    Map<FluidRequirement, Long> fluidAmounts() { return Collections.unmodifiableMap(new LinkedHashMap<FluidRequirement, Long>(fluidAmounts)); }
}
