package club.heiqi.qz_architect.content.vanilla;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 箱名属于主体安装状态；物品货物继续由独立库存工作解释。 */
public final class VanillaChestNames {
    private static final Set<String> FIELDS = new HashSet<>(Arrays.asList("id", "x", "y", "z", "Items", "CustomName"));

    private VanillaChestNames() {}

    public static boolean supports(String identity) {
        return "minecraft:chest".equals(identity) || "minecraft:trapped_chest".equals(identity);
    }

    /** 旧卡的properties保留原值，只将声明完整的箱名投影为正式name；不从错误资料猜默认值。 */
    public static SemanticValue normalize(String identity, SemanticValue state) {
        if (!supports(identity) || state == null || state.type != SemanticValue.Type.PROPERTIES) return state;
        SemanticValue declared = SemanticFields.get(state, "name"), properties = SemanticFields.get(state, "properties");
        if (declared != null && declared.type != SemanticValue.Type.TEXT) return gap(state, "箱名正式状态不是文本");
        SemanticValue legacy = null;
        if (properties != null) {
            if (properties.type != SemanticValue.Type.PROPERTIES || !FIELDS.containsAll(properties.propertyValues().keySet()))
                return gap(state, "箱体来源含未知配置字段");
            SemanticValue id = SemanticFields.get(properties, "id");
            if (id == null || id.type != SemanticValue.Type.TEXT || !"Chest".equals(id.text()))
                return gap(state, "箱体来源不是已声明的Chest载体");
            legacy = SemanticFields.get(properties, "CustomName");
            if (legacy != null && legacy.type != SemanticValue.Type.TEXT) return gap(state, "箱体CustomName不是STRING");
        }
        if (declared != null && legacy != null && !declared.equals(legacy)) return gap(state, "正式箱名与保留来源不一致");
        return SemanticFields.with(state, "name", declared != null ? declared : legacy != null ? legacy : SemanticValue.text(""));
    }

    private static SemanticValue gap(SemanticValue state, String reason) {
        return SemanticFields.with(state, "semantic_gap", SemanticValue.text(reason));
    }
}
