package club.heiqi.qz_architect.server;

import static org.junit.Assert.*;

import java.util.Collections;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.UnitChargeReceipt;

/** 终结只交付 B；世界清扫不再是材料输入。真实落物及删档由平台接线用例覆盖。 */
public class RemovalRefundTest {
    private static final MaterialIdentity KEY = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("test:refund", 0, null);

    /** 成功消费不退；失败只冲正原收费，终结读取这个最终 B。 */
    @Test
    public void closingBalanceContainsInternalRefundOnlyOnce() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(KEY, 64L);
        buffer.beginRun();
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(KEY), 20L));
        UnitChargeReceipt receipt = buffer.consumeReserved(1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(Collections.singletonMap(KEY, 20L)));
        assertEquals(44L, buffer.amountOf(KEY));
        assertTrue(buffer.refundConsumed(receipt, Collections.singletonMap(KEY, 20L)));
        assertEquals(64L, buffer.amountOf(KEY));
        assertEquals(0L, buffer.consumedTotal());
        assertFalse(buffer.refundConsumed(receipt, Collections.singletonMap(KEY, 20L)));
        assertTrue(buffer.withdraw(KEY, buffer.amountOf(KEY)));
        assertTrue(buffer.isEmpty());
    }

    /** 已消费的建筑成本不是终结返料输入，不能按旧 swept/lost 增加一笔。 */
    @Test
    public void successfulConsumptionLeavesOnlyUnconsumedBalance() {
        MaterialBuffer buffer = new MaterialBuffer();
        buffer.deposit(KEY, 20L);
        buffer.beginRun();
        assertTrue(buffer.reserve(club.heiqi.qz_architect.blueprint.projection.MaterialRequirement.exact(KEY), 20L));
        assertNotNull(buffer.consumeReserved(1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.exactRequests(Collections.singletonMap(KEY, 20L))));
        assertTrue(buffer.entries().isEmpty());
        assertEquals(20L, buffer.consumedTotal());
    }
}
