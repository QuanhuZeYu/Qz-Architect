package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import net.minecraft.block.Block;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue.Direction;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 族规则只解释临时 metadata；恒等解析同样经过合法域检查。 */
abstract class MetadataStateFamily implements VanillaStateRule {
    protected abstract int map(ContentId id, int metadata, OrthogonalTransform transform);
    public final ConversionResult<BlueprintState> transform(BlueprintState state, OrthogonalTransform transform)
        throws IOException {
        int meta = VanillaBlockStateEncoding.metadata(state);
        int mapped = "minecraft".equals(state.getType().getNamespace()) ? map(state.getType(), meta, transform) : -1;
        return mapped < 0 ? ConversionResult.unsupported("原版状态或目标姿态不可表达: " + state.getType() + ":" + meta)
            : ConversionResult.supported(VanillaBlockStateEncoding.encode(state.getType(), mapped));
    }
    public final ConversionResult<ResolvedBlockState> resolve(BlueprintState state, Block block) throws IOException {
        ConversionResult<BlueprintState> checked = transform(state, OrthogonalTransform.identity());
        if (checked.kind() != ConversionResult.Kind.SUPPORTED) return ConversionResult.unsupported("原版 metadata 无法可靠恢复: " + state.getType());
        int meta = VanillaBlockStateEncoding.metadata(checked.value());
        String problem = restorationProblem(state.getType(), meta);
        return problem == null ? ConversionResult.supported(new ResolvedBlockState(block, meta)) : ConversionResult.unsupported(problem);
    }
    protected String restorationProblem(ContentId id, int meta) { return null; }
    public ContentRelations relations() { return VanillaContentDefinition.SINGLE; }
    static boolean vertical(OrthogonalTransform transform) {
        Direction up = transform.transformDirection(Direction.UP);
        return up == Direction.UP || up == Direction.DOWN;
    }
    static boolean upright(OrthogonalTransform transform) { return transform.transformDirection(Direction.UP) == Direction.UP; }
    static int directionIndex(Direction[] directions, Direction value) {
        for (int i = 0; i < directions.length; i++) if (directions[i] == value) return i;
        return -1;
    }
}
