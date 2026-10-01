package club.heiqi.qz_architect.blueprint.inventory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.placement.InventoryEffect;
import club.heiqi.qz_architect.blueprint.projection.InventoryTransfer;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.SettlementState;
import club.heiqi.qz_architect.blueprint.projection.TransferKey;

/** 交付、无效果证明、未知效果和退款责任的状态机回归。 */
public class InventoryTransferTest {
    private static final TransferKey KEY = new TransferKey("projection-1/unit-2");

    @Test
    public void deliveredUnitsAreNeverRefundableAndNoEffectUnitsRefundOnce() {
        InventoryTransfer transfer = InventoryTransfer.reserved(KEY, 5L);
        transfer.beginAttempt();
        transfer.confirmDelivered(3L);
        transfer.confirmNoEffect(2L);
        assertTrue(transfer.isResolved());
        assertEquals(2L, transfer.takeRefundable());
        assertEquals(0L, transfer.takeRefundable());
        assertEquals(SettlementState.SETTLED, transfer.settlementState());
    }

    @Test
    public void repeatedBeginAndOverReceiptAreRejected() {
        InventoryTransfer transfer = InventoryTransfer.reserved(KEY, 5L);
        assertThrows(IllegalStateException.class, () -> transfer.confirmDelivered(1L));
        transfer.beginAttempt();
        assertThrows(IllegalStateException.class, transfer::beginAttempt);
        assertThrows(IllegalArgumentException.class, () -> transfer.confirmDelivered(6L));
        transfer.confirmDelivered(5L);
        assertThrows(IllegalStateException.class, () -> transfer.confirmNoEffect(1L));
    }

    @Test
    public void reservedCancellationRefundsTheChargeOnce() {
        InventoryTransfer transfer = InventoryTransfer.reserved(KEY, 4L);
        transfer.cancel();
        assertTrue(transfer.isResolved());
        assertEquals(4L, transfer.takeRefundable());
        assertEquals(0L, transfer.takeRefundable());
        assertEquals(SettlementState.CANCELLED, transfer.settlementState());
    }

    @Test
    public void unknownEffectStaysSettlingUntilExplicitlyResolvedAndReplayIsRejected() {
        InventoryTransfer transfer = InventoryTransfer.reserved(KEY, 5L);
        transfer.beginAttempt();
        transfer.confirmUnknown(5L);
        assertFalse(transfer.isResolved());
        assertEquals(SettlementState.SETTLING, transfer.settlementState());
        assertEquals(0L, transfer.takeRefundable());
        transfer.resolveUnknownNoEffect(5L);
        assertTrue(transfer.isResolved());
        assertEquals(5L, transfer.takeRefundable());
        assertThrows(IllegalStateException.class, () -> transfer.resolveUnknownNoEffect(1L));
    }

    @Test
    public void inventoryEffectSeparatesDeliveryAndReclaimMaps() {
        MaterialIdentity material = new MaterialIdentity(new club.heiqi.qz_architect.blueprint.model.BlueprintContent(
            club.heiqi.qz_architect.blueprint.model.BlueprintState.content(
                new club.heiqi.qz_architect.blueprint.model.SchemaRef(ContentId.parse("minecraft:block_state"), 0),
                ContentId.parse("minecraft:stone"), new ContentId[0],
                new club.heiqi.qz_architect.blueprint.model.StateValue[0]),
            new club.heiqi.qz_architect.blueprint.model.ComponentData[0]));
        InventoryEffect effect = new InventoryEffect(KEY,
            Collections.singletonMap(material, 2L), Collections.singletonMap(material, 1L), false);
        assertEquals(Long.valueOf(2L), effect.confirmed().get(material));
        assertEquals(Long.valueOf(1L), effect.provenNoEffect().get(material));
        assertFalse(effect.unknown());
    }
}
