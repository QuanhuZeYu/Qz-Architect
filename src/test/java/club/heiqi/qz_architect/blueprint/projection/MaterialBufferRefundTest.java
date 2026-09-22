package club.heiqi.qz_architect.blueprint.projection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 材料账的实际原子性与收费凭据隔离回归；只通过生产 API 构造边界，不改私有字段。 */
public class MaterialBufferRefundTest {

    private static final MaterialIdentity STONE = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null);
    private static final MaterialIdentity CHEST = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:chest", 0, "{Items:[]}");

    /** 后一个身份预留不足时，前一个身份不能已经扣掉或被记入消费。 */
    @Test
    public void aLaterShortageRejectsTheWholeCharge() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(STONE, 5L);
        buffer.deposit(CHEST, 5L);
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 3L));
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(CHEST), 2L));
        assertNull(buffer.consumeReserved(0L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(pair(3L, 3L))));
        assertBalance(buffer, STONE, 5L, 3L, 0L, 0L, 0L);
        assertBalance(buffer, CHEST, 5L, 2L, 0L, 0L, 0L);
        assertTotals(buffer, 0L, 0L, 0L);
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(CHEST), 1L));
        assertNotNull(buffer.consumeReserved(0L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(pair(3L, 3L))));
        assertBalance(buffer, STONE, 2L, 0L, 3L, 3L, 0L);
        assertBalance(buffer, CHEST, 2L, 0L, 3L, 3L, 0L);
        assertTotals(buffer, 6L, 0L, 6L);
    }

    /** 单次多身份向量求和溢出时，前面的身份也不能留下半账。 */
    @Test
    public void aChargeVectorOverflowLeavesEveryIdentityUntouched() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(STONE, Long.MAX_VALUE);
        buffer.deposit(CHEST, 1L);
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), Long.MAX_VALUE));
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(CHEST), 1L));
        assertThrows(ArithmeticException.class, () -> buffer.consumeReserved(1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(pair(Long.MAX_VALUE, 1L))));
        assertBalance(buffer, STONE, Long.MAX_VALUE, Long.MAX_VALUE, 0L, 0L, 0L);
        assertBalance(buffer, CHEST, 1L, 1L, 0L, 0L, 0L);
        assertTotals(buffer, 0L, 0L, 0L);
    }

    /** 先前收费已占满计数时，再供入也不能绕过累计边界并在最后一步留下半账。 */
    @Test
    public void accumulatedNetOverflowDoesNotDebitOrReleaseReservations() {
        for (MaterialIdentity nextKey : new MaterialIdentity[] { STONE, CHEST }) {
            MaterialBuffer buffer = new MaterialBuffer();
            buffer.deposit(STONE, Long.MAX_VALUE);
            assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), Long.MAX_VALUE));
            assertNotNull(buffer.consumeReserved(1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(STONE, Long.MAX_VALUE))));
            buffer.deposit(nextKey, 1L);
            assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(nextKey), 1L));
            assertThrows(ArithmeticException.class, () -> buffer.consumeReserved(2L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(nextKey, 1L))));
            assertEquals(1L, buffer.amountOf(nextKey));
            assertEquals(1L, buffer.reservedOf(nextKey));
            assertEquals(Long.MAX_VALUE, buffer.consumedOf(STONE));
            assertEquals(0L, buffer.consumedOf(CHEST));
            assertTotals(buffer, Long.MAX_VALUE, 0L, Long.MAX_VALUE);
        }
    }

    /** 净消费已退到零也不能让总扣款溢出；总计和逐身份计数都要在扣款前校验。 */
    @Test
    public void grossOverflowAfterRefundCannotChargeAgain() {
        for (MaterialIdentity nextKey : new MaterialIdentity[] { STONE, CHEST }) {
            MaterialBuffer buffer = new MaterialBuffer();
            buffer.deposit(STONE, Long.MAX_VALUE);
            assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), Long.MAX_VALUE));
            UnitChargeReceipt first = buffer.consumeReserved(1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(STONE, Long.MAX_VALUE)));
            assertTrue(buffer.refundConsumed(first, first.getChargedAmounts()));
            if (nextKey == CHEST) {
                buffer.deposit(CHEST, 1L);
            }
            assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(nextKey), 1L));
            long balance = buffer.amountOf(nextKey);
            assertThrows(ArithmeticException.class, () -> buffer.consumeReserved(2L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(nextKey, 1L))));
            assertEquals(balance, buffer.amountOf(nextKey));
            assertEquals(1L, buffer.reservedOf(nextKey));
            assertEquals(0L, buffer.consumedOf(nextKey));
            assertTotals(buffer, Long.MAX_VALUE, Long.MAX_VALUE, 0L);
        }
    }

    /** 精确多身份实扣只退一次，不恢复已经消耗的预留，也不重新解释物品身份。 */
    @Test
    public void aCompleteRefundPreservesOtherReservationsAndCannotRepeat() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(STONE, 10L);
        buffer.deposit(CHEST, 8L);
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 6L));
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(CHEST), 5L));
        Map<MaterialIdentity, Long> requested = pair(3L, 4L);
        UnitChargeReceipt receipt = buffer.consumeReserved(27L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(requested));
        requested.clear();
        assertEquals(27L, receipt.getUnitId());
        assertEquals(pair(3L, 4L), receipt.getChargedAmounts());
        assertEquals(7L, receipt.getChargedTotal());
        assertEquals(UnitChargeReceipt.WorldChangeEvidence.UNKNOWN, receipt.getWorldChangeEvidence());
        // 这份证据可在后续 tick 的写后读回形成；从未知到已变不影响退款资格。
        receipt.observeWorldChanged();
        assertTrue(buffer.refundConsumed(receipt, pair(3L, 4L)));
        assertEquals(UnitChargeReceipt.WorldChangeEvidence.CHANGED, receipt.getWorldChangeEvidence());
        assertEquals(UnitChargeReceipt.Settlement.REFUNDED, receipt.getSettlement());
        assertEquals(pair(3L, 4L), receipt.getRefundedAmounts());
        assertEquals(7L, receipt.getRefundedTotal());
        assertTrue(receipt.isRefundSettled());
        assertFalse(receipt.markSuccessful());
        assertFalse(buffer.refundConsumed(receipt, pair(3L, 4L)));
        assertBalance(buffer, STONE, 10L, 3L, 0L, 3L, 3L);
        assertBalance(buffer, CHEST, 8L, 1L, 0L, 4L, 4L);
        assertEquals(7L, buffer.availableOf(STONE));
        assertEquals(7L, buffer.availableOf(CHEST));
        assertTotals(buffer, 7L, 7L, 0L);
    }

    /** 部分退款、超额、替换 NBT 身份都整笔拒绝，且不能锁死原本可合法退款的凭据。 */
    @Test
    public void incompleteOrDifferentRefundVectorsAreRejectedWithoutSettlement() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(STONE, 3L);
        buffer.deposit(CHEST, 4L);
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 3L));
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(CHEST), 4L));
        UnitChargeReceipt receipt = buffer.consumeReserved(1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(pair(3L, 4L)));
        assertFalse(buffer.refundConsumed(receipt, one(STONE, 3L)));
        assertFalse(buffer.refundConsumed(receipt, pair(2L, 4L)));
        assertFalse(buffer.refundConsumed(receipt, pair(4L, 4L)));
        Map<MaterialIdentity, Long> differentNbt = one(STONE, 3L);
        differentNbt.put(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:chest", 0, null), Long.valueOf(4L));
        assertFalse(buffer.refundConsumed(receipt, differentNbt));
        assertThrows(IllegalArgumentException.class, () -> buffer.refundConsumed(receipt, pair(3L, -1L)));
        assertFalse(receipt.isSettled());
        assertTrue(receipt.getRefundedAmounts().isEmpty());
        assertBalance(buffer, STONE, 0L, 0L, 3L, 3L, 0L);
        assertBalance(buffer, CHEST, 0L, 0L, 4L, 4L, 0L);
        assertTrue(buffer.refundConsumed(receipt, receipt.getChargedAmounts()));
        assertTotals(buffer, 7L, 7L, 0L);
    }

    /** 后一个身份余额溢出时，前一个身份也不得先退；凭据保持未决，条件恢复后可完整重试。 */
    @Test
    public void aLaterRefundOverflowLeavesBalancesCountersAndReceiptUntouched() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(STONE, 3L);
        buffer.deposit(CHEST, 4L);
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 3L));
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(CHEST), 4L));
        UnitChargeReceipt receipt = buffer.consumeReserved(1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(pair(3L, 4L)));
        buffer.deposit(STONE, 5L);
        buffer.deposit(CHEST, Long.MAX_VALUE);
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 2L));
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(CHEST), 1L));
        assertThrows(ArithmeticException.class, () -> buffer.refundConsumed(receipt, receipt.getChargedAmounts()));
        assertBalance(buffer, STONE, 5L, 2L, 3L, 3L, 0L);
        assertBalance(buffer, CHEST, Long.MAX_VALUE, 1L, 4L, 4L, 0L);
        assertTotals(buffer, 7L, 0L, 7L);
        assertFalse(receipt.isSettled());
        assertTrue(receipt.getRefundedAmounts().isEmpty());
        assertTrue(buffer.withdraw(CHEST, 4L));
        assertTrue(buffer.refundConsumed(receipt, receipt.getChargedAmounts()));
        assertBalance(buffer, STONE, 8L, 2L, 0L, 3L, 3L);
        assertBalance(buffer, CHEST, Long.MAX_VALUE, 1L, 0L, 4L, 4L);
        assertTotals(buffer, 7L, 7L, 0L);
    }

    /** 同一坐标的新 run 可合法退款，旧凭据不能拿新 run 或另一材料账的消费量来兑现。 */
    @Test
    public void oldRunAndForeignBufferReceiptsCannotRefundCurrentCharges() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(STONE, 10L);
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 4L));
        UnitChargeReceipt old = buffer.consumeReserved(9L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(STONE, 4L)));
        buffer.beginRun();
        assertBalance(buffer, STONE, 6L, 0L, 0L, 0L, 0L);
        assertTotals(buffer, 0L, 0L, 0L);
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 4L));
        UnitChargeReceipt current = buffer.consumeReserved(9L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(STONE, 4L)));
        assertFalse(buffer.refundConsumed(old, old.getChargedAmounts()));
        MaterialBuffer other = new MaterialBuffer();
        other.deposit(STONE, 8L);
        assertTrue(other.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 4L));
        UnitChargeReceipt otherReceipt = other.consumeReserved(9L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(STONE, 4L)));
        assertFalse(other.refundConsumed(current, current.getChargedAmounts()));
        assertBalance(other, STONE, 4L, 0L, 4L, 4L, 0L);
        assertTrue(other.refundConsumed(otherReceipt, otherReceipt.getChargedAmounts()));
        assertTrue(buffer.refundConsumed(current, current.getChargedAmounts()));
        assertBalance(buffer, STONE, 6L, 0L, 0L, 4L, 4L);
        assertFalse(old.isSettled());
    }

    /** 先成功的单元不能因后一个单元失败而被退款；成功和退款锁定互斥。 */
    @Test
    public void aSuccessfulUnitCannotBeRefundedByLaterFailure() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(STONE, 5L);
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 5L));
        UnitChargeReceipt succeeded = buffer.consumeReserved(1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(STONE, 2L)));
        assertTrue(succeeded.markSuccessful());
        assertFalse(succeeded.markSuccessful());
        assertFalse(buffer.refundConsumed(succeeded, succeeded.getChargedAmounts()));
        UnitChargeReceipt failed = buffer.consumeReserved(2L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(STONE, 3L)));
        assertTrue(buffer.refundConsumed(failed, failed.getChargedAmounts()));
        assertEquals(UnitChargeReceipt.Settlement.SUCCEEDED, succeeded.getSettlement());
        assertTrue(succeeded.isSettled());
        assertFalse(succeeded.isRefundSettled());
        assertBalance(buffer, STONE, 3L, 0L, 2L, 5L, 3L);
        assertTotals(buffer, 5L, 3L, 2L);
    }

    /** 免费单元同样能锁定结果，但不能凭空产生材料或收费/退款计数。 */
    @Test
    public void zeroCostUnitsSettleWithoutCreatingAssets() {
        MaterialBuffer buffer = new MaterialBuffer();
        UnitChargeReceipt success = buffer.consumeReserved(0L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(Collections.<MaterialIdentity, Long>emptyMap()));
        assertTrue(success.markSuccessful());
        assertFalse(buffer.refundConsumed(success, Collections.<MaterialIdentity, Long>emptyMap()));
        UnitChargeReceipt failed = buffer.consumeReserved(1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(Collections.<MaterialIdentity, Long>emptyMap()));
        assertTrue(buffer.refundConsumed(failed, Collections.<MaterialIdentity, Long>emptyMap()));
        assertFalse(buffer.refundConsumed(failed, Collections.<MaterialIdentity, Long>emptyMap()));
        assertTrue(buffer.isEmpty());
        assertEquals(0L, failed.getRefundedTotal());
        assertTotals(buffer, 0L, 0L, 0L);
    }

    /** P2 只证明内部退款不改实际供入 S，且 v3 保存的是返还后的余额；不宣称供料生产者已启用。 */
    @Test
    public void refundPersistsTheBalanceWithoutChangingSuppliedTotals() throws Exception {
        Projection projection = new Projection(1L, "owner", "Owner", 0, 0, 0, 0,
            OrthogonalTransform.identity(), LayerOrder.DEFAULT, PlacementMode.STRICT, false, new byte[] { 1 }, 0L);
        projection.setSuppliedTotals(one(STONE, 80L));
        MaterialBuffer buffer = projection.getBuffer();
        buffer.deposit(STONE, 40L);
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(STONE), 10L));
        UnitChargeReceipt receipt = buffer.consumeReserved(1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(one(STONE, 10L)));
        assertTrue(buffer.refundConsumed(receipt, receipt.getChargedAmounts()));
        Projection decoded = ProjectionCodec.decode(ProjectionCodec.encode(projection));
        assertEquals(one(STONE, 80L), decoded.getSuppliedTotals());
        assertEquals(40L, decoded.getBuffer().amountOf(STONE));
        assertFalse(decoded.getBuffer().refundConsumed(receipt, receipt.getChargedAmounts()));
    }

    private static Map<MaterialIdentity, Long> one(MaterialIdentity key, long amount) {
        Map<MaterialIdentity, Long> amounts = new LinkedHashMap<MaterialIdentity, Long>();
        amounts.put(key, Long.valueOf(amount));
        return amounts;
    }

    private static Map<MaterialIdentity, Long> pair(long stone, long chest) {
        Map<MaterialIdentity, Long> amounts = one(STONE, stone);
        amounts.put(CHEST, Long.valueOf(chest));
        return amounts;
    }

    private static void assertBalance(MaterialBuffer buffer, MaterialIdentity key, long balance, long reserved,
        long consumed, long gross, long refunded) {
        assertEquals(balance, buffer.amountOf(key));
        assertEquals(reserved, buffer.reservedOf(key));
        assertEquals(consumed, buffer.consumedOf(key));
        assertEquals(gross, buffer.grossChargedOf(key));
        assertEquals(refunded, buffer.refundedOf(key));
        assertEquals(gross, Math.addExact(consumed, refunded));
    }

    private static void assertTotals(MaterialBuffer buffer, long gross, long refunded, long net) {
        assertEquals(gross, buffer.grossChargedTotal());
        assertEquals(refunded, buffer.refundedTotal());
        assertEquals(net, buffer.netConsumedTotal());
        assertEquals(net, buffer.consumedTotal());
        assertEquals(gross, Math.addExact(net, refunded));
    }
}
