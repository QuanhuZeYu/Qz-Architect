package club.heiqi.qz_architect.server;

import static org.junit.Assert.*;
import java.util.Collections;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.placement.EffectOutcome;
import club.heiqi.qz_architect.blueprint.projection.InventoryRecovery;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.ProjectionCodec;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.projection.TransferKey;
import club.heiqi.qz_architect.server.PlacementJobTest.FluidBuildFixture;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.BuildJob.Stage;

public class BuildInterruptionRecoveryTest {
    @Test public void stoppingUnknownFluidKeepsDurableResponsibility() throws Exception {
        try (FluidBuildFixture f = new FluidBuildFixture(1)) {
            f.outcome = () -> EffectOutcome.rejected(EffectOutcome.SideEffect.MAY_HAVE_CHANGED);
            f.drive(); f.job.rollbackImmediatelyForServerStop();
            assertEquals(Stage.SETTLING, f.phase());
            assertFalse(f.job.converged());
            Projection disk = f.disk();
            assertNotNull(disk);
            InventoryRecovery.replay(disk, disk.getInventoryLedger().pendingSettlements(disk.getId()));
            assertEquals(1L, disk.getInventoryLedger().unknownTotal());
            assertEquals(0L, disk.getBuffer().amountOf(f.water));
            assertEquals(0L, disk.getBuffer().amountOf(f.bucket));
        }
    }
    // 仅验证账本 API 的可信证明消费；原版没有可供 UNKNOWN 使用的事后回执查询。
    @Test public void ledgerApiLateReturnDuringClosingPreservesRecipientAcrossCodecReplay() throws Exception {
        try (FluidBuildFixture f = new FluidBuildFixture(1)) {
            f.outcome = () -> EffectOutcome.rejected(EffectOutcome.SideEffect.MAY_HAVE_CHANGED);
            f.drive();
            Projection p = f.projection;
            assertTrue("前置：真实 BUILD 必须留下未知责任", p.getInventoryLedger().hasUnresolvedTransfers());
            p.setClosing("00000000-0000-0000-0000-0000000000aa", 9L, Collections.emptyMap());
            p.setState(ProjectionState.CLOSING);
            TransferKey key = p.getInventoryLedger().pendingSettlements(p.getId()).get(0).key();
            p.getInventoryLedger().resolveUnknownDelivered(key, 1L);
            p.getInventoryLedger().creditReturns();
            Projection restored = ProjectionCodec.decode(ProjectionCodec.encode(p));
            assertEquals(Long.valueOf(1L), restored.getClosingOpeningBalance().get(f.bucket));
            assertEquals(p.getClosingRecipient(), restored.getClosingRecipient());
            assertEquals(1L, restored.getBuffer().amountOf(f.bucket));
            assertFalse(restored.getInventoryLedger().creditReturns());
        }
    }
}
