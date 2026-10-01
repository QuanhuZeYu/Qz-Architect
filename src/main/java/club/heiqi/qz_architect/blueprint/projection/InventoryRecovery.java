package club.heiqi.qz_architect.blueprint.projection;

import java.util.List;
import java.util.Objects;

/**
 * 重启、取消与接管时的库存责任重放：先把责任收敛到可证明的状态，再决定投影可以进入哪个阶段。
 *
 * <p>重放只依据责任账本身，不读世界：RESERVED 按写前约定一定没碰过世界，整笔撤回到 B；
 * ATTEMPTING 的余下单位可能已写入，只能转为未知（SETTLING），不能由当前空槽或自然流体消失证明无效果；
 * SETTLING 原样保留。最后把已终结责任的未入账返还整笔放回 B（不计入 S）。</p>
 *
 * <p>重放幂等：第二次重放同一份账不会再撤回、再转未知或再入账，也不会复制源物料或返还物。
 * 调用方必须保证此刻没有生产者持有这些责任（装载时、收敛后的取消/接管）。</p>
 */
public final class InventoryRecovery {

    private InventoryRecovery() {}

    /**
     * @param records 由 {@link PersistentInventoryLedger#pendingSettlements(long)} 取得的待处理责任；
     *                只用来选定要重放的键，状态以账内实时状态为准
     * @return 是否改动了责任账或 B（调用方据此决定是否落盘）
     */
    public static boolean replay(Projection projection, List<SettlementRecord> records) {
        Objects.requireNonNull(projection, "projection");
        Objects.requireNonNull(records, "records");
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        for (SettlementRecord record : records) {
            if (record.projectionId() != projection.getId()) {
                throw new IllegalArgumentException("Settlement record belongs to another projection");
            }
        }
        boolean changed = false;
        for (SettlementRecord record : records) {
            changed |= ledger.recover(record.key());
        }
        return ledger.creditReturns() | changed;
    }
}
