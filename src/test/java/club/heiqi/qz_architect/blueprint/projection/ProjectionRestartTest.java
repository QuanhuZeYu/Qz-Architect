package club.heiqi.qz_architect.blueprint.projection;

import static club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedgerTest.CHEST_ITEM;
import static club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedgerTest.KEY;
import static club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedgerTest.ORIGIN;
import static club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedgerTest.projectionWith;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/** 存档直接保存责任状态、来源、键、目标代与原因；解码逐条重验不变量，不以新规则猜认旧回执。 */
public class ProjectionRestartTest {

    private static final String OTHER_CAUSE = "目标容器在写入后被卸载";

    @Test
    public void everyResponsibilityStateSurvivesARestartVerbatim() throws Exception {
        Projection projection = projectionWith(40L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        SettlementRecord.Origin furnace = new SettlementRecord.Origin("minecraft:furnace", "vanilla/1", 12L);
        ledger.reserve(TransferKey.of("reserved"), InventoryAction.DELIVERY, 2L, CHEST_ITEM, ORIGIN);
        ledger.reserve(TransferKey.of("attempting"), InventoryAction.DELIVERY, 3L, CHEST_ITEM, furnace);
        ledger.beginAttempt(TransferKey.of("attempting"));
        ledger.commitDelivery(TransferKey.of("attempting"), 1L);
        ledger.reserve(TransferKey.of("settling"), InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(TransferKey.of("settling"));
        ledger.recordNoEffect(TransferKey.of("settling"), 1L);
        ledger.markUnknown(TransferKey.of("settling"), 3L, OTHER_CAUSE);
        ledger.reserve(TransferKey.of("settled"), InventoryAction.DELIVERY, 5L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(TransferKey.of("settled"));
        ledger.commitDelivery(TransferKey.of("settled"), 3L);
        ledger.recordNoEffect(TransferKey.of("settled"), 2L);

        Projection decoded = ProjectionCodec.decode(ProjectionCodec.encode(projection));

        List<SettlementRecord> before = ledger.pendingSettlements(9L);
        List<SettlementRecord> after = decoded.getInventoryLedger().pendingSettlements(9L);
        assertEquals(4, after.size());
        assertEquals(before, after);
        SettlementRecord attempting = after.get(1);
        assertEquals(9L, attempting.projectionId());
        assertEquals(TransferKey.of("attempting"), attempting.key());
        assertEquals(InventoryAction.DELIVERY, attempting.action());
        assertEquals(CHEST_ITEM, attempting.identity());
        assertEquals(furnace, attempting.origin());
        assertEquals(12L, attempting.origin().targetGeneration());
        assertEquals(3L, attempting.chargedCount());
        assertEquals(1L, attempting.deliveredCount());
        assertEquals(SettlementState.ATTEMPTING, attempting.state());
        assertEquals(OTHER_CAUSE, after.get(2).cause());
        assertEquals(SettlementState.SETTLING, after.get(2).state());
        assertEquals(SettlementState.SETTLED, after.get(3).state());
        assertEquals(2L, after.get(3).unclaimedReturn());
        assertEquals(ledger.reclaims(), decoded.getInventoryLedger().reclaims());
        assertEquals(26L, decoded.getBuffer().amountOf(CHEST_ITEM));
        assertArrayEquals("重编码字节稳定", ProjectionCodec.encode(projection), ProjectionCodec.encode(decoded));
    }

    @Test
    public void theSameKeyAfterARestartIsStillIdempotent() throws Exception {
        Projection projection = projectionWith(10L);
        projection.getInventoryLedger().reserve(KEY, InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN);

        Projection decoded = ProjectionCodec.decode(ProjectionCodec.encode(projection));

        assertEquals(false, decoded.getInventoryLedger().reserve(KEY, InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN));
        assertEquals(6L, decoded.getBuffer().amountOf(CHEST_ITEM));
    }

    /** 被篡改成"已交付 + 无效果超过扣款"的记录不是可以宽松读入的旧回执，而是损坏。 */
    @Test
    public void aLedgerWhoseCountsDoNotAddUpIsRejected() throws Exception {
        Projection projection = projectionWith(10L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(KEY, InventoryAction.DELIVERY, 5L, CHEST_ITEM, ORIGIN);
        ledger.beginAttempt(KEY);
        ledger.commitDelivery(KEY, 2L);
        byte[] encoded = ProjectionCodec.encode(projection);

        int delivered = countsOffset(encoded) + 8;
        encoded[delivered + 7] = 9;

        assertThrows(IOException.class, () -> ProjectionCodec.decode(encoded));
    }

    @Test
    public void anUnknownSettlementStateCodeIsRejected() throws Exception {
        Projection projection = projectionWith(10L);
        projection.getInventoryLedger().reserve(KEY, InventoryAction.DELIVERY, 5L, CHEST_ITEM, ORIGIN);
        byte[] encoded = ProjectionCodec.encode(projection);

        encoded[countsOffset(encoded) + 4 * 8] = 42;

        assertThrows(IOException.class, () -> ProjectionCodec.decode(encoded));
    }

    /** 终结责任冻结的是重放后的 B：带未决扣款或未入账返还的 CLOSING 不能写出，也不能读入。 */
    @Test
    public void closingCannotCarryUnreplayedResponsibility() throws Exception {
        Projection projection = projectionWith(10L);
        projection.getInventoryLedger().reserve(KEY, InventoryAction.DELIVERY, 4L, CHEST_ITEM, ORIGIN);
        projection.setState(ProjectionState.CLOSING);
        projection.setClosing("00000000-0000-0000-0000-0000000000bb", 3L,
            Collections.singletonMap(CHEST_ITEM, Long.valueOf(6L)));

        assertThrows(IOException.class, () -> ProjectionCodec.encode(projection));

        InventoryRecovery.replay(projection, projection.getInventoryLedger().pendingSettlements(9L));
        projection.setClosing("00000000-0000-0000-0000-0000000000bb", 3L,
            Collections.singletonMap(CHEST_ITEM, Long.valueOf(10L)));
        Projection decoded = ProjectionCodec.decode(ProjectionCodec.encode(projection));
        assertEquals(10L, decoded.getBuffer().amountOf(CHEST_ITEM));
    }

    /**
     * 定位 KEY 那条记录的计数段：键文本之后依次是动作码、材料身份、来源三元组；
     * 计数段是扣款、已交付、无效果、未知四个 long，之后是状态码。
     */
    private static int countsOffset(byte[] encoded) {
        byte[] key = KEY.value().getBytes(StandardCharsets.UTF_8);
        int at = indexOf(encoded, key) + key.length;
        at += 1;
        at += 4 + readInt(encoded, at);
        at += 2 + readShort(encoded, at);
        at += 2 + readShort(encoded, at);
        at += 8;
        return at;
    }

    private static int indexOf(byte[] data, byte[] needle) {
        outer:
        for (int index = 0; index + needle.length <= data.length; index++) {
            for (int n = 0; n < needle.length; n++) {
                if (data[index + n] != needle[n]) continue outer;
            }
            return index;
        }
        throw new AssertionError("transfer key not found in encoded projection");
    }

    private static int readInt(byte[] data, int at) {
        return ((data[at] & 0xFF) << 24) | ((data[at + 1] & 0xFF) << 16) | ((data[at + 2] & 0xFF) << 8)
            | (data[at + 3] & 0xFF);
    }

    private static int readShort(byte[] data, int at) {
        return ((data[at] & 0xFF) << 8) | (data[at + 1] & 0xFF);
    }
}
