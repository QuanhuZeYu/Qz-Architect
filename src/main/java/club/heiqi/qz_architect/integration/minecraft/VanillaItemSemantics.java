package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.capture.CaptureCompleteness;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;

/** 物品损伤作为命名整数保存；根 NBT 的 id/Count/Damage 只作证明边界，绝不整包反灌。 */
public final class VanillaItemSemantics implements MinecraftItemSemantics {
    @Override public ConversionResult<BlueprintContent> capture(ItemStack stack, SourceManifest source) {
        try {
            Objects.requireNonNull(stack, "stack");
            Objects.requireNonNull(source, "source");
            MaterialIdentity identity = MaterialIdentities.keyOf(stack);
            BlueprintContent old = identity.getContent();
            return ConversionResult.supported(BlueprintContent.state(old.getState(), old.getComponentMap(), source,
                CaptureCompleteness.complete(1L)));
        } catch (Throwable failure) {
            return ConversionResult.failed(failure);
        }
    }

    @Override public ConversionResult<ItemStack> restore(BlueprintContent item, int count, SourceManifest source,
        NativeReferenceProof proof) {
        try {
            Objects.requireNonNull(item, "item");
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(proof, "proof");
            if (count <= 0) return ConversionResult.unsupported("物品堆数量必须为正: " + count);
            if (item.isUnknown() || item.isEmpty()) return ConversionResult.unsupported("未知或空物品不能执行恢复");
            if (!MaterialIdentities.ITEM_SCHEMA.equals(item.getState().getSchema())
                || item.getState().getPropertyCount() != 1
                || !MaterialIdentities.DAMAGE.equals(item.getState().getPropertyKey(0))
                || item.getState().getPropertyValue(0).getKind() != StateValue.Kind.INTEGER
                || item.getState().getPropertyValue(0).getInteger() < 0) {
                return ConversionResult.unsupported("物品身份不是 canonical 1.7.10 item schema");
            }
            ComponentData root = item.getComponent(MaterialIdentities.ROOT_TAG);
            NBTTagCompound tag = null;
            if (root != null) {
                if (!MaterialIdentities.NBT_SCHEMA.equals(root.getSchema())) return ConversionResult.unsupported("未知物品 NBT schema");
                tag = MaterialIdentities.decodeTag(root.getPayload());
                if (hasNumericNativeReference(tag) && !proof.proves(item.getState().getType())) {
                    return ConversionResult.unsupported("根 NBT 数字原生引用缺少本端 NativeReferenceProof");
                }
                tag = executableTag(tag);
            }
            MaterialIdentity identity = MaterialIdentities.identity(item.getState().getType().toString(),
                item.getState().getPropertyValue(0).getInteger(), tag);
            ItemStack restored = MaterialIdentities.toStack(identity, count);
            return restored == null ? ConversionResult.unsupported("原版物品未注册或 canonical 校验失败")
                : ConversionResult.supported(restored);
        } catch (IOException | RuntimeException | LinkageError failure) {
            return ConversionResult.failed(failure);
        }
    }

    private static boolean hasNumericNativeReference(NBTTagCompound tag) {
        for (String key : new String[] { "id", "Count", "Damage" }) {
            NBTBase value = tag.getTag(key);
            if (value != null && value.getId() >= 1 && value.getId() <= 6) return true;
        }
        return false;
    }

    private static NBTTagCompound executableTag(NBTTagCompound source) {
        NBTTagCompound result = new NBTTagCompound();
        for (Object keyObject : source.func_150296_c()) {
            String key = (String) keyObject;
            if (key.equals("id") || key.equals("Count") || key.equals("Damage")) continue;
            result.setTag(key, source.getTag(key).copy());
        }
        return result;
    }
}
