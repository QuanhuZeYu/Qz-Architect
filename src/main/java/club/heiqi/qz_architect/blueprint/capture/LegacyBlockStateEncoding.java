package club.heiqi.qz_architect.blueprint.capture;

import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;

/** Canonical QZBP state encoding for an uninterpreted Minecraft 1.7.10 block state. */
public final class LegacyBlockStateEncoding {

    /** Minecraft 1.7.10 宿主状态格式；版本标识属性含义，不是 QZBP wire 版本。 */
    public static final SchemaRef SCHEMA =
        new SchemaRef(ContentId.parse("qz_architect:minecraft_1_7_10_block_state"), 0);

    public static final ContentId LEGACY_METADATA = ContentId.parse("qz_architect:legacy_metadata");
    public static final ContentId ORIENTATION_OPAQUE = ContentId.parse("qz_architect:orientation_opaque");
    public static final ContentId AXIS = ContentId.parse("qz_architect:axis");
    public static final ContentId ATTACHMENTS = ContentId.parse("qz_architect:attachments");
    public static final ContentId ASCENDING = ContentId.parse("qz_architect:ascending");
    public static final ContentId CONNECTIONS = ContentId.parse("qz_architect:connections");
    public static final ContentId EXTENDED = ContentId.parse("qz_architect:extended");
    public static final ContentId FACING = ContentId.parse("qz_architect:facing");
    public static final ContentId HINGE_RIGHT = ContentId.parse("qz_architect:hinge_right");
    public static final ContentId LEAN = ContentId.parse("qz_architect:lean");
    public static final ContentId OCCUPIED = ContentId.parse("qz_architect:occupied");
    public static final ContentId PART = ContentId.parse("qz_architect:part");
    public static final ContentId UPRIGHT = ContentId.parse("qz_architect:upright");
    public static final ContentId YAW = ContentId.parse("qz_architect:yaw");
    public static final ContentId SKIN_FACES = ContentId.parse("qz_architect:skin_faces");
    public static final ContentId STICKY = ContentId.parse("qz_architect:sticky");
    public static final ContentId SUPPORT = ContentId.parse("qz_architect:support");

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

    public static BlueprintState semantic(
        ContentId blockId,
        int metadata,
        ContentId[] semanticKeys,
        StateValue[] semanticValues) {
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(semanticKeys, "semanticKeys");
        Objects.requireNonNull(semanticValues, "semanticValues");
        if (metadata < 0 || metadata > 15) {
            throw new IllegalArgumentException("Legacy block metadata must be between 0 and 15");
        }
        if (semanticKeys.length != semanticValues.length) {
            throw new IllegalArgumentException("Semantic property key and value counts must match");
        }
        SortedMap<ContentId, StateValue> properties = new TreeMap<ContentId, StateValue>();
        properties.put(LEGACY_METADATA, StateValue.integer(metadata));
        properties.put(ORIENTATION_OPAQUE, StateValue.booleanValue(false));
        for (int index = 0; index < semanticKeys.length; index++) {
            ContentId key = Objects.requireNonNull(semanticKeys[index], "semantic key");
            StateValue value = Objects.requireNonNull(semanticValues[index], "semantic value");
            if (properties.put(key, value) != null) {
                throw new IllegalArgumentException("Duplicate semantic property: " + key);
            }
        }
        return BlueprintState.content(
            SCHEMA,
            blockId,
            properties.keySet().toArray(new ContentId[properties.size()]),
            properties.values().toArray(new StateValue[properties.size()]));
    }
}
