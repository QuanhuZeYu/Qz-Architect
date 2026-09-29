package club.heiqi.qz_architect.integration.minecraft;

import net.minecraft.item.ItemStack;

import club.heiqi.qz_architect.blueprint.fluid.FluidContainerAction;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerOffer;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;

/** Minecraft 边界上的容器观察与消耗端口。 */
public interface MinecraftFluidContainerAdapter {
    FluidContainerOffer inspect(ItemStack stack, EnvironmentManifest target);
    FluidContainerAction consume(ItemStack stack, FluidRequirement requirement);
}
