package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;

import net.minecraft.nbt.NBTTagCompound;

import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.platform.forge.instance.ForgeMaterialItems;

/**
 * 运行时解释 1.7.10 库存来源的精确等同性；完整扩展字段参与身份。
 * compound 键排序后保留全部值，核心接收不透明资料，蓝图 source 保持原样。
 * 跨版本子类型和嵌套引用由专用适配器解释。
 */
public final class ForgeInventoryMaterialItems {

    private ForgeInventoryMaterialItems() {}

    public static MaterialDemand.Row resolve(SemanticValue item) throws IOException {
        SemanticValue identity = field(item, "identity", SemanticValue.Type.TEXT);
        SemanticValue count = field(item, "count", SemanticValue.Type.INT);
        SemanticValue damage = field(item, "damage", SemanticValue.Type.INT);
        if (identity == null || count == null
            || damage == null
            || !identity.text()
                .contains(":")
            || identity.text()
                .length() > MaterialDemand.MAX_IDENTITY_LENGTH
            || count.bits() <= 0
            || damage.bits() < 0) return null;
        SemanticValue source = field(item, "source", SemanticValue.Type.PROPERTIES);
        NBTTagCompound extra;
        SemanticValue properties = field(item, "properties", SemanticValue.Type.PROPERTIES);
        if (properties != null) {
            extra = ForgeSemanticNbt.compound(properties);
        } else if (source == null) {
            SemanticValue plain = field(item, "plain", SemanticValue.Type.BOOLEAN);
            if (plain == null || plain.bits() == 0) return null;
            extra = new NBTTagCompound();
        } else {
            SemanticValue type = field(source, "data_type", SemanticValue.Type.TEXT);
            SemanticValue encoding = field(source, "encoding", SemanticValue.Type.TEXT);
            SemanticValue raw = field(source, "raw", SemanticValue.Type.BYTES);
            if (type == null || encoding == null
                || raw == null
                || !NbtSnapshot.DATA_TYPE.equals(type.text())
                || !NbtSnapshot.ENCODING.equals(encoding.text())) return null;
            extra = NbtSnapshot.decode(raw.bytes());
        }
        SemanticValue hasNbt = field(item, "has_nbt", SemanticValue.Type.BOOLEAN);
        if (hasNbt != null && (hasNbt.bits() != 0) != extra.hasKey("tag")) return null;
        // 来源剩余字段保持完整；tag 类型异常作为能力缺口，原资料继续留在蓝图。
        if (extra.hasKey("tag") && !extra.hasKey("tag", 10)) return null;
        if (extra.hasKey("id") || extra.hasKey("Count") || extra.hasKey("Damage")) return null;
        byte[] data = extra.hasNoTags() ? null : ForgeMaterialItems.canonicalTag(NbtSnapshot.encode(extra));
        return new MaterialDemand.Row(identity.text(), (int) damage.bits(), count.bits(), data);
    }

    private static SemanticValue field(SemanticValue value, String name, SemanticValue.Type type) {
        SemanticValue found = value != null && value.type == SemanticValue.Type.PROPERTIES ? value.propertyValues()
            .get(name) : null;
        return found != null && found.type == type ? found : null;
    }
}
