package club.heiqi.qz_architect.platform.forge.content;

import java.util.ArrayList;

import club.heiqi.qz_architect.core.content.SemanticValue;

/** 版本编码器将来源位域组装为共同状态使用的语义字段。 */
final class ForgeSpatialStateFields {

    static final String[] SIDES = { "down", "up", "north", "south", "west", "east" };
    static final String[] HORIZONTAL = { "south", "west", "north", "east" };
    private final ArrayList<SemanticValue.Property> fields = new ArrayList<>();

    ForgeSpatialStateFields text(String key, String value) {
        fields.add(SemanticValue.property(key, SemanticValue.text(value)));
        return this;
    }

    ForgeSpatialStateFields number(String key, int value) {
        fields.add(SemanticValue.property(key, SemanticValue.intValue(value)));
        return this;
    }

    ForgeSpatialStateFields flag(String key, boolean value) {
        fields.add(SemanticValue.property(key, SemanticValue.bool(value)));
        return this;
    }

    ForgeSpatialStateFields upright() {
        return text("up", "up");
    }

    SemanticValue value() {
        return SemanticValue.properties(fields.toArray(new SemanticValue.Property[0]));
    }
}
