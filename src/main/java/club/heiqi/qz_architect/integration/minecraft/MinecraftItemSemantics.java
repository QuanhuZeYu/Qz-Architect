package club.heiqi.qz_architect.integration.minecraft;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;
import net.minecraft.item.ItemStack;

/** 原版物品语义适配器，明确区分可执行值与仅供归档的原生引用。 */
public interface MinecraftItemSemantics {
    ConversionResult<BlueprintContent> capture(ItemStack stack, SourceManifest source);
    ConversionResult<ItemStack> restore(BlueprintContent item, int count, SourceManifest source,
        NativeReferenceProof proof);
}
