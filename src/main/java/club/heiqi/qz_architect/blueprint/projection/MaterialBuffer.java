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
 * <p><b>两套账，只有一套持久化（2B §4.1）</b>：</p>
 * <ul>
 *   <li>{@code amounts}（{@link #entries()} 落盘的那份）是<b>未消费总余额 buffer</b>；</li>
 *   <li>{@code reserved} 是<b>本 run 当前活动段/组已锁定、但尚未开工</b>的部分；</li>
 *   <li>{@code available = buffer − reserved} 是当前还能承诺给新单元的额度（{@link #availableOf}）；</li>
 *   <li>{@code consumed} 是<b>本 run 已真实 withdraw</b> 的量（观测用，见 {@link #consumedOf} 与
 *       {@link #consumedTotal()}）。</li>
 * </ul>
 *
 * <p>reserved 是<b>运行期占用，不是第二份资产、不持久化</b>：{@link #entries()} 只含 amounts，
 * ProjectionCodec 的容器段布局一字未改。跨重启 reserved 归零、available = amounts，因此不会留下
 * "预留残留"；跨 run 由 {@link #beginRun()} 重置 reserved 与 consumed，<b>绝不触碰 amounts</b>。</p>
 *
 * <p><b>{@link #amountOf} 必须继续返回 buffer（available + reserved）</b>：既有调用
 * {@code SurvivalModeAdapter.escrow} 用 {@code missing = entry.getCount() - buffer.amountOf(key)}
 * 算差额；若只报 available，一个 run 的中途段托管会把<b>已经预留</b>的材料再搬一遍，
 * 同一份材料收两次。</p>
 *
 * <p><b>为什么需要"原子扣减"</b>：建造按安装单元在首个世界副作用之前把预留转成消费
 *（2B §4.3），因此扣减点必须能表达"要么整份扣、要么一点都不扣"。{@link #withdraw} 就是这个语义——
 * 缺料时<b>保持容器不变</b>并返回 false，调用方不需要自己回滚部分扣减；{@link #consumeReserved}
 * 把"先判预留、再扣、再记消费"整笔做成一步，任一步不成立即整笔不做、不透支。</p>
 *
 * <p><b>数值</b>：一律 long；预留与消费的聚合加法用 {@link Math#addExact(long, long)} 拒溢出
 *（抛 {@link ArithmeticException}），不回绕。</p>
 *
 * <p><b>线程</b>：与投影一样只在服务端主线程访问，本类不做同步。</p>
 */
public final class MaterialBuffer {

    private final Map<MaterialKey, Long> amounts = new LinkedHashMap<MaterialKey, Long>();
    /** 本 run 已预留（锁定但尚未开工）的量；运行期组件，不持久化。 */
    private final Map<MaterialKey, Long> reserved = new LinkedHashMap<MaterialKey, Long>();
    /** 本 run 已真实 withdraw 的量（观测用）；运行期组件，不持久化。 */
    private final Map<MaterialKey, Long> consumed = new LinkedHashMap<MaterialKey, Long>();
    /** 本 run 累计真实 withdraw 件数（观测用，恒等于各身份 consumed 之和）。 */
    private long consumedTotal;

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

    /**
     * @return 该身份当前的<b>未消费总余额</b>（buffer = available + reserved）；无记录返回 0。
     *         <b>不得改成只返回 available</b>——见类注释里 {@code SurvivalModeAdapter.escrow} 的依据。
     */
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

    /**
     * 预留：把 {@code available} 里的一部分锁给当前活动段/组（尚未开工）。
     *
     * <p>额度不足时<b>零改动</b>并返回 false——调用方据此走"缺料"出口，而不是透支。</p>
     *
     * @param key    物品身份
     * @param amount 数量（> 0）
     * @return 是否预留成功
     */
    public boolean reserve(MaterialKey key, long amount) {
        Objects.requireNonNull(key, "key");
        if (amount <= 0L) {
            throw new IllegalArgumentException("Reserved material amount must be positive: " + amount);
        }
        if (availableOf(key) < amount) {
            return false;
        }
        long locked = reservedOf(key);
        reserved.put(key, Long.valueOf(Math.addExact(locked, amount)));
        return true;
    }

    /**
     * 释放未开工的预留（缺料结束、取消、接管、停机都走这里）。
     *
     * <p>{@code reserved} 只允许被减到 0，绝不越过——重复释放只会夹到 0，不会把余额记成负债。</p>
     *
     * @param key    物品身份
     * @param amount 数量（> 0）
     */
    public void releaseReservation(MaterialKey key, long amount) {
        Objects.requireNonNull(key, "key");
        if (amount <= 0L) {
            throw new IllegalArgumentException("Released reservation amount must be positive: " + amount);
        }
        long remaining = Math.max(0L, reservedOf(key) - amount);
        if (remaining == 0L) {
            reserved.remove(key);
        } else {
            reserved.put(key, Long.valueOf(remaining));
        }
    }

    /**
     * 把预留转成<b>真实消费</b>：先判预留够，再 {@link #withdraw}，最后 {@code reserved -= amount}、
     * {@code consumed += amount}。
     *
     * <p>预留不足时<b>零写终结</b>：不调 withdraw、不动预留、不记消费，返回 false（不透支）。
     * 不变式 {@code 0 ≤ reservedOf(key) ≤ amountOf(key)} 保证 withdraw 必然成功；万一被破坏，
     * withdraw 的原子性保证这里同样是零改动（整笔不做），而不是扣了一半。</p>
     *
     * @param key    物品身份
     * @param amount 数量（> 0）
     * @return 是否完成"预留 → 消费"
     */
    public boolean consumeReserved(MaterialKey key, long amount) {
        Objects.requireNonNull(key, "key");
        if (amount <= 0L) {
            throw new IllegalArgumentException("Consumed material amount must be positive: " + amount);
        }
        long locked = reservedOf(key);
        if (locked < amount) {
            return false;
        }
        if (!withdraw(key, amount)) {
            // 防御分支：不变式被破坏时整笔不做，不透支、也不留半份账。
            return false;
        }
        long remaining = locked - amount;
        if (remaining == 0L) {
            reserved.remove(key);
        } else {
            reserved.put(key, Long.valueOf(remaining));
        }
        consumed.put(key, Long.valueOf(Math.addExact(consumedOf(key), amount)));
        consumedTotal = Math.addExact(consumedTotal, amount);
        return true;
    }

    /** @return 本 run 为该身份锁定的预留量（运行期占用，不持久化）；无记录返回 0 */
    public long reservedOf(MaterialKey key) {
        Long current = reserved.get(key);
        return current == null ? 0L : current.longValue();
    }

    /** @return 当前还能承诺给新单元的额度：{@code buffer − reserved}。 */
    public long availableOf(MaterialKey key) {
        return amountOf(key) - reservedOf(key);
    }

    /** @return 本 run 已真实 withdraw 的该身份件数（观测用）；无记录返回 0 */
    public long consumedOf(MaterialKey key) {
        Long current = consumed.get(key);
        return current == null ? 0L : current.longValue();
    }

    /** @return 本 run 累计真实 withdraw 件数（观测用） */
    public long consumedTotal() {
        return consumedTotal;
    }

    /**
     * 开始新的一次 run：清空 reserved 与 consumed（跨 run 重置）。
     *
     * <p><b>绝不触碰 amounts</b>：余额是玩家放进容器的资产，跨 run、跨重启都留在容器里；
     * 这里清掉的只是"本 run 的占用与消费"这两份运行期读数。</p>
     */
    public void beginRun() {
        reserved.clear();
        consumed.clear();
        consumedTotal = 0L;
    }

    /** @return 是否没有任何存量 */
    public boolean isEmpty() {
        return amounts.isEmpty();
    }

    /** @return 不同身份的条目数 */
    public int size() {
        return amounts.size();
    }

    /** @return 按首次存入顺序排列的不可变快照（只含 buffer＝available+reserved，不含 reserved/consumed） */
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
