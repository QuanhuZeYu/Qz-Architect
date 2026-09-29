package club.heiqi.qz_architect.blueprint.projection;

import static club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedgerTest.ORIGIN;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.MaterialTestValues;

/**
 * 容器供料的合法返回物：扣款时连同原供料一起冻结；效果确认才按已交付数形成一次返回物入 B，
 * 证明无效果只退原供料，未知两条线都不动。返回物同样只进 B、不计入 S。
 */
public class LegalReturnLedgerTest {

    private static final MaterialIdentity WATER_BUCKET = MaterialTestValues.identity("minecraft:water_bucket", 0, null);
    private static final MaterialIdentity EMPTY_BUCKET = MaterialTestValues.identity("minecraft:bucket", 0, null);
    private static final SettlementRecord.LegalReturn BUCKET = SettlementRecord.LegalReturn.of(EMPTY_BUCKET, 1L);
    private static final TransferKey KEY = TransferKey.of("unit-3/fluid");

    private static Projection projectionWith(long waterBuckets) {
        Projection projection = new Projection(9L, "owner", "Owner", 0, 0, 64, 0, OrthogonalTransform.identity(),
            LayerOrder.DEFAULT, PlacementMode.STRICT, false, new byte[] {1}, 1L);
        if (waterBuckets > 0L) projection.getBuffer().deposit(WATER_BUCKET, waterBuckets);
        return projection;
    }

    @Test
    public void confirmedEffectConsumesTheSupplyAndCreditsTheLegalReturnOnce() {
        Projection projection = projectionWith(2L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        assertTrue(ledger.covers(WATER_BUCKET, 1L));

        assertTrue(ledger.reserve(KEY, InventoryAction.DELIVERY, 1L, WATER_BUCKET, ORIGIN, BUCKET));
        ledger.beginAttempt(KEY);
        ledger.commitDelivery(KEY, 1L);

        SettlementRecord settled = ledger.pendingSettlements(9L).get(0);
        assertEquals(BUCKET, settled.legalReturn());
        assertEquals(1L, settled.legalReturnAmount());
        assertEquals(1L, settled.unclaimedLegalReturn());
        assertEquals("原供料已被消耗，不形成原料返还", 0L, settled.returnAmount());

        assertTrue(ledger.creditReturns());
        assertFalse("返回物只入账一次", ledger.creditReturns());
        assertEquals(1L, projection.getBuffer().amountOf(WATER_BUCKET));
        assertEquals(1L, projection.getBuffer().amountOf(EMPTY_BUCKET));
        assertTrue("返回物不是玩家供入", projection.getSuppliedTotals().isEmpty());
        assertTrue(ledger.pendingSettlements(9L).isEmpty());
    }

    @Test
    public void provenNoEffectReturnsOnlyTheOriginalSupply() {
        Projection projection = projectionWith(1L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 1L, WATER_BUCKET, ORIGIN, BUCKET);
        ledger.beginAttempt(KEY);
        ledger.recordNoEffect(KEY, 1L);

        assertEquals(0L, ledger.pendingSettlements(9L).get(0).legalReturnAmount());
        assertTrue(ledger.creditReturns());
        assertEquals(1L, projection.getBuffer().amountOf(WATER_BUCKET));
        assertEquals("没有效果就没有合法返回物", 0L, projection.getBuffer().amountOf(EMPTY_BUCKET));
    }

    @Test
    public void unknownEffectKeepsBothLinesUntilTheEffectIsProven() {
        Projection projection = projectionWith(1L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 1L, WATER_BUCKET, ORIGIN, BUCKET);
        ledger.beginAttempt(KEY);
        ledger.markUnknown(KEY, 1L, "setBlock 抛出异常");

        assertFalse(ledger.creditReturns());
        assertEquals(0L, projection.getBuffer().amountOf(WATER_BUCKET));
        assertEquals(0L, projection.getBuffer().amountOf(EMPTY_BUCKET));

        ledger.resolveUnknownDelivered(KEY, 1L);
        assertTrue(ledger.creditReturns());
        assertEquals(0L, projection.getBuffer().amountOf(WATER_BUCKET));
        assertEquals(1L, projection.getBuffer().amountOf(EMPTY_BUCKET));
    }

    @Test
    public void anUnknownEffectProvenAfterARestartCreditsTheLegalReturnOnce() throws Exception {
        Projection projection = projectionWith(1L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 1L, WATER_BUCKET, ORIGIN, BUCKET);
        ledger.beginAttempt(KEY);
        ledger.markUnknown(KEY, 1L, "setBlock 抛出异常");

        Projection restarted = ProjectionCodec.decode(ProjectionCodec.encode(projection));
        PersistentInventoryLedger reloaded = restarted.getInventoryLedger();
        assertEquals(SettlementState.SETTLING, reloaded.pendingSettlements(9L).get(0).state());
        reloaded.resolveUnknownDelivered(KEY, 1L);

        assertTrue(reloaded.creditReturns());
        assertFalse("返回物只入账一次", reloaded.creditReturns());
        assertEquals(0L, restarted.getBuffer().amountOf(WATER_BUCKET));
        assertEquals(1L, restarted.getBuffer().amountOf(EMPTY_BUCKET));
        assertTrue(restarted.getSuppliedTotals().isEmpty());
        assertTrue(reloaded.pendingSettlements(9L).isEmpty());
    }

    @Test
    public void legalReturnIsPartOfTheFrozenTerms() {
        Projection projection = projectionWith(3L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 1L, WATER_BUCKET, ORIGIN, BUCKET);

        assertFalse(ledger.reserve(KEY, InventoryAction.DELIVERY, 1L, WATER_BUCKET, ORIGIN, BUCKET));
        assertThrows(IllegalArgumentException.class,
            () -> ledger.reserve(KEY, InventoryAction.DELIVERY, 1L, WATER_BUCKET, ORIGIN));
        assertThrows(IllegalArgumentException.class, () -> ledger.reserve(KEY, InventoryAction.DELIVERY, 1L,
            WATER_BUCKET, ORIGIN, SettlementRecord.LegalReturn.of(EMPTY_BUCKET, 2L)));
        assertEquals(2L, projection.getBuffer().amountOf(WATER_BUCKET));
    }

    @Test
    public void aLegalReturnThatCannotBeCountedIsRejectedBeforeCharging() {
        Projection projection = projectionWith(3L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();

        assertThrows(IllegalArgumentException.class, () -> ledger.reserve(KEY, InventoryAction.DELIVERY, 2L,
            WATER_BUCKET, ORIGIN, SettlementRecord.LegalReturn.of(EMPTY_BUCKET, Long.MAX_VALUE)));
        assertEquals(3L, projection.getBuffer().amountOf(WATER_BUCKET));
        assertTrue(ledger.pendingSettlements(9L).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> SettlementRecord.LegalReturn.of(EMPTY_BUCKET, 0L));
    }

    @Test
    public void anOverflowingLegalReturnChangesNothingAndStaysPending() {
        Projection projection = projectionWith(1L);
        projection.getBuffer().deposit(EMPTY_BUCKET, Long.MAX_VALUE);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 1L, WATER_BUCKET, ORIGIN, BUCKET);
        ledger.beginAttempt(KEY);
        ledger.commitDelivery(KEY, 1L);

        assertThrows(ArithmeticException.class, ledger::creditReturns);
        assertEquals(Long.MAX_VALUE, projection.getBuffer().amountOf(EMPTY_BUCKET));
        assertEquals(1L, ledger.pendingSettlements(9L).get(0).unclaimedLegalReturn());
        assertTrue("未入账的返回物同样要求先重放", ledger.requiresReplay());
    }

    @Test
    public void legalReturnSurvivesARestartAndForgedAmountsAreRejected() throws Exception {
        Projection projection = projectionWith(2L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 1L, WATER_BUCKET, ORIGIN, BUCKET);
        ledger.beginAttempt(KEY);
        ledger.commitDelivery(KEY, 1L);
        ledger.reserve(TransferKey.of("plain"), InventoryAction.DELIVERY, 1L, WATER_BUCKET, ORIGIN);

        Projection decoded = ProjectionCodec.decode(ProjectionCodec.encode(projection));
        List<SettlementRecord> before = ledger.pendingSettlements(9L);
        assertEquals(before, decoded.getInventoryLedger().pendingSettlements(9L));
        assertEquals(BUCKET, decoded.getInventoryLedger().pendingSettlements(9L).get(0).legalReturn());
        assertFalse(decoded.getInventoryLedger().pendingSettlements(9L).get(1).legalReturn().isPresent());

        // 基线可恢复；返回物数额必须等于终结时的已交付数 × 每单位返回数，入账只能是整笔。
        restorable(record(1L, 1L, 0L, SettlementState.SETTLED, BUCKET, 1L, 1L));
        restorable(record(1L, 1L, 0L, SettlementState.SETTLED, BUCKET, 1L, 0L));
        restorable(record(1L, 0L, 1L, SettlementState.SETTLED, BUCKET, 0L, 0L));
        rejected(record(1L, 1L, 0L, SettlementState.SETTLED, BUCKET, 2L, 2L));
        rejected(record(1L, 1L, 0L, SettlementState.SETTLED, BUCKET, 0L, 0L));
        rejected(record(1L, 0L, 0L, SettlementState.ATTEMPTING, BUCKET, 1L, 1L));
        rejected(record(1L, 1L, 0L, SettlementState.SETTLED, SettlementRecord.LegalReturn.none(), 1L, 1L));
        rejected(record(2L, 0L, 0L, SettlementState.RESERVED, SettlementRecord.LegalReturn.of(EMPTY_BUCKET,
            Long.MAX_VALUE), 0L, 0L));
    }

    private static SettlementRecord record(long charged, long delivered, long noEffect, SettlementState state,
        SettlementRecord.LegalReturn legal, long legalAmount, long unclaimedLegal) {
        long returned = state == SettlementState.SETTLED ? noEffect : 0L;
        return new SettlementRecord(9L, KEY, InventoryAction.DELIVERY, WATER_BUCKET, ORIGIN, charged, delivered,
            noEffect, 0L, state, "", returned, 0L, legal, legalAmount, unclaimedLegal);
    }

    private static void restorable(SettlementRecord record) {
        projectionWith(0L).getInventoryLedger().restore(record);
    }

    private static void rejected(SettlementRecord record) {
        assertThrows(IllegalArgumentException.class, () -> projectionWith(0L).getInventoryLedger().restore(record));
    }
}
