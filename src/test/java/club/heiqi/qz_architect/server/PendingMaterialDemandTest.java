package club.heiqi.qz_architect.server;

import org.junit.Test;
import static org.junit.Assert.*;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;
import club.heiqi.qz_architect.integration.minecraft.RegisteredPriceFixture;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;

public class PendingMaterialDemandTest {
    @Test public void resolvesEveryItemOfOnlyTheSettledUnit() throws Exception {
        try (RegisteredPriceFixture cost = new RegisteredPriceFixture()) {
            PendingMaterialDemand demand = new PendingMaterialDemand();
            demand.add(10L, cost.price);
            demand.add(20L, cost.price);
            demand.add(10L, cost.price);
            cost.price.requirements().forEach((key, amount) -> assertEquals(Long.valueOf(Math.multiplyExact(amount, 2L)), demand.amounts().get(key)));
            demand.resolve(10L);
            demand.resolve(10L);
            assertEquals(cost.price.requirements(), demand.amounts());
            demand.resolve(20L);
            assertTrue(demand.amounts().isEmpty());
        }
    }
    @Test public void fluidObligationIsAccountedAndResolvedPerUnit() {
        PendingMaterialDemand demand = new PendingMaterialDemand();
        FluidRequirement water = water(1L);
        MaterialPrice fluid = MaterialPrice.ofFluid(water);
        demand.add(7L, fluid);
        demand.add(9L, fluid);
        demand.add(7L, fluid); // 同一单元的重复 add 不重复记账
        assertEquals(Long.valueOf(2L), demand.fluidAmounts().get(water));
        demand.resolve(7L);
        assertEquals(Long.valueOf(1L), demand.fluidAmounts().get(water));
        demand.resolve(9L);
        demand.resolve(9L); // 重复 resolve 不得把帐减成负
        assertTrue(demand.fluidAmounts().isEmpty());
    }
    @Test public void resolvingAnItemUnitKeepsOtherUnitsFluidObligation() throws Exception {
        try (RegisteredPriceFixture cost = new RegisteredPriceFixture()) {
            PendingMaterialDemand demand = new PendingMaterialDemand();
            FluidRequirement water = water(1L);
            demand.add(10L, cost.price);
            demand.add(20L, MaterialPrice.ofFluid(water));
            demand.resolve(10L);
            assertTrue(demand.amounts().isEmpty());
            assertEquals(Long.valueOf(1L), demand.fluidAmounts().get(water));
            demand.clear();
            assertTrue(demand.fluidAmounts().isEmpty());
        }
    }
    private static FluidRequirement water(long units) {
        return new FluidRequirement(ContentId.parse("minecraft:water"), units, ContentId.parse("qz_architect:fluid_units"));
    }
    @Test public void quantityOverflowDoesNotPartiallyChangeAggregatedMaterials() {
        net.minecraft.item.Item item = new net.minecraft.item.Item();
        RequiredItemStack required = RequiredItemStack.ofItemTag(item, 0, Integer.MAX_VALUE, null);
        MaterialRequirements requirements = new MaterialRequirements();
        requirements.add(required);
        try {
            requirements.add(RequiredItemStack.ofItemTag(item, 0, 2, null));
            fail("数量溢出必须拒绝");
        } catch (ArithmeticException expected) {
            assertEquals((long) Integer.MAX_VALUE, requirements.getTotalCount());
            assertEquals(Integer.MAX_VALUE, requirements.entries().get(0).getCount());
        }
    }
}
