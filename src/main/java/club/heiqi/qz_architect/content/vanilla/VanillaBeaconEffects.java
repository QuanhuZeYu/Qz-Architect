package club.heiqi.qz_architect.content.vanilla;

import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 信标效果使用命名身份，金字塔等级和运行激活状态由现场生成。 */
public final class VanillaBeaconEffects {
    private VanillaBeaconEffects() {}
    public static SemanticValue defaults(SemanticValue state) {
        if (SemanticFields.get(state, "beacon_primary") != null && SemanticFields.get(state, "beacon_secondary") != null)
            return state;
        SemanticValue properties = SemanticFields.get(state, "properties");
        if (SemanticFields.integer(properties, "Primary", 0) != 0 || SemanticFields.integer(properties, "Secondary", 0) != 0)
            return SemanticFields.with(state, "semantic_gap", SemanticValue.text("旧信标效果缺少命名映射"));
        if (SemanticFields.get(state, "beacon_primary") == null)
            state = SemanticFields.with(state, "beacon_primary", SemanticValue.text(""));
        return SemanticFields.get(state, "beacon_secondary") == null
            ? SemanticFields.with(state, "beacon_secondary", SemanticValue.text("")) : state;
    }
}
