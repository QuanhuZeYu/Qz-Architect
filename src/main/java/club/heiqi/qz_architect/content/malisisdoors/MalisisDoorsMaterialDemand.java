package club.heiqi.qz_architect.content.malisisdoors;

import java.util.Map;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Definition;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Family;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Unit;

/** 只解释正式状态能确定的放置材料；来源配置和多方块主从缺失时保留未解算。 */
public final class MalisisDoorsMaterialDemand {
    private MalisisDoorsMaterialDemand() {}
    public static void register(MaterialDemandResolver resolver, Map<String, MaterialDemand.Row> items) {
        for (Definition definition : MalisisDoorsContracts.definitions())
            resolver.register(ContentRecord.ENTRY, definition.contract, "malisisdoors:materials", null,
                unit -> resolve(unit, definition.family, items.get(definition.contract)));
    }
    private static Resolution resolve(Unit unit, Family family, MaterialDemand.Row item) {
        if (!unit.members.isEmpty() || unit.content.value.type != SemanticValue.Type.PROPERTIES)
            return Resolution.unresolved();
        SemanticValue state = unit.content.value;
        int size = state.propertyValues().size();
        boolean valid;
        switch (family) {
            case DOOR:
                if ("upper".equals(text(state, "role")))
                    return size == 2 && oneOf(text(state, "hinge"), "left", "right")
                        ? Resolution.empty() : Resolution.unresolved();
                valid = size == 3 && "lower".equals(text(state, "role")) && horizontal(state) && flag(state, "open");
                break;
            case COLLISION:
                if (size != 2) return Resolution.unresolved();
                String shape = text(state, "collision_shape");
                valid = oneOf(shape, "thin", "half") && horizontal(state)
                    || "corner".equals(shape) && oneOf(text(state, "connections"),
                        "north,west", "east,north", "east,south", "south,west");
                return valid ? Resolution.empty() : Resolution.unresolved();
            case TRAPDOOR:
                valid = size == 3 && horizontal(state) && flag(state, "open")
                    && oneOf(text(state, "half"), "bottom", "top");
                break;
            case FENCE_GATE:
                valid = size == 2 && horizontal(state) && flag(state, "open");
                break;
            case SENSOR:
                valid = size == 2 && direction(state) && flag(state, "powered");
                break;
            case MIXER: case FACTORY:
                valid = size == 2 && horizontal(state) && flag(state, "unoriented")
                    && (!MalisisDoorsState.flag(state, "unoriented") || "south".equals(text(state, "facing")));
                break;
            case GARAGE:
                valid = size == 3 && horizontal(state) && flag(state, "open")
                    && oneOf(text(state, "role"), "segment", "top");
                break;
            case LADDER:
                valid = size == 1 && horizontal(state);
                break;
            default:
                // Unit 不提供来源 NBT；Row 也不能表达物品配置。大门和舱门另缺主从事实，不能逐格算整件。
                return Resolution.unresolved();
        }
        return valid && item != null ? Resolution.of(item) : Resolution.unresolved();
    }
    private static String text(SemanticValue state, String key) { return MalisisDoorsState.text(state, key); }
    private static boolean flag(SemanticValue state, String key) {
        SemanticValue value = state.propertyValues().get(key);
        return value != null && value.type == SemanticValue.Type.BOOLEAN;
    }
    private static boolean horizontal(SemanticValue state) {
        return oneOf(text(state, "facing"), "north", "south", "east", "west");
    }
    private static boolean direction(SemanticValue state) {
        return horizontal(state) || oneOf(text(state, "facing"), "up", "down");
    }
    private static boolean oneOf(String value, String... candidates) {
        for (String candidate : candidates) if (candidate.equals(value)) return true;
        return false;
    }
}
