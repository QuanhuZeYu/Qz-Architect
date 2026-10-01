package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget;
import club.heiqi.qz_architect.blueprint.placement.TargetProbePort.Comparison;

/** 安全验证先于模式省略；这里只准备值，不读世界、不计价、不产生副作用。 */
public final class PlacementTargetResolver {
    private final PlacementStateResolver rules;
    private final MinecraftTileEntityDataAdapter components;
    public PlacementTargetResolver(MinecraftContentRules rules) { this(rules, rules.components()); }
    public PlacementTargetResolver(PlacementStateResolver rules, MinecraftTileEntityDataAdapter components) {
        this.rules = Objects.requireNonNull(rules, "rules");
        this.components = Objects.requireNonNull(components, "components");
    }
    private void validate(BlueprintContent content) throws IOException {
        rules.validate(content);
        for (ComponentData component : content.getComponents()) {
            if (!MinecraftTileEntityDataAdapter.supports(component)) throw new IOException("Unsupported component: " + component.getId());
            components.validate(component);
        }
    }
    public ConversionResult<EffectivePlacementTarget> prepareMaterialBudget(BlueprintContent transformed) throws IOException {
        // 源预算固定使用生存口径，不虚构玩家，不受当次 BUILD 模式影响。
        return prepare(transformed, SurvivalModeAdapter.INSTANCE);
    }
    public ConversionResult<EffectivePlacementTarget> prepare(BlueprintContent transformed, PlacementModeAdapter mode) throws IOException {
        Objects.requireNonNull(mode, "mode");
        validate(transformed);
        // 空内容没有宿主和模式省略；不向原版空气单例查询 TE 或容器事实。
        if (transformed.getState().isEmpty()) return ConversionResult.supported(new EffectivePlacementTarget(
            transformed, new ContentId[0], Comparison.EXACT_COMPONENT));
        ResolvedBlockState state = rules.resolve(transformed);
        if (state == null) return ConversionResult.unsupported("Cannot resolve transformed placement target");
        // 流体目标只接受同一快照可证明的源；流动、下落或无法判定的液体在 APPLY 前就被排除，所有模式一致。
        if (rules.isLiquid(state)) {
            FluidSourceObservation fluid = rules.observeFluid(transformed.getState().getType(), state);
            if (fluid == null || !fluid.isReliableSource()) {
                return ConversionResult.unsupported("Ignored non-source fluid target: "
                    + transformed.getState().getType());
            }
        }
        if (transformed.getComponent(ComponentData.BLOCK_ENTITY) == null && components.hasTileEntity(state)) {
            throw new IOException("Blueprint omits required TileEntity NBT");
        }
        boolean restore = mode.restoreTileEntityData(state.getBlock(), state.getMetadata(),
            transformed.getComponent(ComponentData.BLOCK_ENTITY), rules.isContainer(transformed, state));
        List<ComponentData> kept = new ArrayList<>();
        List<ContentId> omitted = new ArrayList<>();
        for (ComponentData component : transformed.getComponents()) {
            if (!restore && component.getId().equals(ComponentData.BLOCK_ENTITY)) omitted.add(component.getId());
            else kept.add(component);
        }
        BlueprintContent effective = omitted.isEmpty() ? transformed
            : new BlueprintContent(transformed.getState(), kept.toArray(new ComponentData[kept.size()]));
        validate(effective);
        if (rules.resolve(effective) == null) return ConversionResult.unsupported("Cannot resolve effective placement target");
        return ConversionResult.supported(new EffectivePlacementTarget(effective, omitted.toArray(new ContentId[omitted.size()]),
            restore ? Comparison.EXACT_COMPONENT : Comparison.HOST_COMPONENT_PRESENCE));
    }
}
