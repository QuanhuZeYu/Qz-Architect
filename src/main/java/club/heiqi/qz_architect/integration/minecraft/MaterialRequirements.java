package club.heiqi.qz_architect.integration.minecraft;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import net.minecraft.item.Item;

/**
 * 放置所需的物品需求集合：<b>按身份合并、计数在集合内部</b>。
 *
 * <p><b>为什么不是 {@code List<RequiredItemStack>}</b>：那是"每个可放置格一个对象"的形态——
 * 巨构下最坏可达上千万个对象，而它们最终只在三处被消费（物品栏预检、材料明细、扣减），
 * 三处都是<b>按身份聚合</b>使用。既然消费方只需要聚合结果，就没有理由先把逐格对象攒起来
 * 再聚合一次。用户裁定①要"无上限"，这一条与解码产物一样属于"与体积同阶"的内存，
 * 必须一起拆掉（设计稿 2.9）。</p>
 *
 * <p><b>语义完全等价</b>：聚合键仍是 {@link RequiredItemStack#requirement()}（物品 + 损害值 + NBT），
 * 计数语义与原 {@code SurvivalModeAdapter.aggregate} 逐项一致；插入顺序保留，因此材料明细的行序
 * 与既有实现相同。</p>
 *
 * <p><b>内存上界</b>：条目数 = <b>不同物品身份数</b>（通常几十，至多与蓝图用到的物品种类同阶），
 * 与"可放置格数"无关。</p>
 */
public final class MaterialRequirements {

    private final Map<club.heiqi.qz_architect.blueprint.projection.MaterialRequirement, Entry> entries = new LinkedHashMap<club.heiqi.qz_architect.blueprint.projection.MaterialRequirement, Entry>();
    private long total;

    /** 记入一份需求（同一身份自动合并计数）。 */
    public void add(RequiredItemStack requirement) {
        add(requirement, Objects.requireNonNull(requirement, "requirement").getCount());
    }

    /**
     * 一次合并已经聚合的数量，工作量只与身份有关。
     *
     * <p>移除对账得到的是每种材料的差额；重新按数量逐件调用单份入口，会把巨构结算变回按格数工作。
     * 计数沿用既有 int 范围，溢出在修改任何账目之前拒绝，不能回绕成负数后静默吞掉返还。</p>
     */
    public void add(RequiredItemStack requirement, int count) {
        Objects.requireNonNull(requirement, "requirement");
        if (count < 0) {
            throw new IllegalArgumentException("Material count must not be negative: " + count);
        }
        if (count == 0) {
            return;
        }
        club.heiqi.qz_architect.blueprint.projection.MaterialRequirement key = requirement.requirement();
        Entry entry = entries.get(key);
        int combined = Math.addExact(entry == null ? 0 : entry.count, count);
        long combinedTotal = Math.addExact(total, (long) count);
        if (entry == null) {
            entries.put(key, new Entry(requirement, combined));
        } else {
            entry.count = combined;
        }
        total = combinedTotal;
    }

    /** @return 已记入的物品总数量（不是格数或身份条目数） */
    public long getTotalCount() {
        return total;
    }

    /** @return 不同物品身份的条目数 */
    public int size() {
        return entries.size();
    }

    /** @return 是否没有任何需求 */
    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** @return 按首次出现顺序排列的聚合条目（不可变快照） */
    public List<Entry> entries() {
        return Collections.unmodifiableList(new ArrayList<Entry>(entries.values()));
    }

    /**
     * 兼容既有 {@code List<RequiredItemStack>} 形参的展开视图：<b>每个身份展开为一条</b>。
     *
     * <p>它只用于尚未改成聚合形态的调用点，展开后每身份一项（而不是每格一项），因此对象数与
     * 物品种类同阶。新代码应直接用 {@link #entries()}。</p>
     *
     * @return 每身份一条的需求列表
     */
    public List<RequiredItemStack> distinctList() {
        List<RequiredItemStack> list = new ArrayList<RequiredItemStack>(entries.size());
        for (Entry entry : entries.values()) {
            list.add(entry.requirement);
        }
        return Collections.unmodifiableList(list);
    }

    /** 一条聚合需求：身份 + 需要量。 */
    public static final class Entry {

        private final RequiredItemStack requirement;
        /** 该身份需要的数量；构造即包含首次合并的数量。 */
        private int count;

        private Entry(RequiredItemStack requirement, int count) {
            this.requirement = requirement;
            this.count = count;
        }

        /** @return 该身份的样板需求（物品 / 损害值 / NBT 匹配语义） */
        public RequiredItemStack getRequirement() {
            return requirement;
        }

        /** @return 该身份需要的数量 */
        public int getCount() {
            return count;
        }

        /** @return 所需物品 */
        public Item getItem() {
            return requirement.getItem();
        }

        /** @return 所需损害值 */
        public int getDamage() {
            return requirement.getDamage();
        }

        /** @return 该需求是否携带 TileEntity NBT（材料明细的"是否 NBT 匹配"列） */
        public boolean isNbtMatched() {
            return requirement.getTileEntityNbt() != null;
        }
    }

    /** 供包装类型使用的不可变集合视图（{@link Collection} 语义的只读入口）。 */
    public Collection<Entry> asCollection() {
        return entries();
    }
}
