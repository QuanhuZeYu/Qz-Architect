package club.heiqi.qz_architect.server;

import static org.junit.Assert.*;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.SettlementState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.server.PlacementJobTest.FluidBuildFixture;

/** 捕获免费写流体、先写后扣款、先写后落盘三种真实回归。 */
public class BuildPipelineTest {
    @Test public void missingFluidCanBeReplenishedFromRealPlayerInventoryOnRetry() throws Exception {
        try (FluidBuildFixture f = new FluidBuildFixture(0)) {
            f.drive();
            assertEquals(Status.NOT_ENOUGH_ITEMS, f.status());
            assertEquals(0, f.writes);
            assertEquals(0L, f.projection.getBuffer().amountOf(f.water));
            f.supplyWater();
            f.restart(); f.drive();
            assertEquals(Status.SUCCESS, f.status());
            assertTrue("实际主物品栏供料已扣走", f.sourceEmpty());
            assertEquals(1, f.writes);
            assertEquals(Long.valueOf(1L), f.projection.getSuppliedTotals().get(f.water));
            assertEquals(1L, f.projection.getBuffer().amountOf(f.bucket));
            assertEquals(1L, f.projection.getInventoryLedger().deliveredTotal());
        }
    }
    @Test public void fluidChargeIsDurableBeforeFirstWorldEffectAndReturnsOnlyEmptyBucket() throws Exception {
        try (FluidBuildFixture f = new FluidBuildFixture(1)) {
            f.beforeWrite = () -> {
                assertEquals("首写前已扣原供料", 0L, f.projection.getBuffer().amountOf(f.water));
                Projection disk = f.disk();
                assertNotNull("首写前必须存在真实存档", disk);
                assertEquals(0L, disk.getBuffer().amountOf(f.water));
                assertEquals(SettlementState.ATTEMPTING, disk.getInventoryLedger().pendingSettlements(disk.getId()).get(0).state());
            };
            f.drive();
            assertEquals(Status.SUCCESS, f.status());
            assertEquals(1, f.writes);
            assertEquals(1L, f.projection.getInventoryLedger().deliveredTotal());
            assertEquals(1L, f.projection.getBuffer().amountOf(f.bucket));
            assertEquals(0L, f.projection.getBuffer().amountOf(f.water));
            assertEquals("流体不借普通材料空回执", 0L, f.job.counters().getCharged());
            assertTrue(f.projection.getSuppliedTotals().isEmpty());
            assertEquals(1L, f.disk().getBuffer().amountOf(f.bucket));
        }
    }
    @Test public void matchedFluidTargetDoesNotChargeOrReturnContainer() throws Exception {
        try (FluidBuildFixture f = new FluidBuildFixture(1)) {
            f.setPresent(); f.drive();
            assertEquals(0, f.writes);
            assertEquals(1L, f.projection.getBuffer().amountOf(f.water));
            assertEquals(0L, f.projection.getBuffer().amountOf(f.bucket));
            assertEquals(0L, f.projection.getInventoryLedger().deliveredTotal());
        }
    }
    @Test public void failedWriteAheadNeverEntersWorldAndReclaimsOnce() throws Exception {
        try (FluidBuildFixture f = new FluidBuildFixture(1)) {
            f.breakStorage(); f.drive(); f.drive();
            assertEquals(0, f.writes);
            assertFalse(f.hasWorld());
            assertEquals(1L, f.projection.getBuffer().amountOf(f.water));
            assertEquals(0L, f.projection.getBuffer().amountOf(f.bucket));
            assertEquals(1L, f.projection.getInventoryLedger().returnedTotal());
        }
    }
}
