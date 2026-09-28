package club.heiqi.qz_architect.blueprint.inventory;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;

/** 库存槽位的显式空值、缺读值和数量守恒回归。 */
public class InventoryContentsTest {
    private static final ContentId SLOT_A = ContentId.parse("minecraft:slot_a");
    private static final ContentId SLOT_B = ContentId.parse("minecraft:slot_b");
    private static final BlueprintContent ITEM = new BlueprintContent(
        BlueprintState.content(new SchemaRef(ContentId.parse("minecraft:block_state"), 0),
            ContentId.parse("minecraft:stone"), new ContentId[0], new club.heiqi.qz_architect.blueprint.model.StateValue[0]),
        new club.heiqi.qz_architect.blueprint.model.ComponentData[0]);

    @Test
    public void duplicateSlotsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new InventoryContents(Arrays.asList(
            InventoryContents.Slot.empty(SLOT_A), InventoryContents.Slot.unobserved(SLOT_A))));
    }

    @Test
    public void presentRequiresPositiveCountAndCannotOverflowAggregate() {
        assertThrows(IllegalArgumentException.class, () -> InventoryContents.Slot.present(SLOT_A, ITEM, 0L));
        assertThrows(IllegalArgumentException.class, () -> InventoryContents.Slot.present(SLOT_A, ITEM, -1L));
        assertThrows(ArithmeticException.class, () -> new InventoryContents(Arrays.asList(
            InventoryContents.Slot.present(SLOT_A, ITEM, Long.MAX_VALUE),
            InventoryContents.Slot.present(SLOT_B, ITEM, 1L))));
    }

    @Test
    public void emptyAndUnobservedAreDifferentExplicitStates() {
        InventoryContents empty = new InventoryContents(Collections.singletonList(InventoryContents.Slot.empty(SLOT_A)));
        InventoryContents unobserved = new InventoryContents(Collections.singletonList(InventoryContents.Slot.unobserved(SLOT_A)));
        assertNotEquals(empty, unobserved);
        assertEquals(InventoryContents.Slot.Kind.EMPTY, empty.slot(SLOT_A).kind());
        assertEquals(InventoryContents.Slot.Kind.UNOBSERVED, unobserved.slot(SLOT_A).kind());
        assertFalse(unobserved.isComplete());
    }

    @Test
    public void v0CodecPreservesStableSlotAndItemSemantics() throws Exception {
        InventoryContents original = new InventoryContents(Arrays.asList(
            InventoryContents.Slot.present(SLOT_B, ITEM, 3L),
            InventoryContents.Slot.empty(SLOT_A)));
        byte[] encoded = InventoryComponentCodec.encode(original);
        InventoryContents decoded = InventoryComponentCodec.decode(encoded);
        assertEquals(original, decoded);
        assertArrayEquals(encoded, InventoryComponentCodec.encode(decoded));
    }
}
