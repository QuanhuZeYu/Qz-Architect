package club.heiqi.qz_architect.content.vanilla;

import java.util.ArrayList;
import java.util.List;

import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 四行文本是告示牌的可安装内容；旧正式属性在解释时补成同一语义。 */
public final class VanillaSignText {
    private VanillaSignText() {}
    public static boolean sign(String identity) {
        return "minecraft:standing_sign".equals(identity) || "minecraft:wall_sign".equals(identity);
    }
    public static SemanticValue normalize(SemanticValue state) {
        if (SemanticFields.get(state, "sign_text") != null) return state;
        SemanticValue properties = SemanticFields.get(state, "properties");
        List<SemanticValue> lines = new ArrayList<>();
        for (int n = 1; n <= 4; n++) {
            SemanticValue value = SemanticFields.get(properties, "Text" + n);
            if (value != null && value.type != SemanticValue.Type.TEXT)
                return SemanticFields.with(state, "semantic_gap", SemanticValue.text("告示牌文本类型无法表达"));
            lines.add(value == null ? SemanticValue.text("") : value);
        }
        return SemanticFields.with(state, "sign_text", SemanticValue.list(lines));
    }
}
