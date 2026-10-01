package club.heiqi.qz_architect.blueprint.fluid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.ContentId;

public class FluidContainerPolicyTest {
    private static final ContentId WATER = ContentId.parse("minecraft:water");
    private static final ContentId BUCKET = ContentId.parse("minecraft:bucket");
    private static final ContentId SCHEMA = ContentId.parse("qz_architect:fluid_units");

    @Test
    public void consumableBucketReturnsEmptyBucket() {
        FluidContainerOffer offer = new FluidContainerOffer(BUCKET, WATER, 1000L,
            FluidContainerOffer.ContainerKind.CONSUMABLE, FluidContainerReturn.empty(BUCKET));
        FluidContainerAction action = FluidContainerPolicy.consume(offer,
            new FluidRequirement(WATER, 1000L, SCHEMA));

        assertEquals(1000L, action.consumedUnits());
        assertEquals(FluidContainerReturn.empty(BUCKET), action.returnValue());
    }

    @Test
    public void nonPositiveCapacityAndInsufficientOfferAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new FluidRequirement(WATER, 0L, SCHEMA));
        FluidContainerOffer offer = new FluidContainerOffer(BUCKET, WATER, 500L,
            FluidContainerOffer.ContainerKind.PARTIAL, FluidContainerReturn.empty(BUCKET));
        assertThrows(IllegalArgumentException.class, () -> FluidContainerPolicy.consume(offer,
            new FluidRequirement(WATER, 1000L, SCHEMA)));
    }

    @Test
    public void unsupportedContainerCannotBeTreatedAsAirOrFreeFluid() {
        FluidContainerOffer offer = FluidContainerOffer.unsupported(BUCKET, WATER, "无法证明余量守恒");
        assertThrows(IllegalArgumentException.class, () -> FluidContainerPolicy.consume(offer,
            new FluidRequirement(WATER, 1000L, SCHEMA)));
    }
}
