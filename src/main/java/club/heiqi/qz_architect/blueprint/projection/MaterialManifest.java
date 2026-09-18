package club.heiqi.qz_architect.blueprint.projection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 投影的材料清单：<b>这份投影需要什么、需要多少</b>。
 *
 * <p><b>为什么与容器分开</b>：容器回答"已经托管了多少"，清单回答"总共需要多少"。面板要同时给出两者，
 * 玩家才知道还差什么——只报容器存量（"石头 128"）时，玩家无法判断这是够还是不够。清单在填充算出需求
 * 时一次写定，视图同步与下一次填充的差额计算都读它。</p>
 *
 * <p><b>为什么持久化</b>：清单是投影的<b>静态</b>属性（只取决于蓝图 + 变换 + 层规格 + 模式），与运行态无关。
 * 不落盘的话，玩家重登后视图里的需求量会全部回到 0，而容器存量还在——两边对不上比两个都空更容易误导
 * （玩家会以为"材料被吞了"）。</p>
 *
 * <p><b>为什么与体积无关</b>：条目按物品身份合并（与 {@code MaterialRequirements} 同口径），
 * 条目数与蓝图用到的物品种类同阶，与格数无关。</p>
 */
public final class MaterialManifest {

    private final Map<MaterialKey, Long> needs = new LinkedHashMap<MaterialKey, Long>();

    /**
     * 记入一条需求量。
     *
     * <p>语义是<b>覆盖</b>而不是累加：清单是"需要多少"的快照，重复登记同一身份只改数量。
     * 累加形态在"重算需求"（再编辑 / 移动后重新填充）时会翻倍，那是个静默错误。</p>
     *
     * @param key  物品身份
     * @param need 需要量（> 0）
     */
    public void record(MaterialKey key, long need) {
        Objects.requireNonNull(key, "key");
        if (need <= 0L) {
            throw new IllegalArgumentException("Material need must be positive: " + need);
        }
        needs.put(key, Long.valueOf(need));
    }

    /** @return 该身份的需求量；无记录返回 0 */
    public long needOf(MaterialKey key) {
        Long need = needs.get(key);
        return need == null ? 0L : need.longValue();
    }

    /** @return 是否没有任何需求 */
    public boolean isEmpty() {
        return needs.isEmpty();
    }

    /** @return 条目数（= 不同物品身份数） */
    public int size() {
        return needs.size();
    }

    /** @return 全部需求量之和 */
    public long totalNeed() {
        long total = 0L;
        for (Long need : needs.values()) {
            total += need.longValue();
        }
        return total;
    }

    /** @return 按首次登记顺序排列的不可变快照 */
    public List<Entry> entries() {
        List<Entry> snapshot = new ArrayList<Entry>(needs.size());
        for (Map.Entry<MaterialKey, Long> entry : needs.entrySet()) {
            snapshot.add(new Entry(entry.getKey(), entry.getValue().longValue()));
        }
        return Collections.unmodifiableList(snapshot);
    }

    /** 一条清单条目：身份 + 需求量。 */
    public static final class Entry {

        private final MaterialKey key;
        private final long need;

        // 包内可见：存档解码（ProjectionCodec）按文件顺序重建条目，Entry 不对外暴露构造点。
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
