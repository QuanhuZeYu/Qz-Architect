package club.heiqi.qz_architect.platform.forge.content;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Map;

import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Definition;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Family;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsState;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/**
 * MalisisDoors 1.19.11 的来源状态编解码；原始位域只在 Forge 边界解释。
 * 普通门上半部保存铰链，下半部保存朝向和开合；未定义的上半部位域整体保留来源。大门碰撞格有独立几何合同。
 * TE 的动画、材质和多方块关系由完整来源保留，metadata 按已声明的状态字段解释。
 */
public final class MalisisDoorsStateCodec {

    private static final String[] DOOR = { "west", "north", "east", "south" };
    private static final String[] TRAPDOOR = { "south", "north", "east", "west" };
    private static final String[] GATE = { "south", "west", "north", "east" };
    private static final String[] SIDES = { "down", "up", "north", "south", "west", "east" };
    private static final String[] FRAMES = { "wood", "iron", "gold", "diamond" };
    private static final String[] COLLISION_FACES = { "east", "south", "west", "north" };
    private static final String[] CORNERS = { "north,west", "east,north", "east,south", "south,west" };
    private static final Map<Family, SemanticValue[]> STATES = states();

    private MalisisDoorsStateCodec() {}

    private static Map<Family, SemanticValue[]> states() {
        Map<Family, SemanticValue[]> result = new EnumMap<>(Family.class);
        for (Family family : Family.values()) {
            SemanticValue[] values = new SemanticValue[16];
            for (int metadata = 0; metadata < values.length; metadata++) values[metadata] = decode(family, metadata);
            result.put(family, values);
        }
        return result;
    }

    public static SemanticValue decode(String identity, int metadata) {
        Definition definition = MalisisDoorsContracts.source(identity);
        return definition == null || metadata < 0 || metadata >= 16 ? null : STATES.get(definition.family)[metadata];
    }

    public static int encode(String contract, SemanticValue state) {
        Definition definition = MalisisDoorsContracts.contract(contract);
        if (definition == null || state == null) return -1;
        SemanticValue[] values = STATES.get(definition.family);
        for (int metadata = 0; metadata < values.length; metadata++)
            if (state.equals(values[metadata])) return metadata;
        return -1;
    }

    /** 完整来源和语义入口共用目标编解码；未知嵌套身份交给既有原版空间能力。 */
    public static int transformMetadata(String identity, int metadata, SpatialTransform transform) {
        if (transform.isTranslation()) return metadata;
        Definition definition = MalisisDoorsContracts.source(identity);
        if (definition == null) return ForgeVanillaStateCodec.transformSpatial(identity, metadata, transform);
        return encode(
            definition.contract,
            MalisisDoorsState.transform(definition.contract, decode(identity, metadata), transform));
    }

    public static int[] companionOffset(String identity, int metadata) {
        Definition definition = MalisisDoorsContracts.source(identity);
        return definition == null ? null
            : MalisisDoorsState.companionOffset(definition.contract, decode(identity, metadata));
    }

    /** 组成缺失、半部不符或任一成员不可编码时，由消费适配器整体保留来源。 */
    public static int targetMetadata(String identity, int metadata, SpatialTransform transform, String adjacentIdentity,
        int adjacentMetadata) {
        if (transform.isTranslation()) return metadata;
        int target = transformMetadata(identity, metadata, transform);
        if (target < 0 || companionOffset(identity, metadata) == null) return target;
        if (!identity.equals(adjacentIdentity)) return -1;
        return MalisisDoorsState
            .matchesCompanion(decode(identity, metadata), decode(adjacentIdentity, adjacentMetadata))
            && transformMetadata(adjacentIdentity, adjacentMetadata, transform) >= 0 ? target : -1;
    }

    public static String identity(ContentRecord record) {
        if (record == null || !ContentRecord.ENTRY.equals(record.ref.partition)) return null;
        Definition definition = MalisisDoorsContracts.contract(record.contract);
        return definition == null || encode(record.contract, record.value) < 0 ? null : definition.identity;
    }

    public static int metadata(ContentRecord record) {
        return record != null && ContentRecord.ENTRY.equals(record.ref.partition)
            ? encode(record.contract, record.value)
            : -1;
    }

    private static SemanticValue decode(Family family, int metadata) {
        Fields fields = new Fields();
        switch (family) {
            case DOOR:
            case CUSTOM_DOOR:
                if (metadata < 8) return fields.text("role", "lower")
                    .text("facing", DOOR[metadata & 3])
                    .flag("open", (metadata & 4) != 0)
                    .value();
                if (metadata > 9) return null;
                return fields.text("role", "upper")
                    .text("hinge", (metadata & 1) == 0 ? "left" : "right")
                    .value();
            case TRAPDOOR:
                return fields.text("facing", TRAPDOOR[metadata & 3])
                    .flag("open", (metadata & 4) != 0)
                    .text("half", (metadata & 8) == 0 ? "bottom" : "top")
                    .value();
            case FENCE_GATE:
                return metadata < 8 ? fields.text("facing", GATE[metadata & 3])
                    .flag("open", (metadata & 4) != 0)
                    .value() : null;
            case SENSOR:
                return (metadata & 7) < 6 ? fields.text("facing", SIDES[metadata & 7])
                    .flag("powered", (metadata & 8) != 0)
                    .value() : null;
            case VANISHING:
                return fields.text("frame", FRAMES[metadata & 3])
                    .flag("powered", (metadata & 4) != 0)
                    .flag("in_transition", (metadata & 8) != 0)
                    .value();
            case MIXED:
                return metadata < 6 ? fields.text("facing", SIDES[metadata])
                    .value() : null;
            case MIXER:
            case FACTORY:
                return metadata == 0 || metadata >= 2 && metadata <= 5
                    ? fields.text("facing", metadata == 0 ? "south" : SIDES[metadata])
                        .flag("unoriented", metadata == 0)
                        .value()
                    : null;
            case GARAGE:
                return fields.text("facing", DOOR[metadata & 3])
                    .flag("open", (metadata & 4) != 0)
                    .text("role", (metadata & 8) == 0 ? "segment" : "top")
                    .value();
            case HATCH:
                return fields.text("facing", SIDES[(metadata & 3) + 2])
                    .flag("open", (metadata & 4) != 0)
                    .text("half", (metadata & 8) == 0 ? "bottom" : "top")
                    .value();
            case LADDER:
                return metadata >= 2 && metadata <= 5 ? fields.text("facing", SIDES[metadata])
                    .value() : null;
            case BIG_DOOR:
                return metadata < 8 ? fields.text("facing", DOOR[metadata & 3])
                    .flag("open", (metadata & 4) != 0)
                    .value() : null;
            case FORCEFIELD:
                return metadata == 0 || metadata == 4 ? fields.flag("open", metadata == 4)
                    .value() : null;
            case COLLISION:
                if (metadata >= 12) return null;
                return metadata < 8 ? fields.text("facing", COLLISION_FACES[metadata & 3])
                    .text("collision_shape", metadata < 4 ? "thin" : "half")
                    .value()
                    : fields.text("connections", CORNERS[metadata & 3])
                        .text("collision_shape", "corner")
                        .value();
            default:
                throw new IllegalStateException("MalisisDoors内容族没有状态解码：" + family);
        }
    }

    private static final class Fields {

        private final ArrayList<SemanticValue.Property> fields = new ArrayList<>();

        Fields text(String key, String value) {
            fields.add(SemanticValue.property(key, SemanticValue.text(value)));
            return this;
        }

        Fields flag(String key, boolean value) {
            fields.add(SemanticValue.property(key, SemanticValue.bool(value)));
            return this;
        }

        SemanticValue value() {
            return SemanticValue.properties(fields.toArray(new SemanticValue.Property[0]));
        }
    }
}
