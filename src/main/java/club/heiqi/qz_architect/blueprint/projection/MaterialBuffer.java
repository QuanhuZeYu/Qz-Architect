package club.heiqi.qz_architect.blueprint.projection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 投影的虚拟容器：材料账（物品身份 + 数量）。
 *
 * <p><b>语义（用户 2026-09-18 裁定 D）</b>：材料只能经「填充」进入、经「建造」消耗，
 * <b>玩家不能从容器取出</b>（不变量 P5）。容量<b>无上限</b>——上限就是"这份蓝图需要多少材料"，
 * 由填充方在填充时按需求封顶，容器本身不做限制：给容器加一个与 MC 堆叠/buff 无关的容量规则，
 * 只会多出一个玩家无法从界面理解的失败点。</p>
 *
 * <p><b>为什么需要"原子扣减"</b>：建造只在收口成功时把材料记为已消耗（失败与世界回滚一起退还），
 * 因此扣减点必须能表达"要么整份扣、要么一点都不扣"。{@link #withdraw} 就是这个语义——
 * 缺料时<b>保持容器不变</b>并返回 false，调用方不需要自己回滚部分扣减。</p>
 *
 * <p><b>线程</b>：与投影一样只在服务端主线程访问，本类不做同步。</p>
 */
public final class MaterialBuffer {

    private final Map<MaterialKey, Long> amounts = new LinkedHashMap<MaterialKey, Long>();

    /**
     * 存入一份材料。
     *
     * @param key    物品身份
     * @param amount 数量（> 0）
     */
    public void deposit(MaterialKey key, long amount) {
        Objects.requireNonNull(key, "key");
        if (amount <= 0L) {
            throw new IllegalArgumentException("Deposited material amount must be positive: " + amount);
        }
        Long current = amounts.get(key);
        amounts.put(key, Long.valueOf((current == null ? 0L : current.longValue()) + amount));
    }

    /** @return 该身份当前的存量；无记录返回 0 */
    public long amountOf(MaterialKey key) {
        Long current = amounts.get(key);
        return current == null ? 0L : current.longValue();
    }

    /** @return 该身份存量是否达到 required */
    public boolean covers(MaterialKey key, long required) {
        return amountOf(key) >= required;
    }

    /**
     * 原子扣减：存量不足时<b>不做任何修改</b>并返回 false。
     *
     * @param key    物品身份
     * @param amount 数量（> 0）
     * @return 是否扣减成功
     */
    public boolean withdraw(MaterialKey key, long amount) {
        Objects.requireNonNull(key, "key");
        if (amount <= 0L) {
            throw new IllegalArgumentException("Withdrawn material amount must be positive: " + amount);
        }
        long current = amountOf(key);
        if (current < amount) {
            return false;
        }
        long remaining = current - amount;
        if (remaining == 0L) {
            amounts.remove(key);
        } else {
            amounts.put(key, Long.valueOf(remaining));
        }
        return true;
    }

    /** @return 是否没有任何存量 */
    public boolean isEmpty() {
        return amounts.isEmpty();
    }

    /** @return 不同身份的条目数 */
    public int size() {
        return amounts.size();
    }

    /** @return 全部存量之和（可能溢出 long 的极端场景由填充方封顶规避） */
    public long totalAmount() {
        long total = 0L;
        for (Long amount : amounts.values()) {
            total += amount.longValue();
        }
        return total;
    }

    /** @return 按首次存入顺序排列的不可变快照 */
    public List<Entry> entries() {
        List<Entry> snapshot = new ArrayList<Entry>(amounts.size());
        for (Map.Entry<MaterialKey, Long> entry : amounts.entrySet()) {
            snapshot.add(new Entry(entry.getKey(), entry.getValue().longValue()));
        }
        return Collections.unmodifiableList(snapshot);
    }

    /** 一条容器存量：身份 + 数量。 */
    public static final class Entry {

        private final MaterialKey key;
        private final long amount;

        // 包内可见：存档解码（ProjectionCodec）要按文件里的顺序重建条目，而 Entry 不对外暴露构造点。
        Entry(MaterialKey key, long amount) {
            this.key = key;
            this.amount = amount;
        }

        public MaterialKey getKey() {
            return key;
        }

        public long getAmount() {
            return amount;
        }
    }
}
