package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementStateResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementTargetResolver;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/**
 * 源预算与 BUILD 共用的资源资格裁决。适配器提供目标与材料事实，编排层只接受精确支持结果。
 * 拒绝整个目标，不把未知价格变成免费；真正故障保留 cause，且不捕获非预期异常。
 */
final class MaterialTargetPreparation {
    private final PlacementTargetResolver targets;
    private final PlacementStateResolver states;
    private final PlacementItemCostResolver costs;

    MaterialTargetPreparation(PlacementTargetResolver targets, PlacementStateResolver states, PlacementItemCostResolver costs) {
        this.targets = Objects.requireNonNull(targets, "targets");
        this.states = Objects.requireNonNull(states, "states");
        this.costs = Objects.requireNonNull(costs, "costs");
    }

    ConversionResult<Prepared> prepare(BlueprintContent content, PlacementModeAdapter mode) throws IOException {
        ConversionResult<EffectivePlacementTarget> target = targets.prepare(content, mode);
        if (target.kind() != ConversionResult.Kind.SUPPORTED) return rejected(target, "effective target");
        EffectivePlacementTarget effective = target.value();
        // 创造免材料；不向 COST 查询，缺少材料语义不能阻断可恢复的创造目标。
        if (!mode.requiresMaterials() || effective.getContent().getState().isEmpty()) {
            return ConversionResult.supported(new Prepared(effective, MaterialPrice.free()));
        }
        ResolvedBlockState resolved = states.resolve(effective.getContent());
        if (resolved == null) return ConversionResult.unsupported("Cannot resolve effective material target");
        ConversionResult<MaterialPrice> price = costs.resolve(effective.getContent(), resolved);
        if (price.kind() != ConversionResult.Kind.SUPPORTED) return rejected(price, "material price");
        return ConversionResult.supported(new Prepared(effective, price.value()));
    }

    private static ConversionResult<Prepared> rejected(ConversionResult<?> result, String stage) {
        if (result.kind() == ConversionResult.Kind.FAILED) return ConversionResult.failed(result.cause());
        return ConversionResult.unsupported(stage + ": " + result.kind() + ": " + result.diagnostic());
    }

    /** 同代价格随有效目标一起冻结；后续预留和首写消费不再重新调用材料贡献者。 */
    static final class Prepared {
        private final EffectivePlacementTarget target;
        private final MaterialPrice price;

        private Prepared(EffectivePlacementTarget target, MaterialPrice price) {
            this.target = target;
            this.price = price;
        }

        EffectivePlacementTarget target() { return target; }
        MaterialPrice price() { return price; }
    }
}
