package club.heiqi.qz_architect.server;

import static org.junit.Assert.*;
import org.junit.Test;
import club.heiqi.qz_architect.blueprint.capture.CaptureIgnoreReason;
import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor;
import club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaContentContributorTest;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.SettlementState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.server.PlacementJobTest.FluidBuildFixture;

/** 捕获免费写流体、先写后扣款、先写后落盘三种真实回归。 */
public class BuildPipelineTest {
    /** 同一份捕获事实穿过格式、目标和真实BUILD；不重复已有SETTLING/MOVE矩阵。 */
    @Test public void capturedSourceAndIgnoredFlowRoundTripIntoPaidBuildAndOneReturn() throws Exception {
        try (FluidBuildFixture f = new FluidBuildFixture(0)) {
            MinecraftContentRules rules =
                VanillaContentContributorTest.fluidRules(f.registry.water);
            f.world.setBlock(0, 64, 0, f.registry.water, 0, 0);
            BlueprintContent source = rules.capture(f.world, 0, 64, 0);
            f.world.setBlock(0, 64, 0, f.registry.water, 3, 0);
            BlueprintContent ignored = rules.capture(f.world, 0, 64, 0);
            assertTrue(source.isObserved());
            assertEquals(CaptureIgnoreReason.Kind.UNDETERMINED_FLUID,
                ignored.reason().kind());
            BlueprintHeader header =
                new BlueprintHeader(
                    ContentId.parse("test:fluid_pipeline"), "fluid", 2, 1, 1);
            DenseBlueprintCellSource cells =
                new DenseBlueprintCellSource(header,
                    (x, y, z) -> x == 0 ? source : ignored);
            Blueprint captured =
                Blueprint.builder(header).append(cells.getCell(0)).build();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            BlueprintDecodePolicy policy =
                BlueprintDecodePolicy.defaultPolicy();
            QzbpCodec.write(captured, bytes, policy);
            Blueprint decoded = QzbpCodec.read(
                new ByteArrayInputStream(bytes.toByteArray()), policy);
            assertEquals(captured, decoded);
            TransformedPlacementCursor cursor =
                new TransformedPlacementCursor(decoded,
                    OrthogonalTransform.identity(), rules);
            assertTrue(cursor.get(0).isSupported());
            assertFalse(cursor.get(1).isSupported());
            assertFalse("忽略不是空气，不得变成清理目标", cursor.isEmpty(1));
            f.clearWorld();
            f.supplyWater();
            f.job.releaseResources();
            f.restart(cursor, new PlacementItemCostResolver(rules));
            f.beforeWrite = () -> {
                assertEquals(SettlementState.ATTEMPTING,
                    f.disk().getInventoryLedger().pendingSettlements(f.projection.getId()).get(0).state());
            };
            f.drive();
            assertEquals(Status.SUCCESS, f.status());
            assertTrue(f.sourceEmpty());
            assertEquals(1, f.writes);
            assertEquals(Long.valueOf(1L), f.projection.getSuppliedTotals().get(f.water));
            assertEquals(1L, f.projection.getBuffer().amountOf(f.bucket));
            assertEquals(1L, f.projection.getInventoryLedger().deliveredTotal());
            assertTrue(f.projection.getInventoryLedger().pendingSettlements(f.projection.getId()).isEmpty());
            f.drive();
            assertEquals("重复驱动不得重复返回容器", 1L, f.projection.getBuffer().amountOf(f.bucket));
        }
    }

    /** D 是本轮需求，预检匹配不代表 APPLY 可以免除流体付款。 */
    @Test public void dynamicMatchedFluidDisappearingBeforeApplyRequiresPayment() throws Exception {
        java.lang.reflect.Field planning = club.heiqi.qz_architect.integration.ServerPlacementConfig.class
            .getDeclaredField("segmentActionPlanning");
        planning.setAccessible(true);
        Object previous = planning.get(null);
        planning.set(null, Integer.valueOf(0));
        try (FluidBuildFixture f = new FluidBuildFixture(0)) {
            f.setPresent();
            f.until(ServerProjectionRegistry.BuildJob.Stage.APPLY);
            f.clearWorld(); f.drive();
            assertEquals("动态匹配漂移后无容器不得免费写世界", 0, f.writes);
            assertEquals(Status.NOT_ENOUGH_ITEMS, f.status());
            assertEquals(0L, f.job.counters().getCharged());
            assertEquals(1L, f.readout().getMaterials().get(0).getRunMissing());
            f.supplyWater(); f.restart(); f.drive();
            assertEquals(Status.SUCCESS, f.status());
            assertTrue(f.sourceEmpty());
            assertEquals(1, f.writes);
            assertEquals(1L, f.projection.getBuffer().amountOf(f.bucket));
        } finally { planning.set(null, previous); }
    }

    @Test public void dynamicMatchedFluidDisappearingUsesDurableContainerPayment() throws Exception {
        java.lang.reflect.Field planning = club.heiqi.qz_architect.integration.ServerPlacementConfig.class
            .getDeclaredField("segmentActionPlanning");
        planning.setAccessible(true);
        Object previous = planning.get(null);
        planning.set(null, Integer.valueOf(0));
        try (FluidBuildFixture f = new FluidBuildFixture(1)) {
            f.setPresent(); f.until(ServerProjectionRegistry.BuildJob.Stage.APPLY);
            f.clearWorld();
            f.beforeWrite = () -> {
                assertEquals(0L, f.projection.getBuffer().amountOf(f.water));
                Projection disk = f.disk();
                assertNotNull(disk);
                assertEquals(SettlementState.ATTEMPTING,
                    disk.getInventoryLedger().pendingSettlements(disk.getId()).get(0).state());
            };
            f.drive();
            assertEquals(Status.SUCCESS, f.status());
            assertEquals(1, f.writes);
            assertEquals(1L, f.projection.getBuffer().amountOf(f.bucket));
            assertEquals(1L, f.projection.getInventoryLedger().deliveredTotal());
        } finally { planning.set(null, previous); }
    }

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
        java.lang.reflect.Field planning = club.heiqi.qz_architect.integration.ServerPlacementConfig.class
            .getDeclaredField("segmentActionPlanning");
        planning.setAccessible(true);
        Object previous = planning.get(null);
        try {
            for (int mode : new int[] { 0, 1 }) {
                planning.set(null, Integer.valueOf(mode));
                try (FluidBuildFixture f = new FluidBuildFixture(1)) {
                    f.setPresent(); f.drive();
                    assertEquals(Status.SUCCESS, f.status());
                    assertEquals(0, f.writes);
                    assertEquals(1L, f.projection.getBuffer().amountOf(f.water));
                    assertEquals(0L, f.projection.getBuffer().amountOf(f.bucket));
                    assertEquals(0L, f.projection.getInventoryLedger().deliveredTotal());
                }
            }
        } finally { planning.set(null, previous); }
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
