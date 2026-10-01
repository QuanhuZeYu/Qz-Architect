package club.heiqi.qz_architect.integration.minecraft.vanilla;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import java.io.IOException;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;

public class VanillaBlockStateEncodingTest {
    private static final ContentId STONE = ContentId.parse("minecraft:stone");
    @Test public void allMetadataBitsHaveExactlyOneAuthority() throws Exception {
        for (int metadata = 0; metadata < 16; metadata++) {
            BlueprintState state = VanillaBlockStateEncoding.encode(STONE, metadata);
            assertEquals(STONE, state.getType());
            assertEquals(1, state.getPropertyCount());
            assertEquals(metadata, VanillaBlockStateEncoding.metadata(state));
        }
    }
    @Test public void malformedOrForeignStatesCannotBeReinterpreted() {
        assertThrows(IllegalArgumentException.class, () -> VanillaBlockStateEncoding.encode(STONE, -1));
        assertThrows(IllegalArgumentException.class, () -> VanillaBlockStateEncoding.encode(STONE, 16));
        assertThrows(IOException.class, () -> VanillaBlockStateEncoding.metadata(BlueprintState.empty()));
        for (StateValue value : new StateValue[] { StateValue.integer(-1), StateValue.integer(16), StateValue.token("1") }) {
            assertThrows(IOException.class, () -> VanillaBlockStateEncoding.metadata(raw(VanillaBlockStateEncoding.SCHEMA,
                new ContentId[] { VanillaBlockStateEncoding.METADATA }, new StateValue[] { value })));
        }
        for (SchemaRef schema : new SchemaRef[] { new SchemaRef(ContentId.parse("qz_architect:vanilla_1_7_10_block_state"), 1),
            new SchemaRef(ContentId.parse("test:other"), 0) }) {
            assertThrows(IOException.class, () -> VanillaBlockStateEncoding.metadata(raw(schema,
                new ContentId[] { VanillaBlockStateEncoding.METADATA }, new StateValue[] { StateValue.integer(0) })));
        }
        assertThrows(IOException.class, () -> VanillaBlockStateEncoding.metadata(raw(VanillaBlockStateEncoding.SCHEMA,
            new ContentId[0], new StateValue[0])));
        assertThrows(IOException.class, () -> VanillaBlockStateEncoding.metadata(raw(VanillaBlockStateEncoding.SCHEMA,
            new ContentId[] { VanillaBlockStateEncoding.METADATA, ContentId.parse("qz_architect:opaque") },
            new StateValue[] { StateValue.integer(0), StateValue.integer(1) })));
    }
    private static BlueprintState raw(SchemaRef schema, ContentId[] keys, StateValue[] values) {
        return BlueprintState.content(schema, STONE, keys, values);
    }
}
