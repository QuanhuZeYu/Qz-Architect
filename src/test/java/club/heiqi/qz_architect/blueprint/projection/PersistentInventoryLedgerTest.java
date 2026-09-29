package club.heiqi.qz_architect.blueprint.projection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.MaterialTestValues;

/** 投影库存责任账：收费一次、已交付不可退、无效果只进入一次返还、未知不退、返还只进容器不进 S。 */
public class PersistentInventoryLedgerTest {

    static final MaterialIdentity CHEST_ITEM = MaterialTestValues.identity("minecraft:cobblestone", 0, null);
    static final SettlementRecord.Origin ORIGIN = new SettlementRecord.Origin("minecraft:chest", "none", 7L);
    static final TransferKey KEY = TransferKey.of("unit-12/slot-3");

    static Projection projectionWith(long buffered) {
        Projection projection = new Projection(9L, "owner", "Owner", 0, 0, 64, 0, OrthogonalTransform.identity(),
            LayerOrder.DEFAULT, PlacementMode.STRICT, false, new byte[] {1}, 1L);
        if (buffered > 0L) {
            projection.getBuffer().deposit(CHEST_ITEM, buffered);
        }
        return projection;
    }

    @Test
    public void reservingChargesTheContainerOnceAndReplayingTheSameKeyIsIdempotent() {
        Projection projection = projectionWith(10L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();

        assertTrue(ledger.reserve(KEY, InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN));
        assertEquals(6L, projection.getBuffer().amountOf(CHEST_ITEM));

        assertFalse("同一 TransferKey 重放不得二次扣款", ledger.reserve(KEY, InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN));
        assertEquals(6L, projection.getBuffer().amountOf(CHEST_ITEM));
        assertThrows(IllegalArgumentException.class,
            () -> ledger.reserve(KEY, InventoryAction.DELIVERY, 5L, CHEST_ITEM, ORIGIN));
        assertEquals(1, ledger.pendingSettlements(9L).size());
        assertEquals(SettlementState.RESERVED, ledger.pendingSettlements(9L).get(0).state());
    }

    @Test
    public void reservingMoreThanTheUnreservedContainerChangesNothing() {
        Projection projection = projectionWith(3L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();

        assertThrows(IllegalStateException.class,
            () -> ledger.reserve(KEY, InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN));
        assertEquals(3L, projection.getBuffer().amountOf(CHEST_ITEM));
        assertTrue(ledger.pendingSettlements(9L).isEmpty());
    }

    @Test
    public void deliveredUnitsAreNeverReturnedAndNoEffectEntersOneReclaim() {
        Projection projection = projectionWith(10L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 5L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(KEY);
        ledger.commitDelivery(KEY, 3L);
        ledger.recordNoEffect(KEY, 2L);

        List<ReclaimRecord> reclaims = ledger.reclaims();
        assertEquals(1, reclaims.size());
        assertEquals(2L, reclaims.get(0).amount());
        assertEquals("返还尚未入账前全部未领取", 2L, reclaims.get(0).unclaimed());
        assertEquals(5L, projection.getBuffer().amountOf(CHEST_ITEM));

        assertTrue(ledger.creditReturns());
        assertEquals("只有无效果部分回到容器", 7L, projection.getBuffer().amountOf(CHEST_ITEM));
        assertTrue("返还物不是玩家供入", projection.getSuppliedTotals().isEmpty());
        assertFalse("返还只入账一次", ledger.creditReturns());
        assertEquals(7L, projection.getBuffer().amountOf(CHEST_ITEM));
        assertEquals(1, ledger.reclaims().size());
        assertEquals(0L, ledger.reclaims().get(0).unclaimed());
        assertTrue(ledger.pendingSettlements(9L).isEmpty());
    }

    @Test
    public void unknownEffectStaysSettlingWithItsCauseAndIsNotReturned() {
        Projection projection = projectionWith(10L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 5L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(KEY);
        ledger.commitDelivery(KEY, 1L);
        ledger.markUnknown(KEY, 4L, "目标容器在写入后被卸载");

        assertFalse("未知效果不能退款", ledger.creditReturns());
        assertEquals(5L, projection.getBuffer().amountOf(CHEST_ITEM));
        List<SettlementRecord> pending = ledger.pendingSettlements(9L);
        assertEquals(1, pending.size());
        assertEquals(SettlementState.SETTLING, pending.get(0).state());
        assertEquals(4L, pending.get(0).unknownCount());
        assertEquals("目标容器在写入后被卸载", pending.get(0).cause());
        assertEquals(ORIGIN, pending.get(0).origin());
    }

    @Test
    public void totalsKeepDeliveredOutstandingUnknownAndReturnedApart() {
        Projection projection = projectionWith(20L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        TransferKey delivered = TransferKey.of("delivered");
        TransferKey unknown = TransferKey.of("unknown");
        TransferKey waiting = TransferKey.of("waiting");
        ledger.reserve(delivered, InventoryAction.DELIVERY, 5L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(delivered);
        ledger.commitDelivery(delivered, 3L);
        ledger.recordNoEffect(delivered, 2L);
        ledger.creditReturns();
        ledger.reserve(unknown, InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(unknown);
        ledger.markUnknown(unknown, 4L, "区块未加载");
        ledger.reserve(waiting, InventoryAction.DELIVERY, 6L, CHEST_ITEM, ORIGIN);

        assertEquals(3L, ledger.deliveredTotal());
        assertEquals(6L, ledger.outstandingTotal());
        assertEquals(4L, ledger.unknownTotal());
        assertEquals(2L, ledger.returnedTotal());
    }

    @Test
    public void onlyDeliveryIsAChargedTransferAction() {
        PersistentInventoryLedger ledger = projectionWith(10L).getInventoryLedger();
        assertThrows(IllegalArgumentException.class,
            () -> ledger.reserve(KEY, InventoryAction.RECLAIM, 1L, CHEST_ITEM, ORIGIN));
    }

    /** 普通材料退款凭据：退款向量是独立副本，不与扣款向量共享同一实例。 */
    @Test
    public void refundedAmountsDoNotAliasChargedAmounts() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(CHEST_ITEM, 5L);
        assertTrue(buffer.reserve(MaterialRequirement.exact(CHEST_ITEM), 2L));
        UnitChargeReceipt receipt = buffer.consumeReserved(0L,
            MaterialTestValues.exactRequests(Collections.singletonMap(CHEST_ITEM, 2L)));
        assertTrue(buffer.refundConsumed(receipt, receipt.getChargedAmounts()));

        assertEquals(receipt.getChargedAmounts(), receipt.getRefundedAmounts());
        assertNotSame(receipt.getChargedAmounts(), receipt.getRefundedAmounts());
    }

    @Test
    public void reservingAKeyThatAlreadyLeftReservedIsRejectedWithoutCharging() {
        Projection projection = projectionWith(10L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN);
        assertTrue(ledger.recover(KEY));
        assertEquals(6L, projection.getBuffer().amountOf(CHEST_ITEM));

        // 已撤回的键再以同条款登记：不能答成"已扣款待续"，否则生产者会在未扣款时写世界。
        assertThrows(IllegalStateException.class,
            () -> ledger.reserve(KEY, InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN));
        assertEquals(6L, projection.getBuffer().amountOf(CHEST_ITEM));

        TransferKey attempting = TransferKey.of("unit-12/slot-4");
        ledger.reserve(attempting, InventoryAction.DELIVERY, 2L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(attempting);
        assertThrows(IllegalStateException.class,
            () -> ledger.reserve(attempting, InventoryAction.DELIVERY, 2L, CHEST_ITEM, ORIGIN));
        assertEquals(4L, projection.getBuffer().amountOf(CHEST_ITEM));
    }

    @Test
    public void unresolvedTransfersStayVisibleUntilTheirEffectIsProven() {
        Projection projection = projectionWith(10L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        assertFalse(ledger.hasUnresolvedTransfers());
        ledger.reserve(KEY, InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(KEY);
        ledger.markUnknown(KEY, 4L, "timeout");
        assertTrue("未知效果仍是持久责任", ledger.hasUnresolvedTransfers());
        ledger.resolveUnknownNoEffect(KEY, 4L);
        assertFalse(ledger.hasUnresolvedTransfers());
    }

    @Test
    public void creditingReturnsWhileAMaterialCreditIsOpenChangesNothing() {
        Projection projection = projectionWith(10L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(KEY);
        ledger.recordNoEffect(KEY, 4L);
        projection.getBuffer().credit(Collections.singletonMap(CHEST_ITEM, Long.valueOf(1L)));

        assertThrows(IllegalStateException.class, ledger::creditReturns);
        assertEquals(7L, projection.getBuffer().amountOf(CHEST_ITEM));
        assertEquals(4L, ledger.reclaims().get(0).unclaimed());
    }

    @Test
    public void restoreRejectsCountsThatFitTheChargeButNotTheirState() {
        // 基线：同一形状的合法记录都能恢复，下面的拒绝只来自逐状态不变量，而不是合计超过扣款。
        restorable(record(5L, 1L, 0L, 0L, SettlementState.ATTEMPTING, "", 0L, 0L));
        restorable(record(5L, 1L, 0L, 4L, SettlementState.SETTLING, "timeout", 0L, 0L));
        restorable(record(5L, 3L, 2L, 0L, SettlementState.SETTLED, "", 2L, 2L));
        restorable(record(5L, 0L, 5L, 0L, SettlementState.CANCELLED, "", 5L, 0L));

        rejected(record(5L, 1L, 0L, 2L, SettlementState.SETTLING, "timeout", 0L, 0L));
        rejected(record(5L, 1L, 4L, 0L, SettlementState.CANCELLED, "", 4L, 0L));
        rejected(record(5L, 3L, 2L, 0L, SettlementState.SETTLED, "", 1L, 1L));
        rejected(record(5L, 1L, 0L, 4L, SettlementState.SETTLING, "", 0L, 0L));
        rejected(record(5L, 1L, 0L, 0L, SettlementState.ATTEMPTING, "timeout", 0L, 0L));
        rejected(record(5L, 0L, 5L, 0L, SettlementState.CANCELLED, "timeout", 5L, 0L));
    }

    private static SettlementRecord record(long charged, long delivered, long noEffect, long unknown,
        SettlementState state, String cause, long returned, long unclaimed) {
        return new SettlementRecord(9L, KEY, InventoryAction.DELIVERY, CHEST_ITEM, ORIGIN, charged, delivered,
            noEffect, unknown, state, cause, returned, unclaimed);
    }

    private static void restorable(SettlementRecord record) {
        projectionWith(0L).getInventoryLedger().restore(record);
    }

    private static void rejected(SettlementRecord record) {
        assertThrows(IllegalArgumentException.class, () -> projectionWith(0L).getInventoryLedger().restore(record));
    }
}
