package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import net.minecraft.nbt.NBTTagCompound;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 宿主只编码已解释的四行文本，不带入来源中的其它方块实体字段。 */
public final class ForgeSignText {
    private ForgeSignText() {}
    public static String problem(SemanticValue state) {
        SemanticValue lines = SemanticFields.get(state, "sign_text");
        if (lines == null || lines.type != SemanticValue.Type.LIST || lines.list().size() != 4)
            return "告示牌缺少完整四行文本语义";
        for (SemanticValue line : lines.list()) {
            if (line.type != SemanticValue.Type.TEXT) return "告示牌文本类型无法编码";
            // 1.7.10 TileEntitySign.readFromNBT 对每行按 String.length 截为十五个字符；准入保持来源原文。
            if (line.text().length() > 15) return "告示牌文本超过宿主每行十五个字符的编码上限";
        }
        return "";
    }
    public static void write(NBTTagCompound tag, SemanticValue state) throws IOException {
        String problem = problem(state);
        if (!problem.isEmpty()) throw new ForgeBlockContent.HostEncodingGap(problem);
        SemanticValue lines = SemanticFields.get(state, "sign_text");
        for (int n = 0; n < 4; n++) tag.setString("Text" + (n + 1), lines.list().get(n).text());
    }
}
