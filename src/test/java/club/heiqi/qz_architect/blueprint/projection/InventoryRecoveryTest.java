package club.heiqi.qz_architect.blueprint.projection;

import static club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedgerTest.CHEST_ITEM;
import static club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedgerTest.KEY;
import static club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedgerTest.ORIGIN;
import static club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedgerTest.projectionWith;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

/**
 * 崩溃边界重放：扣款后、世界写中、回执后、返还入账后各存一次档，重启解码再重放。
 *
 * <p>写前约定：生产者在世界写之前保存 ATTEMPTING。因此重启时仍是 RESERVED 的责任一定没有碰过世界，
 * 可以整笔撤回；ATTEMPTING 则可能已写，只能转未知（SETTLING），不能由当前空槽猜成无效果。</p>
 */
public class InventoryRecoveryTest {

    private static Projection restart(Projection projection) throws Exception {
        return ProjectionCodec.decode(ProjectionCodec.encode(projection));
    }

    private static boolean replay(Projection projection) {
        return InventoryRecovery.replay(projection,
            projection.getInventoryLedger().pendingSettlements(projection.getId()));
    }

    @Test
    public void crashAfterTheChargeCancelsTheUntouchedTransferAndRestoresTheContainerOnce() throws Exception {
        Projection projection = projectionWith(10L);
        projection.getInventoryLedger().reserve(KEY, InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN);

        Projection restarted = restart(projection);
        assertEquals(6L, restarted.getBuffer().amountOf(CHEST_ITEM));
        assertEquals(SettlementState.RESERVED,
            restarted.getInventoryLedger().pendingSettlements(9L).get(0).state());

        assertTrue(replay(restarted));
        assertEquals(10L, restarted.getBuffer().amountOf(CHEST_ITEM));
        assertTrue("撤回物不是玩家供入", restarted.getSuppliedTotals().isEmpty());
        assertTrue(restarted.getInventoryLedger().pendingSettlements(9L).isEmpty());

        Projection again = restart(restarted);
        assertFalse("重放幂等：再次重启不得再退一次", replay(again));
        assertEquals(10L, again.getBuffer().amountOf(CHEST_ITEM));
    }

    @Test
    public void crashDuringTheWorldWriteLeavesTheRemainderUnknownAndUnrefunded() throws Exception {
        Projection projection = projectionWith(10L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 5L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(KEY);
        ledger.commitDelivery(KEY, 2L);

        Projection restarted = restart(projection);
        assertEquals(SettlementState.ATTEMPTING,
            restarted.getInventoryLedger().pendingSettlements(9L).get(0).state());
        assertTrue(replay(restarted));

        List<SettlementRecord> pending = restarted.getInventoryLedger().pendingSettlements(9L);
        assertEquals(1, pending.size());
        assertEquals(SettlementState.SETTLING, pending.get(0).state());
        assertEquals(2L, pending.get(0).deliveredCount());
        assertEquals(3L, pending.get(0).unknownCount());
        assertFalse(pending.get(0).cause().isEmpty());
        assertEquals("未知效果不能由重启证明为无效果", 5L, restarted.getBuffer().amountOf(CHEST_ITEM));
        assertFalse(replay(restart(restarted)));
    }

    @Test
    public void crashAfterTheReceiptCreditsTheReturnExactlyOnce() throws Exception {
        Projection projection = projectionWith(10L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 5L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(KEY);
        ledger.commitDelivery(KEY, 3L);
        ledger.recordNoEffect(KEY, 2L);

        Projection restarted = restart(projection);
        assertEquals(2L, restarted.getInventoryLedger().reclaims().get(0).unclaimed());
        assertTrue(replay(restarted));
        assertEquals(7L, restarted.getBuffer().amountOf(CHEST_ITEM));
        assertTrue(restarted.getSuppliedTotals().isEmpty());

        Projection again = restart(restarted);
        assertFalse(replay(again));
        assertEquals("已交付部分永不退，返还只入账一次", 7L, again.getBuffer().amountOf(CHEST_ITEM));
        assertEquals(1, again.getInventoryLedger().reclaims().size());
    }

    @Test
    public void crashAfterTheReturnWasCreditedChangesNothing() throws Exception {
        Projection projection = projectionWith(10L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 5L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(KEY);
        ledger.recordNoEffect(KEY, 5L);
        ledger.creditReturns();

        Projection restarted = restart(projection);
        assertFalse(replay(restarted));
        assertEquals(10L, restarted.getBuffer().amountOf(CHEST_ITEM));
        assertEquals(0L, restarted.getInventoryLedger().reclaims().get(0).unclaimed());
    }

    @Test
    public void settlingResolvedLaterAsNoEffectReturnsOnlyTheProvenPart() throws Exception {
        Projection projection = projectionWith(10L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 5L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(KEY);
        ledger.markUnknown(KEY, 5L, "区块未加载");

        Projection restarted = restart(projection);
        PersistentInventoryLedger reloaded = restarted.getInventoryLedger();
        reloaded.resolveUnknownDelivered(KEY, 3L);
        reloaded.resolveUnknownNoEffect(KEY, 2L);
        assertTrue(replay(restarted));
        assertEquals(7L, restarted.getBuffer().amountOf(CHEST_ITEM));
        assertTrue(reloaded.pendingSettlements(9L).isEmpty());
    }
}
