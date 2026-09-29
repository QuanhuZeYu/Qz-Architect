package club.heiqi.qz_architect.integration.minecraft;

import java.util.Objects;

import net.minecraft.item.ItemStack;

import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerAction;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerOffer;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerTransaction;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.SettlementRecord;
import club.heiqi.qz_architect.blueprint.projection.TransferKey;

/**
 * 在任何扣款前把 B 中的一个原供料冻结为容器事务：由容器适配器证明它整份满足需求，并声明合法返回物。
 *
 * <p>只读：不碰投影容器、不写账本。任何无法证明的情形（物品无法还原、容器不支持、流体或容量不符、
 * 部分充填）都返回 UNSUPPORTED，调用方保持等待材料而不是扣款后再退。</p>
 */
public final class PlacementContainerTransaction {
    private PlacementContainerTransaction() {}

    public static ConversionResult<FluidContainerTransaction> freeze(MinecraftFluidContainerAdapter adapter,
        MaterialIdentity supply, FluidRequirement requirement, TransferKey key, SettlementRecord.Origin origin) {
        Objects.requireNonNull(adapter, "adapter");
        Objects.requireNonNull(supply, "supply");
        Objects.requireNonNull(requirement, "requirement");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(origin, "origin");
        ItemStack stack = MaterialIdentities.toStack(supply, 1L);
        if (stack == null) return ConversionResult.unsupported("原供料无法还原为宿主物品: " + supply);
        FluidContainerOffer offer = adapter.inspect(stack, EnvironmentManifest.unknown());
        if (offer == null || !offer.isSupported()) {
            return ConversionResult.unsupported("容器不支持供料: " + (offer == null ? supply : offer.diagnostic()));
        }
        try {
            FluidContainerAction action = adapter.consume(stack, requirement);
            MaterialIdentity legal = adapter.legalReturn(action);
            return ConversionResult.supported(FluidContainerTransaction.of(key, requirement, action, supply, legal,
                origin));
        } catch (IllegalArgumentException rejected) {
            return ConversionResult.unsupported("容器无法证明整份满足需求: " + rejected.getMessage());
        }
    }
}
