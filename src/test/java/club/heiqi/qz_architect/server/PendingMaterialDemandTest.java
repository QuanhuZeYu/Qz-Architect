package club.heiqi.qz_architect.server;

import org.junit.Test;
import static org.junit.Assert.*;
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
