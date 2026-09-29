package club.heiqi.qz_architect.integration.minecraft;

import java.util.Collections;
import java.util.List;

import net.minecraft.item.ItemStack;

import club.heiqi.qz_architect.blueprint.fluid.FluidContainerAction;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerOffer;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;

/** Minecraft 边界上的容器观察与消耗端口。 */
public interface MinecraftFluidContainerAdapter {
    FluidContainerOffer inspect(ItemStack stack, EnvironmentManifest target);
    FluidContainerAction consume(ItemStack stack, FluidRequirement requirement);

    /** 可向来源请求的整件样本；空表表示只接受已经在 B 中的已知供料，不猜测元数据或 NBT。 */
    default List<MaterialIdentity> supplyCandidates(FluidRequirement requirement) {
        return Collections.emptyList();
    }

    /**
     * 容器动作声明的返回物在材料账中的身份；在扣款前与原供料一起冻结。
     *
     * @return 没有返回物时为 null
     * @throws IllegalArgumentException 返回物无法作为整件材料入账（如部分充填的容器）
     */
    MaterialIdentity legalReturn(FluidContainerAction action);
}
