package club.heiqi.qz_architect.blueprint.projection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;

/**
 * 全蓝图预算的材料正文。世代与扫描前缀由 {@link Projection} 持有，写入只经该实体的原子提交门。
 * 正文与容器余额独立；清空或缩减预算不会追回、归零或返还容器资产。
 */
public final class MaterialManifest {

    private Map<MaterialRequirement, Long> needs = Collections.emptyMap();
    private Map<FluidRequirement, Long> fluids = Collections.emptyMap();

    /** 全量校验后整体替换；只供 Projection 恢复快照或开启新代。 */
    void replace(Map<MaterialRequirement, Long> replacement) {
        needs = checkedCopy(replacement);
        fluids = Collections.emptyMap();
    }

    /** 先在副本完成整片校验与算术，再一次提交；任何失败都不留下半片贡献。 */
    void append(Map<MaterialRequirement, Long> contributions, Map<FluidRequirement, Long> fluidContributions) {
        Map<FluidRequirement, Long> mergedFluids = new LinkedHashMap<>(fluids);
        for (Map.Entry<FluidRequirement, Long> entry : fluidContributions.entrySet()) {
            FluidRequirement key = Objects.requireNonNull(entry.getKey(), "fluid requirement");
            long amount = Objects.requireNonNull(entry.getValue(), "fluid amount");
            if (amount <= 0L || amount % key.units() != 0L) {
                throw new IllegalArgumentException("Fluid need must contain positive whole obligations");
            }
            mergedFluids.put(key, Math.addExact(mergedFluids.getOrDefault(key, 0L), amount));
        }
        Map<MaterialRequirement, Long> checked = checkedCopy(contributions);
        Map<MaterialRequirement, Long> merged = new LinkedHashMap<MaterialRequirement, Long>(needs);
        for (Map.Entry<MaterialRequirement, Long> entry : checked.entrySet()) {
            Long previous = merged.get(entry.getKey());
            merged.put(entry.getKey(), Long.valueOf(Math.addExact(
                previous == null ? 0L : previous.longValue(), entry.getValue().longValue())));
        }
        needs = merged;
        fluids = mergedFluids;
    }

    /** 源预算的语义流体量，与物品数量分开累计，容器解释由同代贡献者负责。 */
    public Map<FluidRequirement, Long> fluidRequirements() {
        return Collections.unmodifiableMap(fluids);
    }

    private static Map<MaterialRequirement, Long> checkedCopy(Map<MaterialRequirement, Long> amounts) {
        Objects.requireNonNull(amounts, "amounts");
        Map<MaterialRequirement, Long> copy = new LinkedHashMap<MaterialRequirement, Long>();
        for (Map.Entry<MaterialRequirement, Long> entry : amounts.entrySet()) {
            MaterialRequirement key = Objects.requireNonNull(entry.getKey(), "material key");
            Long amount = Objects.requireNonNull(entry.getValue(), "material amount");
            if (amount.longValue() <= 0L) {
                throw new IllegalArgumentException("Material need must be positive: " + amount);
            }
            copy.put(key, amount);
        }
        return copy;
    }

    public long needOf(MaterialRequirement key) {
        Long need = needs.get(key);
        return need == null ? 0L : need.longValue();
    }

    public boolean isEmpty() {
        return needs.isEmpty() && fluids.isEmpty();
    }

    public int size() {
        return needs.size();
    }

    /** 按首次贡献顺序返回不可变快照。 */
    public List<Entry> entries() {
        List<Entry> snapshot = new ArrayList<Entry>(needs.size());
        for (Map.Entry<MaterialRequirement, Long> entry : needs.entrySet()) {
            snapshot.add(new Entry(entry.getKey(), entry.getValue().longValue()));
        }
        return Collections.unmodifiableList(snapshot);
    }

    /** 一条清单条目：身份与需求量。 */
    public static final class Entry {

        private final MaterialRequirement key;
        private final long need;

        Entry(MaterialRequirement key, long need) {
            this.key = key;
            this.need = need;
        }

        public MaterialRequirement getKey() {
            return key;
        }

        public long getNeed() {
            return need;
        }
    }
}
