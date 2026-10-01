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
 * <b>玩家不能从容器取出</b>（不变量 P5）。不增加业务容量上限；NORMAL 按预算减累计供入求缺口，
 * REPLENISH 按未消费义务减余额求缺口，允许实际供入超过预算。每个身份的数值边界为 long。</p>
 *
 * <p><b>资产余额与运行期分账，只有余额持久化</b>：</p>
 * <ul>
 *   <li>{@code amounts}（{@link #entries()} 落盘的那份）是<b>未消费总余额 buffer</b>；</li>
 *   <li>{@code reserved} 是<b>本 run 当前活动段/组已锁定、但尚未开工</b>的部分；</li>
 *   <li>{@code available = buffer − reserved} 是当前还能承诺给新单元的额度（{@link #availableOf}）；</li>
 *   <li>{@code consumed} 是<b>本 run 实扣减退款后的净消费</b>（观测用，见 {@link #consumedOf} 与
 *       {@link #consumedTotal()}）；总扣款与退款另列，恒有 grossCharged = consumed + refunded。</li>
 * </ul>
 *
 * <p>reserved 是<b>运行期占用，不是第二份资产、不持久化</b>：{@link #entries()} 只含 amounts，
 * ProjectionCodec 的容器段布局一字未改。跨重启 reserved 归零、available = amounts，因此不会留下
 * "预留残留"；跨 run 由 {@link #beginRun()} 重置 reserved 与 consumed，<b>绝不触碰 amounts</b>。</p>
 *
 * <p><b>{@link #amountOf} 必须继续返回 buffer（available + reserved）</b>：动态供料按 D−B
 * 求缺口；若只报 available，运行中的供料会把已经预留的材料再搬一遍。</p>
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

    private final Map<MaterialIdentity, Long> amounts = new LinkedHashMap<MaterialIdentity, Long>();
    /** 本 run 已预留（锁定但尚未开工）的量；运行期组件，不持久化。 */
    private final Map<MaterialIdentity, Long> reserved = new LinkedHashMap<MaterialIdentity, Long>();
    private final Map<MaterialRequirement, Long> reservationDemands = new LinkedHashMap<MaterialRequirement, Long>();
    /** 本 run 各身份净消费（真实扣款减退款）；运行期组件，不持久化。 */
    private final Map<MaterialIdentity, Long> consumed = new LinkedHashMap<MaterialIdentity, Long>();
    /** 本 run 净消费量，退款同步冲正；总扣款恒等于净消费加已退款。 */
    private long consumedTotal;
    private final Map<MaterialIdentity, Long> grossCharged = new LinkedHashMap<MaterialIdentity, Long>();
    private final Map<MaterialIdentity, Long> refunded = new LinkedHashMap<MaterialIdentity, Long>();
    private long grossChargedTotal;
    private long refundedTotal;
    /** 每个材料账与每次 run 都有独立身份，不靠可回绕的数值世代判定旧凭据。 */
    private Object runToken = new Object();
    /** 保存中的信用独占材料变更；只能通过这笔凭据提交或撤回，不允许余额绕一圈后冒充未变。 */
    private CreditReceipt pendingCredit;

    /**
     * 新供料唯一信用入口：整向量先校验正数和每键溢出，再一次写入。
     * 凭据结束前禁止其他材料变更；调用方必须在同一临界段保存后 commit，失败则 rollback。
     * 旧 deposit 仍供旧移除/解码消费者使用，不能单独改其溢出语义而留下移除半账。
     */
    public CreditReceipt credit(Map<MaterialIdentity, Long> transferred) {
        requireNoPendingCredit();
        Map<MaterialIdentity, Long> copied = copyPositiveAmounts(transferred);
        Map<MaterialIdentity, Long> previous = new LinkedHashMap<MaterialIdentity, Long>();
        Map<MaterialIdentity, Long> next = new LinkedHashMap<MaterialIdentity, Long>();
        long transferredTotal = 0L;
        for (Map.Entry<MaterialIdentity, Long> entry : copied.entrySet()) {
            // 单请求观测也用 long；整向量合计必须在任何余额写入之前可表示。
            transferredTotal = Math.addExact(transferredTotal, entry.getValue().longValue());
            long before = amountOf(entry.getKey());
            previous.put(entry.getKey(), Long.valueOf(before));
            next.put(entry.getKey(), Long.valueOf(Math.addExact(before, entry.getValue().longValue())));
        }
        CreditReceipt receipt = new CreditReceipt(this, previous);
        amounts.putAll(next);
        pendingCredit = receipt;
        return receipt;
    }

    /** 包内可见：库存责任账入账返还前先显式检查，而不是依赖第一次写入抛出。 */
    void requireNoPendingCredit() {
        if (pendingCredit != null) {
            throw new IllegalStateException("Material credit must settle before another mutation");
        }
    }

    /** 仅能撤回自身写入的信用；无任意余额 setter，也不以余额相等替代独占凭据身份。 */
    public static final class CreditReceipt {
        private final MaterialBuffer owner;
        private final Map<MaterialIdentity, Long> previous;
        private boolean settled;

        private CreditReceipt(MaterialBuffer owner, Map<MaterialIdentity, Long> previous) {
            this.owner = owner;
            this.previous = previous;
        }

        public void commit() {
            settle(false);
        }

        public void rollback() {
            settle(true);
        }

        private void settle(boolean rollback) {
            if (settled) {
                return;
            }
            if (owner.pendingCredit != this) {
                throw new IllegalStateException("Material credit no longer owns its destination");
            }
            if (rollback) {
                for (Map.Entry<MaterialIdentity, Long> entry : previous.entrySet()) {
                    commitAmount(owner.amounts, entry.getKey(), entry.getValue());
                }
            }
            owner.pendingCredit = null;
            settled = true;
        }
    }

    /**
     * 存入一份材料。
     *
     * @param key    物品身份
     * @param amount 数量（> 0）
     */
    public void deposit(MaterialIdentity key, long amount) {
        requireNoPendingCredit();
        Objects.requireNonNull(key, "key");
        if (amount <= 0L) {
            throw new IllegalArgumentException("Deposited material amount must be positive: " + amount);
        }
        Long current = amounts.get(key);
        amounts.put(key, Long.valueOf((current == null ? 0L : current.longValue()) + amount));
    }

    /**
     * @return 该身份当前的<b>未消费总余额</b>（buffer = available + reserved）；无记录返回 0。
     *         <b>不得改成只返回 available</b>——动态缺口必须扣除已有预留。
     */
    public long amountOf(MaterialIdentity key) {
        Long current = amounts.get(key);
        return current == null ? 0L : current.longValue();
    }

    /** @return 该身份存量是否达到 required */
    public boolean covers(MaterialIdentity key, long required) {
        return amountOf(key) >= required;
    }

    /**
     * 原子扣减：存量不足时<b>不做任何修改</b>并返回 false。
     *
     * @param key    物品身份
     * @param amount 数量（> 0）
     * @return 是否扣减成功
     */
    public boolean withdraw(MaterialIdentity key, long amount) {
        requireNoPendingCredit();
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
    public boolean reserve(MaterialRequirement requirement, long amount) {
        requireNoPendingCredit();
        if (amount <= 0) throw new IllegalArgumentException("Reserved amount must be positive");
        Map<MaterialRequirement, Long> next = new LinkedHashMap<MaterialRequirement, Long>(reservationDemands);
        next.put(requirement, Math.addExact(next.getOrDefault(requirement,0L),amount));
        MaterialAllocation allocation = MaterialAllocation.plan(next,amounts);
        if (!allocation.missing().isEmpty()) return false;
        replaceReservations(next,allocation);
        return true;
    }

    public void releaseReservation(MaterialRequirement requirement, long amount) {
        requireNoPendingCredit();
        if (amount <= 0) throw new IllegalArgumentException("Released amount must be positive");
        Map<MaterialRequirement, Long> next = new LinkedHashMap<MaterialRequirement, Long>(reservationDemands);
        long remaining = Math.max(0L,next.getOrDefault(requirement,0L) - amount);
        if (remaining == 0) next.remove(requirement); else next.put(requirement,remaining);
        replaceReservations(next,MaterialAllocation.plan(next,amounts));
    }

    private void replaceReservations(Map<MaterialRequirement, Long> next, MaterialAllocation allocation) {
        Map<MaterialIdentity, Long> exact = new LinkedHashMap<MaterialIdentity, Long>();
        for (MaterialRequirement requirement : next.keySet()) {
            for (Map.Entry<MaterialIdentity, Long> entry : allocation.forRequirement(requirement).entrySet())
                exact.put(entry.getKey(),Math.addExact(exact.getOrDefault(entry.getKey(),0L),entry.getValue()));
        }
        reservationDemands.clear(); reservationDemands.putAll(next);
        reserved.clear(); reserved.putAll(exact);
    }

    /** 缺口按整个需求集分配；单项匹配余额不能重复用于多个重叠需求。 */
    public Map<MaterialRequirement, Long> missing(Map<MaterialRequirement, Long> requirements) {
        return MaterialAllocation.plan(requirements,amounts).missing();
    }

    /**
     * 整个安装单元一次收费：所有身份、预留、余额以及净消费/总扣款计数先完成预检，随后一次提交。
     *
     * <p>禁止逐身份调用 withdraw 后再累计计数：后一个身份不足或最后一次加法溢出时，会留下无凭据半账。
     * 这里先复制输入并准备所有新值及凭据，提交阶段不再做可失败算术，不调用世界或来源回调。</p>
     *
     * @param unitId 本 run 内的安装单元身份，允许 0
     * @param charges 精确实扣向量；空表表示免费单元，非空条目必须为正
     * @return 签发的收费凭据；任一身份余额或预留不足时返回 null 且零改动
     * @throws ArithmeticException 任一身份或累计计数溢出，整单元零改动
     */
    public UnitChargeReceipt consumeReserved(long unitId, Map<MaterialRequirement, Long> requests) {
        requireNoPendingCredit();
        MaterialAllocation allocation = MaterialAllocation.plan(reservationDemands,amounts);
        Map<MaterialIdentity, Long> allocated = new LinkedHashMap<MaterialIdentity, Long>();
        for (MaterialRequirement requirement : reservationDemands.keySet())
            for (Map.Entry<MaterialIdentity, Long> entry : allocation.forRequirement(requirement).entrySet())
                allocated.put(entry.getKey(),Math.addExact(allocated.getOrDefault(entry.getKey(),0L),entry.getValue()));
        Map<MaterialIdentity, Long> charges = new LinkedHashMap<MaterialIdentity, Long>();
        Map<MaterialRequirement, Long> next = new LinkedHashMap<MaterialRequirement, Long>(reservationDemands);
        for (Map.Entry<MaterialRequirement, Long> request : requests.entrySet()) {
            long required = request.getValue();
            if (required <= 0) throw new IllegalArgumentException("Charge requirement must be positive");
            long locked = next.getOrDefault(request.getKey(),0L);
            if (locked < required) return null;
            if (locked == required) next.remove(request.getKey()); else next.put(request.getKey(),locked - required);
            for (Map.Entry<MaterialIdentity, Long> entry : allocation.forRequirement(request.getKey()).entrySet()) {
                long take = Math.min(required,entry.getValue());
                if (take > 0) charges.put(entry.getKey(),Math.addExact(charges.getOrDefault(entry.getKey(),0L),take));
                required -= take;
                if (required == 0) break;
            }
            if (required != 0) return null;
        }
        UnitChargeReceipt receipt = consumeExact(unitId,charges,allocated);
        if (receipt != null) replaceReservations(next,MaterialAllocation.plan(next,amounts));
        return receipt;
    }

    private UnitChargeReceipt consumeExact(long unitId, Map<MaterialIdentity, Long> charges,
        Map<MaterialIdentity, Long> allocated) {
        requireNoPendingCredit();
        if (unitId < 0L) {
            throw new IllegalArgumentException("Unit id must be non-negative: " + unitId);
        }
        Map<MaterialIdentity, Long> chargedAmounts = copyPositiveAmounts(charges);
        List<BalanceChange> changes = new ArrayList<BalanceChange>(chargedAmounts.size());
        long chargedTotal = 0L;
        for (Map.Entry<MaterialIdentity, Long> entry : chargedAmounts.entrySet()) {
            MaterialIdentity key = entry.getKey();
            long amount = entry.getValue().longValue();
            long balance = amountOf(key);
            long locked = allocated.getOrDefault(key,0L);
            if (locked < amount || balance < locked) {
                return null;
            }
            chargedTotal = Math.addExact(chargedTotal, amount);
            changes.add(new BalanceChange(key, balance - amount, locked - amount,
                Math.addExact(consumedOf(key), amount), Math.addExact(grossChargedOf(key), amount), refundedOf(key)));
        }
        long nextConsumedTotal = Math.addExact(consumedTotal, chargedTotal);
        long nextGrossChargedTotal = Math.addExact(grossChargedTotal, chargedTotal);
        UnitChargeReceipt receipt = new UnitChargeReceipt(this, runToken, unitId, chargedAmounts, chargedTotal);
        for (BalanceChange change : changes) {
            commitAmount(amounts, change.key, change.balance);
            commitAmount(reserved, change.key, change.reserved);
            commitAmount(consumed, change.key, change.consumed);
            commitAmount(grossCharged, change.key, change.grossCharged);
        }
        consumedTotal = nextConsumedTotal;
        grossChargedTotal = nextGrossChargedTotal;
        return receipt;
    }

    /**
     * 失败安装单元一次返还全部实扣，余额增加与净消费减少在同一材料临界段提交。
     *
     * <p>仅接受凭据完整未返向量，部分、超额、其他身份均拒绝；不发明分笔退款。凭据跨材料账、跨 run、
     * 已判成功或已退款时也拒绝。全量预检通过后才同时更新余额、净消费、退款计数并锁定凭据；
     * reserved 不增不减，退款成为 available。世界变化证据与退款资格无关，不读世界，不调用来源。</p>
     *
     * @return 本次是否提交了退款（免费单元也可用空表结算）；拒绝或重复返回 false 且零改动
     * @throws ArithmeticException 任一余额或计数溢出，账目与凭据均不改变，可在条件恢复后重试
     */
    public boolean refundConsumed(UnitChargeReceipt receipt, Map<MaterialIdentity, Long> refundAmounts) {
        requireNoPendingCredit();
        Objects.requireNonNull(receipt, "receipt");
        if (!receipt.belongsTo(this, runToken) || receipt.isSettled()) {
            return false;
        }
        Map<MaterialIdentity, Long> requested = copyPositiveAmounts(refundAmounts);
        if (!requested.equals(receipt.getChargedAmounts()) || consumedTotal < receipt.getChargedTotal()) {
            return false;
        }
        List<BalanceChange> changes = new ArrayList<BalanceChange>(requested.size());
        for (Map.Entry<MaterialIdentity, Long> entry : requested.entrySet()) {
            MaterialIdentity key = entry.getKey();
            long amount = entry.getValue().longValue();
            long net = consumedOf(key);
            if (net < amount) {
                return false;
            }
            changes.add(new BalanceChange(key, Math.addExact(amountOf(key), amount), reservedOf(key),
                net - amount, grossChargedOf(key), Math.addExact(refundedOf(key), amount)));
        }
        long nextConsumedTotal = consumedTotal - receipt.getChargedTotal();
        long nextRefundedTotal = Math.addExact(refundedTotal, receipt.getChargedTotal());
        for (BalanceChange change : changes) {
            commitAmount(amounts, change.key, change.balance);
            commitAmount(consumed, change.key, change.consumed);
            commitAmount(refunded, change.key, change.refunded);
        }
        consumedTotal = nextConsumedTotal;
        refundedTotal = nextRefundedTotal;
        receipt.commitRefund(requested);
        return true;
    }

    /**
     * 库存责任账专用：把已证明无效果的返还整笔放回余额 B。
     *
     * <p>它不是供入（不经 {@link #credit}，调用方也不得据此增加 S），也不是单元退款（不动净消费与退款计数）。
     * 溢出时抛出且零改动。</p>
     */
    void creditReturn(MaterialIdentity key, long amount) {
        requireNoPendingCredit();
        Objects.requireNonNull(key, "key");
        if (amount <= 0L) {
            throw new IllegalArgumentException("Returned material amount must be positive: " + amount);
        }
        amounts.put(key, Long.valueOf(Math.addExact(amountOf(key), amount)));
    }

    private static Map<MaterialIdentity, Long> copyPositiveAmounts(Map<MaterialIdentity, Long> source) {
        Objects.requireNonNull(source, "amounts");
        Map<MaterialIdentity, Long> copy = new LinkedHashMap<MaterialIdentity, Long>();
        for (Map.Entry<MaterialIdentity, Long> entry : source.entrySet()) {
            MaterialIdentity key = Objects.requireNonNull(entry.getKey(), "material key");
            Long amount = Objects.requireNonNull(entry.getValue(), "material amount");
            if (amount.longValue() <= 0L) {
                throw new IllegalArgumentException("Material amount must be positive: " + amount);
            }
            copy.put(key, amount);
        }
        return Collections.unmodifiableMap(copy);
    }

    private static void commitAmount(Map<MaterialIdentity, Long> target, MaterialIdentity key, Long value) {
        if (value.longValue() == 0L) {
            target.remove(key);
        } else {
            target.put(key, value);
        }
    }

    /** 只存受影响身份的新值；不复制全容器，也不在提交时做装箱或算术。 */
    private static final class BalanceChange {

        private final MaterialIdentity key;
        private final Long balance;
        private final Long reserved;
        private final Long consumed;
        private final Long grossCharged;
        private final Long refunded;

        private BalanceChange(MaterialIdentity key, long balance, long reserved, long consumed,
            long grossCharged, long refunded) {
            this.key = key;
            this.balance = Long.valueOf(balance);
            this.reserved = Long.valueOf(reserved);
            this.consumed = Long.valueOf(consumed);
            this.grossCharged = Long.valueOf(grossCharged);
            this.refunded = Long.valueOf(refunded);
        }
    }

    /** @return 本 run 为该身份锁定的预留量（运行期占用，不持久化）；无记录返回 0 */
    public long reservedOf(MaterialIdentity key) {
        Long current = reserved.get(key);
        return current == null ? 0L : current.longValue();
    }

    /** @return 当前还能承诺给新单元的额度：{@code buffer − reserved}。 */
    public long availableOf(MaterialIdentity key) {
        return amountOf(key) - reservedOf(key);
    }

    public long reservedOf(MaterialRequirement requirement) { return reservationDemands.getOrDefault(requirement,0L); }

    public void releaseAllReservations() {
        requireNoPendingCredit(); reservationDemands.clear(); reserved.clear();
    }

    /** @return 本 run 该身份净消费（实扣减已退款）；无记录返回 0 */
    public long consumedOf(MaterialIdentity key) {
        Long current = consumed.get(key);
        return current == null ? 0L : current.longValue();
    }

    /** @return 本 run 净消费总量（实扣减已退款），保留既有读取入口 */
    public long consumedTotal() {
        return consumedTotal;
    }

    public long netConsumedTotal() {
        return consumedTotal;
    }

    public long grossChargedOf(MaterialIdentity key) {
        Long current = grossCharged.get(key);
        return current == null ? 0L : current.longValue();
    }

    public long refundedOf(MaterialIdentity key) {
        Long current = refunded.get(key);
        return current == null ? 0L : current.longValue();
    }

    public long grossChargedTotal() {
        return grossChargedTotal;
    }

    public long refundedTotal() {
        return refundedTotal;
    }

    /**
     * 开始新的一次 run：更换凭据身份，清空预留、净消费、总扣款与退款观测。
     *
     * <p><b>绝不触碰 amounts</b>：余额是玩家放进容器的资产，跨 run、跨重启都留在容器里；
     * 这里只清运行期占用与计数。调用方必须先完成旧 run 未决凭据的结算，再开始新 run；
     * 本类不持有凭据历史，更换身份后旧凭据一律无法兑现。</p>
     */
    public void beginRun() {
        requireNoPendingCredit();
        reserved.clear();
        reservationDemands.clear();
        consumed.clear();
        grossCharged.clear();
        refunded.clear();
        consumedTotal = 0L;
        grossChargedTotal = 0L;
        refundedTotal = 0L;
        runToken = new Object();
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
        for (Map.Entry<MaterialIdentity, Long> entry : amounts.entrySet()) {
            snapshot.add(new Entry(entry.getKey(), entry.getValue().longValue()));
        }
        return Collections.unmodifiableList(snapshot);
    }

    /** 一条容器存量：身份 + 数量。 */
    public static final class Entry {

        private final MaterialIdentity key;
        private final long amount;

        // 包内可见：存档解码（ProjectionCodec）要按文件里的顺序重建条目，而 Entry 不对外暴露构造点。
        Entry(MaterialIdentity key, long amount) {
            this.key = key;
            this.amount = amount;
        }

        public MaterialIdentity getKey() {
            return key;
        }

        public long getAmount() {
            return amount;
        }
    }
}
