package club.heiqi.qz_architect.blueprint.projection;

import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 投影容器 B 上的库存转移责任账，随投影同一份存档原子提交。
 *
 * <p><b>责任口径</b>：{@link #reserve} 从 B 扣款并记下责任；之后的每个单位只能落入已交付、无效果、未知三者之一。
 * 已交付永不返还；无效果只在责任终结时一次性形成一笔返还（{@link ReclaimRecord}）；未知保持 SETTLING，
 * 不能由当前空槽猜成无效果。返还只回到 B，不是玩家供入，永不计入 S。</p>
 *
 * <p><b>写前约定</b>（给生产者）：世界写之前先把责任推进到 ATTEMPTING 并落盘。于是重启时仍为 RESERVED
 * 的责任一定没碰过世界，可以整笔撤回；ATTEMPTING 的余下单位只能转未知，见 {@link InventoryRecovery}。</p>
 *
 * <p>容器供料可带合法返回物（{@link SettlementRecord.LegalReturn}）：效果确认后按已交付数在终结时一次形成，
 * 与无效果返还一样只进 B、不计入 S；证明无效果只退原供料，未知两条线都不动。</p>
 *
 * <p>同一 {@link TransferKey} 以相同条款重放是幂等的（不二次扣款）；条款不同即拒绝。
 * 所有可失败的检查先于任何改动，失败即零改动。</p>
 */
public final class PersistentInventoryLedger {

    /** 单投影责任条数上限；终结条目为幂等保留键而不回收，满额时拒绝新扣款而不是静默丢键。 */
    static final int MAX_TRANSFERS = 65536;
    static final int MAX_KEY_BYTES = 1024;
    static final int MAX_ORIGIN_BYTES = 1024;
    static final int MAX_CAUSE_BYTES = 4096;
    /** 重启或接管时仍在尝试中的余下单位进入未知所用的原因。 */
    static final String INTERRUPTED_CAUSE = "interrupted-during-attempt";

    private final long projectionId;
    private final MaterialBuffer buffer;
    private final Projection projection;
    private final Map<TransferKey, Entry> entries = new LinkedHashMap<TransferKey, Entry>();

    PersistentInventoryLedger(Projection projection, MaterialBuffer buffer) {
        this.projection = Objects.requireNonNull(projection, "projection");
        this.projectionId = projection.getId();
        this.buffer = Objects.requireNonNull(buffer, "buffer");
    }

    /**
     * 从 B 扣款并登记一条 DELIVERY 责任。
     *
     * @return true 表示本次新扣款；false 表示同键同条款、且仍为 RESERVED 的重放——扣款仍在、没有任何改动，
     *         可以继续 {@link #beginAttempt}
     * @throws IllegalArgumentException 动作不是 DELIVERY、数量非正、文本超出存档预算，或同键条款不同
     * @throws IllegalStateException    B 的未预留余额不足、责任条数已满，或该键已离开 RESERVED（尝试中、
     *                                  未知或已终结——已撤回的键不能被答成"已扣款待续"）；均零改动
     */
    public boolean reserve(TransferKey key, InventoryAction action, long count, MaterialIdentity identity,
        SettlementRecord.Origin origin) {
        return reserve(key, action, count, identity, origin, SettlementRecord.LegalReturn.none());
    }

    /**
     * 同 {@link #reserve(TransferKey, InventoryAction, long, MaterialIdentity, SettlementRecord.Origin)}，
     * 并把合法返回物作为条款的一部分一起冻结；同键重放时返回物不同即条款不同。
     *
     * @throws IllegalArgumentException 另含：扣款数 × 每单位返回数无法计数
     */
    public boolean reserve(TransferKey key, InventoryAction action, long count, MaterialIdentity identity,
        SettlementRecord.Origin origin, SettlementRecord.LegalReturn legalReturn) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(legalReturn, "legalReturn");
        if (action != InventoryAction.DELIVERY) {
            throw new IllegalArgumentException("Only DELIVERY charges the projection container: " + action);
        }
        if (count <= 0L) throw new IllegalArgumentException("Charged count must be positive: " + count);
        Entry existing = entries.get(key);
        if (existing != null) {
            if (existing.action == action && existing.transfer.chargedCount() == count
                && existing.identity.equals(identity) && existing.origin.equals(origin)
                && existing.legal.equals(legalReturn)) {
                if (existing.transfer.settlementState() != SettlementState.RESERVED) {
                    throw new IllegalStateException("Transfer key " + key + " already left RESERVED: "
                        + existing.transfer.settlementState());
                }
                return false;
            }
            throw new IllegalArgumentException("Transfer key " + key + " was already charged with other terms");
        }
        requireEncodable(key.value(), MAX_KEY_BYTES, "transfer key");
        requireEncodable(origin.adapterId(), MAX_ORIGIN_BYTES, "origin adapter id");
        requireEncodable(origin.contract(), MAX_ORIGIN_BYTES, "origin contract");
        requireCountableReturn(count, legalReturn);
        if (entries.size() >= MAX_TRANSFERS) {
            throw new IllegalStateException("Projection inventory ledger is full");
        }
        if (buffer.availableOf(identity) < count || !buffer.withdraw(identity, count)) {
            throw new IllegalStateException("Projection container cannot cover the transfer " + key);
        }
        entries.put(key, new Entry(action, identity, origin, legalReturn, InventoryTransfer.reserved(key, count), ""));
        return true;
    }

    /** B 的未预留余额是否足以支付 count 个该身份；只读，不预留。 */
    public boolean covers(MaterialIdentity identity, long count) {
        Objects.requireNonNull(identity, "identity");
        if (count <= 0L) throw new IllegalArgumentException("Covered count must be positive: " + count);
        return buffer.availableOf(identity) >= count;
    }

    /** 世界写之前调用，并由调用方先落盘（写前约定）。 */
    public void beginAttempt(TransferKey key) {
        entry(key).transfer.beginAttempt();
    }

    public void commitDelivery(TransferKey key, long count) {
        Entry entry = entry(key);
        entry.transfer.confirmDelivered(count);
        settle(entry);
    }

    public void recordNoEffect(TransferKey key, long count) {
        Entry entry = entry(key);
        entry.transfer.confirmNoEffect(count);
        settle(entry);
    }

    /**
     * 余下全部单位的效果无法证明：转入 SETTLING 并记录原因，不退款。
     *
     * @param count 必须等于尚无回执的余下单位数——未知之后不再接受该次尝试的其他回执
     */
    public void markUnknown(TransferKey key, long count, String cause) {
        Entry entry = entry(key);
        requireEncodable(Objects.requireNonNull(cause, "cause"), MAX_CAUSE_BYTES, "settlement cause");
        if (cause.isEmpty()) throw new IllegalArgumentException("Unknown effect needs a cause");
        InventoryTransfer transfer = entry.transfer;
        if (transfer.settlementState() != SettlementState.ATTEMPTING) {
            throw new IllegalStateException("Inventory transfer is not ATTEMPTING");
        }
        if (count != transfer.chargedCount() - transfer.accountedCount()) {
            throw new IllegalArgumentException("Unknown effect must cover every unreceipted unit");
        }
        transfer.confirmUnknown(count);
        entry.cause = cause;
    }

    public void resolveUnknownDelivered(TransferKey key, long count) {
        Entry entry = entry(key);
        entry.transfer.resolveUnknownDelivered(count);
        settle(entry);
    }

    public void resolveUnknownNoEffect(TransferKey key, long count) {
        Entry entry = entry(key);
        entry.transfer.resolveUnknownNoEffect(count);
        settle(entry);
    }

    /**
     * 把所有未入账返还（无效果退回的原供料与合法返回物）整笔放回 B；全量溢出预检通过后才改动，否则零改动抛出。
     *
     * @return 是否有返还入账
     */
    public boolean creditReturns() {
        buffer.requireNoPendingCredit();
        Map<MaterialIdentity, Long> after = new LinkedHashMap<MaterialIdentity, Long>();
        for (Entry entry : entries.values()) {
            addPending(after, entry.identity, entry.unclaimedReturn);
            addPending(after, entry.legal.identity(), entry.unclaimedLegal);
        }
        if (after.isEmpty()) return false;
        // 两边全部通过溢出预检后，在同一个 owner 临界段提交余额与取消者归属。
        projection.includeClosingReturns(after);
        for (Entry entry : entries.values()) {
            if (entry.unclaimedReturn > 0L) {
                buffer.creditReturn(entry.identity, entry.unclaimedReturn);
                entry.unclaimedReturn = 0L;
            }
            if (entry.unclaimedLegal > 0L) {
                buffer.creditReturn(entry.legal.identity(), entry.unclaimedLegal);
                entry.unclaimedLegal = 0L;
            }
        }
        return true;
    }

    private void addPending(Map<MaterialIdentity, Long> after, MaterialIdentity identity, long amount) {
        if (amount == 0L) return;
        Long before = after.get(identity);
        long base = before == null ? buffer.amountOf(identity) : before.longValue();
        after.put(identity, Long.valueOf(Math.addExact(base, amount)));
    }

    /**
     * 尚需处理的责任：未终结的转移，以及已终结但返还尚未入账的转移。
     *
     * @param projectionId 调用方认定的投影；与本账不符即拒绝，防止把别的投影的责任重放到这里
     */
    public List<SettlementRecord> pendingSettlements(long projectionId) {
        if (projectionId != this.projectionId) {
            throw new IllegalArgumentException("Ledger belongs to projection " + this.projectionId);
        }
        List<SettlementRecord> pending = new ArrayList<SettlementRecord>();
        for (Map.Entry<TransferKey, Entry> entry : entries.entrySet()) {
            Entry value = entry.getValue();
            if (!value.transfer.isResolved() || value.unclaimedReturn > 0L || value.unclaimedLegal > 0L) {
                pending.add(snapshot(entry.getKey(), value));
            }
        }
        return Collections.unmodifiableList(pending);
    }

    public List<ReclaimRecord> reclaims() {
        List<ReclaimRecord> reclaims = new ArrayList<ReclaimRecord>();
        for (Map.Entry<TransferKey, Entry> entry : entries.entrySet()) {
            Entry value = entry.getValue();
            if (value.returnAmount > 0L) {
                reclaims.add(new ReclaimRecord(entry.getKey(), value.identity, value.returnAmount,
                    value.unclaimedReturn));
            }
        }
        return Collections.unmodifiableList(reclaims);
    }

    public long deliveredTotal() {
        long total = 0L;
        for (Entry entry : entries.values()) total = Math.addExact(total, entry.transfer.deliveredCount());
        return total;
    }

    /** 已扣款但尚无任何回执的单位。 */
    public long outstandingTotal() {
        long total = 0L;
        for (Entry entry : entries.values()) {
            total = Math.addExact(total, entry.transfer.chargedCount() - entry.transfer.accountedCount());
        }
        return total;
    }

    public long unknownTotal() {
        long total = 0L;
        for (Entry entry : entries.values()) total = Math.addExact(total, entry.transfer.unknownCount());
        return total;
    }

    /** 已形成的返还（含尚未入账的部分）。 */
    public long returnedTotal() {
        long total = 0L;
        for (Entry entry : entries.values()) total = Math.addExact(total, entry.returnAmount);
        return total;
    }

    /** 是否还有尚未证明效果的责任（未尝试、尝试中或未知）；带着它们删档会丢掉已扣款的持久责任。 */
    public boolean hasUnresolvedTransfers() {
        for (Entry entry : entries.values()) {
            if (!entry.transfer.isResolved()) return true;
        }
        return false;
    }

    /** 是否还有必须先重放才能冻结终结责任的条目：未尝试、尝试中或返还未入账。 */
    boolean requiresReplay() {
        for (Entry entry : entries.values()) {
            SettlementState state = entry.transfer.settlementState();
            if (state == SettlementState.RESERVED || state == SettlementState.ATTEMPTING
                || entry.unclaimedReturn > 0L || entry.unclaimedLegal > 0L) {
                return true;
            }
        }
        return false;
    }

    /**
     * 重放单条责任：RESERVED 整笔撤回，ATTEMPTING 的余下单位转未知，其余不动。
     *
     * @return 是否改动了该条责任
     */
    boolean recover(TransferKey key) {
        Entry entry = entry(key);
        InventoryTransfer transfer = entry.transfer;
        switch (transfer.settlementState()) {
            case RESERVED:
                transfer.cancel();
                settle(entry);
                return true;
            case ATTEMPTING:
                markUnknown(key, transfer.chargedCount() - transfer.accountedCount(), INTERRUPTED_CAUSE);
                return true;
            default:
                return false;
        }
    }

    /** 存档写侧：全部条目按登记顺序的快照。 */
    List<SettlementRecord> records() {
        List<SettlementRecord> records = new ArrayList<SettlementRecord>(entries.size());
        for (Map.Entry<TransferKey, Entry> entry : entries.entrySet()) {
            records.add(snapshot(entry.getKey(), entry.getValue()));
        }
        return records;
    }

    /**
     * 存档读侧：逐条重验后恢复。B 已按存档余额恢复（扣款与入账都已反映在其中），这里不改动 B。
     *
     * @throws IllegalArgumentException 任一条款或计数与状态不一致
     */
    void restore(SettlementRecord record) {
        Objects.requireNonNull(record, "record");
        if (record.projectionId() != projectionId) {
            throw new IllegalArgumentException("Settlement record belongs to another projection");
        }
        if (record.action() != InventoryAction.DELIVERY) {
            throw new IllegalArgumentException("Only DELIVERY transfers are persisted: " + record.action());
        }
        if (entries.containsKey(record.key())) {
            throw new IllegalArgumentException("Duplicate transfer key " + record.key());
        }
        if (entries.size() >= MAX_TRANSFERS) throw new IllegalArgumentException("Too many transfers");
        requireEncodable(record.key().value(), MAX_KEY_BYTES, "transfer key");
        requireEncodable(record.origin().adapterId(), MAX_ORIGIN_BYTES, "origin adapter id");
        requireEncodable(record.origin().contract(), MAX_ORIGIN_BYTES, "origin contract");
        requireEncodable(record.cause(), MAX_CAUSE_BYTES, "settlement cause");
        InventoryTransfer transfer = InventoryTransfer.restore(record.key(), record.chargedCount(),
            record.deliveredCount(), record.noEffectCount(), record.unknownCount(), record.state());
        if (record.state() == SettlementState.SETTLING && record.cause().isEmpty()) {
            throw new IllegalArgumentException("Unknown effect needs a cause");
        }
        // 原因只在转入未知时写下；从未进入 SETTLING 的状态带原因即为篡改。
        boolean neverUnknown = record.state() == SettlementState.RESERVED
            || record.state() == SettlementState.ATTEMPTING || record.state() == SettlementState.CANCELLED;
        if (neverUnknown && !record.cause().isEmpty()) {
            throw new IllegalArgumentException("Only an unknown effect carries a cause");
        }
        long expectedReturn = transfer.isResolved() ? transfer.noEffectCount() : 0L;
        if (record.returnAmount() != expectedReturn
            || record.unclaimedReturn() != 0L && record.unclaimedReturn() != record.returnAmount()) {
            throw new IllegalArgumentException("Return does not match the proven no-effect count");
        }
        SettlementRecord.LegalReturn legal = record.legalReturn();
        requireCountableReturn(record.chargedCount(), legal);
        long expectedLegal = transfer.isResolved() && legal.isPresent()
            ? transfer.deliveredCount() * legal.perUnit() : 0L;
        if (record.legalReturnAmount() != expectedLegal || record.unclaimedLegalReturn() != 0L
            && record.unclaimedLegalReturn() != record.legalReturnAmount()) {
            throw new IllegalArgumentException("Legal return does not match the delivered count");
        }
        Entry entry = new Entry(record.action(), record.identity(), record.origin(), legal, transfer, record.cause());
        entry.returnAmount = record.returnAmount();
        entry.unclaimedReturn = record.unclaimedReturn();
        entry.legalAmount = record.legalReturnAmount();
        entry.unclaimedLegal = record.unclaimedLegalReturn();
        entries.put(record.key(), entry);
    }

    private Entry entry(TransferKey key) {
        Entry entry = entries.get(Objects.requireNonNull(key, "key"));
        if (entry == null) throw new IllegalStateException("Unknown transfer key " + key);
        return entry;
    }

    /**
     * 责任终结时一次性取出无效果数形成返还；之后 takeRefundable 恒为 0，不会形成第二笔。
     * 合法返回物同在终结时按已交付数形成；终结只发生一次，已形成的数额不会被重算。
     */
    private static void settle(Entry entry) {
        long refundable = entry.transfer.takeRefundable();
        if (refundable > 0L) {
            entry.returnAmount = refundable;
            entry.unclaimedReturn = refundable;
        }
        if (entry.transfer.isResolved() && entry.legal.isPresent() && entry.legalAmount == 0L) {
            // 扣款时已预检 charged × perUnit 可计数，delivered ≤ charged，这里不会溢出。
            long formed = entry.transfer.deliveredCount() * entry.legal.perUnit();
            entry.legalAmount = formed;
            entry.unclaimedLegal = formed;
        }
    }

    /** 返回物数额必须能按扣款数计出，否则终结时无法形成（也写不进存档）。 */
    private static void requireCountableReturn(long count, SettlementRecord.LegalReturn legal) {
        if (!legal.isPresent()) return;
        try {
            Math.multiplyExact(count, legal.perUnit());
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("Legal return cannot be counted for " + count + " units", overflow);
        }
    }

    private SettlementRecord snapshot(TransferKey key, Entry entry) {
        InventoryTransfer transfer = entry.transfer;
        return new SettlementRecord(projectionId, key, entry.action, entry.identity, entry.origin,
            transfer.chargedCount(), transfer.deliveredCount(), transfer.noEffectCount(), transfer.unknownCount(),
            transfer.settlementState(), entry.cause, entry.returnAmount, entry.unclaimedReturn, entry.legal,
            entry.legalAmount, entry.unclaimedLegal);
    }

    /** 与存档写侧同一口径（严格 UTF-8、字节上限），保证登记成功的责任一定写得出去。 */
    private static void requireEncodable(String text, int maximumBytes, String field) {
        try {
            int length = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text)).remaining();
            if (length > maximumBytes) {
                throw new IllegalArgumentException("Projection " + field + " is too long: " + length);
            }
        } catch (CharacterCodingException failure) {
            throw new IllegalArgumentException("Projection " + field + " is not valid UTF-8", failure);
        }
    }

    private static final class Entry {
        private final InventoryAction action;
        private final MaterialIdentity identity;
        private final SettlementRecord.Origin origin;
        private final SettlementRecord.LegalReturn legal;
        private final InventoryTransfer transfer;
        private String cause;
        private long returnAmount;
        private long unclaimedReturn;
        private long legalAmount;
        private long unclaimedLegal;

        private Entry(InventoryAction action, MaterialIdentity identity, SettlementRecord.Origin origin,
            SettlementRecord.LegalReturn legal, InventoryTransfer transfer, String cause) {
            this.action = action;
            this.identity = identity;
            this.origin = origin;
            this.legal = legal;
            this.transfer = transfer;
            this.cause = cause;
        }
    }
}
