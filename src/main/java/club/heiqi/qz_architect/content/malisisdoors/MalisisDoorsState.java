package club.heiqi.qz_architect.content.malisisdoors;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;

import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Definition;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Family;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialState;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/**
 * 内容姿态表达方向、半部、门组成、铰链、开合与碰撞形态；宿主适配器负责数值编码。
 * 门的上半部保存铰链，下半部保存朝向；变换保持已捕获的成员集合。
 * 木门与大门固定直立，活板门和舱盖可交换上下半部；混合块和传感器可六向转动。姿态表达失败返回 null。
 */
public final class MalisisDoorsState {

    private MalisisDoorsState() {}

    public static SemanticValue transform(String contract, SemanticValue state, SpatialTransform transform) {
        Definition definition = MalisisDoorsContracts.contract(contract);
        if (definition == null || state == null || state.type != SemanticValue.Type.PROPERTIES) return null;
        Family family = definition.family;
        boolean halfPlane = family == Family.TRAPDOOR || family == Family.HATCH;
        if (!halfPlane && family != Family.SENSOR
            && family != Family.MIXED
            && family != Family.VANISHING
            && !"up".equals(VanillaSpatialState.direction("up", transform))) return null;
        SemanticValue result = VanillaSpatialState.transform(state, transform);
        if (result == null) return null;
        // 机器默认朝南；旋转离开默认朝向后清除 unoriented 标记。
        if ((family == Family.MIXER || family == Family.FACTORY) && !"south".equals(text(result, "facing"))
            && flag(result, "unoriented")) {
            TreeMap<String, SemanticValue> fields = new TreeMap<>(result.propertyValues());
            fields.put("unoriented", SemanticValue.bool(false));
            result = value(fields);
        }
        return result;
    }

    /** 普通门与定制门只关联来源中实际存在的另一半，组成判断供预览与复原共用。 */
    public static int[] companionOffset(String contract, SemanticValue state) {
        Definition definition = MalisisDoorsContracts.contract(contract);
        if (state == null || definition == null
            || (definition.family != Family.DOOR && definition.family != Family.CUSTOM_DOOR)) return null;
        return new int[] { 0, "upper".equals(text(state, "role")) ? -1 : 1, 0 };
    }

    public static boolean matchesCompanion(SemanticValue state, SemanticValue other) {
        String role = text(state, "role"), adjacent = text(other, "role");
        return ("upper".equals(role) && "lower".equals(adjacent)) || ("lower".equals(role) && "upper".equals(adjacent));
    }

    public static String text(SemanticValue state, String key) {
        SemanticValue value = field(state, key);
        return value != null && value.type == SemanticValue.Type.TEXT ? value.text() : null;
    }

    public static boolean flag(SemanticValue state, String key) {
        SemanticValue value = field(state, key);
        return value != null && value.type == SemanticValue.Type.BOOLEAN && value.bits() != 0;
    }

    private static SemanticValue field(SemanticValue state, String key) {
        return state != null && state.type == SemanticValue.Type.PROPERTIES ? state.propertyValues()
            .get(key) : null;
    }

    private static SemanticValue value(Map<String, SemanticValue> fields) {
        ArrayList<SemanticValue.Property> values = new ArrayList<>();
        for (Map.Entry<String, SemanticValue> field : fields.entrySet())
            values.add(SemanticValue.property(field.getKey(), field.getValue()));
        return SemanticValue.properties(values.toArray(new SemanticValue.Property[0]));
    }
}
