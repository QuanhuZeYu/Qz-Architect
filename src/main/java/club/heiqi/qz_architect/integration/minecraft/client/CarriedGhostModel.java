package club.heiqi.qz_architect.integration.minecraft.client;

import java.io.IOException;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.adapter.RuleSnapshot;
import club.heiqi.qz_architect.blueprint.ghost.GhostMesh;
import club.heiqi.qz_architect.blueprint.ghost.GhostModelContext;
import club.heiqi.qz_architect.blueprint.ghost.GhostModelResolver;
import club.heiqi.qz_architect.blueprint.ghost.GhostStateView;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentObservation;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

/** 移动活塞携带的已观察方块；沿同一冻结能力编码并渲染，禁止递归占位方块。 */
@SideOnly(Side.CLIENT)
final class CarriedGhostModel {
    private final MinecraftContentRules rules;
    private final GhostModelResolver models;

    CarriedGhostModel(MinecraftContentRules rules, GhostModelResolver models) {
        this.rules = rules;
        this.models = models;
    }

    boolean append(GhostModelContext context, GhostMesh.Builder output, Block block, int metadata) {
        if (block == null || block == Blocks.air || block == Blocks.piston_extension) return false;
        Object registered = Block.blockRegistry.getNameForObject(block);
        if (registered == null) return false;
        ContentId id = ContentId.parse(registered.toString());
        RuleSnapshot.Selection<MinecraftContentCapabilities.Capture> selection = rules.snapshot().select(
            MinecraftContentCapabilities.CAPTURE, id, MinecraftContentCapabilities.OBSERVATION);
        if (selection.kind() != RuleSnapshot.SelectionKind.SELECTED) return false;
        try {
            MinecraftContentObservation observed = new MinecraftContentObservation(id,
                new ResolvedBlockState(block, metadata), new ComponentData[0],
                Math.toIntExact(context.getLocalX()), Math.toIntExact(context.getLocalY()), Math.toIntExact(context.getLocalZ()));
            ConversionResult<BlueprintContent> encoded = selection.implementation().capture(observed);
            if (encoded.kind() != ConversionResult.Kind.SUPPORTED) return false;
            BlueprintContent carried = encoded.value();
            GhostStateView view = (x, y, z) -> x == context.getLocalX() && y == context.getLocalY()
                && z == context.getLocalZ() ? carried : context.getStates().content(x, y, z);
            // 复用本预览已绑定的完整贡献链，携带模型与静态模型享有同一第三方覆盖语义。
            return models.append(new GhostModelContext(view, carried.getState(),
                context.getLocalX(), context.getLocalY(), context.getLocalZ()), output);
        } catch (IOException failure) {
            throw new IllegalArgumentException("Carried piston content cannot be adapted for ghost rendering", failure);
        }
    }
}
