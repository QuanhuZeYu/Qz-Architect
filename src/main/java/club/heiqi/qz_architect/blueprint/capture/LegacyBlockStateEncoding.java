package club.heiqi.qz_architect.blueprint.capture;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;

/** 非原版宿主的未解释 metadata 格式；原版使用独立的内容族定义。 */
public final class LegacyBlockStateEncoding {

    /** Minecraft 1.7.10 宿主状态格式；版本标识属性含义，不是 QZBP wire 版本。 */
    public static final SchemaRef SCHEMA =
        new SchemaRef(ContentId.parse("qz_architect:minecraft_1_7_10_block_state"), 0);

    public static final ContentId LEGACY_METADATA = ContentId.parse("qz_architect:legacy_metadata");
    public static final ContentId ORIENTATION_OPAQUE = ContentId.parse("qz_architect:orientation_opaque");
    private LegacyBlockStateEncoding() {}

    public static BlueprintState opaque(ContentId blockId, int metadata) {
        Objects.requireNonNull(blockId, "blockId");
        if (metadata < 0 || metadata > 15) {
            throw new IllegalArgumentException("Legacy block metadata must be between 0 and 15");
        }
        return BlueprintState.content(
            SCHEMA,
            blockId,
            new ContentId[] { LEGACY_METADATA, ORIENTATION_OPAQUE },
            new StateValue[] { StateValue.integer(metadata), StateValue.booleanValue(true) });
    }

}
