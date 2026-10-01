package club.heiqi.qz_architect.integration.minecraft;

import static club.heiqi.qz_architect.integration.minecraft.FluidPlacementFixture.content;
import static club.heiqi.qz_architect.integration.minecraft.FluidPlacementFixture.target;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import net.minecraft.tileentity.TileEntity;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.adapter.BoundContribution;
import club.heiqi.qz_architect.blueprint.adapter.Capability;
import club.heiqi.qz_architect.blueprint.adapter.ContentSelection;
import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.adapter.ContributionRegistry;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.adapter.SchemaRange;
import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget;
import club.heiqi.qz_architect.blueprint.placement.ObservedWorldCell;
import club.heiqi.qz_architect.blueprint.placement.PlacementActionPlan;
import club.heiqi.qz_architect.blueprint.placement.PlacementActionPlan.ActionKind;
import club.heiqi.qz_architect.blueprint.placement.PlacementVerification;
import club.heiqi.qz_architect.blueprint.placement.TargetProbePort;
import club.heiqi.qz_architect.blueprint.placement.VerificationResult;
import club.heiqi.qz_architect.integration.minecraft.FluidPlacementFixture.CellWorld;
import club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaFluidSourceAdapter;

/**
 * 放置桥的单一匹配入口与瞬时 VERIFY：液体目标按可证明的源语义比较（流动水的 0 级也是水源），
 * 固体按方块、精确 metadata 与组件存在性比较；核对只是这一刻的观察，世界之后变化照实反映。
 */
public class PlacementWorldBridgeVerificationTest {

    private static final ObservedWorldCell A = new ObservedWorldCell(0, 64, 0);
    private static final ObservedWorldCell B = new ObservedWorldCell(1, 64, 0);

    @Test
    public void aLevelZeroFlowingBlockSatisfiesASourceTarget() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            CellWorld world = CellWorld.create();
            MinecraftPlacementWorldBridge bridge = fixture.bridge(world);
            EffectivePlacementTarget water = target("minecraft:water", 0);

            world.put(0, 64, 0, fixture.flowingWater, 0);
            assertTrue(bridge.matchesStateBeforeWrite(A, water));
            assertTrue(bridge.matches(A, water));
            world.put(0, 64, 0, fixture.water, 0);
            assertTrue(bridge.matches(A, water));
        }
    }

    @Test
    public void flowingFallingOrForeignBlocksNeverSatisfyASourceTarget() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            CellWorld world = CellWorld.create();
            MinecraftPlacementWorldBridge bridge = fixture.bridge(world);
            EffectivePlacementTarget water = target("minecraft:water", 0);

            assertFalse("空格不是水源", bridge.matchesStateBeforeWrite(A, water));
            for (int meta : new int[] { 1, 7, 8, 9 }) {
                world.put(0, 64, 0, fixture.water, meta);
                assertFalse("metadata " + meta, bridge.matchesStateBeforeWrite(A, water));
                assertFalse("metadata " + meta, bridge.matches(A, water));
            }
            world.put(0, 64, 0, fixture.stone, 0);
            assertFalse(bridge.matches(A, water));
        }
    }

    @Test
    public void aNonSourceTargetCannotBeMatchedAtAll() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            CellWorld world = CellWorld.create();
            MinecraftPlacementWorldBridge bridge = fixture.bridge(world);
            world.put(0, 64, 0, fixture.water, 3);

            // 流动目标在准备阶段就被排除；若仍被送来，比较拒绝执行而不是把它答成"已满足"。
            assertThrows(IllegalArgumentException.class,
                () -> bridge.matches(A, target("minecraft:flowing_water", 3)));
            assertNull(bridge.targetFluid(target("minecraft:stone", 0)));
            assertEquals(FluidSourceObservation.Kind.FLOWING,
                bridge.targetFluid(target("minecraft:flowing_water", 3)).kind());
        }
    }

    /** REMOVE 不经有效目标准备：旧蓝图里的流动/下落液体格按"忽略"跳过，不清理现场，也不让整份作业失败。 */
    @Test
    public void removalProbeTreatsANonSourceFluidTargetAsNeverMatched() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            CellWorld world = CellWorld.create();
            MinecraftPlacementWorldBridge bridge = fixture.bridge(world);
            world.put(0, 64, 0, fixture.water, 3);

            for (TargetProbePort.Comparison comparison : TargetProbePort.Comparison.values()) {
                assertFalse(comparison.name(),
                    bridge.probeTarget(0, 64, 0, content("minecraft:flowing_water", 3), comparison));
                assertFalse(comparison.name(), bridge.probeTarget(0, 64, 0, content("minecraft:water", 8), comparison));
            }
            world.put(0, 64, 0, fixture.water, 0);
            assertTrue("源目标照常按源语义比较",
                bridge.probeTarget(0, 64, 0, content("minecraft:water", 0), TargetProbePort.Comparison.EXACT_COMPONENT));
        }
    }

    /** 单个成员无法核对（目标不可比较、组件读取失败）只记为该成员不一致，不中断整段 VERIFY。 */
    @Test
    public void aMemberThatCannotBeObservedIsReportedAloneAsAMismatch() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            CellWorld world = CellWorld.create();
            MinecraftPlacementWorldBridge bridge = fixture.bridge(world);
            PlacementActionPlan.Builder builder = PlacementActionPlan.builder(2L);
            builder.put(0L, ActionKind.PLACE).bind(0L, A, target("minecraft:flowing_water", 3));
            builder.put(1L, ActionKind.PLACE).bind(1L, B, target("minecraft:stone", 0));
            PlacementActionPlan plan = builder.freeze();
            world.put(0, 64, 0, fixture.water, 3);
            world.put(1, 64, 0, fixture.stone, 0);

            VerificationResult result = PlacementVerification.verify(plan, bridge);

            assertEquals(Collections.singletonList(Long.valueOf(0L)), result.mismatchedIndices());
            assertEquals(1, result.matchedCount());
        }
    }

    @Test
    public void solidTargetsCompareExactMetadataAndComponentPresence() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            CellWorld world = CellWorld.create();
            MinecraftPlacementWorldBridge bridge = fixture.bridge(world);
            EffectivePlacementTarget stone = target("minecraft:stone", 0);

            world.put(0, 64, 0, fixture.stone, 3);
            assertFalse(bridge.matchesStateBeforeWrite(A, stone));
            world.put(0, 64, 0, fixture.stone, 0);
            assertTrue(bridge.matchesStateBeforeWrite(A, stone));
            assertTrue(bridge.matches(A, stone));
            world.tiles.put("0,64,0", new TileEntity());
            assertTrue("写前比较只看状态", bridge.matchesStateBeforeWrite(A, stone));
            assertFalse("宿主不应有组件的方块多出组件不算满足", bridge.matches(A, stone));
        }
    }

    @Test
    public void verificationIsAnInstantaneousObservationOfEveryBoundMember() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            CellWorld world = CellWorld.create();
            MinecraftPlacementWorldBridge bridge = fixture.bridge(world);
            PlacementActionPlan.Builder builder = PlacementActionPlan.builder(4L);
            builder.put(0L, ActionKind.PLACE).bind(0L, A, target("minecraft:water", 0));
            builder.put(1L, ActionKind.REMOVE_THEN_PLACE).bind(1L, B, target("minecraft:stone", 0));
            builder.put(2L, ActionKind.SKIP_MATCHED);
            builder.put(3L, ActionKind.REMOVE_MATCHED).bind(3L, new ObservedWorldCell(3, 64, 0), null);
            PlacementActionPlan plan = builder.freeze();
            world.put(0, 64, 0, fixture.water, 0);
            world.put(1, 64, 0, fixture.stone, 0);

            VerificationResult clean = PlacementVerification.verify(plan, bridge);
            assertTrue(clean.isClean());
            assertEquals(3, clean.matchedCount());

            // 自然流走：核对如实报告不一致，不承诺世界不变。
            world.clear(0, 64, 0);
            world.put(3, 64, 0, fixture.stone, 0);
            VerificationResult drifted = PlacementVerification.verify(plan, bridge);
            assertFalse(drifted.isClean());
            assertEquals(Arrays.asList(Long.valueOf(0L), Long.valueOf(3L)), drifted.mismatchedIndices());
            assertEquals(1, drifted.matchedCount());

            // 重新观察：目标重新出现即再次一致。
            world.put(0, 64, 0, fixture.flowingWater, 0);
            world.clear(3, 64, 0);
            assertTrue(PlacementVerification.verify(plan, bridge).isClean());
        }
    }

    @Test
    public void bindingsAreFrozenWithThePlanAndMustCoverEveryWrittenMember() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            MinecraftPlacementWorldBridge bridge = fixture.bridge(CellWorld.create());
            PlacementActionPlan.Builder builder = PlacementActionPlan.builder(3L);
            builder.put(0L, ActionKind.PLACE);
            builder.put(1L, ActionKind.SKIP_AIR);
            assertThrows("跳过的格没有可核对的目标", IllegalArgumentException.class,
                () -> builder.bind(1L, B, target("minecraft:stone", 0)));
            assertThrows("写入格必须带目标", IllegalArgumentException.class, () -> builder.bind(0L, A, null));
            assertThrows(IllegalStateException.class, () -> builder.bind(2L, A, target("minecraft:stone", 0)));
            PlacementActionPlan plan = builder.freeze();
            assertNull(plan.binding(0L));
            assertThrows(IllegalStateException.class, () -> PlacementVerification.verify(plan, bridge));
        }
    }

    @Test
    public void preparationExcludesNonSourceFluidTargetsBeforeApply() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            PlacementTargetResolver resolver = new PlacementTargetResolver(fixture.states(),
                new MinecraftTileEntityDataAdapter());
            for (PlacementModeAdapter mode : new PlacementModeAdapter[] {
                CreativeModeAdapter.INSTANCE, SurvivalModeAdapter.INSTANCE, AdventureModeAdapter.INSTANCE }) {
                assertEquals(ConversionResult.Kind.UNSUPPORTED,
                    resolver.prepare(content("minecraft:flowing_water", 2), mode).kind());
                assertEquals(ConversionResult.Kind.UNSUPPORTED,
                    resolver.prepare(content("minecraft:water", 8), mode).kind());
                assertEquals(ConversionResult.Kind.SUPPORTED,
                    resolver.prepare(content("minecraft:water", 0), mode).kind());
                assertEquals(ConversionResult.Kind.SUPPORTED,
                    resolver.prepare(content("minecraft:stone", 0), mode).kind());
            }
        }
    }

    @Test
    public void contentRulesInterpretFluidStateOnlyThroughTheSelectedFluidSource() throws Exception {
        try (FluidPlacementFixture fixture = new FluidPlacementFixture()) {
            ContentId water = ContentId.parse("minecraft:water");
            ContentId owner = ContentId.parse("fluid_test:rules");
            ContributionRegistry registry = new ContributionRegistry();
            TrustedComponentServices.register(registry);
            registry.register(owner, Collections.<Capability<?>>singletonList(MinecraftContentCapabilities.FLUID_SOURCE),
                () -> Collections.singletonList(new BoundContribution<>(new ContributionDescriptor<>(owner,
                    MinecraftContentCapabilities.FLUID_SOURCE, ContentSelection.indexed(Collections.singletonList(water)),
                    SchemaRange.exactly(MinecraftContentCapabilities.OBSERVATION), 0, "fluid",
                    ContributionDescriptor.ExecutionDomain.OWNER_THREAD),
                    (MinecraftContentCapabilities.FluidSource) observation -> new VanillaFluidSourceAdapter()
                        .observe(observation.state().getBlock(), observation.state().getMetadata()))));
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());

            assertTrue(rules.observeFluid(water, new ResolvedBlockState(fixture.water, 0)).isReliableSource());
            assertEquals(FluidSourceObservation.Kind.FALLING,
                rules.observeFluid(water, new ResolvedBlockState(fixture.water, 8)).kind());
            assertNull("固体没有流体语义", rules.observeFluid(water, new ResolvedBlockState(fixture.stone, 0)));
            assertNull("没有声明源判定能力的液体无法证明为源",
                rules.observeFluid(ContentId.parse("minecraft:flowing_water"),
                    new ResolvedBlockState(fixture.flowingWater, 0)));
        }
    }
}
