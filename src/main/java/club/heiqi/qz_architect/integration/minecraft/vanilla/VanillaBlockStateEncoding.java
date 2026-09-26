package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;

/** 原版存储只记录真实注册身份和完整 metadata；空间语义由内容族临时解释。 */
public final class VanillaBlockStateEncoding {
    public static final SchemaRef SCHEMA = new SchemaRef(ContentId.parse("qz_architect:vanilla_1_7_10_block_state"), 0);
    public static final ContentId METADATA = ContentId.parse("qz_architect:metadata");
    private VanillaBlockStateEncoding() {}
    public static BlueprintState encode(ContentId id, int metadata) {
        if (metadata < 0 || metadata > 15) throw new IllegalArgumentException("Metadata must be in 0..15");
        return BlueprintState.content(SCHEMA, id, new ContentId[] { METADATA }, new StateValue[] { StateValue.integer(metadata) });
    }
    public static int metadata(BlueprintState state) throws IOException {
        if (state.isEmpty() || !SCHEMA.equals(state.getSchema()) || state.getPropertyCount() != 1
            || !METADATA.equals(state.getPropertyKey(0)) || state.getPropertyValue(0).getKind() != StateValue.Kind.INTEGER) {
            throw new IOException("Expected vanilla 1.7.10 state with exactly one integer metadata property");
        }
        int metadata = state.getPropertyValue(0).getInteger();
        if (metadata < 0 || metadata > 15) throw new IOException("Metadata must be in 0..15");
        return metadata;
    }
}
