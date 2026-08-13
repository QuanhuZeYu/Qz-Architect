package club.heiqi.qz_architect.blueprint.capture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;

public class LegacyBlockStateEncodingTest {

    @Test
    public void opaqueStateUsesCanonicalMetadataAndMarkerProperties() {
        ContentId blockId = ContentId.parse("gregtech:gt.blockmachines");

        BlueprintState state = LegacyBlockStateEncoding.opaque(blockId, 15);

        assertEquals(blockId, state.getType());
        assertEquals(2, state.getPropertyCount());
        assertEquals(LegacyBlockStateEncoding.LEGACY_METADATA, state.getPropertyKey(0));
        assertEquals(StateValue.Kind.INTEGER, state.getPropertyValue(0).getKind());
        assertEquals(15, state.getPropertyValue(0).getInteger());
        assertEquals(LegacyBlockStateEncoding.ORIENTATION_OPAQUE, state.getPropertyKey(1));
        assertEquals(StateValue.Kind.BOOLEAN, state.getPropertyValue(1).getKind());
        assertTrue(state.getPropertyValue(1).getBoolean());
        assertTrue(state.getPropertyKey(0).compareTo(state.getPropertyKey(1)) < 0);
    }

    @Test
    public void metadataKeepsFullFourBitRangeAndRejectsAnythingElse() {
        ContentId blockId = ContentId.parse("minecraft:stone");

        assertEquals(0, LegacyBlockStateEncoding.opaque(blockId, 0).getPropertyValue(0).getInteger());
        assertEquals(15, LegacyBlockStateEncoding.opaque(blockId, 15).getPropertyValue(0).getInteger());
        assertThrows(IllegalArgumentException.class, () -> LegacyBlockStateEncoding.opaque(blockId, -1));
        assertThrows(IllegalArgumentException.class, () -> LegacyBlockStateEncoding.opaque(blockId, 16));
        assertThrows(NullPointerException.class, () -> LegacyBlockStateEncoding.opaque(null, 0));
    }
}
