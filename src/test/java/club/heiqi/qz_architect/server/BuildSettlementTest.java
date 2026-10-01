package club.heiqi.qz_architect.server;

import static org.junit.Assert.*;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.placement.EffectOutcome;
import club.heiqi.qz_architect.blueprint.projection.TransferKey;
import club.heiqi.qz_architect.server.PlacementJobTest.FluidBuildFixture;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.BuildJob.Stage;

/** 未知不能被当前空格退款，也不能被遍历完成、取消或释放绕过。 */
public class BuildSettlementTest {
    @Test public void unknownEffectRetainsResponsibilityWithoutInventingLaterProof() throws Exception {
        try (FluidBuildFixture f = new FluidBuildFixture(1)) {
            f.outcome = () -> { f.setPresent(); return EffectOutcome.rejected(EffectOutcome.SideEffect.MAY_HAVE_CHANGED); };
            f.drive();
            assertEquals(Stage.SETTLING, f.phase());
            assertTrue(f.hasWorld());
            assertEquals(0, f.terminalCalls());
            assertEquals(0L, f.projection.getBuffer().amountOf(f.water));
            assertEquals(0L, f.projection.getBuffer().amountOf(f.bucket));
            assertEquals(1L, f.disk().getInventoryLedger().unknownTotal());
            f.clearWorld(); f.job.abortWithoutRollback(); f.job.releaseResources(); f.drive();
            assertEquals("后续空格不是无效果证明", Stage.SETTLING, f.phase());
            f.drive();
            assertEquals(1, f.writes);
            assertEquals(0, f.terminalCalls());
            assertEquals(1L, f.projection.getInventoryLedger().unknownTotal());
            assertEquals(0L, f.projection.getBuffer().amountOf(f.bucket));
            assertEquals(0L, f.projection.getBuffer().amountOf(f.water));
        }
    }
    @Test public void knownOutcomesConvergeThroughProductionRetryAfterStorageRecovers() throws Exception {
        for (boolean delivered : new boolean[] { true, false }) {
            try (FluidBuildFixture f = new FluidBuildFixture(1)) {
                f.beforeWrite = () -> {
                    try { f.breakStorage(); }
                    catch (Exception failure) { throw new AssertionError(failure); }
                };
                if (!delivered) f.outcome = () -> EffectOutcome.rejected(EffectOutcome.SideEffect.NOT_ENTERED);
                f.drive();
                assertEquals(Stage.SETTLING, f.phase());
                assertEquals(0, f.terminalCalls());
                assertEquals(1, f.writes);
                f.restoreStorage(); f.drive(); f.drive();
                assertEquals(Stage.DONE, f.phase());
                assertEquals(1, f.terminalCalls());
                assertEquals(1, f.writes);
                assertEquals(delivered ? 1L : 0L, f.projection.getBuffer().amountOf(f.bucket));
                assertEquals(delivered ? 0L : 1L, f.projection.getBuffer().amountOf(f.water));
                assertEquals(delivered ? 1L : 0L, f.projection.getInventoryLedger().deliveredTotal());
                assertEquals(delivered ? 0L : 1L, f.projection.getInventoryLedger().returnedTotal());
                assertEquals(f.projection.getBuffer().amountOf(f.bucket), f.disk().getBuffer().amountOf(f.bucket));
                assertEquals(f.projection.getBuffer().amountOf(f.water), f.disk().getBuffer().amountOf(f.water));
            }
        }
    }
    @Test public void provenNoEffectReturnsOnceAndRetryUsesNewTransferKey() throws Exception {
        try (FluidBuildFixture f = new FluidBuildFixture(1)) {
            f.outcome = () -> EffectOutcome.rejected(EffectOutcome.SideEffect.NOT_ENTERED);
            f.drive();
            assertEquals(1L, f.projection.getInventoryLedger().returnedTotal());
            TransferKey first = f.projection.getInventoryLedger().reclaims().get(0).key();
            f.restart(); f.drive();
            assertEquals(2L, f.projection.getInventoryLedger().returnedTotal());
            assertNotEquals(first, f.projection.getInventoryLedger().reclaims().get(1).key());
            assertEquals(1L, f.projection.getBuffer().amountOf(f.water));
            assertEquals(0L, f.projection.getBuffer().amountOf(f.bucket));
        }
    }
}
