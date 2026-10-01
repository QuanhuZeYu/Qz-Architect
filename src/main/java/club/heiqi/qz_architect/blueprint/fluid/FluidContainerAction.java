package club.heiqi.qz_architect.blueprint.fluid;

import java.util.Objects;

/** 一次已验证的容器供料结果；执行层据此分别记账供料和返回物。 */
public final class FluidContainerAction {
    private final FluidRequirement requirement;
    private final FluidContainerOffer offer;
    private final long consumedUnits;
    private final long remainingUnits;
    private final FluidContainerReturn returnValue;

    FluidContainerAction(FluidRequirement requirement, FluidContainerOffer offer, long consumedUnits,
        long remainingUnits, FluidContainerReturn returnValue) {
        this.requirement = Objects.requireNonNull(requirement, "requirement");
        this.offer = Objects.requireNonNull(offer, "offer");
        this.consumedUnits = consumedUnits;
        this.remainingUnits = remainingUnits;
        this.returnValue = Objects.requireNonNull(returnValue, "returnValue");
    }

    public FluidRequirement requirement() { return requirement; }
    public FluidRequirement getRequirement() { return requirement; }
    public FluidContainerOffer offer() { return offer; }
    public FluidContainerOffer getOffer() { return offer; }
    public long consumedUnits() { return consumedUnits; }
    public long getConsumedUnits() { return consumedUnits; }
    public long remainingUnits() { return remainingUnits; }
    public long getRemainingUnits() { return remainingUnits; }
    public FluidContainerReturn returnValue() { return returnValue; }
    public FluidContainerReturn getReturnValue() { return returnValue; }
}
