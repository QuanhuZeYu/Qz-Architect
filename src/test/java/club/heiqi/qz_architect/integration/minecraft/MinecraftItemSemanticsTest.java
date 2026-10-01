package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

/** 原版物品只恢复已验证的损伤字段，数字原生引用没有证明时不能执行。 */
public class MinecraftItemSemanticsTest {
    @Test public void captureAndRestorePreserveDamageAndDyeVariant() throws Exception {
        MinecraftItemSemantics semantics = new VanillaItemSemantics();
        try (RegisteredPriceFixture fixture = new RegisteredPriceFixture(false)) {
        ItemStack source = new ItemStack(fixture.first, 1, 5);
        ConversionResult<BlueprintContent> captured = semantics.capture(source, SourceManifest.unknown());
        assertEquals(ConversionResult.Kind.SUPPORTED, captured.kind());
        ConversionResult<ItemStack> restored = semantics.restore(captured.value(), 1,
            SourceManifest.unknown(), NativeReferenceProof.none());
        assertEquals(ConversionResult.Kind.SUPPORTED, restored.kind());
        assertNotNull(restored.value());
        assertEquals(5, restored.value().getItemDamage());
        }
    }

    @Test public void numericRootReferenceIsArchiveOnlyWithoutNativeProof() throws Exception {
        MinecraftItemSemantics semantics = new VanillaItemSemantics();
        try (RegisteredPriceFixture fixture = new RegisteredPriceFixture(false)) {
        ItemStack source = new ItemStack(fixture.first, 1, 5);
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("id", 1);
        source.setTagCompound(tag);
        BlueprintContent captured = semantics.capture(source, SourceManifest.unknown()).value();
        ConversionResult<ItemStack> restored = semantics.restore(captured, 1,
            SourceManifest.unknown(), NativeReferenceProof.none());
        assertEquals(ConversionResult.Kind.UNSUPPORTED, restored.kind());
        }
    }
}
