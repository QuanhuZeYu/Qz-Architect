package club.heiqi.qz_architect.blueprint.fluid;

import java.util.Objects;

/** 在容器执行前验证流体身份、容量、容器种类和余量守恒。 */
public final class FluidContainerPolicy {
    private FluidContainerPolicy() {}

    public static FluidContainerAction consume(FluidContainerOffer offer, FluidRequirement requirement) {
        Objects.requireNonNull(offer, "offer");
        Objects.requireNonNull(requirement, "requirement");
        if (!offer.isSupported()) throw new IllegalArgumentException(offer.diagnostic());
        if (!offer.fluid().equals(requirement.fluid())) throw new IllegalArgumentException("Fluid identity mismatch");
        if (offer.transferable() < requirement.units()) throw new IllegalArgumentException("Container has insufficient fluid");
        if (offer.kind() == FluidContainerOffer.ContainerKind.CONSUMABLE
            && offer.transferable() != requirement.units()) {
            throw new IllegalArgumentException("Consumable container cannot prove a partial remainder");
        }
        long remaining = offer.transferable() - requirement.units();
        FluidContainerReturn returned = remaining == 0L
            ? offer.remainder()
            : FluidContainerReturn.partial(offer.container(), offer.fluid(), remaining);
        return new FluidContainerAction(requirement, offer, requirement.units(), remaining, returned);
    }
}
