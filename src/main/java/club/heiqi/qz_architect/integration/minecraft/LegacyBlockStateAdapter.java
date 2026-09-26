package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaIdentities;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

/** 仅保留非原版宿主的 opaque metadata 格式；旧原版语义必须重新捕获。 */
public final class LegacyBlockStateAdapter {
    private final MinecraftRegistryView registry;
    private final MinecraftTileEntityDataAdapter components;
    private final Map<ContentId, Block> vanilla = VanillaIdentities.observe();
    private final Set<Block> vanillaObjects = Collections.newSetFromMap(new IdentityHashMap<Block, Boolean>());
    public LegacyBlockStateAdapter() { this(new MinecraftRegistryView(), new MinecraftTileEntityDataAdapter()); }
    LegacyBlockStateAdapter(MinecraftRegistryView registry, MinecraftTileEntityDataAdapter components) {
        this.registry = registry;
        this.components = components;
        vanillaObjects.addAll(vanilla.values());
        vanillaObjects.remove(null);
    }
    public ResolvedBlockState resolve(BlueprintState state) throws IOException {
        if (state.isEmpty()) return new ResolvedBlockState(Blocks.air, 0);
        if (!LegacyBlockStateEncoding.SCHEMA.equals(state.getSchema())) return null;
        Block block = registry.block(state.getType());
        if (vanilla.containsKey(state.getType()) || vanillaObjects.contains(block)) return null;
        if (block == null || block == Blocks.air) throw new IOException("Blueprint block is not registered: " + state.getType());
        StateValue metadata = null;
        StateValue opaque = null;
        for (int i = 0; i < state.getPropertyCount(); i++) {
            if (LegacyBlockStateEncoding.LEGACY_METADATA.equals(state.getPropertyKey(i))) metadata = state.getPropertyValue(i);
            if (LegacyBlockStateEncoding.ORIENTATION_OPAQUE.equals(state.getPropertyKey(i))) opaque = state.getPropertyValue(i);
        }
        if (state.getPropertyCount() != 2 || metadata == null || opaque == null || metadata.getKind() != StateValue.Kind.INTEGER
            || opaque.getKind() != StateValue.Kind.BOOLEAN || !opaque.getBoolean() || metadata.getInteger() < 0 || metadata.getInteger() > 15) {
            throw new IOException("Blueprint state has invalid opaque host metadata");
        }
        return new ResolvedBlockState(block, metadata.getInteger());
    }
    public ConversionResult<BlueprintContent> transform(BlueprintContent content, OrthogonalTransform transform) throws IOException {
        java.util.Objects.requireNonNull(transform, "transform");
        for (ComponentData component : content.getComponents()) components.validate(component);
        return resolve(content.getState()) == null ? ConversionResult.unsupported("Unsupported host schema; 请重新捕获蓝图")
            : ConversionResult.supported(content);
    }
}
