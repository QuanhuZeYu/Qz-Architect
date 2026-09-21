package club.heiqi.qz_architect.blueprint.projection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 全蓝图预算的材料正文。世代与扫描前缀由 {@link Projection} 持有，写入只经该实体的原子提交门。
 * 正文与容器余额独立；清空或缩减预算不会追回、归零或返还容器资产。
 */
public final class MaterialManifest {

    private Map<MaterialKey, Long> needs = Collections.emptyMap();

    /** 全量校验后整体替换；只供 Projection 恢复快照或开启新代。 */
    void replace(Map<MaterialKey, Long> replacement) {
        needs = checkedCopy(replacement);
    }

    /** 先在副本完成整片校验与算术，再一次提交；任何失败都不留下半片贡献。 */
    void append(Map<MaterialKey, Long> contributions) {
        Map<MaterialKey, Long> checked = checkedCopy(contributions);
        Map<MaterialKey, Long> merged = new LinkedHashMap<MaterialKey, Long>(needs);
        for (Map.Entry<MaterialKey, Long> entry : checked.entrySet()) {
            Long previous = merged.get(entry.getKey());
            merged.put(entry.getKey(), Long.valueOf(Math.addExact(
                previous == null ? 0L : previous.longValue(), entry.getValue().longValue())));
        }
        needs = merged;
    }

    private static Map<MaterialKey, Long> checkedCopy(Map<MaterialKey, Long> amounts) {
        Objects.requireNonNull(amounts, "amounts");
        Map<MaterialKey, Long> copy = new LinkedHashMap<MaterialKey, Long>();
        for (Map.Entry<MaterialKey, Long> entry : amounts.entrySet()) {
            MaterialKey key = Objects.requireNonNull(entry.getKey(), "material key");
            Long amount = Objects.requireNonNull(entry.getValue(), "material amount");
            if (amount.longValue() <= 0L) {
                throw new IllegalArgumentException("Material need must be positive: " + amount);
            }
            copy.put(key, amount);
        }
        return copy;
    }

    public long needOf(MaterialKey key) {
        Long need = needs.get(key);
        return need == null ? 0L : need.longValue();
    }

    public boolean isEmpty() {
        return needs.isEmpty();
    }

    public int size() {
        return needs.size();
    }

    /** 按首次贡献顺序返回不可变快照。 */
    public List<Entry> entries() {
        List<Entry> snapshot = new ArrayList<Entry>(needs.size());
        for (Map.Entry<MaterialKey, Long> entry : needs.entrySet()) {
            snapshot.add(new Entry(entry.getKey(), entry.getValue().longValue()));
        }
        return Collections.unmodifiableList(snapshot);
    }

    /** 一条清单条目：身份与需求量。 */
    public static final class Entry {

        private final MaterialKey key;
        private final long need;

        Entry(MaterialKey key, long need) {
            this.key = key;
            this.need = need;
        }

        public MaterialKey getKey() {
            return key;
        }

        public long getNeed() {
            return need;
        }
    }
}
