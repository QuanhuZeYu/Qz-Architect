package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.File;
import java.nio.file.Files;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprintTest;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.projection.BudgetIdentity;
import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.ProjectionCodec;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters;
import club.heiqi.qz_architect.integration.minecraft.gate.GateStateTestBridge;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;
import club.heiqi.qz_architect.blueprint.adapter.BoundContribution;
import club.heiqi.qz_architect.blueprint.adapter.ContentSelection;
import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.adapter.RuleSnapshot;
import club.heiqi.qz_architect.blueprint.adapter.SchemaRange;
import cpw.mods.fml.common.registry.FMLControlledNamespacedRegistry;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import sun.misc.Unsafe;

/** 独立预算的真实状态/成本扩展链回归；没有世界、玩家或 BUILD 执行器参与。 */
public class BudgetComputationTest {

    private static final String BLOCK_NAME = "budget_test:solid";
    private static final MaterialIdentity KEY = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("budget_test:item", 0, null);
    private ContentRulesTestSupport rulesScope;
    private Object savedBlocks;
    private Object savedItems;
    private GateStateTestBridge.Snapshot gates;
    private Item item;

    @Before
    public void isolateRegistries() throws Exception {
        savedBlocks = freshRegistry(Block.class, 4095, 0, (char) 1);
        savedItems = freshRegistry(Item.class, 31999, 4096, (char) 2);
        copyRegistry(savedBlocks, Block.blockRegistry);
        copyRegistry(savedItems, Item.itemRegistry);
        copyRegistry(Block.blockRegistry, freshRegistry(Block.class, 4095, 0, (char) 1));
        copyRegistry(Item.itemRegistry, freshRegistry(Item.class, 31999, 4096, (char) 2));
        rulesScope = new ContentRulesTestSupport();
        gates = GateStateTestBridge.snapshot();
        Field contributors = ContainerGateAdapters.class.getDeclaredField("CONTRIBUTORS");
        contributors.setAccessible(true);
        ((List<?>) contributors.get(null)).clear();
        ContainerGateAdapters.invalidate();
        Field unsafe = Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        Block block = (Block) ((Unsafe) unsafe.get(null)).allocateInstance(Block.class);
        addRaw(Block.blockRegistry, 1, BLOCK_NAME, block);
        item = new Item().setUnlocalizedName("budget_test:item");
        addRaw(Item.itemRegistry, 4096, "budget_test:item", item);
    }

    @After
    public void restoreRegistries() throws Exception {
        rulesScope.close();
        GateStateTestBridge.restore(gates);
        copyRegistry(Block.blockRegistry, savedBlocks);
        copyRegistry(Item.itemRegistry, savedItems);
    }

    @Test
    public void budgetSkipsIncompleteOrConflictingPairsBeforePricing() throws Exception {
        java.util.concurrent.atomic.AtomicInteger prices = new java.util.concurrent.atomic.AtomicInteger();
        pairRules(false, prices);
        rulesScope.publish();
        for (Blueprint source : new Blueprint[] { blueprint(pairState(0)), blueprint(pairState(0), pairState(0)) }) {
            Projection projection = projection(source);
            BudgetEnvironment environment = new BudgetEnvironment();
            begin(projection, environment, source.getHeader().getSizeX());
            BudgetComputation computation = computation(projection, source, environment);
            computation.step(PlacementJobTest.tickBudget());
            assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
            assertEquals(source.getHeader().getSizeX(), projection.getBudget().getScannedPrefix());
            assertTrue(projection.getManifest().isEmpty());
            assertEquals("伙伴未闭合不能调用成本能力", 0, prices.get());
        }
    }

    @Test
    public void cursorRejectsAContributorThatDoesNotTransformItsPairRelation() throws Exception {
        pairRules(true, new java.util.concurrent.atomic.AtomicInteger());
        rulesScope.publish();
        Blueprint source = blueprint(pairState(0), pairState(1));
        TransformedPlacementCursor cursor = new TransformedPlacementCursor(source, OrthogonalTransform.mirrorX(),
            new club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules(MinecraftContributions.snapshot()));
        assertFalse("变换成功还必须复核目标关系", cursor.get(0L).isSupported());
    }

    @Test
    public void budgetSkipsAContributorThatDoesNotTransformItsPairRelation() throws Exception {
        java.util.concurrent.atomic.AtomicInteger prices = new java.util.concurrent.atomic.AtomicInteger();
        pairRules(true, prices);
        rulesScope.publish();
        Blueprint source = blueprint(pairState(0), pairState(1));
        Projection projection = projection(source, OrthogonalTransform.mirrorX());
        BudgetEnvironment environment = new BudgetEnvironment();
        begin(projection, environment, 2L);
        computation(projection, source, environment).step(PlacementJobTest.tickBudget());
        assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
        assertEquals(2L, projection.getBudget().getScannedPrefix());
        assertTrue(projection.getManifest().isEmpty());
        assertEquals(0, prices.get());
    }

    @Test
    public void mirroredPairAcrossCellsConvergesOnTheIoDomainAndPricesOnlyTheAnchor() throws Exception {
        java.util.concurrent.atomic.AtomicInteger prices = new java.util.concurrent.atomic.AtomicInteger();
        pairRules(false, prices);
        rulesScope.publish();
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("budget_test:pair"), "pair", 32, 1, 1);
        Blueprint.Builder builder = Blueprint.builder(header);
        for (int cell = 0; cell < 2; cell++) {
            PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
            for (int i = 0; i < CubicCell.VOLUME; i++) ids.append(i == (cell == 0 ? 15 : 0) ? 1 : 0);
            builder.append(new CubicCell(new BlueprintState[] { BlueprintState.empty(), pairState(cell) }, ids.freeze()));
        }
        Blueprint source = builder.build();
        Projection projection = projection(source, OrthogonalTransform.mirrorX());
        BudgetEnvironment environment = new BudgetEnvironment();
        begin(projection, environment, 32L);
        IndexedBlueprint indexed = PlacementBlueprints.openBuild(projection.getQzbp(), BlueprintDecodePolicy.defaultPolicy());
        List<club.heiqi.qz_architect.blueprint.execution.SerialCellReadPort> pumped = new ArrayList<>();
        List<Integer> bounds = new ArrayList<>();
        BudgetComputation computation = new BudgetComputation(projection, indexed, environment.current().rules,
            environment, environment.current(), (port, maxReads) -> { pumped.add(port); bounds.add(maxReads); });
        try {
            computation.step(PlacementJobTest.tickBudget());
            assertEquals(0L, projection.getBudget().getScannedPrefix());
            for (int i = 0; i < 64 && projection.getBudget().getStatus() == BudgetStatus.PARTIAL; i++) {
                runPumpedReads(pumped, bounds);
                computation.step(PlacementJobTest.tickBudget());
            }
            runPumpedReads(pumped, bounds);
            assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
            assertEquals(32L, projection.getBudget().getScannedPrefix());
            assertEquals(2L, projection.getManifest().needOf(
                club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(KEY)));
            assertEquals("完整需求只在锚点计价", 1, prices.get());
        } finally {
            runPumpedReads(pumped, bounds);
            computation.cancel(); indexed.close();
        }
    }

    @Test
    public void eagerAndIndexedHaveTheSameEffectiveTargets() throws Exception {
        byte[] bytes = IndexedBlueprintTest.encodedCells(6, BLOCK_NAME);
        Blueprint eager = PlacementBlueprints.decode(bytes);
        try (IndexedBlueprint lazy = PlacementBlueprints.openBuild(bytes, BlueprintDecodePolicy.defaultPolicy())) {
            org.junit.Assert.assertThrows(IllegalStateException.class, () -> lazy.getCell(0));
            // 调用方修改原数组不能破坏已经交给来源的定义。
            java.util.Arrays.fill(bytes, (byte) 0);
            while (!lazy.isReady()) lazy.advance();
            long content = 0;
            for (OrthogonalTransform transform : new OrthogonalTransform[] {
                OrthogonalTransform.identity(), OrthogonalTransform.quarterTurnY(), OrthogonalTransform.mirrorX()
            }) {
                TransformedPlacementCursor expected = new TransformedPlacementCursor(eager, transform,
                    club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport.rules());
                TransformedPlacementCursor actual = new TransformedPlacementCursor(lazy, transform,
                    club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport.rules());
                for (long i = expected.getVolume() - 1; i >= 0; i--) {
                    PlacementSlot a = expected.get(i);
                    PlacementSlot z = actual.get(i);
                    assertEquals(a.isSupported(), z.isSupported());
                    if (a.isSupported()) {
                        assertEquals(a.getState(), z.getState());
                        assertEquals(a.getContent(), z.getContent());
                        if (!a.getState().isEmpty()) content++;
                    }
                }
            }
            assertTrue("确实比较了非空有效目标，不能只比较不支持/空气", content > 0);
        }
    }

    @Test
    public void indexedBudgetOwnsLeaseAndWaitsForValidationWithoutPublishingPrefix() throws Exception {
        price(false, null);
        Blueprint blueprint = blueprint(state(), state());
        Projection projection = projection(blueprint);
        rulesScope.publish();
        rulesScope.publish();
        BudgetEnvironment environment = new BudgetEnvironment();
        begin(projection, environment, 2L);
        club.heiqi.qz_architect.blueprint.io.IndexedBlueprint build =
            club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints.openBuild(projection.getQzbp(),
                club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy.defaultPolicy());
        BudgetComputation budget = new BudgetComputation(projection, build, environment.current().rules, environment, environment.current());
        try {
            assertFalse(build.isReady());
            build.close(); // BUILD先结束，预算自己的游标仍须可用。
            CellWorkBudget expired = new CellWorkBudget();
            expired.start(0L);
            assertFalse(budget.step(expired));
            assertEquals(0L, projection.getBudget().getScannedPrefix());
            assertEquals(BudgetStatus.PARTIAL, projection.getBudget().getStatus());
            // 验证完成后直接使用同一份剩余预算，不要求额外等待一个 tick。
            assertTrue(budget.step(PlacementJobTest.tickBudget()));
            assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
            assertEquals(2L, projection.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(KEY)));
            Field definition = BudgetComputation.class.getDeclaredField("definition");
            definition.setAccessible(true);
            org.junit.Assert.assertNull(definition.get(budget));
        } finally {
            budget.cancel();
            build.close();
        }
    }

    /**
     * 跨 cell 蓝图的预算是<b>能收敛</b>的（回归防线）。
     *
     * <p>线性格序 x→z→y 在 16³ 边界回绕，同一 cell 会被反复访问：32×1×2 的格序前 32 格属于 cell 0、
     * 后 32 格先回 cell 0 再进 cell 1。而受限预取只保证 <b>cell 单调消费</b>（{@code CellPrefetchFeed}
     * 淘汰更早的位且不补发），因此扫描必须按 cell 序推进。旧实现按格序问
     * {@code isCellReady(cellIndexOf(next))}，会在换行处等到一个已被淘汰的 cell 并永远停在 PARTIAL——
     * 该缺陷在此用例下可见：按格序的实现在第 32 格 break，此后每片都同样 break。</p>
     */
    @Test
    public void budgetAcrossCellsConvergesInsteadOfWaitingForeverOnAnEvictedCell() throws Exception {
        price(false, null);
        Blueprint blueprint = filledBlueprint(32, 1, 2, state());
        Projection projection = projection(blueprint);
        rulesScope.publish();
        BudgetEnvironment environment = new BudgetEnvironment();
        long volume = 32L * 1L * 2L;
        begin(projection, environment, volume);
        IndexedBlueprint build =
            club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints.openBuild(projection.getQzbp(),
                BlueprintDecodePolicy.defaultPolicy());
        BudgetComputation budget = new BudgetComputation(projection, build, environment.current().rules, environment, environment.current());
        try {
            long slices = 0L;
            while (projection.getBudget().getStatus() == BudgetStatus.PARTIAL && slices < 64L) {
                budget.step(PlacementJobTest.tickBudget());
                slices++;
            }
            assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
            assertEquals(volume, projection.getBudget().getScannedPrefix());
            assertEquals(volume,
                projection.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(KEY)));
        } finally {
            budget.cancel();
            build.close();
        }
    }

    /** 改变施工方向不改变预算身份和贡献，已算前缀可继续而不重复计价。 */
    @Test
    public void layerDirectionDoesNotInvalidateOrDuplicateBudgetContributions() throws Exception {
        price(false, BudgetComputationTest::slowCost);
        Blueprint blueprint = blueprint(state(), state());
        Projection projection = projection(blueprint);
        rulesScope.publish();
        BudgetEnvironment environment = new BudgetEnvironment();
        begin(projection, environment, 2L);
        BudgetComputation computation = computation(projection, blueprint, environment);
        assertTrue(computation.step(PlacementJobTest.tickBudget()));
        long generation = projection.getBudget().getGeneration();
        String identity = projection.getBudget().getIdentity();
        for (int axis = 0; axis < 3; axis++) {
            for (club.heiqi.qz_architect.blueprint.placement.LayerOrder.Direction direction
                : club.heiqi.qz_architect.blueprint.placement.LayerOrder.Direction.values()) {
                Projection moved = new Projection(projection.getId(), projection.getOwnerId(),
                    projection.getOwnerName(), projection.getDimension(), axis, 64, 0, projection.getTransform(),
                    new club.heiqi.qz_architect.blueprint.placement.LayerOrder(axis, direction),
                    projection.getMode(), projection.isForce(), projection.getQzbp(), projection.getCreatedAtMillis());
                BudgetEnvironment.Snapshot current = environment.current();
                assertEquals(identity, BudgetIdentity.create(moved.getQzbpDigest(), moved.getTransform(),
                    current.policy, current.fingerprint));
                assertEquals(generation, projection.getBudget().getGeneration());
                assertEquals(1L, projection.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(KEY)));
            }
        }
        assertTrue(computation.step(PlacementJobTest.tickBudget()));
        assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
        assertEquals(2L, projection.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(KEY)));
        assertEquals(generation, projection.getBudget().getGeneration());
    }

    @Test
    public void budgetAggregatesAllPriceItemsAndTheirQuantities() throws Exception {
        registerCost("multi-quantity", () -> (content, resolved) -> ConversionResult.supported(
            MaterialPrice.ofItems(java.util.Arrays.asList(
                club.heiqi.qz_architect.integration.minecraft.RequiredItemStack.ofItemTag(item, 0, 2, null),
                club.heiqi.qz_architect.integration.minecraft.RequiredItemStack.ofItemTag(item, 1, 3, null)))));
        Blueprint blueprint = blueprint(state(), state());
        Projection projection = projection(blueprint);
        rulesScope.publish();
        BudgetEnvironment environment = new BudgetEnvironment();
        begin(projection, environment, 2L);
        BudgetComputation computation = computation(projection, blueprint, environment);
        assertTrue(computation.step(PlacementJobTest.tickBudget()));
        assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
        for (int damage = 0; damage < 2; damage++) {
            club.heiqi.qz_architect.blueprint.projection.MaterialRequirement key =
                club.heiqi.qz_architect.integration.minecraft.RequiredItemStack.ofItemTag(item, damage, 1, null).requirement();
            assertEquals(Math.multiplyExact(2L, damage == 0 ? 2L : 3L), projection.getManifest().needOf(key));
        }
    }

    @Test
    public void boundedPrefixCheckpointResumesExactlyOnceAndKeepsTheBalance() throws Exception {
        price(false, BudgetComputationTest::slowCost);
        Blueprint blueprint = blueprint(state(), state());
        Projection projection = projection(blueprint);
        projection.getBuffer().deposit(KEY, 9L);
        rulesScope.publish();
        BudgetEnvironment environment = new BudgetEnvironment();
        begin(projection, environment, 2L);
        BudgetComputation first = computation(projection, blueprint, environment);
        CellWorkBudget expired = new CellWorkBudget();
        expired.start(0L);
        assertFalse("过期预算只让出，不能把零进展提交成失败", first.step(expired));
        assertEquals(BudgetStatus.PARTIAL, projection.getBudget().getStatus());
        assertEquals(0L, projection.getBudget().getScannedPrefix());
        assertTrue(projection.getManifest().isEmpty());
        assertTrue(first.step(PlacementJobTest.tickBudget()));
        assertEquals(BudgetStatus.PARTIAL, projection.getBudget().getStatus());
        assertEquals(1L, projection.getBudget().getScannedPrefix());
        assertEquals(1L, projection.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(KEY)));
        Projection restored = ProjectionCodec.decode(ProjectionCodec.encode(projection));
        BudgetComputation resumed = computation(restored, blueprint, environment);
        assertTrue(resumed.step(PlacementJobTest.tickBudget()));
        assertEquals(BudgetStatus.VALID, restored.getBudget().getStatus());
        assertEquals(2L, restored.getBudget().getScannedPrefix());
        assertEquals(2L, restored.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(KEY)));
        assertEquals(9L, restored.getBuffer().amountOf(KEY));
        assertFalse("完整后再次推进不重记贡献", resumed.step(PlacementJobTest.tickBudget()));
    }

    @Test
    public void unsupportedContentDoesNotBlockTheBudgetOfIndependentContent() throws Exception {
        price(false, BudgetComputationTest::slowCost);
        Blueprint broken = blueprint(state(), BlueprintState.content(LegacyBlockStateEncoding.SCHEMA, ContentId.parse("budget_test:unsupported"),
            new ContentId[0], new club.heiqi.qz_architect.blueprint.model.StateValue[0]));
        Projection projection = projection(broken);
        rulesScope.publish();
        BudgetEnvironment environment = new BudgetEnvironment();
        begin(projection, environment, 2L);
        BudgetComputation computation = computation(projection, broken, environment);
        computation.step(PlacementJobTest.tickBudget());
        computation.step(PlacementJobTest.tickBudget());
        assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
        assertEquals(2L, projection.getBudget().getScannedPrefix());
        assertEquals(1L, projection.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(KEY)));
        assertFalse(computation.step(PlacementJobTest.tickBudget()));
    }

    @Test
    public void aCostCallbackFailureAndOverflowKeepTheLastCommittedPrefix() throws Exception {
        boolean[] fail = { true };
        price(false, () -> { if (fail[0]) throw new IllegalArgumentException("broken cost"); });
        Blueprint blueprint = blueprint(state(), state());
        Projection projection = projection(blueprint);
        rulesScope.publish();
        BudgetEnvironment environment = new BudgetEnvironment();
        begin(projection, environment, 2L);
        assertTrue(computation(projection, blueprint, environment).step(PlacementJobTest.tickBudget()));
        assertEquals(BudgetStatus.FAILED, projection.getBudget().getStatus());
        assertEquals(0L, projection.getBudget().getScannedPrefix());
        assertTrue(projection.getManifest().isEmpty());
        // 用生产注册入口替换高优先级规则，给后续片制造 long 聚合溢出。
        fail[0] = false;
        MinecraftContributions.invalidate();
        long generation = projection.beginBudget("overflow", 2L);
        projection.advanceBudget(generation, 0L, 1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(Collections.singletonMap(KEY, Long.valueOf(Long.MAX_VALUE))));
        BudgetComputation overflow = computation(projection, blueprint, environment);
        overflow.step(PlacementJobTest.tickBudget());
        assertEquals(BudgetStatus.FAILED, projection.getBudget().getStatus());
        assertEquals(1L, projection.getBudget().getScannedPrefix());
        assertEquals(Long.MAX_VALUE, projection.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(KEY)));
    }

    @Test
    public void invalidTileEntityPayloadNeverReachesTheCostCallback() throws Exception {
        int[] calls = { 0 };
        price(false, () -> calls[0]++);
        Blueprint base = blueprint(state());
        CubicCell cell = base.getCell(0L);
        Blueprint invalid = Blueprint.builder(base.getHeader()).append(new CubicCell(cell.getPalette(),
            cell.getPaletteIds(), new int[] { 0 }, new club.heiqi.qz_architect.blueprint.model.ComponentData[][] { {
                new club.heiqi.qz_architect.blueprint.model.ComponentData(
                    club.heiqi.qz_architect.blueprint.model.ComponentData.BLOCK_ENTITY,
                    club.heiqi.qz_architect.blueprint.model.ComponentData.MINECRAFT_1_7_10_NBT, null,
                    new byte[] { 10, 0 }) } })).build();
        Projection projection = projection(invalid);
        rulesScope.publish();
        BudgetEnvironment environment = new BudgetEnvironment();
        begin(projection, environment, 1L);
        computation(projection, invalid, environment).step(PlacementJobTest.tickBudget());
        assertEquals(BudgetStatus.FAILED, projection.getBudget().getStatus());
        assertEquals(0L, projection.getBudget().getScannedPrefix());
        assertEquals("原始 NBT 在变换和成本解码前先过同源信任边界", 0, calls[0]);
    }

    @Test
    public void cancellationAndLateGenerationCannotPublish() throws Exception {
        BudgetComputation[] inCallback = new BudgetComputation[1];
        price(false, () -> inCallback[0].cancel());
        Blueprint blueprint = blueprint(state());
        Projection projection = projection(blueprint);
        rulesScope.publish();
        BudgetEnvironment environment = new BudgetEnvironment();
        begin(projection, environment, 1L);
        inCallback[0] = computation(projection, blueprint, environment);
        assertFalse(inCallback[0].step(PlacementJobTest.tickBudget()));
        assertEquals(0L, projection.getBudget().getScannedPrefix());
        assertTrue(projection.getManifest().isEmpty());
        BudgetComputation late = computation(projection, blueprint, environment);
        projection.beginBudget("replacement", 1L);
        assertFalse(late.step(PlacementJobTest.tickBudget()));
        assertEquals(0L, projection.getBudget().getScannedPrefix());
    }

    @Test
    public void unknownRulesReuseOnlyWithinSessionAndInvalidateOnRevision() throws Exception {
        price(false, null);
        rulesScope.publish();
        BudgetEnvironment environment = new BudgetEnvironment();
        BudgetEnvironment.Snapshot before = environment.current();
        assertSame("每次查询不重新哈希环境", before, environment.current());
        assertNotEquals("未签名成本不能跨会话伪造命中", before.fingerprint,
            new BudgetEnvironment().current().fingerprint);
        MinecraftContributions.invalidate();
        assertNotEquals("同一会话的 revision 变化也必须失效", before.fingerprint,
            environment.current().fingerprint);
        Blueprint blueprint = blueprint(state());
        Projection projection = projection(blueprint);
        begin(projection, environment, 1L);
        computation(projection, blueprint, environment).step(PlacementJobTest.tickBudget());
        long completedGeneration = projection.getBudget().getGeneration();
        File directory = Files.createTempDirectory("budget-unknown-restart").toFile();
        assertTrue(ProjectionStore.save(directory, projection));
        ServerProjectionRegistry registry = registry(directory);
        invoke(registry, "loadProjections", new Class<?>[0]);
        Projection loaded = projections(registry).get(Long.valueOf(1L));
        invoke(registry, "activateBudget", new Class<?>[] { Projection.class, club.heiqi.qz_architect.blueprint.model.CellSource.class }, loaded, blueprint);
        assertEquals(completedGeneration + 1L, loaded.getBudget().getGeneration());
        assertEquals(BudgetStatus.PARTIAL, loaded.getBudget().getStatus());
        assertTrue(loaded.getManifest().isEmpty());
        long resumedGeneration = loaded.getBudget().getGeneration();
        invoke(registry, "activateBudget", new Class<?>[] { Projection.class, club.heiqi.qz_architect.blueprint.model.CellSource.class }, loaded, blueprint);
        assertEquals("同会话再次主动检查不得反复重算", resumedGeneration, loaded.getBudget().getGeneration());
    }

    @Test
    public void trustedIdentityStillRequiresSemanticBudgetAfterRestore() throws Exception {
        // Forge 的 Loader 构造器硬转 LaunchClassLoader；Gradle JUnit 没有启动器，直接调用会
        // ClassCastException 并正确降级成不可证明环境。这里只补齐空模组平台事实，不伪造预算指纹。
        Field loaderInstance = cpw.mods.fml.common.Loader.class.getDeclaredField("instance");
        loaderInstance.setAccessible(true);
        Object previousLoader = loaderInstance.get(null);
        Field unsafe = Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        cpw.mods.fml.common.Loader emptyLoader = (cpw.mods.fml.common.Loader)
            ((Unsafe) unsafe.get(null)).allocateInstance(cpw.mods.fml.common.Loader.class);
        Field controller = cpw.mods.fml.common.Loader.class.getDeclaredField("modController");
        controller.setAccessible(true);
        controller.set(emptyLoader, new cpw.mods.fml.common.LoadController(emptyLoader));
        loaderInstance.set(null, emptyLoader);
        try {
            // 免材料来自有签名的明确策略；缺少物品形态本身不构成免费证据。
            price(true, null);
            Blueprint blueprint = blueprint(state());
            Projection projection = projection(blueprint);
            rulesScope.publish();
        BudgetEnvironment first = new BudgetEnvironment();
            begin(projection, first, 1L);
            assertTrue(computation(projection, blueprint, first).step(PlacementJobTest.tickBudget()));
            assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
            assertTrue(projection.getManifest().isEmpty());
            Projection restored = ProjectionCodec.decode(ProjectionCodec.encode(projection));
            BudgetEnvironment.Snapshot restarted = new BudgetEnvironment().current();
            assertEquals(restored.getBudget().getIdentity(), BudgetIdentity.create(restored.getQzbpDigest(),
                restored.getTransform(), restarted.policy, restarted.fingerprint));
            File directory = Files.createTempDirectory("budget-restart").toFile();
            assertTrue(ProjectionStore.save(directory, restored));
            ServerProjectionRegistry registry = registry(directory);
            invoke(registry, "loadProjections", new Class<?>[0]);
            Projection loaded = projections(registry).get(Long.valueOf(restored.getId()));
            long generation = loaded.getBudget().getGeneration();
            invoke(registry, "activateBudget", new Class<?>[] { Projection.class, club.heiqi.qz_architect.blueprint.model.CellSource.class }, loaded, null);
            // 旧正文不能区分明确免费与被忽略的纯流体；指纹可信也不能证明语义预算完整。
            assertEquals("恢复后重算缺失的语义正文", Math.addExact(generation, 1L), loaded.getBudget().getGeneration());
            assertFalse("建立独立扫描任务", budgets(registry).isEmpty());
            long rebuilt = loaded.getBudget().getGeneration();
            invoke(registry, "activateBudget", new Class<?>[] { Projection.class,
                club.heiqi.qz_architect.blueprint.model.CellSource.class }, loaded, null);
            assertEquals("同会话只重算一次", rebuilt, loaded.getBudget().getGeneration());
        } finally {
            loaderInstance.set(null, previousLoader);
        }
    }

    @Test
    public void independentCompletionPersistsWithoutAnyBuildAndWrongIdentityResetsThePrefix() throws Exception {
        price(false, null);
        Blueprint blueprint = blueprint(state(), state());
        Projection projection = projection(blueprint);
        projection.getBuffer().deposit(KEY, 9L);
        long previous = projection.beginBudget("old-definition", 2L);
        projection.advanceBudget(previous, 0L, 1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(Collections.singletonMap(KEY, Long.valueOf(80L))));
        rulesScope.publish();
        File directory = Files.createTempDirectory("budget-independent").toFile();
        ServerProjectionRegistry registry = registry(directory);
        projections(registry).put(Long.valueOf(projection.getId()), projection);
        invoke(registry, "activateBudget", new Class<?>[] { Projection.class, club.heiqi.qz_architect.blueprint.model.CellSource.class }, projection, blueprint);
        assertEquals(previous + 1L, projection.getBudget().getGeneration());
        assertEquals(0L, projection.getBudget().getScannedPrefix());
        assertTrue("错身份不能混入旧贡献", projection.getManifest().isEmpty());
        for (int tick = 0; tick < 8 && projection.getBudget().getStatus() == BudgetStatus.PARTIAL; tick++) {
            registry.onServerTick(new TickEvent.ServerTickEvent(TickEvent.Phase.START));
        }
        assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
        assertEquals(2L, projection.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(KEY)));
        assertEquals(9L, projection.getBuffer().amountOf(KEY));
        Projection saved = ProjectionStore.loadAll(directory).get(0);
        assertEquals("无 BUILD 终态也必须立即保存", BudgetStatus.VALID, saved.getBudget().getStatus());
        assertEquals(2L, saved.getManifest().needOf(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(KEY)));
    }

    @Test
    public void failedBindingCannotReplacePublishedRules() throws Exception {
        boolean[] reject = { false };
        registerCost("binding", () -> {
            if (reject[0]) throw new IllegalStateException("binding failed");
            return (content, resolved) -> ConversionResult.supported(MaterialPrice.free());
        });
        rulesScope.publish();
        RuleSnapshot published = MinecraftContributions.snapshot();
        reject[0] = true;
        org.junit.Assert.assertThrows(IllegalStateException.class, MinecraftContributions::invalidate);
        assertSame(published, MinecraftContributions.snapshot());
    }

    private static ServerProjectionRegistry registry(File directory) throws Exception {
        Constructor<ServerProjectionRegistry> constructor = ServerProjectionRegistry.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        ServerProjectionRegistry registry = constructor.newInstance();
        Field world = ServerProjectionRegistry.class.getDeclaredField("worldDirectory");
        world.setAccessible(true);
        world.set(registry, directory);
        return registry;
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, Projection> projections(ServerProjectionRegistry registry) throws Exception {
        Field field = ServerProjectionRegistry.class.getDeclaredField("projections");
        field.setAccessible(true);
        return (Map<Long, Projection>) field.get(registry);
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, BudgetComputation> budgets(ServerProjectionRegistry registry) throws Exception {
        Field field = ServerProjectionRegistry.class.getDeclaredField("budgets");
        field.setAccessible(true);
        return (Map<Long, BudgetComputation>) field.get(registry);
    }

    private static Object invoke(ServerProjectionRegistry registry, String name, Class<?>[] types, Object... args)
        throws Exception {
        Method method = ServerProjectionRegistry.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(registry, args);
    }

    private static void slowCost() {
        try {
            Thread.sleep(120L);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private void price(boolean free, Runnable callback) {
        registerCost("price:" + free, () -> {
            final Item boundItem = item;
            return (content, resolved) -> {
                if (callback != null) callback.run();
                return ConversionResult.supported(free ? MaterialPrice.free() : MaterialPrice.of(boundItem, 0));
            };
        });
    }

    private void registerCost(String signature, java.util.function.Supplier<MinecraftContentCapabilities.Cost> binder) {
        ContentId id = ContentId.parse("budget_test:cost");
        MinecraftContributions.register(id, MinecraftContentCapabilities.COST, () -> new BoundContribution<>(
            new ContributionDescriptor<>(id, MinecraftContentCapabilities.COST,
                ContentSelection.indexed(Collections.singletonList(ContentId.parse(BLOCK_NAME))),
                SchemaRange.exactly(LegacyBlockStateEncoding.SCHEMA), 10, signature,
                ContributionDescriptor.ExecutionDomain.OWNER_THREAD), binder.get()));
    }

    private void pairRules(boolean brokenTransform, java.util.concurrent.atomic.AtomicInteger prices) {
        club.heiqi.qz_architect.blueprint.adapter.ContentRelations relations = new club.heiqi.qz_architect.blueprint.adapter.ContentRelations() {
            public club.heiqi.qz_architect.blueprint.model.RelativeOffset partner(club.heiqi.qz_architect.blueprint.model.BlueprintContent content) {
                int value = pairMetadata(content);
                return new club.heiqi.qz_architect.blueprint.model.RelativeOffset((value == 0 || value == 3) ? 1 : -1, 0, 0);
            }
            public club.heiqi.qz_architect.blueprint.model.RelativeOffset groupPartner(club.heiqi.qz_architect.blueprint.model.BlueprintContent content) { return partner(content); }
            public boolean canonicalAnchor(club.heiqi.qz_architect.blueprint.model.BlueprintContent content) { return (pairMetadata(content) & 1) == 0; }
            public boolean compatible(club.heiqi.qz_architect.blueprint.model.BlueprintContent a, club.heiqi.qz_architect.blueprint.model.BlueprintContent b) {
                return !b.getState().isEmpty() && (pairMetadata(a) ^ pairMetadata(b)) == 1;
            }
        };
        pairCapability(MinecraftContentCapabilities.RELATIONS, relations);
        pairCapability(MinecraftContentCapabilities.TRANSFORM, (content, transform) -> {
            int value = pairMetadata(content);
            if (!brokenTransform && transform.equals(OrthogonalTransform.mirrorX())) value ^= 2;
            return ConversionResult.supported(new club.heiqi.qz_architect.blueprint.model.BlueprintContent(pairState(value), content.getComponents()));
        });
        registerCost("pair", () -> (content, resolved) -> {
            prices.incrementAndGet();
            return ConversionResult.supported(relations.canonicalAnchor(content)
                ? MaterialPrice.of(item, 0, 2, null) : MaterialPrice.free());
        });
    }

    private <T> void pairCapability(club.heiqi.qz_architect.blueprint.adapter.Capability<T> capability, T implementation) {
        ContentId id = ContentId.parse("budget_test:pair_" + capability.id().getPath());
        MinecraftContributions.register(id, capability, () -> new BoundContribution<>(new ContributionDescriptor<>(
            id, capability, ContentSelection.indexed(Collections.singletonList(ContentId.parse(BLOCK_NAME))),
            SchemaRange.exactly(LegacyBlockStateEncoding.SCHEMA), 10, "pair",
            ContributionDescriptor.ExecutionDomain.OWNER_THREAD), implementation));
    }

    private static int pairMetadata(club.heiqi.qz_architect.blueprint.model.BlueprintContent content) {
        BlueprintState state = content.getState();
        for (int i = 0; i < state.getPropertyCount(); i++) {
            if (state.getPropertyKey(i).equals(LegacyBlockStateEncoding.LEGACY_METADATA)) return state.getPropertyValue(i).getInteger();
        }
        throw new AssertionError("Missing pair metadata");
    }

    private static BlueprintState pairState(int metadata) { return LegacyBlockStateEncoding.opaque(ContentId.parse(BLOCK_NAME), metadata); }

    private static BlueprintState state() {
        return LegacyBlockStateEncoding.opaque(ContentId.parse(BLOCK_NAME), 0);
    }

    private static Blueprint blueprint(BlueprintState... states) {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("budget_test:blueprint"), "budget", states.length, 1, 1);
        List<BlueprintState> palette = new ArrayList<BlueprintState>();
        palette.add(BlueprintState.empty());
        for (BlueprintState state : states) {
            if (!palette.contains(state)) palette.add(state);
        }
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, palette.size());
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(index < states.length ? palette.indexOf(states[index]) : 0);
        }
        return Blueprint.builder(header).append(new CubicCell(palette.toArray(new BlueprintState[0]), ids.freeze())).build();
    }

    /**
     * 磁盘来源的索引读取必须挂到串行 IO 域（回归防线，设计 §6.5「文件读写／索引」）。
     *
     * <p>owner（服务端主线程）只做两件事：登记推进、排空回执。因此在本用例里「IO 域」由测试线程
     * 显式扮演——owner 的 step 跑完而 IO 域一次都没执行时，前缀必须仍是 0；若读取退回 owner 线程，
     * 这条断言立刻失败。</p>
     */
    @Test
    public void indexedBudgetReadsOnTheIoDomainAndTheOwnerOnlyConsumesReadyCells() throws Exception {
        price(false, null);
        Blueprint blueprint = filledBlueprint(32, 1, 2, state());
        Projection projection = projection(blueprint);
        rulesScope.publish();
        BudgetEnvironment environment = new BudgetEnvironment();
        long volume = 32L * 1L * 2L;
        begin(projection, environment, volume);
        IndexedBlueprint build =
            club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints.openBuild(projection.getQzbp(),
                BlueprintDecodePolicy.defaultPolicy());
        final List<club.heiqi.qz_architect.blueprint.execution.SerialCellReadPort> pumped =
            new ArrayList<club.heiqi.qz_architect.blueprint.execution.SerialCellReadPort>();
        final List<Integer> bounds = new ArrayList<Integer>();
        BudgetComputation budget = new BudgetComputation(projection, build, environment.current().rules, environment,
            environment.current(), (port, maxReads) -> {
                pumped.add(port);
                bounds.add(Integer.valueOf(maxReads));
            });
        try {
            budget.step(PlacementJobTest.tickBudget());
            assertFalse("owner 必须把读取交给执行域", pumped.isEmpty());
            assertEquals("IO 域尚未执行时 owner 不得有任何进度", 0L, projection.getBudget().getScannedPrefix());
            long slices = 0L;
            while (projection.getBudget().getStatus() == BudgetStatus.PARTIAL && slices < 64L) {
                runPumpedReads(pumped, bounds);
                budget.step(PlacementJobTest.tickBudget());
                slices++;
            }
            runPumpedReads(pumped, bounds);
            assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
            assertEquals(volume, projection.getBudget().getScannedPrefix());
        } finally {
            budget.cancel();
            build.close();
        }
    }

    /** 扮演 IO 域：按请求的每次上界执行受限推进（读完后归还推进权，owner 下一片可再请求）。 */
    private static void runPumpedReads(List<club.heiqi.qz_architect.blueprint.execution.SerialCellReadPort> pumped,
        List<Integer> bounds) {
        for (int index = 0; index < pumped.size(); index++) {
            pumped.get(index).advanceBounded(bounds.get(index).intValue());
        }
        pumped.clear();
        bounds.clear();
    }

    /**
     * 逐格填满的跨 cell 蓝图：cell 序与 header 一致，<b>padding 恒为空</b>（蓝图 AABB 外的格不得非空）。
     */
    private static Blueprint filledBlueprint(int sizeX, int sizeY, int sizeZ, BlueprintState fill) {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("budget_test:blueprint"), "budget", sizeX, sizeY, sizeZ);
        BlueprintState[] palette = new BlueprintState[] { BlueprintState.empty(), fill };
        Blueprint.Builder builder = Blueprint.builder(header);
        for (long ordinal = 0L; ordinal < header.getCellCount(); ordinal++) {
            long originX = header.getCellX(ordinal) * CubicCell.EDGE;
            long originY = header.getCellY(ordinal) * CubicCell.EDGE;
            long originZ = header.getCellZ(ordinal) * CubicCell.EDGE;
            int[] idsByIndex = new int[CubicCell.VOLUME];
            for (int localX = 0; localX < CubicCell.EDGE; localX++) {
                for (int localY = 0; localY < CubicCell.EDGE; localY++) {
                    for (int localZ = 0; localZ < CubicCell.EDGE; localZ++) {
                        boolean inside = originX + localX < sizeX
                            && originY + localY < sizeY
                            && originZ + localZ < sizeZ;
                        idsByIndex[CubicCell.localIndex(localX, localY, localZ)] = inside ? 1 : 0;
                    }
                }
            }
            PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, palette.length);
            for (int index = 0; index < CubicCell.VOLUME; index++) {
                ids.append(idsByIndex[index]);
            }
            builder.append(new CubicCell(palette, ids.freeze()));
        }
        return builder.build();
    }

    private static Projection projection(Blueprint blueprint) throws IOException {
        return projection(blueprint, OrthogonalTransform.identity());
    }

    private static Projection projection(Blueprint blueprint, OrthogonalTransform transform) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        QzbpCodec.write(blueprint, bytes);
        return new Projection(1L, "owner", "Owner", 0, 0, 64, 0, transform, null,
            PlacementMode.STRICT, false, bytes.toByteArray(), 0L);
    }

    private static void begin(Projection projection, BudgetEnvironment environment, long volume) {
        BudgetEnvironment.Snapshot snapshot = environment.current();
        projection.beginBudget(BudgetIdentity.create(projection.getQzbpDigest(), projection.getTransform(),
            snapshot.policy, snapshot.fingerprint), volume);
    }

    private static BudgetComputation computation(Projection projection, Blueprint blueprint, BudgetEnvironment environment) {
        return new BudgetComputation(projection, blueprint, environment.current().rules, environment, environment.current());
    }

    private static Object freshRegistry(Class<?> type, int maximum, int minimum, char discriminator) throws Exception {
        Constructor<?> constructor = FMLControlledNamespacedRegistry.class.getDeclaredConstructor(
            String.class, int.class, int.class, Class.class, char.class);
        constructor.setAccessible(true);
        return constructor.newInstance(null, maximum, minimum, type, discriminator);
    }

    private static void copyRegistry(Object target, Object source) throws Exception {
        Method method = FMLControlledNamespacedRegistry.class.getDeclaredMethod("set", FMLControlledNamespacedRegistry.class);
        method.setAccessible(true);
        method.invoke(target, source);
    }

    private static void addRaw(Object registry, int id, String name, Object value) throws Exception {
        Method method = FMLControlledNamespacedRegistry.class.getDeclaredMethod("addObjectRaw", int.class, String.class, Object.class);
        method.setAccessible(true);
        method.invoke(registry, id, name, value);
    }

    /** 只在测试中隔离全局贡献者；保留生产注册表对象，离开时恢复原始内容和冻结状态。 */
    static final class RegistrySnapshot {
        private final Object registry;
        private final Map<Field, Object> fields = new LinkedHashMap<Field, Object>();
        @SuppressWarnings({ "rawtypes", "unchecked" })
        RegistrySnapshot(Class<?> facade) throws Exception {
            Field field = facade.getDeclaredField("REGISTRY");
            field.setAccessible(true);
            registry = field.get(null);
            for (Field member : registry.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(member.getModifiers()) || "extensionPoint".equals(member.getName())) continue;
                member.setAccessible(true);
                Object value = member.get(registry);
                fields.put(member, value instanceof Map ? new LinkedHashMap((Map) value)
                    : value instanceof List ? new ArrayList((List) value) : value);
                if (Modifier.isFinal(member.getModifiers()) && value instanceof Map) ((Map) value).clear();
                else if (Modifier.isFinal(member.getModifiers()) && value instanceof List) ((List) value).clear();
                else if (member.getType() == boolean.class) member.setBoolean(registry, false);
                else if (member.getType() == long.class) member.setLong(registry, "fingerprintRevision".equals(member.getName()) ? -1L : 0L);
                else member.set(registry, null);
            }
        }
        @SuppressWarnings({ "rawtypes", "unchecked" })
        void restore() throws Exception {
            for (Map.Entry<Field, Object> entry : fields.entrySet()) {
                Field field = entry.getKey();
                Object value = field.get(registry);
                if (Modifier.isFinal(field.getModifiers()) && value instanceof Map) {
                    ((Map) value).clear(); ((Map) value).putAll((Map) entry.getValue());
                } else if (Modifier.isFinal(field.getModifiers()) && value instanceof List) {
                    ((List) value).clear(); ((List) value).addAll((List) entry.getValue());
                } else field.set(registry, entry.getValue());
            }
        }
    }
}
