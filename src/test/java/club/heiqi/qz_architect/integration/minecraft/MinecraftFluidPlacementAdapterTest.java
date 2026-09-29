package club.heiqi.qz_architect.integration.minecraft;

import static club.heiqi.qz_architect.integration.minecraft.FluidPlacementFixture.target;
import static club.heiqi.qz_architect.integration.minecraft.PlacementContainerTransactionTest.EMPTY_BUCKET;
import static club.heiqi.qz_architect.integration.minecraft.PlacementContainerTransactionTest.KEY;
import static club.heiqi.qz_architect.integration.minecraft.PlacementContainerTransactionTest.ONE_SOURCE;
import static club.heiqi.qz_architect.integration.minecraft.PlacementContainerTransactionTest.ORIGIN;
import static club.heiqi.qz_architect.integration.minecraft.PlacementContainerTransactionTest.WATER_BUCKET;
import static club.heiqi.qz_architect.integration.minecraft.PlacementContainerTransactionTest.projection;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.function.BooleanSupplier;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.fluid.FluidContainerTransaction;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.placement.EffectOutcome;
import club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget;
import club.heiqi.qz_architect.blueprint.placement.InventoryEffect;
import club.heiqi.qz_architect.blueprint.placement.ObservedWorldCell;
import club.heiqi.qz_architect.blueprint.placement.PlacementActionPlan;
import club.heiqi.qz_architect.blueprint.placement.PlacementVerification;
import club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedger;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.SettlementRecord;
import club.heiqi.qz_architect.blueprint.projection.SettlementState;
import club.heiqi.qz_architect.integration.minecraft.FluidPlacementFixture.CellWorld;
import club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaFluidContainerAdapter;

/**
 * 流体 APPLY：只在目标是可证明的源、世界尚未满足且容器供料可扣时才写源方块；写前推进并落盘 ATTEMPTING。
 * 确认效果只把合法返回物（空桶）入 B，证明无效果只退原供料一次，未知保持 SETTLING；
 * 失败不回滚世界，自然流走不退款。
 */
public class MinecraftFluidPlacementAdapterTest {

    private static final ObservedWorldCell CELL = new ObservedWorldCell(0, 64, 0);

    private static final class Scene implements AutoCloseable {
        final FluidPlacementFixture fixture = new FluidPlacementFixture();
        final CellWorld world = CellWorld.create();
        final MinecraftPlacementWorldBridge bridge = fixture.bridge(world);
        final Projection projection = projection();
        final PersistentInventoryLedger ledger = projection.getInventoryLedger();
        final FluidContainerTransaction transaction = PlacementContainerTransaction.freeze(
            new VanillaFluidContainerAdapter(), WATER_BUCKET, ONE_SOURCE, KEY, ORIGIN).value();
        int persisted;
        boolean persistable = true;
        SettlementState stateAtPersist;
        int writesAtPersist = -1;

        Scene() throws Exception {}

        InventoryEffect apply(EffectivePlacementTarget target) {
            BooleanSupplier writeAhead = () -> {
                persisted++;
                stateAtPersist = ledger.pendingSettlements(9L).get(0).state();
                writesAtPersist = world.writes;
                return persistable;
            };
            return new MinecraftFluidPlacementAdapter().applyFluid(ONE_SOURCE, transaction,
                new WorldWriteContext(bridge, CELL, target, ledger, writeAhead));
        }

        long amount(club.heiqi.qz_architect.blueprint.projection.MaterialIdentity identity) {
            return projection.getBuffer().amountOf(identity);
        }

        @Override public void close() throws Exception { fixture.close(); }
    }

    @Test
    public void aSourceIsWrittenOnlyAfterTheBucketIsChargedAndTheAttemptIsPersisted() throws Exception {
        try (Scene scene = new Scene()) {
            scene.projection.getBuffer().deposit(WATER_BUCKET, 2L);

            InventoryEffect effect = scene.apply(target("minecraft:water", 0));

            assertEquals(InventoryEffect.Disposition.CHARGED, effect.disposition());
            assertEquals(Collections.singletonMap(WATER_BUCKET, Long.valueOf(1L)), effect.confirmed());
            assertTrue(effect.provenNoEffect().isEmpty());
            assertFalse(effect.unknown());
            assertSame(scene.fixture.water, scene.world.getBlock(0, 64, 0));
            assertEquals(0, scene.world.getBlockMetadata(0, 64, 0));
            assertEquals("写前约定：ATTEMPTING 先落盘", 1, scene.persisted);
            assertEquals(SettlementState.ATTEMPTING, scene.stateAtPersist);
            assertEquals(0, scene.writesAtPersist);
            assertEquals(1L, scene.amount(WATER_BUCKET));
            assertEquals("效果已确认：只交付合法返回物", 1L, scene.amount(EMPTY_BUCKET));
            assertTrue(scene.projection.getSuppliedTotals().isEmpty());
            assertTrue(scene.ledger.pendingSettlements(9L).isEmpty());
        }
    }

    @Test
    public void aSatisfiedTargetCostsNothingAndReturnsNoBucket() throws Exception {
        try (Scene scene = new Scene()) {
            scene.projection.getBuffer().deposit(WATER_BUCKET, 1L);
            scene.world.put(0, 64, 0, scene.fixture.flowingWater, 0);

            InventoryEffect effect = scene.apply(target("minecraft:water", 0));

            assertEquals(InventoryEffect.Disposition.ALREADY_SATISFIED, effect.disposition());
            assertTrue(effect.confirmed().isEmpty());
            assertEquals(0, scene.world.writes);
            assertEquals(0, scene.persisted);
            assertEquals(1L, scene.amount(WATER_BUCKET));
            assertEquals(0L, scene.amount(EMPTY_BUCKET));
            assertTrue(scene.ledger.pendingSettlements(9L).isEmpty());
        }
    }

    @Test
    public void missingMaterialWaitsWithoutTouchingTheWorld() throws Exception {
        try (Scene scene = new Scene()) {
            InventoryEffect effect = scene.apply(target("minecraft:water", 0));

            assertEquals(InventoryEffect.Disposition.AWAITING_MATERIAL, effect.disposition());
            assertEquals(0, scene.world.writes);
            assertEquals(0, scene.persisted);
            assertTrue(scene.ledger.pendingSettlements(9L).isEmpty());
        }
    }

    @Test
    public void aNonSourceTargetIsExcludedAgainBeforeApply() throws Exception {
        try (Scene scene = new Scene()) {
            scene.projection.getBuffer().deposit(WATER_BUCKET, 1L);

            for (EffectivePlacementTarget excluded : new EffectivePlacementTarget[] {
                target("minecraft:flowing_water", 2), target("minecraft:water", 8), target("minecraft:stone", 0) }) {
                assertEquals(InventoryEffect.Disposition.NOT_APPLICABLE, scene.apply(excluded).disposition());
            }
            assertEquals(0, scene.world.writes);
            assertEquals(1L, scene.amount(WATER_BUCKET));
            assertTrue(scene.ledger.pendingSettlements(9L).isEmpty());
        }
    }

    @Test
    public void aWriteRefusedBeforeEnteringTheWorldReturnsTheOriginalSupplyOnce() throws Exception {
        try (Scene scene = new Scene()) {
            scene.projection.getBuffer().deposit(WATER_BUCKET, 1L);
            scene.fixture.placeOutcome = () -> EffectOutcome.rejected(EffectOutcome.SideEffect.NOT_ENTERED);

            InventoryEffect effect = scene.apply(target("minecraft:water", 0));

            assertEquals(InventoryEffect.Disposition.CHARGED, effect.disposition());
            assertEquals(Collections.singletonMap(WATER_BUCKET, Long.valueOf(1L)), effect.provenNoEffect());
            assertEquals(1L, scene.amount(WATER_BUCKET));
            assertEquals("没有效果就没有返回物", 0L, scene.amount(EMPTY_BUCKET));
            assertFalse(scene.ledger.creditReturns());
            assertEquals(1L, scene.amount(WATER_BUCKET));
        }
    }

    @Test
    public void anUnpersistedAttemptNeverReachesTheWorld() throws Exception {
        try (Scene scene = new Scene()) {
            scene.projection.getBuffer().deposit(WATER_BUCKET, 1L);
            scene.persistable = false;

            InventoryEffect effect = scene.apply(target("minecraft:water", 0));

            assertEquals(Collections.singletonMap(WATER_BUCKET, Long.valueOf(1L)), effect.provenNoEffect());
            assertEquals(0, scene.world.writes);
            assertEquals(1L, scene.amount(WATER_BUCKET));
            assertTrue("责任已终结，不留 ATTEMPTING 待重放", scene.ledger.pendingSettlements(9L).isEmpty());
        }
    }

    /** 写前落盘抛出链接错误或栈溢出同样证明世界未被触碰：退原供料一次，账本不停在 ATTEMPTING。 */
    @Test
    public void aWriteAheadErrorIsProvenNoEffect() throws Exception {
        for (Error thrown : new Error[] { new NoClassDefFoundError("存档类"), new StackOverflowError() }) {
            try (Scene scene = new Scene()) {
                scene.projection.getBuffer().deposit(WATER_BUCKET, 1L);

                InventoryEffect effect = new MinecraftFluidPlacementAdapter().applyFluid(ONE_SOURCE, scene.transaction,
                    new WorldWriteContext(scene.bridge, CELL, target("minecraft:water", 0), scene.ledger,
                        () -> { throw thrown; }));

                assertEquals(Collections.singletonMap(WATER_BUCKET, Long.valueOf(1L)), effect.provenNoEffect());
                assertEquals(0, scene.world.writes);
                assertEquals(1L, scene.amount(WATER_BUCKET));
                assertTrue(scene.ledger.pendingSettlements(9L).isEmpty());
            }
        }
    }

    /** 进入宿主后的非异常拒绝不能证明世界未变：保持 SETTLING，原因只记回执种类。 */
    @Test
    public void aRejectionThatMayHaveChangedTheWorldStaysUnknown() throws Exception {
        try (Scene scene = new Scene()) {
            scene.projection.getBuffer().deposit(WATER_BUCKET, 1L);
            scene.fixture.placeOutcome = () -> EffectOutcome.rejected(EffectOutcome.SideEffect.MAY_HAVE_CHANGED);

            InventoryEffect effect = scene.apply(target("minecraft:water", 0));

            assertTrue(effect.unknown());
            SettlementRecord pending = scene.ledger.pendingSettlements(9L).get(0);
            assertEquals(SettlementState.SETTLING, pending.state());
            assertEquals("world-write-rejected", pending.cause());
            assertEquals(0L, scene.amount(WATER_BUCKET));
            assertEquals(0L, scene.amount(EMPTY_BUCKET));
        }
    }

    /** B 中已有待入账返还时，本次返还推迟到结算重放，不重试也不丢弃。 */
    @Test
    public void aDeferredCreditStaysPendingForReplay() throws Exception {
        try (Scene scene = new Scene()) {
            scene.projection.getBuffer().deposit(WATER_BUCKET, 1L);
            scene.projection.getBuffer().deposit(EMPTY_BUCKET, Long.MAX_VALUE);

            InventoryEffect effect = scene.apply(target("minecraft:water", 0));

            assertEquals(Collections.singletonMap(WATER_BUCKET, Long.valueOf(1L)), effect.confirmed());
            assertSame(scene.fixture.water, scene.world.getBlock(0, 64, 0));
            assertEquals(Long.MAX_VALUE, scene.amount(EMPTY_BUCKET));
            assertEquals(1L, scene.ledger.pendingSettlements(9L).get(0).unclaimedLegalReturn());
        }
    }

    @Test
    public void aFailureAfterTheWriteKeepsTheSceneAndSettlesLater() throws Exception {
        try (Scene scene = new Scene()) {
            scene.projection.getBuffer().deposit(WATER_BUCKET, 1L);
            scene.world.failAfterWrite = true;

            InventoryEffect effect = scene.apply(target("minecraft:water", 0));

            assertTrue(effect.unknown());
            assertTrue(effect.confirmed().isEmpty());
            assertTrue(effect.provenNoEffect().isEmpty());
            assertSame("不回滚已写世界", scene.fixture.water, scene.world.getBlock(0, 64, 0));
            SettlementRecord pending = scene.ledger.pendingSettlements(9L).get(0);
            assertEquals(SettlementState.SETTLING, pending.state());
            assertFalse(pending.cause().isEmpty());
            assertEquals("未知不退款", 0L, scene.amount(WATER_BUCKET));
            assertEquals("未知也不交付返回物", 0L, scene.amount(EMPTY_BUCKET));
        }
    }

    @Test
    public void naturalFlowAwayIsReportedByVerifyButIsNeverARefund() throws Exception {
        try (Scene scene = new Scene()) {
            scene.projection.getBuffer().deposit(WATER_BUCKET, 1L);
            scene.apply(target("minecraft:water", 0));
            PlacementActionPlan.Builder builder = PlacementActionPlan.builder(1L);
            builder.put(0L, PlacementActionPlan.ActionKind.PLACE).bind(0L, CELL, target("minecraft:water", 0));
            PlacementActionPlan plan = builder.freeze();
            assertTrue(PlacementVerification.verify(plan, scene.bridge).isClean());

            scene.world.clear(0, 64, 0);

            assertFalse(PlacementVerification.verify(plan, scene.bridge).isClean());
            assertFalse(scene.ledger.creditReturns());
            assertEquals(0L, scene.amount(WATER_BUCKET));
            assertEquals(1L, scene.amount(EMPTY_BUCKET));
            assertTrue(scene.ledger.pendingSettlements(9L).isEmpty());
        }
    }

    @Test
    public void theTransactionMustBeFrozenForThisRequirement() throws Exception {
        try (Scene scene = new Scene()) {
            FluidRequirement other = new FluidRequirement(ContentId.parse("minecraft:water"), 2000L,
                ContentId.parse("qz_architect:fluid_units"));
            assertThrows(IllegalArgumentException.class, () -> new MinecraftFluidPlacementAdapter().applyFluid(other,
                scene.transaction, new WorldWriteContext(scene.bridge, CELL, target("minecraft:water", 0),
                    scene.ledger, () -> true)));
        }
    }
}
