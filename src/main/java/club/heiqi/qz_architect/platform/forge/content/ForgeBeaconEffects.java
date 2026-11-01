package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.potion.Potion;
import net.minecraft.tileentity.TileEntityBeacon;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 仅映射宿主公开的可选效果，不恢复来源中的等级、激活状态或其它实体字段。 */
public final class ForgeBeaconEffects {
    private ForgeBeaconEffects() {}
    private static String name(int id, boolean primary) {
        if (id == 0) return "";
        for (int row = 0; row < TileEntityBeacon.effectsList.length && row < (primary ? 3 : 4); row++)
            for (Potion effect : TileEntityBeacon.effectsList[row]) if (effect != null && effect.id == id) return effect.getName();
        return null;
    }
    private static int id(String name, boolean primary) {
        if (name == null) return -1;
        if (name.isEmpty()) return 0;
        int found = -1;
        for (int row = 0; row < TileEntityBeacon.effectsList.length && row < (primary ? 3 : 4); row++)
            for (Potion effect : TileEntityBeacon.effectsList[row]) if (effect != null && name.equals(effect.getName())) {
                if (found >= 0 && found != effect.id) return -1;
                found = effect.id;
            }
        return found;
    }
    public static SemanticValue normalize(SemanticValue state) {
        SemanticValue properties = SemanticFields.get(state, "properties");
        for (String field : new String[] { "beacon_primary", "beacon_secondary" }) {
            if (SemanticFields.get(state, field) != null) continue;
            boolean primary = field.equals("beacon_primary");
            SemanticValue raw = SemanticFields.get(properties, primary ? "Primary" : "Secondary");
            if (raw != null && raw.type != SemanticValue.Type.INT)
                return SemanticFields.with(state, "semantic_gap", SemanticValue.text("信标效果来源字段类型无法表达"));
            String name = name(SemanticFields.integer(properties, primary ? "Primary" : "Secondary", 0), primary);
            if (name == null) return SemanticFields.with(state, "semantic_gap", SemanticValue.text("宿主无法命名信标效果"));
            state = SemanticFields.with(state, field, SemanticValue.text(name));
        }
        return state;
    }
    public static String problem(SemanticValue state) {
        String primary = SemanticFields.text(state, "beacon_primary"), secondary = SemanticFields.text(state, "beacon_secondary");
        if (id(primary, true) < 0 || id(secondary, false) < 0)
            return "宿主缺少目标信标命名效果或字段类型无法编码";
        if (primary.isEmpty()) return secondary.isEmpty() ? "" : "信标没有主效果时不能配置次级效果";
        // GUI 更换主效果保留已有次级效果；前三组主效果与前四组次级效果可形成合法持久组合。
        // 金字塔拆除后配置继续保存，等级与激活由现场生成。
        return "";
    }
    public static void write(NBTTagCompound tag, SemanticValue state) throws IOException {
        String problem = problem(state);
        if (!problem.isEmpty()) throw new ForgeBlockContent.HostEncodingGap(problem);
        tag.setInteger("Primary", id(SemanticFields.text(state, "beacon_primary"), true));
        tag.setInteger("Secondary", id(SemanticFields.text(state, "beacon_secondary"), false));
    }
}
