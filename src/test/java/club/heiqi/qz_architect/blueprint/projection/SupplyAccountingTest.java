package club.heiqi.qz_architect.blueprint.projection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 实际供入、消费、退款及动态补料的同一份账，覆盖后项溢出与可撤信用的真实回归。 */
public class SupplyAccountingTest {

    private static final MaterialIdentity STONE = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null);
    private static final MaterialIdentity CHEST = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:chest", 0, null);

    @Test
    public void normalAndReplenishUseIndependentWatermarksIncludingRefunds() throws Exception {
        Projection projection = projection();
        MaterialBuffer buffer = projection.getBuffer();
        projection.creditSupply(one(STONE, 30L)).commit();
        long normal = SupplyMode.NORMAL.missing(80L, supplied(projection), 0L, buffer.amountOf(STONE));
        assertEquals(50L, normal);
        projection.creditSupply(one(STONE, normal)).commit();
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 50L));
        UnitChargeReceipt success = buffer.consumeReserved(1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(STONE, 40L)));
        assertTrue(success.markSuccessful());
        UnitChargeReceipt failed = buffer.consumeReserved(2L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(STONE, 10L)));
        assertTrue(buffer.refundConsumed(failed, failed.getChargedAmounts()));
        assertEquals(80L, supplied(projection));
        assertEquals(40L, buffer.amountOf(STONE));
        assertEquals(0L, SupplyMode.NORMAL.missing(80L, supplied(projection), 70L, buffer.amountOf(STONE)));
        long dynamic = SupplyMode.REPLENISH.missing(80L, supplied(projection), 70L, buffer.amountOf(STONE));
        assertEquals(30L, dynamic);
        projection.creditSupply(one(STONE, dynamic)).commit();
        assertEquals(110L, supplied(projection));
        assertEquals(70L, buffer.amountOf(STONE));
        assertEquals(0L, SupplyMode.REPLENISH.missing(80L, supplied(projection), 70L, buffer.amountOf(STONE)));
        assertEquals(0L, SupplyMode.NORMAL.missing(60L, supplied(projection), 70L, buffer.amountOf(STONE)));
        assertEquals(supplied(projection), Math.addExact(buffer.amountOf(STONE), buffer.consumedTotal()));
        assertFalse(projection.isBuildAccepted());
        Projection restored = ProjectionCodec.decode(ProjectionCodec.encode(projection));
        assertEquals(projection.getSuppliedTotals(), restored.getSuppliedTotals());
        assertEquals(70L, restored.getBuffer().amountOf(STONE));
    }

    /** B 已含 reserved，预留本身不能产生新缺口；预算未知值不能压制动态供料。 */
    @Test
    public void dynamicGapIncludesReservedAndDoesNotNeedBudget() {
        Projection projection = projection();
        projection.creditSupply(one(STONE, 40L)).commit();
        assertTrue(projection.getBuffer().reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 30L));
        assertEquals(30L, SupplyMode.REPLENISH.missing(0L, 40L, 70L, projection.getBuffer().amountOf(STONE)));
        assertEquals(Long.MAX_VALUE, SupplyMode.REPLENISH.missing(0L, Long.MAX_VALUE, Long.MAX_VALUE, 0L));
        assertEquals(0L, SupplyMode.NORMAL.missing(0L, Long.MAX_VALUE, Long.MAX_VALUE, 0L));
        assertEquals(Long.MAX_VALUE, SupplyMode.NORMAL.missing(Long.MAX_VALUE, 0L, 0L, 0L));
    }

    /** 后项 S 溢出和后项 B 溢出分别拒绝整笔，前项不出现半账。 */
    @Test
    public void eitherLedgerOverflowRejectsEveryIdentityBeforeMutation() {
        Projection suppliedOverflow = projection();
        suppliedOverflow.setSuppliedTotals(one(CHEST, Long.MAX_VALUE));
        assertThrows(ArithmeticException.class, () -> suppliedOverflow.creditSupply(pair(3L, 1L)));
        assertEquals(one(CHEST, Long.MAX_VALUE), suppliedOverflow.getSuppliedTotals());
        assertTrue(suppliedOverflow.getBuffer().isEmpty());
        suppliedOverflow.creditSupply(one(STONE, 1L)).commit();

        Projection balanceOverflow = projection();
        balanceOverflow.getBuffer().deposit(CHEST, Long.MAX_VALUE);
        assertThrows(ArithmeticException.class, () -> balanceOverflow.creditSupply(pair(3L, 1L)));
        assertTrue(balanceOverflow.getSuppliedTotals().isEmpty());
        assertEquals(0L, balanceOverflow.getBuffer().amountOf(STONE));
        assertEquals(Long.MAX_VALUE, balanceOverflow.getBuffer().amountOf(CHEST));
        balanceOverflow.creditSupply(one(STONE, 1L)).commit();
    }

    /** 各身份本身未溢出但单请求合计超 long 时，也必须在信用提交前整笔拒绝。 */
    @Test
    public void transferTotalOverflowDoesNotCreateAssets() {
        Projection projection = projection();
        assertThrows(ArithmeticException.class, () -> projection.creditSupply(pair(Long.MAX_VALUE, 1L)));
        assertTrue(projection.getSuppliedTotals().isEmpty());
        assertTrue(projection.getBuffer().isEmpty());
        projection.creditSupply(one(STONE, 1L)).commit();
    }

    /** 信用期间禁止任何余额/预留/收费/退款变化，避免余额 ABA 或旧快照覆盖后续账。 */
    @Test
    public void pendingCreditExcludesOtherMutationsAndRollbackPreservesRunAccounting() {
        Projection projection = projection();
        MaterialBuffer buffer = projection.getBuffer();
        projection.creditSupply(pair(10L, 4L)).commit();
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 6L));
        UnitChargeReceipt charge = buffer.consumeReserved(1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(STONE, 2L)));
        Map<MaterialIdentity, Long> transferred = pair(3L, 2L);
        Projection.SupplyCredit credit = projection.creditSupply(transferred);
        transferred.clear();
        assertEquals(11L, buffer.amountOf(STONE));
        assertEquals(pair(13L, 6L), projection.getSuppliedTotals());
        assertThrows(IllegalStateException.class, () -> buffer.deposit(STONE, 1L));
        assertThrows(IllegalStateException.class, () -> buffer.withdraw(STONE, 1L));
        assertThrows(IllegalStateException.class, () -> buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 1L));
        assertThrows(IllegalStateException.class, () -> buffer.releaseReservation(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 1L));
        assertThrows(IllegalStateException.class, () -> buffer.consumeReserved(2L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(STONE, 1L))));
        assertThrows(IllegalStateException.class, () -> buffer.refundConsumed(charge, charge.getChargedAmounts()));
        assertThrows(IllegalStateException.class, buffer::beginRun);
        assertThrows(IllegalStateException.class, () -> buffer.credit(one(STONE, 1L)));
        assertThrows(IllegalStateException.class, () -> projection.creditSupply(one(STONE, 1L)));
        assertThrows(IllegalStateException.class, () -> projection.setSuppliedTotals(one(STONE, 1L)));
        credit.rollback();
        credit.rollback();
        assertEquals(pair(10L, 4L), projection.getSuppliedTotals());
        assertEquals(8L, buffer.amountOf(STONE));
        assertEquals(4L, buffer.amountOf(CHEST));
        assertEquals(4L, buffer.reservedOf(STONE));
        assertEquals(2L, buffer.consumedOf(STONE));
        assertTrue(buffer.refundConsumed(charge, charge.getChargedAmounts()));
        projection.creditSupply(one(STONE, 5L)).commit();
        credit.rollback();
        assertEquals(15L, buffer.amountOf(STONE));
        assertEquals(pair(15L, 4L), projection.getSuppliedTotals());
    }

    @Test
    public void emptyCreditsSettleAndCannotRevokeACommittedTransfer() {
        Projection projection = projection();
        projection.creditSupply(Collections.<MaterialIdentity, Long>emptyMap()).rollback();
        projection.creditSupply(Collections.<MaterialIdentity, Long>emptyMap()).commit();
        Projection.SupplyCredit credit = projection.creditSupply(one(STONE, 3L));
        credit.commit();
        credit.commit();
        assertTrue(projection.getBuffer().withdraw(STONE, 1L));
        credit.rollback();
        assertEquals(one(STONE, 3L), projection.getSuppliedTotals());
        assertEquals(2L, projection.getBuffer().amountOf(STONE));
    }

    @Test
    public void invalidLaterEntryNeverCommitsAnEarlierCredit() {
        Projection projection = projection();
        assertThrows(IllegalArgumentException.class, () -> projection.creditSupply(pair(3L, 0L)));
        assertThrows(IllegalArgumentException.class, () -> projection.creditSupply(pair(3L, -1L)));
        assertTrue(projection.getSuppliedTotals().isEmpty());
        assertTrue(projection.getBuffer().isEmpty());
        projection.creditSupply(pair(3L, 2L)).commit();
        assertEquals(pair(3L, 2L), projection.getSuppliedTotals());
    }

    private static long supplied(Projection projection) {
        return projection.getSuppliedTotals().get(STONE).longValue();
    }

    private static Projection projection() {
        return new Projection(1L, "owner", "Owner", 0, 0, 0, 0, OrthogonalTransform.identity(),
            LayerOrder.DEFAULT, PlacementMode.STRICT, false, new byte[] { 1 }, 0L);
    }

    private static Map<MaterialIdentity, Long> one(MaterialIdentity key, long amount) {
        Map<MaterialIdentity, Long> result = new LinkedHashMap<MaterialIdentity, Long>();
        result.put(key, Long.valueOf(amount));
        return result;
    }

    private static Map<MaterialIdentity, Long> pair(long stone, long chest) {
        Map<MaterialIdentity, Long> result = one(STONE, stone);
        result.put(CHEST, Long.valueOf(chest));
        return result;
    }
}
