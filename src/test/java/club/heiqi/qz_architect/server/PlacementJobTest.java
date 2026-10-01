package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.job.JobState;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.placement.EffectOutcome;
import club.heiqi.qz_architect.blueprint.placement.TargetProbePort;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementCursorSource;
import club.heiqi.qz_architect.blueprint.placement.PlacementGroupSource;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.ScopedPlacementCursor;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.BlockIdentityResolver;
import club.heiqi.qz_architect.integration.minecraft.CostSeamTestBridge;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.MinecraftPlacementWorldBridge;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.Escrow;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.InventoryVerdict;
import club.heiqi.qz_architect.integration.minecraft.RollbackNoticeStore;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapterFactory;
import club.heiqi.qz_architect.integration.minecraft.PlacementStateResolver;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.UnitChargeReceipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ExpectedActual;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.FirstFailure;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProgressStage;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWait;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.ProjectionJob;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.ProjectionSettled;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.MaterialEscrow;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.PersistSink;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.BuildJob;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.BuildJob.Stage;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.ItemInWorldManager;
import net.minecraft.server.management.PlayerManager;
import net.minecraft.server.management.ServerConfigurationManager;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.LongHashMap;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.EmptyChunk;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraft.world.storage.ISaveHandler;
import sun.misc.Unsafe;

/**
 * 以合成世界驱动真实放置作业，覆盖预检、扣料、分步写入、失败结算与终态通知。
 * 解析与成本策略由端口注入；真实注册表、原版TE回调与世界持久化仍需运行环境验证。
 */
public class PlacementJobTest {
    private club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport rulesScope;

    @org.junit.Before public void publishContentRules() throws Exception {
        rulesScope = new club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport();
        rulesScope.publish();
    }

    @org.junit.After public void restoreContentRules() {
        if (rulesScope != null) rulesScope.close();
    }

    /** 真实 BUILD 的 fluid-only 价格不能被空物品需求表抵销。 */
    @Test
    public void fluidOnlyBuildWithoutContainerMustNotWriteForFree() throws Exception {
        try (FluidBuildFixture f = new FluidBuildFixture(0)) {
            f.drive();
            assertTrue("没有流体容器时不得写世界", !f.hasWorld());
            assertEquals(Status.NOT_ENOUGH_ITEMS, f.status());
            assertEquals(0L, f.job.counters().getCharged());
            assertFalse(f.projection.getInventoryLedger().hasUnresolvedTransfers());
            assertEquals(1L, f.readout().getMaterials().get(0).getRunDemand());
            assertEquals(1L, f.readout().getMaterials().get(0).getRunMissing());
        }
    }

    @Test
    public void creativeBuildDoesNotRequireAConvertibleItem() throws Exception {
        ShellWorld world = world(0, new File("."));
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Projection projection = forcedProjection();
        jobCostResolver = CostSeamTestBridge.resolverWithLookup((block, metadata) -> {
            throw new AssertionError("创造 BUILD 不得计价");
        });
        BuildJob job = job(player, world, projection, new FakeCursor(1, 1, 1, true),
            content -> new ResolvedBlockState(SHELL_BLOCK, 0),
            club.heiqi.qz_architect.integration.minecraft.CreativeModeAdapter.INSTANCE);
        try {
            drive(job, 64);
            assertTrue(isDone(job));
            assertEquals(Status.SUCCESS, recorder.status);
            assertEquals(1L, job.counters().getPlaced());
            assertEquals(0L, job.counters().getCharged());
        } finally { job.releaseResources(); }
    }

    @Test
    public void workingSliceFreezesModeDecisionAndUnitPrice() throws Exception {
        ShellWorld world = world(0, new File("."));
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        int[] prices = { 0 };
        Item item = new Item().setUnlocalizedName("test:frozen_price");
        jobCostResolver = CostSeamTestBridge.resolverWithLookup((block, metadata) -> {
            prices[0]++;
            return item;
        });
        RecordingModeAdapter mode = new RecordingModeAdapter();
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(1, 1, 1, true),
            content -> new ResolvedBlockState(SHELL_BLOCK, 0), mode);
        try {
            drive(job, 64);
            assertEquals(Status.SUCCESS, recorder.status);
            assertEquals("匹配、预留和写入共用有效目标", 1, mode.restoreCalls);
            assertEquals("预留和首写使用同一价格", 1, prices[0]);
        } finally { job.releaseResources(); }
    }

    /** 缺列等待不能推进游标；恢复后必须检查原格，不匹配内容零写零供料。 */
    @Test
    public void removalRetriesUnloadedCellAndPreservesMismatchedWorld() throws Exception {
        ShellWorld world = world(0, new File("."));
        UnloadingProvider provider = new UnloadingProvider();
        provider.missing = true;
        setField(world, ShellWorld.class, "provider", provider.provider());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Projection projection = forcedProjection();
        Block other = shell(ShellBlock.class);
        world.blocks.put("0,64,0", other);
        int[] reads = { 0 };
        world.onBlockAccess = () -> {
            assertTrue("世界读取必须发生在区块可用后", provider.loadCalls > 0);
            reads[0]++;
        };
        ScopedPlacementCursor cursor = new ScopedPlacementCursor(new FakeCursor(1, 1, 1, true),
            PlacementScope.full(1, 1, 1));
        BuildJob job = new BuildJob(player, projection, world, cursor, RegionBounds.at(0, 64, 0, 1, 1, 1),
            new RunIdentity(1, projection.getId(), Operation.REMOVE.getCode(), 1L), OBSERVATIONS, FAKE_IDENTITY,
            content -> new ResolvedBlockState(SHELL_BLOCK, 0), new MinecraftTileEntityDataAdapter(),
            new RecordingModeAdapter(), jobCostResolver,
            (target, required) -> { throw new AssertionError("REMOVE 不得供料"); }, recorder, BuildJob.Purpose.REMOVE);
        try {
            drive(job, 64);
            assertTrue("移除作业必须收敛", isDone(job));
            assertTrue("缺列恢复后不得跳过原格", reads[0] > 0);
            assertSame(other, world.blocks.get("0,64,0"));
            assertTrue("不匹配内容零写入", world.writeOrder.isEmpty());
            assertEquals(Status.SUCCESS, recorder.status);
            assertEquals(RunPhase.DONE, recorder.phase);
            assertEquals(1, recorder.calls);
        } finally {
            job.releaseResources();
        }
    }

    /** 覆盖移除按成员推进；前一成员已清除后，后一成员拒绝不会恢复前一成员。 */
    @Test
    public void removalKeepsEarlierWorldChangesWhenLaterRemovalIsRejected() throws Exception {
        ShellWorld world = world(0, new File("."));
        world.allowAirRemoval = true;
        world.blocks.put("0,64,0", SHELL_BLOCK);
        world.blocks.put("1,64,0", SHELL_BLOCK);
        world.rejectedWriteAt = "1,64,0";
        MinecraftPlacementWorldBridge bridge = new MinecraftPlacementWorldBridge(world,
            content -> new ResolvedBlockState(SHELL_BLOCK, 0), new MinecraftTileEntityDataAdapter(), FAKE_IDENTITY);
        MinecraftPlacementWorldBridge.RemovalResult first = bridge.removeAndCollect(0, 64, 0);
        MinecraftPlacementWorldBridge.RemovalResult second = bridge.removeAndCollect(1, 64, 0);
        assertEquals(MinecraftPlacementWorldBridge.RemovalResult.Acceptance.REMOVED, first.acceptance());
        assertEquals(MinecraftPlacementWorldBridge.RemovalResult.Acceptance.REJECTED, second.acceptance());
        assertFalse("前一成员的已发生变化必须保留", world.blocks.containsKey("0,64,0"));
        assertFalse("拒绝写入已进入宿主后，实际清除结果必须保留", world.blocks.containsKey("1,64,0"));
    }

    /** 单成员移除成功后不携带任何原子回滚责任。 */
    @Test
    public void removalDoesNotCreateRollbackResponsibility() throws Exception {
        ShellWorld world = world(0, new File("."));
        world.allowAirRemoval = true;
        world.blocks.put("0,64,0", SHELL_BLOCK);
        MinecraftPlacementWorldBridge bridge = new MinecraftPlacementWorldBridge(world,
            content -> new ResolvedBlockState(SHELL_BLOCK, 0), new MinecraftTileEntityDataAdapter(), FAKE_IDENTITY);
        MinecraftPlacementWorldBridge.RemovalResult result = bridge.removeAndCollect(0, 64, 0);
        assertEquals(MinecraftPlacementWorldBridge.RemovalResult.Acceptance.REMOVED, result.acceptance());
        assertTrue("移除后当前位置应为空", world.blocks.isEmpty());
    }

    /** 精确匹配的 REMOVE 才能清理世界；清理计数独立于 BUILD 材料账。 */
    @Test
    public void removalClearsAnExactMatchWithoutChargingMaterials() throws Exception {
        ShellWorld world = world(0, new File("."));
        UnloadingProvider provider = new UnloadingProvider();
        setField(world, ShellWorld.class, "provider", provider.provider());
        world.blocks.put("0,64,0", SHELL_BLOCK);
        world.allowAirRemoval = true;
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Projection projection = forcedProjection();
        ScopedPlacementCursor cursor = new ScopedPlacementCursor(new FakeCursor(1, 1, 1, true),
            PlacementScope.full(1, 1, 1));
        BuildJob job = new BuildJob(player, projection, world, cursor, RegionBounds.at(0, 64, 0, 1, 1, 1),
            new RunIdentity(1, projection.getId(), Operation.REMOVE.getCode(), 2L), OBSERVATIONS, FAKE_IDENTITY,
            content -> new ResolvedBlockState(SHELL_BLOCK, 0), new MinecraftTileEntityDataAdapter(),
            new RecordingModeAdapter(), jobCostResolver,
            (target, required) -> { throw new AssertionError("REMOVE 不得供料"); }, recorder, BuildJob.Purpose.REMOVE);
        try {
            drive(job, 64);
            assertTrue("匹配方块必须被清理", world.blocks.isEmpty());
            assertEquals(Status.SUCCESS, recorder.status);
            assertEquals(RunPhase.DONE, recorder.phase);
            assertEquals(1L, recorder.placedBlocks);
            assertEquals(0L, job.counters().getCharged());
            assertEquals(0L, job.counters().getNetConsumed());
        } finally {
            job.releaseResources();
        }
    }

    /** 真实宿主写返回 false 或回调异常时，不能把已进入世界误报成未写；成功后禁止回读。 */
    @Test
    public void placementEffectsPreserveEntryAndOriginalFailureWithoutReadback() throws Exception {
        ShellWorld world = world(0, new File("."));
        BlueprintContent content = new FakeCursor(1, 1, 1, true).get(0).getContent();
        MinecraftPlacementWorldBridge bridge = new MinecraftPlacementWorldBridge(
            world, state -> new ResolvedBlockState(SHELL_BLOCK, 1), new MinecraftTileEntityDataAdapter(), FAKE_IDENTITY);
        world.forbidBlockRead = true;
        world.forbidMetadataRead = true;
        EffectOutcome accepted = bridge.installState(0, 64, 0, content);
        assertEquals(EffectOutcome.Acceptance.ACCEPTED, accepted.acceptance());
        assertEquals(EffectOutcome.SideEffect.MAY_HAVE_CHANGED, accepted.sideEffect());
        world.rejectedWriteAt = "1,64,0";
        EffectOutcome rejected = bridge.installState(1, 64, 0, content);
        assertEquals(EffectOutcome.Acceptance.REJECTED, rejected.acceptance());
        assertEquals(EffectOutcome.SideEffect.MAY_HAVE_CHANGED, rejected.sideEffect());
        assertSame(SHELL_BLOCK, world.blocks.get("1,64,0"));
        RuntimeException failure = new IllegalStateException("宿主回调失败");
        world.afterWrite = () -> { throw failure; };
        EffectOutcome failed = bridge.installState(2, 64, 0, content);
        assertSame(failure, failed.cause());
        assertEquals(EffectOutcome.SideEffect.MAY_HAVE_CHANGED, failed.sideEffect());
        assertSame(SHELL_BLOCK, world.blocks.get("2,64,0"));
        world.afterWrite = null;
        world.forbidMetadataRead = false;
        world.afterMetadataWrite = () -> { throw new AssertionError("同值不得调用 setter"); };
        EffectOutcome unchanged = bridge.restoreProperties(0, 64, 0, content);
        assertEquals(EffectOutcome.Acceptance.NO_CHANGE, unchanged.acceptance());
        assertEquals(EffectOutcome.SideEffect.NOT_ENTERED, unchanged.sideEffect());

        java.io.IOException resolutionFailure = new java.io.IOException("目标无法解析");
        MinecraftPlacementWorldBridge broken = new MinecraftPlacementWorldBridge(
            world, state -> { throw resolutionFailure; }, new MinecraftTileEntityDataAdapter(), FAKE_IDENTITY);
        EffectOutcome notEntered = broken.installState(3, 64, 0, content);
        assertSame(resolutionFailure, notEntered.cause());
        assertEquals(EffectOutcome.SideEffect.NOT_ENTERED, notEntered.sideEffect());
        assertFalse(world.blocks.containsKey("3,64,0"));
    }

    @Test
    public void omittedComponentPresenceFollowsTheHostBlockInsteadOfTheEmptyPayload() throws Exception {
        ShellWorld world = world(0, new File("."));
        ShellBlock container = shell(ShellBlock.class); container.hasTile = true;
        ResolvedBlockState target = new ResolvedBlockState(container, 0);
        BlueprintContent content = new FakeCursor(1, 1, 1, true).get(0).getContent();
        MinecraftPlacementWorldBridge bridge = new MinecraftPlacementWorldBridge(
            world, state -> target, new MinecraftTileEntityDataAdapter(), FAKE_IDENTITY);
        world.blocks.put("0,64,0", container);
        assertFalse("缺少宿主应有的实体必须不匹配", bridge.probeTarget(0, 64, 0, content, TargetProbePort.Comparison.HOST_COMPONENT_PRESENCE));
        world.tileEntity = new TileEntity();
        assertTrue("省略 payload 仍应接受默认实体", bridge.probeTarget(0, 64, 0, content, TargetProbePort.Comparison.HOST_COMPONENT_PRESENCE));
        assertFalse(bridge.probeTarget(0, 64, 0, content, TargetProbePort.Comparison.COMPONENT_PRESENCE));
        container.hasTile = false;
        assertFalse("不带实体的宿主不能接受多余实体", bridge.probeTarget(0, 64, 0, content, TargetProbePort.Comparison.HOST_COMPONENT_PRESENCE));
        world.tileEntity = null;
        assertTrue(bridge.probeTarget(0, 64, 0, content, TargetProbePort.Comparison.HOST_COMPONENT_PRESENCE));
    }

    /** 搬迁逐格比较不能扩大活世界读取范围，所有组件比较分支都应短路。 */
    @Test
    public void placementWorldBridgeShortCircuitsUnreadWorldFields() throws Exception {
        ShellWorld world = world(0, new File("."));
        ResolvedBlockState target = new ResolvedBlockState(SHELL_BLOCK, 1);
        MinecraftPlacementWorldBridge bridge = new MinecraftPlacementWorldBridge(
            world, state -> target, new MinecraftTileEntityDataAdapter(), FAKE_IDENTITY);
        Block other = shell(ShellBlock.class);
        world.tileEntityReadFailure = new AssertionError("状态不匹配时不得读取 TE");
        for (TargetProbePort.Comparison comparison : new TargetProbePort.Comparison[] {
            TargetProbePort.Comparison.EXACT_COMPONENT, TargetProbePort.Comparison.COMPONENT_PRESENCE,
            TargetProbePort.Comparison.HOST_COMPONENT_PRESENCE }) {
            world.blocks.put("0,64,0", other);
            world.forbidMetadataRead = true;
            bridge.clearObservation();
            assertFalse(bridge.probeTarget(0, 64, 0, new FakeCursor(1, 1, 1, true).get(0).getContent(),
                comparison));
            assertSame(other, bridge.observedBlock());
            assertFalse("短路时不得声称已经读取 metadata", bridge.observedMetadataKnown());

            world.blocks.put("0,64,0", SHELL_BLOCK);
            world.forbidMetadataRead = false;
            world.metadata.put("0,64,0", Integer.valueOf(0));
            bridge.clearObservation();
            assertFalse(bridge.probeTarget(0, 64, 0, new FakeCursor(1, 1, 1, true).get(0).getContent(),
                comparison));
            assertSame(SHELL_BLOCK, bridge.observedBlock());
            assertTrue(bridge.observedMetadataKnown());
            assertEquals(0, bridge.observedMetadata());
        }
    }

    /** 收尾清空只丢弃观察，不得重新读世界，也不能让下一格继承上一格的 metadata。 */
    @Test
    public void placementWorldBridgeClearsObservationWithoutReadingWorld() throws Exception {
        ShellWorld world = world(0, new File("."));
        ResolvedBlockState target = new ResolvedBlockState(SHELL_BLOCK, 1);
        MinecraftPlacementWorldBridge bridge = new MinecraftPlacementWorldBridge(
            world, state -> target, new MinecraftTileEntityDataAdapter(), FAKE_IDENTITY);
        world.blocks.put("0,64,0", SHELL_BLOCK);
        world.metadata.put("0,64,0", Integer.valueOf(1));
        assertTrue(bridge.probeTarget(0, 64, 0, new FakeCursor(1, 1, 1, true).get(0).getContent(),
            TargetProbePort.Comparison.EXACT_COMPONENT));
        assertSame(SHELL_BLOCK, bridge.observedBlock());
        assertTrue(bridge.observedMetadataKnown());
        assertEquals(1, bridge.observedMetadata());

        world.forbidBlockRead = true;
        world.forbidMetadataRead = true;
        world.tileEntityReadFailure = new AssertionError("清空观察不得读取 TE");
        bridge.clearObservation();
        assertNull(bridge.observedBlock());
        assertFalse(bridge.observedMetadataKnown());

        world.forbidBlockRead = false;
        Block other = shell(ShellBlock.class);
        world.blocks.put("1,64,0", other);
        assertFalse(bridge.probeTarget(1, 64, 0, new FakeCursor(1, 1, 1, true).get(0).getContent(),
            TargetProbePort.Comparison.EXACT_COMPONENT));
        assertSame(other, bridge.observedBlock());
        assertFalse("下一格未读 metadata，上一格的值不能作为已知事实", bridge.observedMetadataKnown());
    }

    @Test
    public void indexedDefinitionRejectsTailAndCumulativeLimitBeforeAnyWorldWrite() throws Exception {
        byte[] valid = club.heiqi.qz_architect.blueprint.io.IndexedBlueprintTest.encodedCells(3);
        for (int variant = 0; variant < 3; variant++) {
            byte[] input = variant == 0 ? java.util.Arrays.copyOf(valid, valid.length + 1)
                : variant == 1 ? java.util.Arrays.copyOf(valid, valid.length - 1) : valid;
            club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy policy = variant == 2
                ? club.heiqi.qz_architect.blueprint.io.IndexedBlueprintTest.policy(2, Long.MAX_VALUE, Long.MAX_VALUE)
                : club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy.defaultPolicy();
            ShellWorld world = world(0, Files.createTempDirectory("indexed-job-test").toFile());
            ShellPlayer player = player(server("tester"), world, "tester", 0);
            Projection projection = blueprintProjection(input);
            club.heiqi.qz_architect.blueprint.io.IndexedBlueprint definition =
                club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints.openBuild(input, policy);
            TransformedPlacementCursor transformed = new TransformedPlacementCursor(definition,
                projection.getTransform(), club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport.rules());
            ScopedPlacementCursor cursor = new ScopedPlacementCursor(transformed,
                PlacementScope.full(48, 1, 1), transformed);
            RecordingModeAdapter mode = new RecordingModeAdapter();
            BuildJob job = new BuildJob(player, projection, world, cursor, RegionBounds.at(0, 64, 0, 48, 1, 1),
                runIdentity(projection), OBSERVATIONS, FAKE_IDENTITY, state -> new ResolvedBlockState(SHELL_BLOCK, 0),
                new MinecraftTileEntityDataAdapter(), mode, jobCostResolver, escrowPort(player, mode), recorder,
                BuildJob.Purpose.BUILD, definition);
            try {
                CellWorkBudget expired = new CellWorkBudget();
                expired.start(0L);
                job.step(expired);
                assertEquals(Stage.DEFINITION, jobState(job).phase());
                assertFalse(definition.isReady());
                drive(job, 32);
                assertTrue(isDone(job));
                assertEquals(variant == 2 ? Status.BLUEPRINT_TOO_LARGE : Status.BLUEPRINT_INVALID, recorder.status);
                assertEquals(RunPhase.FAILED, recorder.phase);
                assertTrue(world.blocks.isEmpty());
                assertEquals(0, mode.escrowCalls);
                assertEquals(0L, job.counters().getCharged());
                assertThrows(IllegalStateException.class, () -> definition.getCell(0));
            } finally {
                job.releaseResources();
            }
        }
    }

    private static final Unsafe U = unsafe();

    /** 账本用的方块身份替身（纯 JVM 里没有方块注册表；生产实现仍走注册表，见端口 javadoc）。 */
    private static final BlockIdentityResolver FAKE_IDENTITY = new FakeBlockIdentity();
    /**
     * 观测序号来源。
     *
     * <p>生产侧由注册表持有；用例里多个作业共用一份即可——序号只需要单调递增，
     * 它回答的是"这次读数比上次新"，不要求全局唯一。</p>
     */
    private static final ServerProjectionRegistry.ObservationClock OBSERVATIONS =
        new ServerProjectionRegistry.ObservationClock();

    /**
     * 终态记录器：接在作业的终态回报端口上，每个用例一份。
     *
     * <p>为什么要有它：终态码此前只出现在发往玩家的那一帧里，而纯 JVM 没有网络通道——仓内因此只能读
     * 「回滚前的失败码」{@code failureStatus}，当前实际首失败码 这条分支怎么改都没反应。
     * 端口化之后，这里读到的就是生产路径上真实回报的那一份 {@link Result}。</p>
     */
    private final Recorder recorder = new Recorder();
    /** 作业用的计价器；用例可换成「每个方块都有物品形态」的版本（纯 JVM 里生产版对一切都是免费）。 */
    private PlacementItemCostResolver jobCostResolver = CostSeamTestBridge.resolverWithItem(null);

    /** 空世界里的方块替身：只为让「解析结果」非空，不参与任何注册表查询。 */
    private static final Block SHELL_BLOCK = shellBlock();
    private static final Block OTHER_BLOCK = shellBlock();

    private static Block shellBlock() {
        try {
            return shell(ShellBlock.class);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    /** 全空气蓝图必须如实结束为无可放置内容，并且不写世界、不记账。 */
    @Test
    public void nothingPlaceableEndsWithoutWritingOrRollback() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Projection target = blueprintProjection(allAirBlueprint(16));
        BuildJob job = job(player, world, target, state -> new ResolvedBlockState(SHELL_BLOCK, 0));

        for (int tick = 0; tick < 256 && !isDone(job); tick++) {
            job.step(PlacementJobTest.tickBudget());
        }

        assertTrue("作业必须在 64 tick 内终结", isDone(job));
        // Q1：没有可放置内容是一次**成功的空操作**（DONE），不再降级为失败
        assertEquals("没有可放置内容必须如实成码", Status.NOTHING_PLACEABLE, recorder.status);
        assertEquals("空操作以 DONE 收口", JobState.Lifecycle.SUCCEEDED, lifecycleStage(job));
        // 用例名与 javadoc 声称「不写世界、不消费」，这里补上对应断言（第 47 路审查 F6：此前叙事大于断言）
        assertEquals("没有可放置内容时不得写世界", 0, world.blocks.size());
        assertEquals("没有可放置内容时不得扣料", 0L,
            job.counters().getCharged());
        assertTrue("没有可放置内容时不得预留", target.getBuffer().isEmpty());
        job.releaseResources();
    }

    /**
     * <b>建造进度必须写回投影</b>（第 53 路审查 I2 的定点防线）。
     *
     * <p>进度有两条通道：realtime 帧（可丢、要新鲜度）与投影表里的 done/total（视图同步的内容）。
     * 只发帧不写回的话，视图里的进度永远是 0——玩家重登或任何一次视图刷新后，面板显示 0/0。</p>
     */
    @Test
    public void progressIsWrittenBackToTheProjection() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Projection target = forcedProjection();
        BuildJob job = job(player, world, target, new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));

        // 每 tick 只推一格：让进度在作业未结束时就真的写回投影（终态那一步 publishProgress 会跳过）
        world.onBlockAccess = expireBudgetOnAccess(job);
        for (int tick = 0; tick < 256 && !isDone(job); tick++) {
            job.step(PlacementJobTest.tickBudget());
            if (isDone(job)) {
                break;
            }
            // 判据取"总量被写回 + 已完成格数与段边界累计一致"，不取"done > 0"：
            // 段未 RELEASE 时 releasedSlots 本来就是 0——用 done > 0 会把"段边界"误判成"没写回"
            assertEquals("进度必须写回投影：总量 = 作用域体积", 8L, target.getTotal());
            assertEquals("写回的已完成格数必须与执行器同一时刻的段边界累计一致",
                ((Number) readField(job, "releasedSlots")).longValue(), target.getDone());
        }
        job.releaseResources();
    }

    /**
     * <b>材料在预检末尾托管一次、在提交点从容器扣光</b>——这是容器接管材料流后的完整材料账。
     *
     * <p>做法：注入记录型模式适配器替身（生产实现按 GameType 选创造/生存/冒险），推着强制放置走完
     * 写入 → 校验 → 通知。删掉托管调用会看到 0 次托管；删掉收口扣减会看到容器里材料留着没动。</p>
     *
     * <p><b>为什么要手工注入一条需求</b>：纯 JVM 里没有可用的物品注册表，替身方块解析不出物品形态，
     * 需求恒为空——容器恒空的链路上"收口扣减"是零覆盖。注入一条真实需求后，托管与扣减都必须真的发生。</p>
     */
    @Test
    public void successPathEscrowsMaterialThenConsumesItAtCommit() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        Projection projection = forcedProjection();
        Item item = new Item().setUnlocalizedName("test:escrow");
        // 需求必须由真实聚合产生（八格各一份）：扣减现在按「APPLY 实际动手的格」结算，
        // 手动塞进 requiredItems 的假需求不会再被扣——测试必须走真实链路才说明问题。
        jobCostResolver = CostSeamTestBridge.resolverWithItem(item);

        BuildJob job = job(player, world, projection, new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0), adapter);
        drive(job, 256);

        assertEquals("必须成功收口", Status.SUCCESS, recorder.status);
        assertEquals("统一终态相位", RunPhase.DONE, recorder.phase);
        assertEquals("两层分别按当前片差额托管", 2, adapter.escrowCalls);
        assertEquals("最后一层需求为四格，前层已安装", 4L, adapter.lastRequestedTotal);
        assertEquals("每个安装单元在首个世界 API 前消费：八格各扣一件", 8L,
            job.counters().getCharged());
        assertTrue("成功路径容器必须扣空", projection.getBuffer().isEmpty());
        assertTrue("BUILD 不再写预算；独立预算任务负责完整性和保存", projection.getManifest().isEmpty());
        jobCostResolver = CostSeamTestBridge.resolverWithItem(null);
        job.releaseResources();
    }

    /**
     * <b>已经与蓝图一致的格子不再计费</b>（蓝图 §1.2：填充建造对已建造的块是「按蓝图新增」）。
     *
     * <p>独立审查实测：建造成功 → 再编辑 → 再次填充，玩家会为同一份结构付两次材料，而世界里一个
     * 新方块都没多。判据与 snapshot() 统计 changedBlocks 用的那条一致（matchesDesired，精确比对 TE）。</p>
     *
     * <p>做法：把作用域里的两格预置成「已经与蓝图一致」，再用「每个方块都有物品形态」的计价器驱动
     * PREFLIGHT——需求只该覆盖剩下六格。</p>
     */
    @Test
    public void slotsAlreadyMatchingTheBlueprintAreNotCharged() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        Projection projection = forcedProjection();
        Item item = new Item().setUnlocalizedName("test:costed");
        jobCostResolver = CostSeamTestBridge.resolverWithItem(item);
        world.blocks.put("0,64,0", SHELL_BLOCK);
        world.blocks.put("1,64,0", SHELL_BLOCK);

        BuildJob job = job(player, world, projection, new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0), adapter);
        drive(job, 256);

        assertEquals("八格里有两格已经建好：只该为其余六格真实扣料", 6L,
            job.counters().getCharged());
        jobCostResolver = CostSeamTestBridge.resolverWithItem(null);
        job.releaseResources();
    }

    /**
     * <b>非强制模式下，已经与蓝图一致的格不再被当成冲突</b>（用户 2026-09-20 裁定）。
     *
     * <p>旧顺序先对所有 non-force 非空气报 CONFLICT，于是「已经建好一部分」的投影再次填充时，会在
     * 第一个已建成的格上被自己的成果挡住——补建（重试补齐）永远走不到。修正后先判「这一格是不是已经
     * 达成目标」：达成即跳过；整份投影都达成时收口为「无事可做的成功」，而不是失败。</p>
     *
     * <p>变异实测：把判定顺序改回去（冲突检查在前），本条会看到 CONFLICT。</p>
     */
    @Test
    public void nonForcedRebuildSkipsAlreadyMatchingSlotsInsteadOfConflicting() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        Projection projection = projection(13L, false, allAirBlueprintQuietly(16));
        // 唯一要放置的那格（作用域 index 0 -> 世界 (0,64,0)）已经是目标状态
        world.blocks.put("0,64,0", SHELL_BLOCK);

        BuildJob job = job(player, world, projection, new FakeCursor(2, 2, 2, true),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0), adapter);
        drive(job, 256);

        assertEquals("世界已达成蓝图：这是一次无事可做的成功，不是 NOTHING_PLACEABLE",
            Status.SUCCESS, recorder.status);
        assertEquals("零写入：预置的那格必须原样留着", 1, world.blocks.size());
        job.releaseResources();
    }

    /** 默认新增策略下，已有不匹配方块只跳过当前格，后续目标仍继续建造。 */
    @Test
    public void nonForcedBuildSkipsOccupiedMismatchAndContinues() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        Set<Long> content = new HashSet<Long>();
        content.add(Long.valueOf(0L));
        content.add(Long.valueOf(1L));
        Projection projection = projection(15L, false, allAirBlueprintQuietly(16));
        world.blocks.put("0,64,0", OTHER_BLOCK);

        BuildJob job = job(player, world, projection, new FakeCursor(2, 1, 1, content),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0), adapter);
        drive(job, 256);

        assertEquals("已有不匹配块只应跳过，不应让作业冲突失败", Status.SUCCESS, recorder.status);
        assertEquals("后续空位仍必须完成建造", SHELL_BLOCK, world.blocks.get("1,64,0"));
        assertEquals("已有不匹配块必须保留", OTHER_BLOCK, world.blocks.get("0,64,0"));
        assertEquals("动作账必须记录一个占用跳过", 1L, job.actionCounters().getSkippedOccupied());
        assertEquals("动作账必须记录一个普通放置", 1L, job.actionCounters().getPlaced());
        job.releaseResources();
    }

    /**
     * <b>收口扣减必须先全量预检：容器不足时一件都不扣</b>。
     *
     * <p>半扣的账既对不上整份需求，也说不清玩家还剩多少——而失败路径的语义是"材料留在容器里"。
     * 变异实测：删掉预检后逐条扣减会先把第一条扣掉，本条会看到容器从 1 变成 0。</p>
     *
     * <p>做法：让托管替身只把每个身份的一件记进容器（模拟"容器与需求不一致"），于是收口预检必然失败。</p>
     */
    @Test
    public void commitWithdrawalNeverHalfChargesTheContainer() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        Item item = new Item().setUnlocalizedName("test:escrow");
        RequiredItemStack held = RequiredItemStack.of(item, 0, null);
        MaterialIdentity heldKey = MaterialIdentities.requirementOf(held).sample();
        // 真实聚合出八份同身份需求，而替身每身份最多只记 3 份进容器 —— 收口预检必然失败
        jobCostResolver = CostSeamTestBridge.resolverWithItem(item);
        adapter.bufferCap = 3L;
        Projection projection = forcedProjection();

        BuildJob job = job(player, world, projection, new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0), adapter);
        drive(job, 256);

        // 逐单元原子：PREFLIGHT 段末按本段需求 reserve，容器只有 3 件时整段预留不成立
        assertEquals("段预留不足必须如实成码", Status.NOT_ENOUGH_ITEMS, recorder.status);
        assertEquals("预留失败时一件都不能扣（半扣的账对不上任何东西）", 0L,
            job.counters().getCharged());
        assertEquals("容器里那 3 件必须原样留着",
            3L, projection.getBuffer().amountOf(heldKey));
        jobCostResolver = CostSeamTestBridge.resolverWithItem(null);
        job.releaseResources();
    }

    /**
     * <b>来源搬运不成立时容器不得留下半份</b>（H6 降级后仍保留的"来源搬运 undo"口径）。
     *
     * <p>来源不足且实际转入为空时，不产生 S/B 信用；对照充足回执必须经统一提交进入容器。
     * P4 的部分转入与保存失败撤回另有来源/平台回归，本条保留零转入时不造账的防线。</p>
     */
    @Test
    public void anEmptySourceShortageDoesNotCreditTheProjection() {
        Projection projection = forcedProjection();
        MaterialRequirements required = new MaterialRequirements();
        RequiredItemStack escrowed = RequiredItemStack.of(
            new Item().setUnlocalizedName("test:escrow"), 0, null);
        required.add(escrowed);
        RecordingModeAdapter adapter = new RecordingModeAdapter();

        // 玩家参数传 null：替身不碰物品栏（真实搬运由 PlacementInventoryLogicTest 覆盖）
        Status failed = ServerProjectionRegistry.escrowForSegment(
            projection,
            required,
            (escrowPlayer, escrowRequired) -> new Escrow(
                InventoryVerdict.shortage("no source material"), Collections.<MaterialIdentity, Long>emptyMap(), () -> { }),
            null, target -> true, () -> true);

        assertEquals(Status.NOT_ENOUGH_ITEMS, failed);
        assertTrue("来源不成立时容器必须保持调用前状态", projection.getBuffer().isEmpty());

        // 对照：来源充足时必须真的搬运进容器，否则"不变"这条断言可能只是因为压根没跑
        Status accepted = ServerProjectionRegistry.escrowForSegment(
            projection,
            required,
            (escrowPlayer, escrowRequired) ->
                adapter.escrowMaterials(escrowPlayer,escrowRequired),
            null, target -> true, () -> true);

        assertNull("来源充足必须放行", accepted);
        assertEquals("段差额必须搬进容器",
            1L, projection.getBuffer().amountOf(MaterialIdentities.requirementOf(escrowed).sample()));
    }

    /** 来源部分可得是真实供入；保存失败必须撤回 S/B 和来源，下一次仍按完整缺口重读。 */
    @Test
    public void partialSupplyRollsBackOnSaveFailureAndCommitsExactlyOnce() {
        Projection projection = forcedProjection();
        RequiredItemStack item = RequiredItemStack.of(new Item().setUnlocalizedName("test:partial"), 0, null);
        MaterialIdentity key = MaterialIdentities.requirementOf(item).sample();
        MaterialRequirements required = new MaterialRequirements();
        required.add(item);
        required.add(item);
        int[] source = { 1 };
        ServerProjectionRegistry.MaterialProvider provider = (player, missing) -> {
            assertEquals(Long.valueOf(2L), missing.get(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(key)));
            source[0]--;
            return new Escrow(InventoryVerdict.shortage("partial"), Collections.singletonMap(key, Long.valueOf(1L)),
                () -> source[0]++);
        };
        assertEquals(Status.SERVER_STORAGE_UNAVAILABLE, ServerProjectionRegistry.escrowForSegment(
            projection, required, provider, null, target -> false, () -> true));
        assertEquals(1, source[0]);
        assertTrue(projection.getBuffer().isEmpty());
        assertTrue(projection.getSuppliedTotals().isEmpty());
        assertEquals(Status.NOT_ENOUGH_ITEMS, ServerProjectionRegistry.escrowForSegment(
            projection, required, provider, null, target -> true, () -> true));
        assertEquals(0, source[0]);
        assertEquals(1L, projection.getBuffer().amountOf(key));
        assertEquals(Long.valueOf(1L), projection.getSuppliedTotals().get(key));
    }

    /**
     * <b>首写前收费，写后失败退回该单元费用</b>：托管与收费已经发生，失败只冲正材料账，
     * 不恢复世界。未开工的预留在全部未决单元结算后释放，不额外调用来源补料。
     */
    @Test
    public void failedPlacementKeepsTheEscrowedMaterialInTheContainer() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        // 必须由setter明确拒绝；返回成功但未保留目标已不再属于放置失败。
        world.rejectedWriteAt = "0,64,0";
        world.ignoreWrites = true;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        Projection projection = forcedProjection();
        Item item = new Item().setUnlocalizedName("test:escrow");
        RequiredItemStack escrowed = RequiredItemStack.of(item, 0, null);
        jobCostResolver = CostSeamTestBridge.resolverWithItem(item);

        BuildJob job = job(player, world, projection, new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0), adapter);
        drive(job, 256);
        jobCostResolver = CostSeamTestBridge.resolverWithItem(null);

        assertEquals("失败必须如实成码", Status.PLACEMENT_FAILED, recorder.status);
        assertEquals("保留现场：失败以 PARTIAL_ERROR 收口，不做回滚", RunPhase.PARTIAL_ERROR, recorder.phase);
        assertEquals("托管发生在写入之前，因此失败路径上它已经发生过一次", 1, adapter.escrowCalls);
        assertEquals("首格确实在世界调用前扣过一件", 1L, job.counters().getCharged());
        assertEquals("失败单元退回本次实际扣款", 1L, job.counters().getRefunded());
        assertEquals("失败冲正同步归零净消费", 0L, job.counters().getNetConsumed());
        assertEquals("退款不再谎报耗损", 0L, job.counters().getLost());
        assertEquals("首层失败退款与未开工预留全部回到容器，后层未供料",
            4L, projection.getBuffer().amountOf(MaterialIdentities.requirementOf(escrowed).sample()));
        job.releaseResources();
    }

    /**
     * <b>停机路径必须保留现场、落结果告知并释放作业</b>（2B：BUILD 一律不回滚）。
     *
     * <p>做法：把在途作业挂到在途执行器表上（字段注入），再调真实停服入口 {@code onServerStopping()}：
     * 它执行同步停机处置 → {@code RollbackNoticeStore.append} → 释放预留与执行器。断言世界里的已写入格
     * <b>仍在</b>、告知是「中断未回滚」而不是「已回滚」、作业被释放。</p>
     */
    @Test
    public void serverStopRollsBackPersistsANoticeAndReleasesTheJob() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        // 每 tick 只推一格，让作业停在"写了若干格但未收口"的在途态（停机路径的真实前置）
        world.onBlockAccess = expireBudgetOnAccess(job);
        for (int tick = 0; tick < 64 && !isDone(job) && world.blocks.isEmpty(); tick++) {
            job.step(PlacementJobTest.tickBudget());
        }
        assertFalse("前置：作业必须仍在途且已写过世界", world.blocks.isEmpty());
        int writtenAtStop = world.blocks.size();

        ServerProjectionRegistry manager = ServerProjectionRegistry.getInstance();
        // 投影模型是在途执行器的表（投影 id -> 执行器）；jobs 是 final 字段，读引用后 put。
        Map<Long, ProjectionJob> jobs = jobsOf(manager);
        jobs.put(Long.valueOf(job.requestId()), job);
        try {
            manager.onServerStopping();
            // 断言必须在 try 内：finally 会清表，放在它之后就恒真了（第 50 路审查 O-1）
            assertTrue("停机后必须释放执行器", jobs.isEmpty());
        } finally {
            jobs.clear();
        }
        // 2B：BUILD 停机**保留现场、不回滚**
        assertEquals("停机不得回滚已写入的现场", writtenAtStop, world.blocks.size());
        List<RollbackNotice> notices = RollbackNoticeStore.read(dir);
        assertEquals("停机路径必须留下一条作业结果告知", 1, notices.size());
        RollbackNotice notice = notices.get(0);
        assertEquals("BUILD 停机是「中断未回滚」，不是「回滚完成」",
            RollbackNotice.Kind.INTERRUPTED_NOT_ROLLED_BACK, notice.getKind());
        assertTrue(notice.isInterruptedNotRolledBack());
        assertEquals("restoredBlocks 携带的是已确认装入并保留的格数",
            ((Number) readField(job, "placedBlocks")).longValue(), notice.getRestoredBlocks());
        assertEquals("告知必须记在发起玩家名下", "tester", notice.getPlayerName());
        job.releaseResources();
    }

    /**
     * <b>BUILD 的停机兜底不得谎报回滚</b>（第 48 路审查 I2 的 2B 形态）。
     *
     * <p>旧实现用"回滚兜底留痕 + 裸 incomplete 布尔"表达未知状态；2B 的 BUILD 停机不回滚，因此
     * {@code incompleteRollbackNotice()} 必须<b>显式返回 null</b>——绝不把"状态未知"当成"回滚不完整"，
     * 也绝不谎称"已回滚"。真实的停机告知由 {@code rollbackImmediatelyForServerStop()} 以
     * 「中断未回滚」形状给出。判据从"兜底必须产出留痕"改为"兜底绝不产出二义回滚结论，且中断事实另路可靠"。</p>
     */
    @Test
    public void serverStopFallbackStillProducesAnIncompleteNotice() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        world.onBlockAccess = expireBudgetOnAccess(job);
        for (int tick = 0; tick < 64 && !isDone(job) && world.blocks.isEmpty(); tick++) {
            job.step(PlacementJobTest.tickBudget());
        }
        assertFalse("前置：作业必须真的写过世界", world.blocks.isEmpty());

        assertNull("BUILD 的兜底留痕必须显式为空（不产生回滚告知）", job.incompleteRollbackNotice());
        assertNull("兜底方法在 BUILD 上同样为空",
            ServerProjectionRegistry.incompleteStopNotice(job, new IllegalStateException("停机回滚抛出")));

        RollbackNotice notice = job.rollbackImmediatelyForServerStop();
        assertNotNull("写过世界的 BUILD 停机必须给出告知", notice);
        assertEquals(RollbackNotice.Kind.INTERRUPTED_NOT_ROLLED_BACK, notice.getKind());
        assertEquals("告知必须记在发起玩家名下", "tester", notice.getPlayerName());
        assertEquals("告知必须带上作用域坐标", 0, notice.getMinX());
        job.releaseResources();
    }

    /**
     * <b>停机入口必须真的把 BUILD 的结果告知落盘</b>（第 49 路审查 I-1 的 2B 形态）。
     *
     * <p>将真实在途作业挂到执行器表，断言停机完成结算与资源释放、保留世界现场，
     * 并落下「中断未回滚」告知。不可把唯一状态聚合反射置空：那会制造生产构造不可能产生的对象，
     * 无法检验任何合法迁移。异常留痕分支由独立 ProjectionJob 失败用例覆盖。</p>
     */
    @Test
    public void serverStopSettlesRealJobAndPersistsInterruptionNotice() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        world.onBlockAccess = expireBudgetOnAccess(job);
        for (int tick = 0; tick < 64 && !isDone(job) && world.blocks.isEmpty(); tick++) {
            job.step(PlacementJobTest.tickBudget());
        }
        assertFalse("前置：作业必须真的写过世界", world.blocks.isEmpty());
        int writtenAtStop = world.blocks.size();

        ServerProjectionRegistry manager = ServerProjectionRegistry.getInstance();
        Map<Long, ProjectionJob> jobs = jobsOf(manager);
        jobs.put(Long.valueOf(job.requestId()), job);
        try {
            manager.onServerStopping();
            // 断言必须在 try 内：finally 会清表，放在它之后就恒真了（第 50 路审查 O-1）
            assertTrue("停机后必须释放执行器", jobs.isEmpty());
        } finally {
            jobs.clear();
        }

        assertEquals("停机不得回滚已写入的现场", writtenAtStop, world.blocks.size());
        List<RollbackNotice> notices = RollbackNoticeStore.read(dir);
        assertEquals("停机入口必须真的产出并落盘一条告知", 1, notices.size());
        assertEquals("BUILD 入口落下的是「中断未回滚」",
            RollbackNotice.Kind.INTERRUPTED_NOT_ROLLED_BACK, notices.get(0).getKind());
        job.releaseResources();
    }

    /** 读注册表的在途执行器表（final 字段，读引用后由调用方 put/clear）。 */
    @SuppressWarnings("unchecked")
    private static Map<Long, ProjectionJob> jobsOf(ServerProjectionRegistry manager) throws Exception {
        Field field = ServerProjectionRegistry.class.getDeclaredField("jobs");
        field.setAccessible(true);
        return (Map<Long, ProjectionJob>) field.get(manager);
    }

    /** 读作业的统一生命周期阶段（接线的可观测结果）。 */
    private static JobState.Lifecycle lifecycleStage(BuildJob job) throws Exception {
        return jobState(job).lifecycle();
    }

    private static JobState<?> jobState(BuildJob job) throws Exception {
        Object lifecycle = readField(job, "lifecycle");
        return (JobState<?>) lifecycle.getClass().getMethod("state").invoke(lifecycle);
    }

    /**
     * 空气蓝图遇到非空气世界时没有可建单元，必须以 NOTHING_PLACEABLE 收口，且<b>不得进入回滚</b>。
     */
    @Test
    public void occupiedAirBlueprintSettlesWithoutRollback() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.air = false;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, blueprintProjection(allAirBlueprint(16)),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));

        List<String> phases = new ArrayList<String>();
        for (int tick = 0; tick < 256 && !isDone(job); tick++) {
            job.step(PlacementJobTest.tickBudget());
            String phase = String.valueOf(jobState(job).phase());
            if (phases.isEmpty() || !phases.get(phases.size() - 1).equals(phase)) {
                phases.add(phase);
            }
        }

        assertTrue("作业必须终结", isDone(job));
        assertEquals("空气蓝图没有可建单元，不得产生失败状态", null, readField(job, "failureStatus"));
        assertEquals("无可建单元必须成功收口", JobState.Lifecycle.SUCCEEDED, lifecycleStage(job));
        assertEquals("无可建单元必须进入 DONE", RunPhase.DONE, recorder.phase);
        assertFalse("无写入即终态，不得进入回滚链，实测相位序列 " + phases, phases.contains("ROLLBACK"));
        assertEquals("无可建单元不得扣料", 0L, job.counters().getCharged());
        assertEquals("空气蓝图的终态码", Status.NOTHING_PLACEABLE, recorder.status);
        job.releaseResources();
    }

    /** 同 tick 跨工作片完成，同时在阶段边界服务缺列作业；用调用计数而非墙钟判断空转。 */
    @Test
    public void registryContinuesAcrossSlicesAndYieldsBlockedWork() throws Exception {
        File dir = Files.createTempDirectory("placement-round-robin").toFile();
        ShellWorld readyWorld = world(0, dir);
        ShellWorld blockedWorld = world(0, dir);
        UnloadingProvider missing = new UnloadingProvider();
        missing.missing = true;
        IChunkProvider delegate = missing.provider();
        int[] checks = { 0 };
        IChunkProvider counted = (IChunkProvider) Proxy.newProxyInstance(
            IChunkProvider.class.getClassLoader(), new Class<?>[] { IChunkProvider.class },
            (proxy, method, args) -> {
                if ("chunkExists".equals(method.getName()) && ++checks[0] > 16) {
                    throw new AssertionError("缺列作业在同 tick 重复空转");
                }
                return method.invoke(delegate, args);
            });
        setField(blockedWorld, ShellWorld.class, "provider", counted);
        ShellPlayer readyPlayer = player(server("tester"), readyWorld, "tester", 0);
        ShellPlayer blockedPlayer = player(server("tester"), blockedWorld, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(readyPlayer, 1 << 20);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(blockedPlayer, 1 << 20);
        BuildJob ready = job(readyPlayer, readyWorld, projection(201L, true, allAirBlueprint(1)),
            new FakeCursor(48, 1, 1), state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        BuildJob blocked = job(blockedPlayer, blockedWorld, projection(202L, true, allAirBlueprint(1)),
            new FakeCursor(1, 1, 1), state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        java.lang.reflect.Constructor<ServerProjectionRegistry> constructor =
            ServerProjectionRegistry.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        ServerProjectionRegistry registry = constructor.newInstance();
        setField(registry, ServerProjectionRegistry.class, "worldDirectory", dir);
        jobsOf(registry).put(ready.requestId(), ready);
        jobsOf(registry).put(blocked.requestId(), blocked);
        Field budget = ServerPlacementConfig.class.getDeclaredField("placementBudgetMillis");
        budget.setAccessible(true);
        Object original = budget.get(null);
        checks[0] = 0;
        // 单个 WorkUnit 的检验与写入在同一 owner tick 连续收口；队列公平性在本 tick 后续轮转断言。
        readyWorld.afterWrite = () -> { };
        blockedWorld.onBlockAccess = () -> { throw new AssertionError("缺列不得读取世界"); };
        try {
            // 使用真实配置的大合法预算排除机器速度波动；生产代码不增加时钟或测试分支。
            budget.set(null, Integer.valueOf(60_000));
            registry.onServerTick(new TickEvent.ServerTickEvent(TickEvent.Phase.START));
            assertTrue("单 tick 应跨过所有阶段及多个工作片", isDone(ready));
            assertEquals(48L, ((Number) readField(ready, "releasedSlots")).longValue());
            assertTrue(((Number) readField(ready, "segmentOrdinal")).longValue() > 0L);
            assertEquals(48, readyWorld.blocks.size());
            assertEquals(Stage.PREFLIGHT, jobState(blocked).phase());
            assertFalse("无进展作业必须让出", blocked.canContinueThisTick());
            assertEquals("本 tick 新登记需求不得再次刷新加载配额", 0, missing.loadCalls);
            assertTrue("缺列作业确实被调度", checks[0] > 0);
        } finally {
            budget.set(null, original);
            ready.releaseResources();
            blocked.releaseResources();
        }
    }

    /** 实际慢世界回调耗尽全局预算，后继 BUILD 与独立预算都必须等待各自的轮转机会。 */
    @Test
    @SuppressWarnings("unchecked")
    public void slowBuildSharesDeadlineWithFollowingBuildAndBudget() throws Exception {
        File dir = Files.createTempDirectory("placement-global-budget").toFile();
        ShellWorld firstWorld = world(0, dir);
        ShellWorld secondWorld = world(0, dir);
        ShellPlayer firstPlayer = player(server("tester"), firstWorld, "tester", 0);
        ShellPlayer secondPlayer = player(server("tester"), secondWorld, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(firstPlayer, 1 << 20);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(secondPlayer, 1 << 20);
        Projection firstProjection = projection(101L, true, allAirBlueprint(1));
        Projection secondProjection = projection(102L, true, allAirBlueprint(1));
        BuildJob first = job(firstPlayer, firstWorld, firstProjection, new FakeCursor(1, 1, 1),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        BuildJob second = job(secondPlayer, secondWorld, secondProjection, new FakeCursor(1, 1, 1),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        java.lang.reflect.Constructor<ServerProjectionRegistry> constructor =
            ServerProjectionRegistry.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        ServerProjectionRegistry registry = constructor.newInstance();
        setField(registry, ServerProjectionRegistry.class, "worldDirectory", dir);
        jobsOf(registry).put(first.requestId(), first);
        jobsOf(registry).put(second.requestId(), second);
        Map<Long, Projection> projections = (Map<Long, Projection>) readField(registry, "projections");
        projections.put(firstProjection.getId(), firstProjection);
        projections.put(secondProjection.getId(), secondProjection);
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
        for (int i = 0; i < CubicCell.VOLUME; i++) ids.append(i == 0 ? 1 : 0);
        // 调度公平性以明确失败作为预算获服务的证据，不依赖原版注册表，也不改写内容常量。
        // 旧夹具用 Unsafe 临时改写 static final Blocks.air，恢复字段不能保证已折叠的读取失效；
        // 为隔离这种全局身份污染风险，直接使用缺少宿主语义的内容。
        BlueprintState unsupported = BlueprintState.content(LegacyBlockStateEncoding.SCHEMA, ContentId.parse("qz_architect:scheduler_unsupported"),
            new ContentId[0], new club.heiqi.qz_architect.blueprint.model.StateValue[0]);
        Blueprint blueprint = Blueprint.builder(header(1)).append(
            new CubicCell(new BlueprintState[] { BlueprintState.empty(), unsupported }, ids.freeze())).build();
        Projection budgetProjection = projection(103L, true, allAirBlueprint(1));
        BudgetEnvironment environment = new BudgetEnvironment();
        BudgetEnvironment.Snapshot snapshot = environment.current();
        budgetProjection.beginBudget("scheduler-test", 1L);
        BudgetComputation computation = new BudgetComputation(budgetProjection, blueprint,
            snapshot.rules, environment, snapshot);
        projections.put(budgetProjection.getId(), budgetProjection);
        ((Map<Long, BudgetComputation>) readField(registry, "budgets")).put(budgetProjection.getId(), computation);
        int[] accesses = { 0, 0 };
        firstWorld.onBlockAccess = () -> { accesses[0]++; slowWorldCallback(); };
        secondWorld.onBlockAccess = () -> { accesses[1]++; slowWorldCallback(); };
        int[] captureReads = { 0 };
        ServerBlueprintCaptureManager captures = ServerBlueprintCaptureManager.getInstance();
        assertNull(captures.scheduledJob());
        ServerBlueprintCaptureManager.CaptureJob capture = new ServerBlueprintCaptureManager.CaptureJob(
            new club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request(104L, 0, 0, 0, 0, 15, 15, 15,
                "qz_architect:scheduler_capture", "capture", 0L, 0L, 0L), 64, () -> false, result -> {},
            new ServerBlueprintCaptureManager.Environment() {
            public club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules recoveryRules() {
                return club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport.rules();
            }
                public club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status scopeFailure() { return null; }
                public java.nio.file.Path shardDirectory() { return dir.toPath(); }
                public void publish(club.heiqi.qz_architect.blueprint.transfer.ShardStore shards) {}
                public club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource source(BlueprintHeader header) {
                    return club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header, (x, y, z) -> {
                        captureReads[0]++;
                        return BlueprintState.empty();
                    });
                }
                public ChunkSupplyPlatform chunkSupplyPlatform() {
                    return new ChunkSupplyPlatform() {
                        public boolean providerAvailable() { return true; }
                        public boolean loaded(int x, int z) { return true; }
                        public boolean generated(int x, int z) { return true; }
                        public void load(int x, int z) {}
                        public void retain(int x, int z, boolean loaded) {}
                        public boolean releaseRetained(int x, int z) { return false; }
                        public void markUnload(int x, int z) {}
                        public int residentChunks() { return 0; }
                    };
                }
            });
        setField(captures, ServerBlueprintCaptureManager.class, "activeJob", capture);
        setField(captures, ServerBlueprintCaptureManager.class, "activeJobOwner", firstPlayer);
        try {
            registry.onServerTick(new TickEvent.ServerTickEvent(TickEvent.Phase.START));
            assertTrue("首任务确实进入慢世界回调", accesses[0] > 0);
            assertEquals("同 tick 后继 BUILD 零开工", 0, accesses[1]);
            assertEquals("捕获不得从独立tick入口重获截止时间", 0, captureReads[0]);
            assertEquals("独立预算不能重获一份时间", BudgetStatus.PARTIAL, budgetProjection.getBudget().getStatus());
            registry.onServerTick(new TickEvent.ServerTickEvent(TickEvent.Phase.START));
            assertTrue("下一 tick 队尾 BUILD 获得机会", accesses[1] > 0);
            assertEquals("第二个慢回调后预算仍不能开工", BudgetStatus.PARTIAL, budgetProjection.getBudget().getStatus());
            registry.onServerTick(new TickEvent.ServerTickEvent(TickEvent.Phase.START));
            assertEquals("第三 tick 预算获服务，不可恢复内容不计需求", BudgetStatus.VALID, budgetProjection.getBudget().getStatus());
            for (int i = 0; i < 8 && captureReads[0] == 0; i++) {
                registry.onServerTick(new TickEvent.ServerTickEvent(TickEvent.Phase.START));
            }
            assertTrue("慢 BUILD 不能跨tick饿死捕获", captureReads[0] > 0);
        } finally {
            captures.onServerStopping();
            first.releaseResources();
            second.releaseResources();
        }
    }

    private static void slowWorldCallback() {
        try {
            Thread.sleep(20L);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    /** 平台访问结束时把 deadline 置为到期，不靠睡眠或整体耗时上限判断是否逐格让出。 */
    @Test
    public void costlyBuildCellsYieldAndStillCommitWorldAndMaterials() throws Exception {
        runBuildWithExpiredCellBudget();
    }

    /**
     * <b>段内每一相位都必须按真实工作逐格让出</b>：把 deadline 在每次世界访问时置为到期，作业每 tick
     * 只能完成当前一格的推进，但仍必须收敛到成功、世界与材料账完整。2B 段驱动后"处理量"由段内
     * {@code cellIndex} 表达，{@code releasedSlots} 只在 RELEASE 段边界累计。
     */
    private void runBuildWithExpiredCellBudget() throws Exception {
        File dir = Files.createTempDirectory("placement-cell-budget").toFile();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Projection projection = forcedProjection();
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        jobCostResolver = CostSeamTestBridge.resolverWithItem(new Item().setUnlocalizedName("test:budgeted"));
        BuildJob job = job(player, world, projection, new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0), adapter);
        world.onBlockAccess = expireBudgetOnAccess(job);
        Set<Stage> yielded = java.util.EnumSet.noneOf(Stage.class);
        try {
            for (int tick = 0; tick < 128 && !isDone(job); tick++) {
                Stage entered = (Stage) jobState(job).phase();
                yielded.add(entered);
                long before = ((Number) readField(job, "cellIndex")).longValue();
                long beforePlaced = job.progressReading(1L).getCounters().getPlaced();
                int beforePass = ((Number) readField(job, "pass")).intValue();
                job.step(PlacementJobTest.tickBudget());
                if (!isDone(job) && jobState(job).phase() == entered) {
                    int afterPass = ((Number) readField(job, "pass")).intValue();
                    long after = ((Number) readField(job, "cellIndex")).longValue();
                    if (afterPass == beforePass) {
                        // 到期后只完成当前格：段内游标恰好前进一格（不是整段一次做完）
                        assertEquals("到期后只完成当前格：" + entered, before + 1L, after);
                    } else {
                        // 非液体趟走完、进入液体趟：段内游标从段首重新开始
                        assertEquals("进入下一趟时游标必须归零：" + entered, 0L, after);
                    }
                    assertEquals("读数属于当前真实阶段", entered.name(),
                        job.progressReading(1L).getStage().name());
                    assertEquals("此夹具每阶段均处理完整作用域", 8L, job.progressReading(1L).getTotal());
                    if (job.progressReading(1L).getStage().isPreparing()) {
                        // placed 是"即时确认安装成功"的格数：准备阶段尚无确认写入，必须是 0（不是 UNKNOWN）
                        assertEquals("当前片准备阶段不得新增已放置格",
                            beforePlaced, job.progressReading(1L).getCounters().getPlaced());
                        assertEquals("当前片准备不改变已有世界", beforePlaced, world.blocks.size());
                    }
                }
            }
            assertTrue("逐格让出仍必须收敛", isDone(job));
            for (Stage phase : new Stage[] { Stage.PREFLIGHT, Stage.APPLY, Stage.FINALIZE,
                Stage.NOTIFY, Stage.RELEASE }) {
                assertTrue("段内相位必须被真实走到：" + phase, yielded.contains(phase));
            }
            assertEquals(Status.SUCCESS, recorder.status);
            assertEquals("只结算一次", 1, recorder.calls);
            assertEquals("最终世界完整", 8, world.blocks.size());
            assertEquals("两层各自托管", 2, adapter.escrowCalls);
            assertEquals("逐格让出不能漏算末层材料", 4L, adapter.lastRequestedTotal);
            assertEquals("真实扣减件数", 8L,
                job.counters().getCharged());
            assertEquals("即时确认安装格数", 8L,
                ((Number) readField(job, "placedBlocks")).longValue());
            assertTrue("成功路径容器必须扣空", projection.getBuffer().isEmpty());
        } finally {
            job.releaseResources();
        }
    }

    @Test
    public void supplyTimeCountsAndAnExpiredBudgetStartsNoReadyCell() throws Exception {
        File dir = Files.createTempDirectory("placement-supply-budget").toFile();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        UnloadingProvider provider = new UnloadingProvider();
        provider.missing = true;
        world.provider = provider.provider();
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        provider.onLoad = expireBudgetOnAccess(job);
        try {
            job.step(PlacementJobTest.tickBudget());
            assertEquals("PENDING 不推进段内游标", 0L,
                ((Number) readField(job, "cellIndex")).longValue());
            assertSame("缺列必须显示等待区块",
                RunWait.CHUNKS, job.progressReading(1L).getWait());
            assertEquals("登记需求后不在同 tick 重复 advance", 0, provider.loadCalls);
            job.step(PlacementJobTest.tickBudget());
            assertEquals("供给耗尽预算后不能赠送首格", 0L,
                ((Number) readField(job, "cellIndex")).longValue());
            assertEquals("本 tick 仅一次供给", 1, provider.loadCalls);
            // 下一 tick 获得新预算后可继续，不靠赠送首格维持进展。
            world.onBlockAccess = expireBudgetOnAccess(job);
            drive(job, 128);
            assertTrue("下一 tick 新预算恢复后必须收敛", isDone(job));
            assertEquals(Status.SUCCESS, recorder.status);
            assertEquals(8, world.blocks.size());
        } finally {
            job.releaseResources();
        }
    }

    /** 两套真实执行器夹具复用同一到期动作；只反射生产已有 deadline，不增加生产注入点。 */
    static CellWorkBudget tickBudget() {
        CellWorkBudget work = new CellWorkBudget();
        work.start(100_000_000L);
        return work;
    }

    static Runnable expireBudgetOnAccess(ProjectionJob job) throws Exception {
        return () -> {
            try {
                Object budget = readField(job, "workBudget");
                Field deadline = field(budget.getClass(), "deadline");
                deadline.setLong(budget, System.nanoTime());
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        };
    }

    /**
     * <b>强制放置走完「写入 → 校验 → 成功」</b>——放置流水线首次在仓内跑完整条链。
     *
     * <p>独立审查实测：从 SNAPSHOT 起（含整条回滚链）此前在仓内从未被执行过一次——把 snapshot / apply /
     * verify / notifyChanges / rollback 任一相位改成「进入即抛」，全仓用例照样全绿。批次 87 把游标契约上提、
     * 批次 89 又给账本抽了方块身份端口，两个「纯 JVM 不可达」的阻碍都已移除，于是本用例能断言：空状态在
     * force 模式下真的被写进世界、账本真的记账、校验通过、成功收口到统一终态 DONE。</p>
     */
    @Test
    public void forcedPlacementWritesVerifiesAndSucceeds() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        drive(job, 256);

        assertEquals("写入 → 校验 → 通知必须真的走完", true, isDone(job));
        assertNull("成功路径不得留下失败码", readField(job, "failureStatus"));
        assertEquals("成功必须恰好回报一次终态", 1, recorder.calls);
        assertEquals("回报的终态码必须是 SUCCESS", Status.SUCCESS, recorder.status);
        assertEquals("成功收口必须落到统一终态 DONE", JobState.Lifecycle.SUCCEEDED, lifecycleStage(job));
        assertEquals("成功相位是 DONE", RunPhase.DONE, recorder.phase);
        assertEquals("八格都要被即时确认安装成功", 8L,
            ((Number) readField(job, "placedBlocks")).longValue());
        assertEquals("空壳世界必须真的收到八次写入", 8, world.blocks.size());
        job.releaseResources();
    }

    /** 世界接受写调用后即确认交付；VERIFY 可读出漂移但不得追溯退款。 */
    @Test
    public void acceptedWriteDoesNotRequireTheWorldToKeepTheTarget() throws Exception {
        ShellWorld world = world(0, Files.createTempDirectory("placement-accepted-").toFile());
        world.ignoreWrites = true;
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(1, 1, 1),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        // APPLY/FINALIZE 的收费结论不得依赖回读；进入只读 VERIFY 后才恢复观察。
        world.afterWrite = () -> world.forbidBlockRead = true;
        advanceTo(job, Stage.VERIFY);
        world.forbidBlockRead = false;
        drive(job, 256);
        assertTrue(isDone(job));
        assertEquals(Status.SUCCESS, recorder.status);
        assertEquals(RunPhase.DONE, recorder.phase);
        assertEquals(1L, job.counters().getPlaced());
        assertEquals("成功是调用回执，不是世界快照", 0, world.blocks.size());
        assertEquals(1L, job.warnings().getWarningCount());
        job.releaseResources();
    }

    /** 保留metadata恢复，但setter接受写入后不回读核对。 */
    @Test
    public void acceptedMetadataRestoreDoesNotRequireAReadbackMatch() throws Exception {
        ShellWorld world = world(0, Files.createTempDirectory("placement-metadata-").toFile());
        world.ignoreMetadata = true;
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 1));
        int[] restored = {0};
        world.afterMetadataWrite = () -> restored[0]++;
        drive(job, 256);
        assertTrue(isDone(job));
        assertEquals(Status.SUCCESS, recorder.status);
        assertEquals("恢复调用仍执行", 8, restored[0]);
        assertEquals("成功回执不因世界保留旧metadata而失败", 8L, job.counters().getPlaced());
        assertEquals(8, world.blocks.size());
        job.releaseResources();
    }

    /**
     * <b>预检通过后世界变成非空气：新增策略在写入相位跳过当前格。</b>
     */
    @Test
    public void occupiedMismatchAppearingAfterPreflightIsSkippedAtApply() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Projection target = projection(13L, false, allAirBlueprintQuietly(16));
        BuildJob job = job(player, world, target, new FakeCursor(2, 2, 2, true),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));

        Field planningMode = ServerPlacementConfig.class.getDeclaredField("segmentActionPlanning");
        planningMode.setAccessible(true);
        Object previousPlanningMode = planningMode.get(null);
        planningMode.set(null, Integer.valueOf(0));
        try {
            job.step(PlacementJobTest.tickBudget());
        // 动态备用模式：PREFLIGHT 走完即进 APPLY（不再有 SNAPSHOT）
        assertEquals("预检必须先在空气世界里通过", "APPLY", String.valueOf(jobState(job).phase()));
        world.air = false;

        drive(job, 256);
        assertEquals(true, isDone(job));
        assertEquals("占用变化不应让新增策略冲突失败", Status.SUCCESS, recorder.status);
        assertEquals("动态 APPLY 必须记录整段占用跳过，实际=" + job.actionCounters().getSkippedOccupied(),
            8L, job.actionCounters().getSkippedOccupied());
        } finally {
            planningMode.set(null, previousPlanningMode);
            job.releaseResources();
        }
    }

    /** FINALIZE 后由瞬时只读 VERIFY 记录漂移 warning，不追溯退款。 */
    @Test
    public void worldChangesAfterFinalizeProduceVerificationWarningWithoutRefund() throws Exception {
        ShellWorld world = world(0, Files.createTempDirectory("placement-no-verify-").toFile());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        jobCostResolver = CostSeamTestBridge.resolverWithItem(new Item().setUnlocalizedName("test:drift"));
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(1, 1, 1),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0), new RecordingModeAdapter());
        advanceTo(job, Stage.VERIFY);
        world.blocks.clear();
        drive(job, 128);
        assertTrue(isDone(job));
        assertEquals(Status.SUCCESS, recorder.status);
        assertEquals(RunPhase.DONE, recorder.phase);
        assertEquals(0L, job.counters().getRefunded());
        assertEquals(1L, job.counters().getNetConsumed());
        assertEquals(1L, job.counters().getPlaced());
        assertEquals(1L, job.warnings().getWarningCount());
        assertEquals(1, recorder.calls);
        job.releaseResources();
    }

    /**
     * <b>域内完整组正常成组：锚点先写、整组一次收费、两格都装成。</b>
     *
     * <p>本条经测试侧 {@link #jobInScope} 自行把 {@link PlacementGroupSource} 注入
     * {@code ScopedPlacementCursor}，钉的是<b>核心组语义</b>（成组、整组单收费、锚点先写）。</p>
     *
     * <p><b>它不覆盖生产接线</b>：{@code ServerProjectionRegistry.fill} 里
     * {@code new ScopedPlacementCursor(transformed, scope, transformed)} 的第三参（约 {@code :776}）
     * 没有任何纯 JVM 判据——把第三参改回两参，全仓用例不会变红（原版配对解析依赖方块注册表，
     * 归审查 / 实机覆盖）。<b>装配组生产接线无 JVM 回归守卫</b>，此处不冒充有防线。</p>
     */
    @Test
    public void aCompleteFiniteGroupInstallsBothMembersWithOneCharge() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        Item item = new Item().setUnlocalizedName("test:group");
        jobCostResolver = CostSeamTestBridge.resolverWithItem(item);
        // 一对成员：规范锚点在 z=15（下半/脚部），伙伴在 z=16
        GroupCursor groups = new GroupCursor(1, 1, 32)
            .member(15L, 0, 0, 1, true)
            .member(16L, 0, 0, -1, false);

        BuildJob job = job(player, world, groupProjection(), groups,
            state -> new ResolvedBlockState(SHELL_BLOCK, 0), adapter);
        drive(job, 256);

        assertEquals("完整组必须成功收口", Status.SUCCESS, recorder.status);
        assertEquals("整组两格都必须写下去", 2, world.blocks.size());
        assertEquals("锚点先写", "0,64,15", world.writeOrder.get(0));
        assertEquals("伙伴后写", "0,64,16", world.writeOrder.get(1));
        assertEquals("整组只收一次费（成本所有者 = 规范锚点）", 1L,
            job.counters().getCharged());
        assertEquals("两段合计只记锚点一份（伙伴自身不得另收）", 1L, adapter.escrowedTotal);
        assertEquals("整组两格都即时确认安装成功", 2L,
            ((Number) readField(job, "placedBlocks")).longValue());
        jobCostResolver = CostSeamTestBridge.resolverWithItem(null);
        job.releaseResources();
    }

    /** 模式准备之后必须再次问关系能力；源组完整不能授权破坏后的有效目标。 */
    @Test
    public void effectivePairConflictSkipsThePairAndInstallsIndependentContent() throws Exception {
        ShellWorld world = world(0, Files.createTempDirectory("effective-pair-conflict-").toFile());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        GroupCursor groups = new GroupCursor(1, 1, 32)
            .member(15L, 0, 0, 1, true).member(16L, 0, 0, -1, false);
        groups.offsets.put(Long.valueOf(17L), null); // 无伙伴的独立单格，紧邻失配组。
        int[] checks = { 0 };
        int[] prices = { 0 };
        Item item = new Item().setUnlocalizedName("test:independent");
        jobCostResolver = CostSeamTestBridge.resolverWithLookup((block, metadata) -> {
            prices[0]++;
            return item;
        });
        BuildJob job = job(player, world, groupProjection(), groups, new PlacementStateResolver() {
            public ResolvedBlockState resolve(BlueprintContent content) { return new ResolvedBlockState(SHELL_BLOCK, 0); }
            public boolean isCompatibleAssembly(BlueprintContent first, BlueprintContent second) {
                checks[0]++;
                return false;
            }
        }, new RecordingModeAdapter());
        drive(job, 256);
        assertTrue(checks[0] > 0);
        assertEquals(RunPhase.COMPLETE_WITH_SKIPS, recorder.phase);
        assertEquals(1L, ((Number) readField(job, "skippedGroups")).longValue());
        assertEquals("失配组不能连带跳过独立单格", 1, world.blocks.size());
        assertEquals("0,64,17", world.writeOrder.get(0));
        assertEquals("只有独立单格参与计价", 1, prices[0]);
        assertEquals(1L, job.counters().getCharged());
        job.releaseResources();
    }

    /** STRICT 的占位策略不改变恢复能力不足：裁域残缺组跳过，绝不写半组。 */
    @Test
    public void aGroupCutByTheScopeIsSkippedInStrictModeWithoutWritingHalf() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        GroupCursor groups = new GroupCursor(1, 1, 32)
            .member(15L, 0, 0, 1, true)
            .member(16L, 0, 0, -1, false);

        // 裁域只覆盖 source z=0..15：锚点在域内、伙伴（z=16）被裁掉 ⇒ 组不完整
        BuildJob job = jobInScope(player, world, groupProjection(), groups,
            PlacementScope.full(1, 1, 16), state -> new ResolvedBlockState(SHELL_BLOCK, 0), adapter);
        drive(job, 256);

        assertEquals(RunPhase.COMPLETE_WITH_SKIPS, recorder.phase);
        assertNull(readField(job, "failureStatus"));
        assertEquals(1L, ((Number) readField(job, "skippedGroups")).longValue());
        assertEquals("绝不写半组", 0, world.blocks.size());
        job.releaseResources();
    }

    /** <b>裁域裁掉一半：宽松模式整组跳过并计数，仍不写半组。</b> */
    @Test
    public void aGroupCutByTheScopeIsSkippedWholeInWeakMode() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        GroupCursor groups = new GroupCursor(1, 1, 32)
            .member(15L, 0, 0, 1, true)
            .member(16L, 0, 0, -1, false);

        BuildJob job = jobInScope(player, world, weakProjection(), groups,
            PlacementScope.full(1, 1, 16), state -> new ResolvedBlockState(SHELL_BLOCK, 0), adapter);
        drive(job, 256);

        assertTrue("作业必须终结", isDone(job));
        assertNull("整组跳过不构成硬失败", readField(job, "failureStatus"));
        assertEquals("整组跳过必须计数", 1L, ((Number) readField(job, "skippedGroups")).longValue());
        assertEquals("绝不写半组", 0, world.blocks.size());
        // §5：有跳过事实的轮次不得误归"无内容 DONE"，必须是 COMPLETE_WITH_SKIPS
        assertEquals("有跳过事实应报 COMPLETE_WITH_SKIPS", RunPhase.COMPLETE_WITH_SKIPS, recorder.phase);
        job.releaseResources();
    }

    /**
     * <b>朝后伙伴跨列（玩家朝北摆床）：伙伴列必须在 RELEASE 归还，窗口不得随已处理列数增长。</b>
     *
     * <p>伙伴偏移可为 -Z，于是伙伴落在<b>上一列</b>——那一列早已 release + retire，重新登记后若不归还，
     * 直到整轮 releaseAll 才释放，{@code outstandingDemands} 随列数单调增长（审核实测 4×4=16 列 ⇒ 12）。
     * 本条用四列、每列一个朝后伙伴，逐 tick 观测供给层：登记列数 ≤ 活动窗口，且五桶恒等式始终成立。</p>
     */
    @Test
    public void backwardPartnerColumnsAreReleasedAndTheWindowStaysBounded() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        // 四列（z = 0..63）：每列边界（z=16/32/48）放一个朝后床锚点，伙伴落在上一列（z=15/31/47）
        GroupCursor groups = new GroupCursor(1, 1, 64)
            .member(16L, 0, 0, -1, true)
            .member(15L, 0, 0, 1, false)
            .member(32L, 0, 0, -1, true)
            .member(31L, 0, 0, 1, false)
            .member(48L, 0, 0, -1, true)
            .member(47L, 0, 0, 1, false);

        BuildJob job = job(player, world, groupProjection(), groups,
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));

        int windowColumns = ((Number) readField(job, "windowColumns")).intValue();
        int maxOutstanding = 0;
        for (int tick = 0; tick < 512 && !isDone(job); tick++) {
            job.step(PlacementJobTest.tickBudget());
            maxOutstanding = Math.max(maxOutstanding, outstandingDemands(job));
            ChunkSupply.Snapshot snapshot = supplySnapshot(job);
            assertEquals("五桶之和必须恒等于选区列数", snapshot.total(),
                snapshot.ready() + snapshot.loading() + snapshot.waiting()
                    + snapshot.failed() + snapshot.retired());
            assertTrue("任何一桶都不可能为负，实测 " + snapshot, snapshot.waiting() >= 0L);
        }

        assertTrue("作业必须在有限 tick 内终结", isDone(job));
        assertTrue("实际活动窗口列数必须有界", maxOutstanding <= 5);
        assertTrue("朝后伙伴列必须被归还：登记列数不得超过活动窗口，实测 " + maxOutstanding,
            maxOutstanding <= windowColumns);
        assertEquals("作业结束后不得留下任何登记列", 0, outstandingDemands(job));
        assertEquals("三组都装成", 6, world.blocks.size());
        job.releaseResources();
    }

    /** APPLY与FINALIZE共用同一扣款凭据，成功恢复不重复收费。 */
    @Test
    public void aPaidUnitIsChargedOnceEvenWhenFinalizeWritesAgain() throws Exception {
        try (club.heiqi.qz_architect.integration.minecraft.RegisteredPriceFixture cost =
            new club.heiqi.qz_architect.integration.minecraft.RegisteredPriceFixture(false)) {
            ShellWorld world = world(0, Files.createTempDirectory("placement-paid-restore-").toFile());
            world.ignoredMetadataAt = "1,64,0";
            ShellPlayer player = player(server("tester"), world, "tester", 0);
            ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
            Projection projection = forcedProjection();
            jobCostResolver = cost.resolver;
            Set<Long> content = new HashSet<Long>();
            for (long index = 0; index < 8; index++) content.add(index);
            RecordingModeAdapter mode = new RecordingModeAdapter();
            BuildJob job = job(player, world, projection, new FakeCursor(2, 2, 2, content),
                state -> new ResolvedBlockState(SHELL_BLOCK, 1), mode);
            drive(job, 256);
            long expected = Math.multiplyExact(8L, cost.price.items().get(0).getCount());
            assertEquals(Status.SUCCESS, recorder.status);
            assertEquals("每单元两件，恢复不重复收费", expected, job.counters().getCharged());
            assertEquals(expected, mode.escrowedTotal);
            assertEquals(0L, job.counters().getRefunded());
            assertEquals(expected, job.counters().getNetConsumed());
            assertEquals(Long.valueOf(expected), projection.getSuppliedTotals().get(cost.price.items().get(0).requirement().sample()));
            assertEquals(0L, job.counters().getLost());
            assertEquals(8, world.blocks.size());
            job.releaseResources();
        }
    }

    /**
     * <b>F 项：前一个单元已装成、后一个单元在收费前失败时，不得把已装成单元计进耗损。</b>
     *
     * <p>第一个单元 APPLY 后尚未 FINALIZE；后单元收费前失败时，收尾按当时完整目标确认前单元成功，
     * 不追溯退款、不把该费用标为耗损。</p>
     *
     * <p>本夹具用两个装配单元：第 1 个（锚点 + 伙伴）付费装成，第 2 个的锚点在第 7 次
     * {@code canEditAt} 上被拒（前 4 次来自 PREFLIGHT 两个锚点的锚 / 伙伴复检，第 5、6 次来自 APPLY
     * 第 1 个单元，第 7 次正是 APPLY 第 2 个单元的锚点），失败发生在收费之前。</p>
     */
    @Test
    public void anInstalledUnitIsNotCountedAsLostWhenTheNextUnitFailsBeforeCharging() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        adapter.denyEditAtCall = 6;
        Item item = new Item().setUnlocalizedName("test:lost");
        jobCostResolver = CostSeamTestBridge.resolverWithItem(item);
        // 两个单元同段：锚点 (0,0,0) / (0,0,1)，伙伴各自 +X
        GroupCursor groups = new GroupCursor(2, 1, 2)
            .member(0L, 1, 0, 0, true)
            .member(1L, -1, 0, 0, false)
            .member(2L, 1, 0, 0, true)
            .member(3L, -1, 0, 0, false);

        BuildJob job = job(player, world, groupProjection(), groups,
            state -> new ResolvedBlockState(SHELL_BLOCK, 0), adapter);
        drive(job, 256);

        assertEquals("第二个单元在收费前被拒必须如实成码", Status.ADVENTURE_DENIED, recorder.status);
        assertEquals("第一个单元已付费", 1L,
            job.counters().getCharged());
        assertEquals("已装成的单元不得被计进耗损", 0L, job.counters().getLost());
        assertEquals("前单元尚未完成FINALIZE，退回未完成安装扣款", 1L, job.counters().getRefunded());
        assertEquals("未完成单元没有净消费", 0L, job.counters().getNetConsumed());
        assertEquals("现场保留：第一个单元的两格必须留着", 2, world.blocks.size());
        jobCostResolver = CostSeamTestBridge.resolverWithItem(null);
        job.releaseResources();
    }

    /** 用真实扣款/写入/结算链验证门与故障隔离，日志入口从既有会话字段设置，不增加生产接缝。 */
    @Test
    public void refundObservationFollowsReliableResultAndCannotChangeBalance() throws Exception {
        ServerProjectionRegistry registry = ServerProjectionRegistry.getInstance();
        Object previous = readField(registry, "refundObservations");
        try {
            for (int variant = 0; variant < 4; variant++) {
                File dir = Files.createTempDirectory("placement-observation-").toFile();
                if (variant == 2) Files.createDirectories(dir.toPath().resolve("refund-observations/refund-2.jsonl"));
                RefundObservationSink sink = new RefundObservationSink(dir.toPath());
                setField(registry, ServerProjectionRegistry.class, "refundObservations", sink);
                java.util.concurrent.locks.ReentrantLock lock =
                    (java.util.concurrent.locks.ReentrantLock) readField(sink, "lock");
                lock.lock();
                if (variant == 3) {
                    for (int i = 0; i < 128; i++) assertTrue(sink.tryOffer(new byte[] {'{', '}', 10}));
                }
                try {
                    ShellWorld world = world(0, dir);
                    ShellPlayer player = player(server("tester"), world, "tester", 0);
                    ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
                    Projection projection = forcedProjection();
                    Item item = new Item().setUnlocalizedName("test:observation");
                    MaterialIdentity key = MaterialIdentities.requirementOf(RequiredItemStack.of(item, 0, null)).sample();
                    jobCostResolver = CostSeamTestBridge.resolverWithItem(item);
                    BuildJob job = job(player, world, projection, new FakeCursor(1, 1, 1),
                        state -> new ResolvedBlockState(SHELL_BLOCK, 0), new RecordingModeAdapter());
                    if (variant == 1) {
                        world.rejectedWriteAt = "0,64,0";
                    } else {
                        advanceTo(job, Stage.FINALIZE);
                        world.metadata.put("0,64,0", Integer.valueOf(1));
                        world.rejectMetadata = true;
                    }
                    final int expectedQueued = variant == 3 ? 128 : 0;
                    recorder.afterSettlement = () -> {
                        try {
                            assertEquals("可靠结果出口时仍未编码排队", expectedQueued,
                                ((java.util.Collection<?>) readField(sink, "queue")).size());
                            assertEquals("退款必须先到账", 1L, projection.getBuffer().amountOf(key));
                        } catch (Exception failure) { throw new AssertionError(failure); }
                    };
                    drive(job, 256);
                    assertTrue(isDone(job));
                    assertEquals(Status.PLACEMENT_FAILED, recorder.status);
                    assertEquals(1L, job.counters().getRefunded());
                    assertEquals(0L, job.counters().getNetConsumed());
                    assertTrue(((List<?>) readField(job, "refundFacts")).isEmpty());
                    if (variant == 3) {
                        java.util.Collection<?> queued = (java.util.Collection<?>) readField(sink, "queue");
                        assertEquals(128, queued.size());
                        for (Object row : queued) assertEquals("{}\n",
                            new String((byte[]) row, java.nio.charset.StandardCharsets.UTF_8));
                    }
                    job.releaseResources();
                } finally {
                    recorder.afterSettlement = null;
                    lock.unlock();
                    try {
                        if (variant == 0) awaitCompleteObservation(dir);
                    } finally { sink.close(); }
                }
                List<String> lines = observationLines(dir);
                if (variant == 3) {
                    assertTrue("尽力flush允许丢失剩余诊断", lines.size() <= 128);
                    for (String line : lines) assertEquals("{}", line);
                } else {
                    assertEquals("仅实际退款且已确认变化时记录", variant == 0 ? 1 : 0, lines.size());
                }
                if (variant == 0) {
                    com.google.gson.JsonObject json = new com.google.gson.JsonParser().parse(lines.get(0)).getAsJsonObject();
                    assertEquals(1L, json.get("amount").getAsLong());
                    assertEquals(1L, json.get("runId").getAsLong());
                    assertTrue(json.get("identityDigest").getAsString().length() == 64);
                }
            }
        } finally {
            setField(registry, ServerProjectionRegistry.class, "refundObservations", previous);
            jobCostResolver = CostSeamTestBridge.resolverWithItem(null);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void takeoverAndServerStopPublishDeferredRefundFacts() throws Exception {
        ServerProjectionRegistry singleton = ServerProjectionRegistry.getInstance();
        Object previous = readField(singleton, "refundObservations");
        try {
            for (boolean stopping : new boolean[] {false, true}) {
                File dir = Files.createTempDirectory("placement-observation-terminal-").toFile();
                RefundObservationSink sink = new RefundObservationSink(dir.toPath());
                setField(singleton, ServerProjectionRegistry.class, "refundObservations", sink);
                java.util.concurrent.locks.ReentrantLock lock =
                    (java.util.concurrent.locks.ReentrantLock) readField(sink, "lock");
                lock.lock();
                try {
                    java.lang.reflect.Constructor<ServerProjectionRegistry> constructor =
                        ServerProjectionRegistry.class.getDeclaredConstructor();
                    constructor.setAccessible(true);
                    ServerProjectionRegistry registry = constructor.newInstance();
                    setField(registry, ServerProjectionRegistry.class, "worldDirectory", dir);
                    ShellWorld world = world(0, dir);
                    ShellPlayer player = player(server("tester"), world, "tester", 0);
                    ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
                    Projection projection = forcedProjection();
                    jobCostResolver = CostSeamTestBridge.resolverWithItem(new Item().setUnlocalizedName("test:terminal"));
                    BuildJob job = job(player, world, projection, new FakeCursor(1, 1, 1),
                        state -> new ResolvedBlockState(SHELL_BLOCK, 0), new RecordingModeAdapter());
                    advanceTo(job, Stage.FINALIZE);
                    world.blocks.clear();
                    projection.setState(club.heiqi.qz_architect.blueprint.projection.ProjectionState.BUILDING);
                    ((Map<Long, Projection>) readField(registry, "projections")).put(projection.getId(), projection);
                    ((Map<Long, ProjectionJob>) readField(registry, "jobs")).put(projection.getId(), job);
                    if (stopping) {
                        java.lang.reflect.Method stop = ServerProjectionRegistry.class.getDeclaredMethod(
                            "rollbackOnServerStop", ProjectionJob.class);
                        stop.setAccessible(true);
                        stop.invoke(registry, job);
                    } else {
                        job.abortWithoutRollback();
                        drive(job, 256);
                        assertEquals("接管结果尚未由注册表发布", 1, ((List<?>) readField(job, "refundFacts")).size());
                        assertEquals(0, observationLines(dir).size());
                        Class<?> takeover = Class.forName(ServerProjectionRegistry.class.getName() + "$PendingTakeover");
                        java.lang.reflect.Method abort = ServerProjectionRegistry.class.getDeclaredMethod(
                            "abortInFlight", Projection.class, takeover);
                        abort.setAccessible(true);
                        assertEquals(Boolean.TRUE, abort.invoke(registry, projection, null));
                    }
                    assertTrue(isDone(job));
                    assertEquals(1L, job.counters().getRefunded());
                    assertTrue(((List<?>) readField(job, "refundFacts")).isEmpty());
                    assertEquals(club.heiqi.qz_architect.blueprint.projection.ProjectionState.MARKED, projection.getState());
                    job.releaseResources();
                } finally {
                    lock.unlock();
                    try { awaitCompleteObservation(dir); }
                    finally { sink.close(); }
                }
                assertEquals("真实注册表入口必须在结算后发布观测", 1, observationLines(dir).size());
            }
        } finally {
            setField(singleton, ServerProjectionRegistry.class, "refundObservations", previous);
            jobCostResolver = CostSeamTestBridge.resolverWithItem(null);
        }
    }

    /** 正例等待实际完整 JSONL，而不是把生产的 250ms 尽力停止误当可靠 flush。 */
    private static void awaitCompleteObservation(File world) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            for (int i = 0; i < 3; i++) {
                java.nio.file.Path path = world.toPath().resolve("refund-observations/refund-" + i + ".jsonl");
                if (Files.isRegularFile(path)) {
                    byte[] bytes = Files.readAllBytes(path);
                    if (bytes.length > 0 && bytes[bytes.length - 1] == 10) {
                        new com.google.gson.JsonParser().parse(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                        return;
                    }
                }
            }
            Thread.sleep(5L);
        }
        throw new AssertionError("退款观测未在测试期限内写成完整JSONL");
    }

    private static List<String> observationLines(File world) throws Exception {
        List<String> lines = new ArrayList<String>();
        for (int i = 0; i < 3; i++) {
            java.nio.file.Path path = world.toPath().resolve("refund-observations/refund-" + i + ".jsonl");
            if (Files.isRegularFile(path)) lines.addAll(Files.readAllLines(path, java.nio.charset.StandardCharsets.UTF_8));
        }
        return lines;
    }

    /** 写调用拒绝、写后抛异常与读回异常都退款；已写现场不因退款被撤销。 */
    @Test
    public void paidWriteFailuresRefundOnceEvenWhenTheWorldChanged() throws Exception {
        for (int failureKind = 0; failureKind < 2; failureKind++) {
            try (club.heiqi.qz_architect.integration.minecraft.RegisteredPriceFixture cost =
                new club.heiqi.qz_architect.integration.minecraft.RegisteredPriceFixture(false)) {
            File dir = Files.createTempDirectory("placement-refund-").toFile();
            ShellWorld world = world(0, dir);
            ShellPlayer player = player(server("tester"), world, "tester", 0);
            ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
            Projection projection = forcedProjection();
            Item item = cost.first;
            MaterialIdentity key = MaterialIdentities.requirementOf(RequiredItemStack.of(item, 0, null)).sample();
            jobCostResolver = cost.resolver;
            BuildJob job = job(player, world, projection, new FakeCursor(1, 1, 1, true),
                state -> new ResolvedBlockState(SHELL_BLOCK, 0), new RecordingModeAdapter());
            UnitChargeReceipt[] charged = new UnitChargeReceipt[1];
            final int kind = failureKind;
            world.rejectedWriteAt = kind == 0 ? "0,64,0" : null;
            world.afterWrite = () -> {
                assertEquals("首个世界副作用前已经完整扣账", 2L, job.counters().getCharged());
                assertEquals(0L, projection.getBuffer().amountOf(key));
                charged[0] = pendingReceipt(job);
                if (kind == 1) {
                    throw new IllegalStateException("写入已改变世界后抛出");
                }
            };
            drive(job, 256);
            assertTrue(isDone(job));
            assertEquals(Status.PLACEMENT_FAILED, recorder.status);
            assertEquals(2L, job.counters().getCharged());
            assertEquals(2L, job.counters().getRefunded());
            assertEquals(0L, job.counters().getNetConsumed());
            assertEquals(2L, projection.getBuffer().amountOf(key));
            assertEquals("写过的现场始终保留", 1, world.blocks.size());
            assertEquals(UnitChargeReceipt.Settlement.REFUNDED, charged[0].getSettlement());
            assertEquals("拒绝或异常均没有成功写回执，不能冒称已证明变化",
                UnitChargeReceipt.WorldChangeEvidence.UNKNOWN, charged[0].getWorldChangeEvidence());
            job.abortWithoutRollback();
            job.step(PlacementJobTest.tickBudget());
            assertEquals("重复异常/中止不会重复退款", 2L, job.counters().getRefunded());
            assertEquals("退款不改累计来源供入", Long.valueOf(2L), projection.getSuppliedTotals().get(key));
            job.releaseResources();
            }
        }
    }

    @Test
    public void multiItemUnitChargesTogetherAndRefundsOnlyOnce() throws Exception {
        try (club.heiqi.qz_architect.integration.minecraft.RegisteredPriceFixture cost =
            new club.heiqi.qz_architect.integration.minecraft.RegisteredPriceFixture()) {
            ShellWorld world = world(0, Files.createTempDirectory("placement-multi-refund-").toFile());
            ShellPlayer player = player(server("tester"), world, "tester", 0);
            ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
            Projection projection = forcedProjection();
            jobCostResolver = cost.resolver;
            BuildJob job = job(player, world, projection, new FakeCursor(1, 1, 1, true),
                state -> new ResolvedBlockState(SHELL_BLOCK, 0), new RecordingModeAdapter());
            long total = cost.price.requirements().values().stream().mapToLong(Long::longValue).sum();
            world.afterWrite = () -> {
                assertEquals("首个副作用前扣掉整个需求集合", total, job.counters().getCharged());
                assertTrue(projection.getBuffer().isEmpty());
                throw new IllegalStateException("收费后写入失败");
            };
            drive(job, 256);
            assertEquals(Status.PLACEMENT_FAILED, recorder.status);
            assertEquals(total, job.counters().getRefunded());
            for (Map.Entry<club.heiqi.qz_architect.blueprint.projection.MaterialRequirement, Long> item : cost.price.requirements().entrySet()) {
                assertEquals(item.getValue().longValue(), projection.getBuffer().amountOf(item.getKey().sample()));
            }
            job.abortWithoutRollback();
            job.step(tickBudget());
            assertEquals("重复收口不重复退款", total, job.counters().getRefunded());
            job.releaseResources();
        }
    }

    @Test
    public void missingOnePriceItemPreventsEveryWorldWriteAndCharge() throws Exception {
        try (club.heiqi.qz_architect.integration.minecraft.RegisteredPriceFixture cost =
            new club.heiqi.qz_architect.integration.minecraft.RegisteredPriceFixture()) {
            ShellWorld world = world(0, Files.createTempDirectory("placement-multi-shortage-").toFile());
            ShellPlayer player = player(server("tester"), world, "tester", 0);
            ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
            Projection projection = forcedProjection();
            RecordingModeAdapter mode = new RecordingModeAdapter();
            mode.skippedKey = cost.price.items().get(1).requirement().sample();
            jobCostResolver = cost.resolver;
            BuildJob job = job(player, world, projection, new FakeCursor(1, 1, 1, true),
                state -> new ResolvedBlockState(SHELL_BLOCK, 0), mode);
            drive(job, 256);
            assertEquals(Status.NOT_ENOUGH_ITEMS, recorder.status);
            assertTrue(world.blocks.isEmpty());
            assertEquals(0L, job.counters().getCharged());
            assertEquals(0L, job.counters().getRefunded());
            assertEquals(2L, projection.getBuffer().amountOf(cost.price.items().get(0).requirement().sample()));
            job.releaseResources();
        }
    }

    /** 伙伴被拒即退整组，锚点残件与跨成员积累的变化证据均保留。 */
    @Test
    public void aFailedPartnerRefundsTheWholeGroupAndKeepsItsAnchor() throws Exception {
        ShellWorld world = world(0, Files.createTempDirectory("placement-half-group-").toFile());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Projection projection = groupProjection();
        Item item = new Item().setUnlocalizedName("test:half_group");
        jobCostResolver = CostSeamTestBridge.resolverWithItem(item);
        GroupCursor group = new GroupCursor(2, 1, 1)
            .member(0L, 1, 0, 0, true).member(1L, -1, 0, 0, false);
        BuildJob job = job(player, world, projection, group,
            state -> new ResolvedBlockState(SHELL_BLOCK, 0), new RecordingModeAdapter());
        UnitChargeReceipt[] charged = new UnitChargeReceipt[1];
        world.afterWrite = () -> {
            charged[0] = pendingReceipt(job);
            // 首成员成功，下一成员的写调用明确拒绝。
            world.rejectedWriteAt = "1,64,0";
            world.ignoreWrites = true;
        };
        drive(job, 256);
        assertEquals(Status.PLACEMENT_FAILED, recorder.status);
        assertEquals("整组只收一件", 1L, job.counters().getCharged());
        assertEquals("半组退整组原扣款", 1L, job.counters().getRefunded());
        assertEquals(0L, job.counters().getNetConsumed());
        assertEquals("锚点残件不回滚", 1, world.blocks.size());
        assertSame(SHELL_BLOCK, world.blocks.get("0,64,0"));
        assertEquals(UnitChargeReceipt.WorldChangeEvidence.CHANGED, charged[0].getWorldChangeEvidence());
        job.releaseResources();
    }

    /** 中止按调用完成记录结算；外界补齐也不能把尚未完成恢复的单元补判成功。 */
    @Test
    public void abortRefundsPendingGroupsWithoutReadingTheWorld() throws Exception {
        for (boolean completedByOthers : new boolean[] { false, true }) {
            ShellWorld world = world(0, Files.createTempDirectory("placement-abort-decision-").toFile());
            ShellPlayer player = player(server("tester"), world, "tester", 0);
            ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
            Projection projection = groupProjection();
            jobCostResolver = CostSeamTestBridge.resolverWithItem(new Item().setUnlocalizedName("test:abort"));
            GroupCursor group = new GroupCursor(2, 1, 1)
                .member(0L, 1, 0, 0, true).member(1L, -1, 0, 0, false);
            BuildJob job = job(player, world, projection, group,
                state -> new ResolvedBlockState(SHELL_BLOCK, 1), new RecordingModeAdapter());
            advanceTo(job, Stage.FINALIZE);
            UnitChargeReceipt charged = pendingReceipt(job);
            assertEquals(UnitChargeReceipt.WorldChangeEvidence.CHANGED, charged.getWorldChangeEvidence());
            world.blocks.remove("1,64,0");
            job.abortWithoutRollback();
            assertFalse("中止请求不能提前发布终态", isDone(job));
            assertEquals(0L, job.counters().getRefunded());
            if (completedByOthers) {
                world.blocks.put("1,64,0", SHELL_BLOCK);
            }
            world.forbidBlockRead = true;
            drive(job, 256);
            assertTrue(isDone(job));
            assertEquals(1L, job.counters().getRefunded());
            assertEquals(0L, job.counters().getNetConsumed());
            assertEquals(UnitChargeReceipt.Settlement.REFUNDED, charged.getSettlement());
            assertEquals("跨 tick 保留先前变化证据", UnitChargeReceipt.WorldChangeEvidence.CHANGED,
                charged.getWorldChangeEvidence());
            assertEquals("接管不额外发送 BUILD 终态回执", 0, recorder.calls);
            job.releaseResources();
        }
    }

    /** step 外层异常也必须走同一收尾，不能先发终态后退款。 */
    @Test
    public void aStepFailureSettlesOtherPendingUnitsBeforeReporting() throws Exception {
        ShellWorld world = world(0, Files.createTempDirectory("placement-step-refund-").toFile());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        jobCostResolver = CostSeamTestBridge.resolverWithItem(new Item().setUnlocalizedName("test:step"));
        boolean[] failNextResolution = new boolean[1];
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 1, 1), state -> {
            if (failNextResolution[0]) {
                failNextResolution[0] = false;
                throw new IllegalStateException("段扫描解析失败");
            }
            return new ResolvedBlockState(SHELL_BLOCK, 1);
        }, new RecordingModeAdapter());
        advanceTo(job, Stage.FINALIZE);
        world.blocks.remove("0,64,0");
        failNextResolution[0] = true;
        job.step(PlacementJobTest.tickBudget());
        assertEquals("尚有未决凭据不得先报告终态", 0, recorder.calls);
        drive(job, 256);
        assertEquals(Status.PLACEMENT_FAILED, recorder.status);
        assertEquals("尚未完成FINALIZE的单元均退款", 2L, job.counters().getRefunded());
        assertEquals("不通过世界匹配补判成功", 0L, job.counters().getNetConsumed());
        assertEquals(1, recorder.calls);
        job.releaseResources();
    }

    /** metadata 已精确恢复，随后的 TE 恢复异常仍退原扣款，不能拿成品外观否定失败。 */
    @Test
    public void aTileEntityFinalizeFailureRefundsAfterMetadataWasRestored() throws Exception {
        ShellWorld world = world(0, Files.createTempDirectory("placement-te-finalize-").toFile());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        jobCostResolver = CostSeamTestBridge.resolverWithItem(new Item().setUnlocalizedName("test:te_failure"));
        net.minecraft.nbt.NBTTagCompound nbt = new net.minecraft.nbt.NBTTagCompound();
        nbt.setString("id", "test:finalize_probe");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        net.minecraft.nbt.CompressedStreamTools.write(nbt, new java.io.DataOutputStream(bytes));
        FakeCursor cursor = new FakeCursor(1, 1, 1, true);
        cursor.components = new ComponentData[] { new ComponentData(ComponentData.BLOCK_ENTITY,
            ComponentData.MINECRAFT_1_7_10_NBT, null, bytes.toByteArray()) };
        BuildJob job = job(player, world, forcedProjection(), cursor,
            state -> new ResolvedBlockState(SHELL_BLOCK, 1), new RecordingModeAdapter());
        advanceTo(job, Stage.FINALIZE);
        world.metadata.put("0,64,0", Integer.valueOf(0));
        world.afterMetadataWrite = () -> world.tileEntityReadFailure = new IllegalStateException("TE恢复失败");
        drive(job, 256);
        assertEquals(Status.PLACEMENT_FAILED, recorder.status);
        assertEquals(Stage.FINALIZE, readField(job, "failureStage"));
        assertEquals("metadata 恢复结果保留", 1, world.getBlockMetadata(0, 64, 0));
        assertEquals(1, world.blocks.size());
        assertEquals(1L, job.counters().getRefunded());
        assertEquals(0L, job.counters().getNetConsumed());
        job.releaseResources();
    }

    /** 缺失组件是 KEEP；metadata 恢复之后不得因隐式移除再触碰 TE。 */
    @Test
    public void missingComponentDoesNotInvokeRemoveDuringFinalize() throws Exception {
        ShellWorld world = world(0, Files.createTempDirectory("placement-component-keep-").toFile());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(1, 1, 1),
            state -> new ResolvedBlockState(SHELL_BLOCK, 1), new RecordingModeAdapter());
        advanceTo(job, Stage.FINALIZE);
        world.metadata.put("0,64,0", Integer.valueOf(0));
        world.afterMetadataWrite = () -> world.tileEntityReadFailure = new AssertionError("KEEP 不得调用组件移除");
        advanceTo(job, Stage.VERIFY);
        world.tileEntityReadFailure = null;
        drive(job, 256);
        assertEquals(Status.SUCCESS, recorder.status);
        assertEquals(0L, job.counters().getRefunded());
        job.releaseResources();
    }

    /** 停机未加载区块按未知失败退款，不调用加载，不声称世界从未改变。 */
    @Test
    public void stoppingRefundsUnknownPendingTargetsWithoutLoadingChunks() throws Exception {
        ShellWorld world = world(0, Files.createTempDirectory("placement-stop-refund-").toFile());
        UnloadingProvider provider = new UnloadingProvider();
        setField(world, ShellWorld.class, "provider", provider.provider());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        jobCostResolver = CostSeamTestBridge.resolverWithItem(new Item().setUnlocalizedName("test:stop"));
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(1, 1, 1),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0), new RecordingModeAdapter());
        advanceTo(job, Stage.FINALIZE);
        UnitChargeReceipt charged = pendingReceipt(job);
        provider.missing = true;
        int loadsBefore = provider.loadCalls;
        job.rollbackImmediatelyForServerStop();
        assertTrue(isDone(job));
        assertEquals("停机不得加载缺失区块", loadsBefore, provider.loadCalls);
        assertEquals(1L, job.counters().getRefunded());
        assertEquals(0L, job.counters().getNetConsumed());
        assertEquals(1, world.blocks.size());
        assertEquals(UnitChargeReceipt.WorldChangeEvidence.CHANGED, charged.getWorldChangeEvidence());
        job.releaseResources();
    }

    private static void advanceTo(BuildJob job, Stage target) throws Exception {
        for (int tick = 0; tick < 128 && jobState(job).phase() != target && !isDone(job); tick++) {
            job.step(PlacementJobTest.tickBudget());
        }
        assertEquals("必须真实推进到目标阶段", target, jobState(job).phase());
    }

    private static UnitChargeReceipt pendingReceipt(BuildJob job) {
        try {
            Map<?, ?> pending = (Map<?, ?>) readField(job, "pendingUnits");
            assertFalse("前置：必须存在真实扣款凭据", pending.isEmpty());
            return (UnitChargeReceipt) readField(pending.values().iterator().next(), "receipt");
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    /**
     * <b>Q20：RELEASE 不得把 run 级"已开工"事实与安装单元 token 一起清空。</b>
     *
     * <p><b>为什么必须推进到 {@code DONE}</b>：{@code advanceStage} 的 do-while 在相位切换即退出
     * （{@code while (stage == entered && …)}），而 {@code enterPhase(Stage.RELEASE)} 发生在
     * {@code notifySegment} 内部——那一个 step 里 {@code releaseSegment()} 根本不会执行。旧写法在
     * {@code stage} 首次等于 RELEASE 时就退出，实际只钉住"进入 RELEASE 不清"，钉不住 RELEASE 处理器
     * （独立变异实测：把清除加回 {@code releaseSegment}，旧写法仍全绿）。</p>
     */
    @Test
    public void releaseDoesNotClearTheStartedFact() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        world.onBlockAccess = expireBudgetOnAccess(job);
        drive(job, 512);

        assertTrue("必须推进到 DONE，否则 RELEASE 处理器（releaseSegment）从未执行", isDone(job));
        assertEquals("RELEASE 不得把 run 级开工事实清空", Boolean.TRUE,
            readField(job, "worldWriteEntered"));
        job.releaseResources();
    }

    /**
     * <b>Q20：接管相位由"首个世界调用点之前置真的单调事实"决定——写前 CANCELLED、写后 INTERRUPTED。</b>
     *
     * <p>判据不能用阶段名或 placed&gt;0：API 可能已造成副作用却没有确认成品。</p>
     */
    @Test
    public void abortPhaseIsCancelledBeforeAnyWriteAndInterruptedAfter() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);

        BuildJob before = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        before.step(PlacementJobTest.tickBudget());
        assertEquals("前置：还没调用过世界 API", Boolean.FALSE, readField(before, "worldWriteEntered"));
        assertEquals("写前接管是 CANCELLED", RunPhase.CANCELLED, before.abortPhase());
        before.releaseResources();

        BuildJob after = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 0));
        for (int tick = 0; tick < 64 && !Boolean.TRUE.equals(readField(after, "worldWriteEntered"));
            tick++) {
            after.step(PlacementJobTest.tickBudget());
        }
        assertEquals("前置：已经调用过世界 API", Boolean.TRUE, readField(after, "worldWriteEntered"));
        assertEquals("写后接管是 INTERRUPTED", RunPhase.INTERRUPTED, after.abortPhase());
        after.releaseResources();
    }

    /**
     * <b>失败现场采集自己出错（Exception 面）时，根因一个字段都不能丢</b>。
     *
     * <p>现场摘要要读世界（可能触发区块加载、实体 NBT 反序列化），这条路径上的失败与"放置失败"是两回事：
     * 拿它当根因上报，会把真正的失败码换成一个诊断故障的栈。做法：让写权限检查先产生
     * ADVENTURE_DENIED（这条判定本身不读实体），同时让世界的实体读取恒抛。</p>
     */
    @Test
    public void diagnosticReadFailureKeepsTheFirstFailure() throws Exception {
        assertDiagnosticFailureKeepsTheRootCause(new IllegalStateException("tile entity read failed"));
    }

    /**
     * <b>同一个故障面里的 {@link Error} 分支</b>：诊断读实体时 {@code StackOverflowError} 与普通异常
     * 必须同等对待。
     *
     * <p>它不是假想分支——读实体 NBT 走的是嵌套结构反序列化，深层数据正是抛 {@code StackOverflowError}
     * 的地方。只兜 {@code Exception} 时它会穿到 {@code step()} 的兜底，把终态码换成
     * {@code MALFORMED_BLUEPRINT}，而首失败因为"相位已经记过"不再采——原始码与坐标一起丢，
     * 载荷变成空。这条用例就是为那次放行准备的（修复前它会红）。</p>
     */
    @Test
    public void diagnosticStackOverflowKeepsTheFirstFailure() throws Exception {
        assertDiagnosticFailureKeepsTheRootCause(new StackOverflowError("nested tile entity data"));
    }

    /**
     * <b>不属于引擎失败面的 {@link Error} 一律放行</b>——包括诊断自己抛的 {@link AssertionError}。
     *
     * <p>契约不是"任何诊断故障都保住根因"，而是"诊断的兜底面与引擎自身的失败面一致"：引擎接
     * {@code IOException / RuntimeException / LinkageError / StackOverflowError}，诊断就接这四类；
     * {@code AssertionError} 表示代码缺陷、{@code VirtualMachineError} 表示不可恢复状态——吞掉它们只会把
     * 必然暴露的问题变成一条"现场未采集"的 WARN。独立审查用反射实测过这条会逃出 tick，本用例把它钉住：
     * 谁把兜底列表扩成"所有 Error"，这里就会红。</p>
     *
     * <p>同时钉住"放行也不留半状态"：先采后置的顺序保证 {@code failureStage} 与 {@code firstFailure}
     * 都停留在"没写下过"。</p>
     */
    @Test
    public void occupiedForcedCellRecordsPermissionFailure() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.tileEntityReadFailure = new AssertionError("diagnostic assertion probe");
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter mode = new RecordingModeAdapter();
        mode.denyEditAtCall = 0;
        BuildJob job = job(player, world, forcedProjection(),
            new FakeCursor(1, 1, 1, true), state -> new ResolvedBlockState(SHELL_BLOCK, 0), mode);

        drive(job, 16);
        assertNotNull("强制单元权限拒绝必须记录失败相位", readField(job, "failureStage"));
        assertNotNull("强制单元权限拒绝必须记录首失败载荷", readField(job, "firstFailure"));
        job.releaseResources();
    }

    private void assertDiagnosticFailureKeepsTheRootCause(Throwable injected) throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.tileEntityReadFailure = injected;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter mode = new RecordingModeAdapter();
        mode.denyEditAtCall = 0;
        BuildJob job = job(player, world, projection(13L, false, allAirBlueprintQuietly(16)),
            new FakeCursor(1, 1, 1, true), state -> new ResolvedBlockState(SHELL_BLOCK, 0), mode);
        drive(job, 16);

        assertEquals(true, isDone(job));
        assertEquals("根因必须是权限拒绝，不能被诊断故障替换", Status.ADVENTURE_DENIED, recorder.status);
        assertEquals(ResultDetail.Kind.FAILURE, recorder.detail.getKind());
        FirstFailure root = recorder.detail.getFailure();
        assertEquals(Status.ADVENTURE_DENIED, root.getOriginalStatus());
        assertEquals(ProgressStage.PREFLIGHT, root.getStage());
        assertTrue("坐标必须照样带上", recorder.detail.isPositioned());
        assertEquals(0, recorder.detail.getX());
        assertEquals(64, recorder.detail.getY());
        assertEquals(0, recorder.detail.getZ());
        assertNotNull("诊断失败必须保留现场载荷", root.getExpectedActual());
        assertEquals("诊断失败的实际侧必须保留已观测空气", "minecraft:air/0 te=none", root.getExpectedActual().getActual());
        job.releaseResources();
    }

    /**
     * <b>失败保留现场、终态就是首失败原始码，且首失败载荷与可靠回执都不得被改写。</b>
     *
     * <p>旧实现把终态码改写成 当前实际首失败码（世界停在中间态）；2B 的 BUILD 不回滚，终态就是
     * 首失败原始码，但"最初为什么失败"（原始码 + 阶段 + 坐标 + 现场）仍必须原样在载荷里，并经协议往返。</p>
     */
    @Test
    public void incompleteRollbackIsReportedAsRollbackFailed() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.ignoreMetadata = true;
        world.rejectMetadata = true;
        world.ignoreAirWrites = true;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedBlockState(SHELL_BLOCK, 1));
        drive(job, 256);

        assertEquals(true, isDone(job));
        assertEquals("终态只回报一次", 1, recorder.calls);
        assertEquals("不回滚：终态就是首失败原始码", Status.PLACEMENT_FAILED, recorder.status);
        assertEquals("调用过世界 API：PARTIAL_ERROR", RunPhase.PARTIAL_ERROR, recorder.phase);
        assertEquals("世界保留首层写入的格，后层不能先装", 4, world.blocks.size());

        // 首失败载荷原样保留（不会被任何终态结论改写）
        assertEquals("终态载荷必须是首失败", ResultDetail.Kind.FAILURE, recorder.detail.getKind());
        FirstFailure root = recorder.detail.getFailure();
        assertEquals("不得覆盖原始码", Status.PLACEMENT_FAILED, root.getOriginalStatus());
        assertEquals("原始失败阶段必须是终局化", ProgressStage.FINALIZE, root.getStage());
        assertTrue("首失败必须带坐标", recorder.detail.isPositioned());
        ExpectedActual states = root.getExpectedActual();
        assertNotNull("现场必须采到（期望写 metadata=1、实际被世界吞成 0）", states);
        assertEquals("期望侧必须是蓝图要求的形态", "qz_architect:shell/1 te=none", states.getExpected());
        assertEquals("实际侧必须是世界当前的样子", "qz_architect:shell/0 te=none", states.getActual());

        // 终态往返：可靠性由回执承载，编解码不得丢掉这些字段里的任何一个
        Receipt roundTripped = BlueprintPlacementProtocol.decodeReceipt(
            BlueprintPlacementProtocol.encodeReceipt(
                Receipt.settled(Operation.BUILD, recorder.status, 1L, recorder.detail)));
        assertEquals(Status.PLACEMENT_FAILED, roundTripped.getStatus());
        ResultDetail shipped = roundTripped.getDetail();
        assertEquals(ResultDetail.Kind.FAILURE, shipped.getKind());
        // 独立预期值，不是"发送前与发送后自比"：坐标采错时自比恒真，采对才成立
        assertEquals("坐标必须指向终局化卡住的那一格", 0, recorder.detail.getX());
        assertEquals(64, recorder.detail.getY());
        assertEquals(0, recorder.detail.getZ());
        assertEquals(recorder.detail.getX(), shipped.getX());
        assertEquals(recorder.detail.getY(), shipped.getY());
        assertEquals(recorder.detail.getZ(), shipped.getZ());
        assertEquals(Status.PLACEMENT_FAILED, shipped.getFailure().getOriginalStatus());
        assertEquals(ProgressStage.FINALIZE, shipped.getFailure().getStage());
        assertEquals(states.getExpected(), shipped.getFailure().getExpectedActual().getExpected());
        assertEquals(states.getActual(), shipped.getFailure().getExpectedActual().getActual());
        job.releaseResources();
    }

    /**
     * F5（2B 窗口形态）：BUILD 的活动窗口必须<b>有界</b>——每 tick 发起的加载数不超过
     * {@code chunksPerTick}，同一时刻驻留的列不超过活动窗口列数；窗口取代了旧的"整份足迹一次性备齐"，
     * 因此本条的判据从"预算提高吞吐"改为"预算与窗口两个上界都不被突破，且仍把需要的列都备到"。
     */
    @Test
    public void chunkBudgetAboveOneActuallyRaisesPrefetchThroughput() throws Exception {
        java.lang.reflect.Field budgetField = ServerPlacementConfig.class.getDeclaredField("chunksPerTick");
        budgetField.setAccessible(true);
        Object previous = budgetField.get(null);
        try {
            for (int budget : new int[] { 1, 8 }) {
                budgetField.set(null, Integer.valueOf(budget));
                File dir = Files.createTempDirectory("placement-prefetch-").toFile();
                ShellWorld world = world(0, dir);
                UnloadingProvider provider = new UnloadingProvider();
                provider.missing = true;
                setField(world, ShellWorld.class, "provider", provider.provider());
                ShellPlayer player = player(server("tester"), world, "tester", 0);
                ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
                BuildJob job = job(player, world, forcedProjection(), new FakeCursor(16 * 8, 1, 1),
                    state -> new ResolvedBlockState(SHELL_BLOCK, 0));

                int windowColumns = ((Number) readField(job, "windowColumns")).intValue();
                int maxPerTick = 0;
                for (int tick = 0; tick < 256 && !isDone(job); tick++) {
                    int before = provider.loadCalls;
                    job.step(PlacementJobTest.tickBudget());
                    maxPerTick = Math.max(maxPerTick, provider.loadCalls - before);
                }

                assertTrue("高配置工作片峰值仍受有界闭包限制", maxPerTick <= 5);
                assertEquals("八列最终都要被真正加载（窗口轮换不放大总量），实测 " + provider.loadCalls,
                    8, provider.loadCalls);
                assertTrue("每 tick 发起的加载数不得超过配置值，实测 " + maxPerTick,
                    maxPerTick <= budget);
                assertTrue("窗口模式下预算只是上界，不得抬到窗口之外", maxPerTick <= windowColumns);
                job.releaseResources();
            }
        } finally {
            budgetField.set(null, previous);
        }
    }

    /**
     * F4：收尾释放必须尊重「当前有玩家在看这一列」。
     *
     * <p>修复前的实测（审查探针）：作业加载一列后玩家走近，收尾仍按历史 {@code ours} 请求卸载 ——
     * {@code watched=true, markedForUnload=true}，于是玩家脚下的列被排队卸载、随后又重载。修复后平台在
     * 标记前复查观察者与强制加载票据，同一路径必须不再请求卸载。</p>
     */
    @Test
    public void releaseDoesNotQueueUnloadForAChunkAPlayerIsWatching() throws Exception {
        File dir = Files.createTempDirectory("placement-release-watch-").toFile();
        ShellWorld world = world(0, dir);
        ReleaseRecordingProvider provider = new ReleaseRecordingProvider(world);
        setField(world, ShellWorld.class, "provider", provider);
        installChunkWatcher(world, 10, 10);

        PlacementChunkGate gate = PlacementChunkGate.openWindow(world,
            RegionBounds.at(160, 64, 160, 1, 1, 1), 1);
        assertFalse("缺列时不得直接放行", gate.ready(160, 160));
        gate.advance(tickBudget());
        assertTrue("供给层加载后必须放行", gate.ready(160, 160));

        gate.releaseAll();

        assertFalse("玩家正在看的列不得被排队卸载", provider.unloadRequested);
    }

    /** 只观察"有没有请求原版排队卸载"，不做 spawn 距离判定（判据本身由原版负责）。 */
    private static final class ReleaseRecordingProvider extends ChunkProviderServer {

        private boolean unloadRequested;

        private ReleaseRecordingProvider(WorldServer world) {
            super(world, null, null);
        }

        @Override
        public Chunk loadChunk(int chunkX, int chunkZ) {
            Chunk chunk = new EmptyChunk(worldObj, chunkX, chunkZ);
            loadedChunkHashMap.add(ChunkCoordIntPair.chunkXZ2Int(chunkX, chunkZ), chunk);
            loadedChunks.add(chunk);
            return chunk;
        }

        @Override
        public void unloadChunksIfNotNearSpawn(int chunkX, int chunkZ) {
            unloadRequested = true;
        }
    }

    /** 在原版存档卸载使用的观察者表里登记一条存在记录（{@code func_152621_a} 据此返回 true）。 */
    private static void installChunkWatcher(ShellWorld world, int chunkX, int chunkZ) throws Exception {
        PlayerManager manager = shell(PlayerManager.class);
        LongHashMap watchers = new LongHashMap();
        long key = (long) chunkX + 2147483647L | ((long) chunkZ + 2147483647L) << 32;
        watchers.add(key, shell(Class.forName("net.minecraft.server.management.PlayerManager$PlayerInstance")));
        setField(manager, PlayerManager.class, "playerInstances", watchers);
        setField(world, WorldServer.class, "thePlayerManager", manager);
    }

    /**
     * 可用性可切换的区块提供者替身：{@code missing} 为真时只有「本次加载过」的列才算存在。
     *
     * <p>它复现的是原版行为：{@code ChunkProviderServer.chunkExists} 只查内存哈希表，而
     * {@code loadChunk} 会读盘 / 生成并把列放回内存。</p>
     */
    private static final class UnloadingProvider {

        private boolean missing;
        private int loadCalls;
        private Runnable onLoad;
        private final Set<Long> loaded = new HashSet<Long>();

        private static long keyOf(int chunkX, int chunkZ) {
            return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
        }

        private IChunkProvider provider() {
            return (IChunkProvider) Proxy.newProxyInstance(
                IChunkProvider.class.getClassLoader(),
                new Class<?>[] { IChunkProvider.class },
                (proxy, method, args) -> {
                    if ("chunkExists".equals(method.getName())) {
                        long key = keyOf(((Integer) args[0]).intValue(), ((Integer) args[1]).intValue());
                        return !missing || loaded.contains(Long.valueOf(key));
                    }
                    if ("loadChunk".equals(method.getName())) {
                        long key = keyOf(((Integer) args[0]).intValue(), ((Integer) args[1]).intValue());
                        loadCalls++;
                        if (onLoad != null) {
                            onLoad.run();
                        }
                        loaded.add(Long.valueOf(key));
                        return null;
                    }
                    Class<?> type = method.getReturnType();
                    if (type == boolean.class) {
                        return Boolean.FALSE;
                    }
                    if (type == int.class) {
                        return Integer.valueOf(0);
                    }
                    if (type == List.class) {
                        return Collections.emptyList();
                    }
                    return null;
                });
        }
    }

    /** 反射调用作业的私有方法（只在用例里用，生产代码不为测试开任何接缝）。 */
    private static Object invoke(Object target, String name, Class<?>[] types, Object[] args) throws Exception {
        java.lang.reflect.Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
    }

    /** 推着作业跑到终态（上限只用于防止活锁把测试挂死）。 */
    private static void drive(BuildJob job, int maxTicks) throws Exception {
        for (int tick = 0; tick < maxTicks && !isDone(job); tick++) {
            job.step(PlacementJobTest.tickBudget());
        }
    }

    /**
     * 账本用的方块身份替身：纯 JVM 里没有方块注册表，用合成名顶上。
     *
     * <p>生产实现 {@code MinecraftBlockIdentity} 仍走 {@code Block.blockRegistry}；这条替身只让「记账 → 回滚」
     * 这段可以在仓内被驱动——独立审查实测此前整条写入链因为记账抛错而从未执行过。</p>
     */
    private static final class FakeBlockIdentity implements BlockIdentityResolver {

        @Override
        public String nameOf(Block block) {
            return block == null ? "qz_architect:air" : "qz_architect:shell";
        }

        @Override
        public boolean knows(String blockName) {
            return true;
        }

        @Override
        public Block blockOf(String blockName) {
            return "qz_architect:shell".equals(blockName) ? SHELL_BLOCK : null;
        }
    }

    /** 不碰方块注册表的假游标：所有格都是「可放置的空状态」。 */
    private static final class FakeCursor implements PlacementCursorSource {

        private final long sizeX;
        private final long sizeY;
        private final long sizeZ;
        private final Set<Long> contentSlots;
        private ComponentData[] components = new ComponentData[0];

        private FakeCursor(long sizeX, long sizeY, long sizeZ) {
            this(sizeX, sizeY, sizeZ, Collections.<Long>emptySet());
        }

        private FakeCursor(long sizeX, long sizeY, long sizeZ, boolean firstSlotHasContent) {
            this(sizeX, sizeY, sizeZ, firstSlotHasContent
                ? Collections.singleton(Long.valueOf(0L)) : Collections.<Long>emptySet());
        }

        private FakeCursor(long sizeX, long sizeY, long sizeZ, Set<Long> contentSlots) {
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
            this.contentSlots = new HashSet<Long>(contentSlots);
        }

        @Override
        public TransformedDimensions getDimensions() {
            return new TransformedDimensions(sizeX, sizeY, sizeZ);
        }

        @Override
        public long getVolume() {
            return sizeX * sizeY * sizeZ;
        }

        @Override
        public long localX(long index) {
            return index % sizeX;
        }

        @Override
        public long localZ(long index) {
            return (index / sizeX) % sizeZ;
        }

        @Override
        public long localY(long index) {
            return index / (sizeX * sizeZ);
        }

        @Override
        public boolean isEmpty(long index) {
            return !contentSlots.contains(Long.valueOf(index));
        }

        @Override
        public PlacementSlot get(long index) {
            if (contentSlots.contains(Long.valueOf(index))) {
                // 非 force 模式下只有非空格才算「可放置内容」；解析交给注入的假解析器，不碰注册表
                return PlacementSlot.supported(new BlueprintContent(BlueprintState.content(LegacyBlockStateEncoding.SCHEMA, ContentId.parse("qz_architect:probe"), new ContentId[0],
                        new club.heiqi.qz_architect.blueprint.model.StateValue[0]), components));
            }
            return PlacementSlot.supported(new BlueprintContent(BlueprintState.empty(), new ComponentData[0]));
        }
    }

    /**
     * 有限装配组替身：在目标局部坐标下给出伙伴偏移，并回答规范锚点。
     *
     * <p>它让"整组语义"在纯 JVM 里可达——核心 {@link ScopedPlacementCursor} 只依赖
     * {@link PlacementGroupSource} 端口，不需要方块注册表；Q14 的 kind 白名单仍由平台侧完成。</p>
     */
    private static final class GroupCursor implements PlacementCursorSource, PlacementGroupSource {

        private final long sizeX;
        private final long sizeY;
        private final long sizeZ;
        private final Map<Long, int[]> offsets = new java.util.HashMap<Long, int[]>();
        private final Set<Long> anchors = new HashSet<Long>();

        private GroupCursor(long sizeX, long sizeY, long sizeZ) {
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
        }

        /** 登记一个成员：偏移是本格目标局部坐标下相对伙伴的偏移。 */
        private GroupCursor member(long index, int dx, int dy, int dz, boolean anchor) {
            offsets.put(Long.valueOf(index), new int[] { dx, dy, dz });
            if (anchor) {
                anchors.add(Long.valueOf(index));
            }
            return this;
        }

        @Override
        public TransformedDimensions getDimensions() {
            return new TransformedDimensions(sizeX, sizeY, sizeZ);
        }

        @Override
        public long getVolume() {
            return sizeX * sizeY * sizeZ;
        }

        @Override
        public long localX(long index) {
            return index % sizeX;
        }

        @Override
        public long localZ(long index) {
            return (index / sizeX) % sizeZ;
        }

        @Override
        public long localY(long index) {
            return index / (sizeX * sizeZ);
        }

        @Override
        public boolean isEmpty(long index) {
            return !offsets.containsKey(Long.valueOf(index));
        }

        @Override
        public PlacementSlot get(long index) {
            // 组员给"有内容"的目标状态，其余格给空状态：非强制投影下空网格子按"已匹配"跳过，
            // 于是断言只落在组本身（写了几格、收几次费）。
            if (offsets.containsKey(Long.valueOf(index))) {
                return PlacementSlot.supported(new BlueprintContent(BlueprintState.content(LegacyBlockStateEncoding.SCHEMA, ContentId.parse("qz_architect:group_probe"), new ContentId[0],
                        new club.heiqi.qz_architect.blueprint.model.StateValue[0]), new ComponentData[0]));
            }
            return PlacementSlot.supported(new BlueprintContent(BlueprintState.empty(), new ComponentData[0]));
        }

        @Override
        public int[] targetPartnerOffset(long targetLinearIndex) {
            int[] offset = offsets.get(Long.valueOf(targetLinearIndex));
            return offset == null ? null : offset.clone();
        }

        @Override
        public boolean isCanonicalAnchor(long targetLinearIndex) {
            return anchors.contains(Long.valueOf(targetLinearIndex));
        }
    }

    /** 六方向实际写世界，层间六相位完整；低/高配置的真实持有列不随全域增长。 */
    @Test
    public void allDirectionsBuildEveryWorldLayerWithBoundedChunks() throws Exception {
        Field resident = ServerPlacementConfig.class.getDeclaredField("maxResidentChunks");
        resident.setAccessible(true);
        Object previous = resident.get(null);
        try {
            for (int ceiling : new int[] { 2, 8 }) {
                resident.set(null, Integer.valueOf(ceiling));
                for (int axis = 0; axis < 3; axis++) {
                    for (club.heiqi.qz_architect.blueprint.placement.LayerOrder.Direction direction
                        : club.heiqi.qz_architect.blueprint.placement.LayerOrder.Direction.values()) {
                        club.heiqi.qz_architect.blueprint.placement.LayerOrder order =
                            new club.heiqi.qz_architect.blueprint.placement.LayerOrder(axis, direction);
                        ShellWorld world = world(0, Files.createTempDirectory("layer-build").toFile());
                        world.writeOrder = new ArrayList<String>();
                        UnloadingProvider provider = new UnloadingProvider();
                        provider.missing = true;
                        setField(world, ShellWorld.class, "provider", provider.provider());
                        ShellPlayer player = player(server("tester"), world, "tester", 0);
                        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
                        // 真实非立方源蓝图旋转后成为18×2×2；施工方向必须是目标世界轴，不能再旋转一次。
                        BlueprintHeader header = new BlueprintHeader(ContentId.parse("qz_architect:layer_probe"),
                            "layer-probe", 2, 2, 18, 0, 0, 0);
                        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 1);
                        for (int i = 0; i < CubicCell.VOLUME; i++) ids.append(0);
                        CubicCell cell = new CubicCell(new BlueprintState[] { BlueprintState.empty() }, ids.freeze());
                        Blueprint blueprint = Blueprint.builder(header).append(cell).append(cell).build();
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        QzbpCodec.write(blueprint, bytes);
                        OrthogonalTransform transform = OrthogonalTransform.quarterTurnY();
                        TransformedPlacementCursor source = new TransformedPlacementCursor(blueprint, transform,
                            club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport.rules());
                        assertEquals(18L, source.getDimensions().getSizeX());
                        assertEquals(2L, source.getDimensions().getSizeZ());
                        RegionBounds bounds = RegionBounds.at(-17, 64, 15,
                            source.getDimensions().getSizeX(), source.getDimensions().getSizeY(),
                            source.getDimensions().getSizeZ());
                        Projection projection = new Projection(12L, "owner", "tester", 0, -17, 64, 15,
                            transform, order, PlacementMode.STRICT, true, bytes.toByteArray(), 0L);
                        ScopedPlacementCursor cursor = new ScopedPlacementCursor(source, PlacementScope.full(18, 2, 2), source);
                        RecordingModeAdapter adapter = new RecordingModeAdapter();
                        jobCostResolver = CostSeamTestBridge.resolverWithItem(new Item().setUnlocalizedName("test:layers"));
                        BuildJob job = new BuildJob(player, projection, world, cursor, bounds, runIdentity(projection),
                            OBSERVATIONS, FAKE_IDENTITY, state -> new ResolvedBlockState(SHELL_BLOCK, 0),
                            new MinecraftTileEntityDataAdapter(), adapter, jobCostResolver, escrowPort(player, adapter), recorder);
                        int frozenWindow = ((Number) readField(job, "windowColumns")).intValue();
                        assertEquals(ceiling < 5 ? 2 : 5, frozenWindow);
                        // 当前运行降配置保留已经冻结的闭包 floor，后续构造重新取最新配置。
                        resident.set(null, Integer.valueOf(2));
                        int peak = 0;
                        long lastLayer = -1L;
                        for (int tick = 0; tick < 2048 && !isDone(job); tick++) {
                            job.step(PlacementJobTest.tickBudget());
                            peak = Math.max(peak, outstandingDemands(job));
                            ChunkSupply.Snapshot snapshot = supplySnapshot(job);
                            assertEquals(snapshot.total(), snapshot.ready() + snapshot.loading() + snapshot.waiting()
                                + snapshot.failed() + snapshot.retired());
                            assertTrue(snapshot.waiting() >= 0L);
                            RunSnapshot reading = job.progressReading(1L);
                            assertEquals(order, reading.getLayerOrder());
                            assertTrue(reading.getLayerIndex() >= lastLayer);
                            lastLayer = reading.getLayerIndex();
                        }
                        assertTrue("有界推进必须结束", isDone(job));
                        assertEquals(Status.SUCCESS, recorder.status);
                        assertEquals(72, world.blocks.size());
                        assertEquals(72L, job.counters().getCharged());
                        assertEquals(72L, job.progressReading(1L).getDone());
                        assertTrue(peak <= (ceiling < 5 ? 2 : 5));
                        assertEquals(0, outstandingDemands(job));
                        int previousLayer = direction == club.heiqi.qz_architect.blueprint.placement.LayerOrder.Direction.ASCENDING
                            ? Integer.MIN_VALUE : Integer.MAX_VALUE;
                        Set<String> unique = new HashSet<String>();
                        for (String coordinate : world.writeOrder) {
                            if (!unique.add(coordinate)) continue;
                            int current = Integer.parseInt(coordinate.split(",")[axis]);
                            assertTrue("必须走完当前全域层再进入下一层", direction
                                == club.heiqi.qz_architect.blueprint.placement.LayerOrder.Direction.ASCENDING
                                ? current >= previousLayer : current <= previousLayer);
                            previousLayer = current;
                        }
                        assertEquals(72, unique.size());
                        job.releaseResources();
                        if (ceiling >= 5) {
                            BuildJob next = new BuildJob(player, projection, world, cursor, bounds, runIdentity(projection),
                                OBSERVATIONS, FAKE_IDENTITY, state -> new ResolvedBlockState(SHELL_BLOCK, 0),
                                new MinecraftTileEntityDataAdapter(), adapter, jobCostResolver, escrowPort(player, adapter), recorder);
                            assertEquals("降配置后的新运行实际选择两列单格片", 2,
                                ((Number) readField(next, "windowColumns")).intValue());
                            for (int tick = 0; tick < 2048 && !isDone(next); tick++) {
                                next.step(PlacementJobTest.tickBudget());
                                assertTrue(outstandingDemands(next) <= 2);
                            }
                            assertTrue(isDone(next));
                            assertEquals(0, outstandingDemands(next));
                            next.releaseResources();
                        }
                        resident.set(null, Integer.valueOf(ceiling));
                    }
                }
            }
        } finally {
            resident.set(null, previous);
            jobCostResolver = CostSeamTestBridge.resolverWithItem(null);
        }
    }

    /** 倒序先遇上半/伙伴时仍由规范锚点先写，一次收费，跨层伙伴本片立即刷新。 */
    @Test
    public void descendingGroupOwnershipKeepsCanonicalWriteAndImmediateNotification() throws Exception {
        for (int axis : new int[] { 0, 1, 2 }) {
            long sx = axis == 0 ? 18 : 1, sy = axis == 1 ? 2 : 1, sz = axis == 2 ? 18 : 1;
            long first = axis == 1 ? 0 : 15, second = first + 1;
            int dx = axis == 0 ? 1 : 0, dy = axis == 1 ? 1 : 0, dz = axis == 2 ? 1 : 0;
            GroupCursor groups = new GroupCursor(sx, sy, sz)
                .member(first, dx, dy, dz, true).member(second, -dx, -dy, -dz, false);
            ShellWorld world = world(0, Files.createTempDirectory("layer-group").toFile());
            world.writeOrder = new ArrayList<String>();
            world.notifications = new HashSet<String>();
            ShellPlayer player = player(server("tester"), world, "tester", 0);
            ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
            Projection seed = groupProjection();
            Projection projection = new Projection(seed.getId(), seed.getOwnerId(), seed.getOwnerName(),
                seed.getDimension(), 0, 64, 0, seed.getTransform(),
                new club.heiqi.qz_architect.blueprint.placement.LayerOrder(axis,
                    club.heiqi.qz_architect.blueprint.placement.LayerOrder.Direction.DESCENDING),
                seed.getMode(), seed.isForce(), seed.getQzbp(), seed.getCreatedAtMillis());
            RecordingModeAdapter adapter = new RecordingModeAdapter();
            jobCostResolver = CostSeamTestBridge.resolverWithItem(new Item().setUnlocalizedName("test:reverse_group"));
            BuildJob job = job(player, world, projection, groups, state -> new ResolvedBlockState(SHELL_BLOCK, 0), adapter);
            String anchor = groups.localX(first) + "," + (64 + groups.localY(first)) + "," + groups.localZ(first);
            String partner = groups.localX(second) + "," + (64 + groups.localY(second)) + "," + groups.localZ(second);
            boolean checked = false;
            for (int tick = 0; tick < 512 && !isDone(job); tick++) {
                job.step(PlacementJobTest.tickBudget());
                if (!checked && jobState(job).phase() == Stage.RELEASE && world.blocks.size() == 2) {
                    assertEquals(anchor, world.writeOrder.get(0));
                    assertEquals(partner, world.writeOrder.get(1));
                    assertTrue(world.notifications.contains(anchor));
                    assertTrue(world.notifications.contains(partner));
                    checked = true;
                }
            }
            assertTrue(checked);
            assertTrue(isDone(job));
            assertEquals(Status.SUCCESS, recorder.status);
            assertEquals(1L, job.counters().getCharged());
            assertEquals(2L, job.counters().getPlaced());
            assertEquals(2, world.blocks.size());
            job.releaseResources();
        }
        jobCostResolver = CostSeamTestBridge.resolverWithItem(null);
    }

    /** 强制模式投影：空状态也会被真的写下去。 */
    private static Projection forcedProjection() {
        return projection(12L, true, allAirBlueprintQuietly(16));
    }

    /**
     * 投影替身。
     *
     * <p>阶段机只关心"锚点 / 姿态 / 强制位 / 蓝图"这四件事，因此归属者 / 维度 / 层规格固定成常量；
     * 投影 id 由调用方给，用于把日志与断言对上同一份投影。</p>
     */
    private static Projection projection(long id, boolean force, byte[] qzbp) {
        return new Projection(
            id,
            "00000000-0000-0000-0000-0000000000aa",
            "Tester",
            0,
            0,
            64,
            0,
            OrthogonalTransform.identity(),
            null,
            PlacementMode.STRICT,
            force,
            qzbp,
            0L);
    }

    private static byte[] allAirBlueprintQuietly(int size) {
        try {
            return allAirBlueprint(size);
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    /** 任务12复用同一真实阶段机夹具；只替换宿主世界，存档使用临时目录中的真实 ProjectionStore。 */
    static final class FluidBuildFixture implements AutoCloseable {
        static {
            // WorldServer/Blocks 必须在临时宿主注册表换入前初始化，沿用原有 ShellWorld 的初始化次序。
            try { Class.forName("net.minecraft.world.WorldServer"); }
            catch (ClassNotFoundException failure) { throw new AssertionError(failure); }
        }
        final PlacementJobTest owner = new PlacementJobTest();
        final club.heiqi.qz_architect.integration.minecraft.FluidPlacementFixture registry =
            new club.heiqi.qz_architect.integration.minecraft.FluidPlacementFixture();
        final club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport rules =
            new club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport();
        final File directory = Files.createTempDirectory("fluid-build-").toFile();
        final Object previousDirectory;
        final ShellWorld world = world(0, directory);
        final ShellPlayer player = player(server("tester"), world, "tester", 0);
        final Projection projection = forcedProjection();
        final MaterialIdentity water = MaterialIdentities.identity("minecraft:water_bucket", 0, null);
        final MaterialIdentity bucket = MaterialIdentities.identity("minecraft:bucket", 0, null);
        java.util.function.Supplier<EffectOutcome> outcome;
        Runnable beforeWrite;
        int writes;
        BuildJob job;
        FluidBuildFixture(long supply) throws Exception {
            club.heiqi.qz_architect.integration.minecraft.MinecraftContributions.register(
                club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaFluidContainerAdapter.contributionId(),
                club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities.FLUID_CONTAINER,
                club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaFluidContainerAdapter::binding);
            rules.publish();
            previousDirectory = readField(ServerProjectionRegistry.getInstance(), "worldDirectory");
            setField(ServerProjectionRegistry.getInstance(), ServerProjectionRegistry.class, "worldDirectory", directory);
            ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
            if (supply > 0) projection.getBuffer().deposit(water, supply);
            owner.jobCostResolver = CostSeamTestBridge.resolverWithPrice(
                club.heiqi.qz_architect.integration.minecraft.MaterialPrice.ofFluid(
                    new club.heiqi.qz_architect.blueprint.fluid.FluidRequirement(ContentId.parse("minecraft:water"),
                        1000L, ContentId.parse("qz_architect:fluid_units"))));
            restart();
        }
        void restart() throws Exception {
            restart(new FakeCursor(1, 1, 1, true), owner.jobCostResolver);
        }
        void restart(PlacementCursorSource cursor, PlacementItemCostResolver pricing) throws Exception {
            owner.jobCostResolver = pricing;
            job = owner.job(player, world, projection, cursor, new PlacementStateResolver() {
                @Override public ResolvedBlockState resolve(BlueprintContent content) {
                    return new ResolvedBlockState(registry.water, 0);
                }
                @Override public boolean isLiquid(ResolvedBlockState state) { return state.getBlock() == registry.water; }
                @Override public club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation observeFluid(
                    ContentId id, ResolvedBlockState state) {
                    return isLiquid(state) ? club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation.source(
                        ContentId.parse("minecraft:water"), new club.heiqi.qz_architect.blueprint.model.StateValue[0]) : null;
                }
                @Override public EffectOutcome place(World target, int x, int y, int z, ResolvedBlockState state) {
                    if (beforeWrite != null) beforeWrite.run();
                    writes++;
                    return outcome == null ? PlacementStateResolver.super.place(target, x, y, z, state) : outcome.get();
                }
            }, club.heiqi.qz_architect.integration.minecraft.SurvivalModeAdapter.INSTANCE);
        }
        @SuppressWarnings("unchecked")
        ProjectionReadout readout() throws Exception {
            ServerProjectionRegistry server = ServerProjectionRegistry.getInstance();
            Map<Long, ProjectionJob> jobs = (Map<Long, ProjectionJob>) readField(server, "jobs");
            ProjectionJob previous = jobs.put(projection.getId(), job);
            try {
                java.lang.reflect.Method method = ServerProjectionRegistry.class.getDeclaredMethod("readoutOf", Projection.class, long.class);
                method.setAccessible(true);
                return (ProjectionReadout) method.invoke(server, projection, 1L);
            } finally {
                if (previous == null) jobs.remove(projection.getId());
                else jobs.put(projection.getId(), previous);
            }
        }
        void restoreStorage() throws Exception {
            setField(ServerProjectionRegistry.getInstance(), ServerProjectionRegistry.class, "worldDirectory", directory);
        }
        void supplyWater() { player.inventory.mainInventory[0] = MaterialIdentities.toStack(water, 1L); }
        boolean sourceEmpty() { return player.inventory.mainInventory[0] == null; }
        void drive() throws Exception { PlacementJobTest.drive(job, 64); }
        void until(Stage phase) throws Exception { advanceTo(job, phase); }
        Stage phase() { return (Stage) job.lifecycle().state().phase(); }
        int terminalCalls() { return owner.recorder.calls; }
        Status status() { return owner.recorder.status; }
        void setPresent() { world.blocks.put("0,64,0", registry.water); }
        void clearWorld() { world.blocks.clear(); }
        boolean hasWorld() { return !world.blocks.isEmpty(); }
        Projection disk() { List<Projection> values = ProjectionStore.loadAll(directory); return values.isEmpty() ? null : values.get(0); }
        void breakStorage() throws Exception {
            File unavailable = new File(directory, "not-directory");
            Files.write(unavailable.toPath(), new byte[] {1});
            setField(ServerProjectionRegistry.getInstance(), ServerProjectionRegistry.class, "worldDirectory", unavailable);
        }
        @Override public void close() throws Exception {
            job.releaseResources();
            setField(ServerProjectionRegistry.getInstance(), ServerProjectionRegistry.class, "worldDirectory", previousDirectory);
            rules.close(); registry.close();
            try (java.util.stream.Stream<java.nio.file.Path> paths = Files.walk(directory.toPath())) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (java.io.IOException failure) { throw new RuntimeException(failure); }
                });
            }
        }
    }

    // ------------------------------------------------------------------ 装配

    /** 非 static：终态记录器（{@link #recorder}）是每用例一份的实例状态。 */
    private BuildJob job(
        ShellPlayer player,
        ShellWorld world,
        Projection projection,
        PlacementStateResolver resolver) throws Exception {
        return job(player, world, projection, null, resolver);
    }

    private BuildJob job(
        ShellPlayer player,
        ShellWorld world,
        Projection projection,
        PlacementCursorSource fakeCursor,
        PlacementStateResolver resolver) throws Exception {
        return job(player, world, projection, fakeCursor, resolver, PlacementModeAdapterFactory.forPlayer(player));
    }

    /**
     * 建造的动态补料端口替身：复用统一来源转入与 S/B 信用提交，持久化端口在本组作业测试中成功。
     * 真实存储失败与撤回由平台接线回归覆盖，本夹具不提前向容器写入材料。
     */
    private static MaterialEscrow escrowPort(
        final ShellPlayer player, final PlacementModeAdapter modeAdapter) {
        return new MaterialEscrow() {

            @Override
            public Status escrow(Projection projection, MaterialRequirements required) {
                // 来源回执必须经真实信用提交后，安装作业才能看到对应余额与累计供入。
                return ServerProjectionRegistry.escrowForSegment(
                    projection,
                    required,
                    (escrowPlayer, escrowRequired) ->
                        modeAdapter.escrowMaterials(escrowPlayer,escrowRequired),
                    player, target -> true, () -> true);
            }
        };
    }

    /** 观测归属用的固定运行身份：attempt 必须为正、operation 必须是已知操作码。 */
    private static RunIdentity runIdentity(Projection projection) {
        return new RunIdentity(1, projection.getId(), Operation.BUILD.getCode(), 1L);
    }

    /** 同上，但注入指定的模式适配器（材料托管口径要按适配器断言）。 */
    private BuildJob job(
        ShellPlayer player,
        ShellWorld world,
        Projection projection,
        PlacementCursorSource fakeCursor,
        PlacementStateResolver resolver,
        PlacementModeAdapter modeAdapter) throws Exception {
        if (fakeCursor != null) {
            PlacementScope fakeScope = PlacementScope.full(
                fakeCursor.getDimensions().getSizeX(),
                fakeCursor.getDimensions().getSizeY(),
                fakeCursor.getDimensions().getSizeZ());
            return jobInScope(player, world, projection, fakeCursor, fakeScope, resolver, modeAdapter);
        }
        Blueprint blueprint = club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints
            .decode(projection.getQzbp(), club.heiqi.qz_architect.integration.ServerPlacementConfig.decodePolicy());
        TransformedPlacementCursor transformed = new TransformedPlacementCursor(
            blueprint, projection.getTransform(), club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport.rules());
        PlacementScope scope = PlacementScope.full(
            transformed.getDimensions().getSizeX(),
            transformed.getDimensions().getSizeY(),
            transformed.getDimensions().getSizeZ());
        ScopedPlacementCursor cursor = new ScopedPlacementCursor(transformed, scope);
        RegionBounds bounds = RegionBounds.at(
            0, 64, 0, cursor.getDimensions().getSizeX(), cursor.getDimensions().getSizeY(),
            cursor.getDimensions().getSizeZ());
        return new BuildJob(
            player,
            projection,
            world,
            cursor,
            bounds,
            runIdentity(projection),
            OBSERVATIONS,
            FAKE_IDENTITY,
            resolver,
            new MinecraftTileEntityDataAdapter(),
            modeAdapter,
            jobCostResolver,
            escrowPort(player, modeAdapter),
            recorder);
    }

    /**
     * 与 {@link #job} 同形，但注入指定的裁域：装配组的"域后完整性"要靠它构造"伙伴被裁掉一半"。
     *
     * <p><b>本夹具自行注入组端口，不代表生产接线</b>：第三参只在源游标真的实现
     * {@link PlacementGroupSource} 时给。生产 {@code ServerProjectionRegistry.fill} 传的是
     * {@code transformed}，那条接线<b>没有纯 JVM 判据</b>（需要方块注册表解析原版配对），只能靠审查与
     * 实机覆盖——把 {@code fill} 的第三参改回两参，本仓用例不会变红。此处如实登记，不写成"接线定点防线"。</p>
     */
    private BuildJob jobInScope(
        ShellPlayer player,
        ShellWorld world,
        Projection projection,
        PlacementCursorSource fakeCursor,
        PlacementScope scope,
        PlacementStateResolver resolver,
        PlacementModeAdapter modeAdapter) throws Exception {
        PlacementGroupSource groups = fakeCursor instanceof PlacementGroupSource
            ? (PlacementGroupSource) fakeCursor : null;
        ScopedPlacementCursor cursor = new ScopedPlacementCursor(fakeCursor, scope, groups);
        RegionBounds bounds = RegionBounds.at(
            0, 64, 0, cursor.getDimensions().getSizeX(), cursor.getDimensions().getSizeY(),
            cursor.getDimensions().getSizeZ());
        // 运行身份只用于观测归属，纯 JVM 用例给一个固定值即可（attempt 必须为正、operation 必须是已知码）
        return new BuildJob(player, projection, world, cursor, bounds,
            runIdentity(projection), OBSERVATIONS, FAKE_IDENTITY, resolver,
            new MinecraftTileEntityDataAdapter(), modeAdapter,
            jobCostResolver, escrowPort(player, modeAdapter), recorder);
    }

    /** 宽松（SKIP_UNPLACEABLE）投影：用于"整组跳过而非硬失败"的判据。 */
    private static Projection weakProjection() {
        return new Projection(14L, "00000000-0000-0000-0000-0000000000aa", "Tester", 0, 0, 64, 0,
            OrthogonalTransform.identity(), null, PlacementMode.SKIP_UNPLACEABLE, false,
            allAirBlueprintQuietly(16), 0L);
    }

    /** 非强制投影：只有组员（有内容）需要写，空网格子按"已匹配"跳过。 */
    private static Projection groupProjection() {
        return projection(13L, false, allAirBlueprintQuietly(16));
    }

    private static Projection blueprintProjection(byte[] qzbp) {
        return projection(11L, false, qzbp);
    }

    /** 全空气蓝图：没有任何可放置内容（用于「没有东西可放」与冲突路径）。 */
    private static byte[] allAirBlueprint(int size) throws Exception {
        BlueprintHeader header = header(size);
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 1);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(0);
        }
        CubicCell cell = new CubicCell(new BlueprintState[] { BlueprintState.empty() }, ids.freeze());
        return encode(header, cell);
    }


    private static BlueprintHeader header(int size) {
        return new BlueprintHeader(
            ContentId.parse("qz_architect:placement_job_test"), "placement-job-test", size, size, size, 0, 0, 0);
    }

    private static byte[] encode(BlueprintHeader header, CubicCell cell) throws Exception {
        Blueprint blueprint = Blueprint.builder(header).append(cell).build();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        QzbpCodec.write(blueprint, out);
        return out.toByteArray();
    }

    private static boolean isDone(BuildJob job) throws Exception {
        return "DONE".equals(String.valueOf(jobState(job).phase()));
    }

    /**
     * 记录材料托管的模式适配器替身。
     *
     * <p>生产实现按 GameType 分创造 / 生存 / 冒险（{@code PlacementModeAdapterFactory}）；本替身做两件事：
     * 返回实际转入回执并记下调用次数和缺口；<b>统一供料提交</b>负责真正记入 S/B，
     * 收口从容器扣料，容器空空如也时这条链会在提交点抛「does not cover」，
     * 那是替身造假而不是被测代码的问题。真实的物品栏搬运（{@code SurvivalModeAdapter.escrow}）由
     * {@code PlacementInventoryLogicTest} 覆盖。</p>
     */
    private static final class RecordingModeAdapter implements PlacementModeAdapter {

        private int restoreCalls;
        private int escrowCalls;
        private long lastRequestedTotal;
        /** 所有 escrow 调用携带的需求件数之和（多段时逐段累加；末次调用可能只带空需求）。 */
        private long escrowedTotal;
        /** 每个身份最多记进容器的量（用于构造"收口时容器不足"的场景）。 */
        private long bufferCap = Long.MAX_VALUE;
        /** 故意不记进容器的身份（用于构造"多条需求里有一条缺货"的场景）。 */
        private MaterialIdentity skippedKey;
        /** 第几次 {@code canEditAt} 调用返回拒绝（-1 ＝ 全放行）；用于让"后一个单元"在收费前失败。 */
        private int denyEditAtCall = -1;
        private int editCalls;

        @Override
        public boolean canEditAt(EntityPlayerMP player, WorldServer world, int x, int y, int z) {
            int call = editCalls++;
            return call != denyEditAtCall;
        }

        @Override
        public Escrow escrowMaterials(final EntityPlayerMP player, Map<club.heiqi.qz_architect.blueprint.projection.MaterialRequirement, Long> missing) {
            escrowCalls++;
            lastRequestedTotal = 0L;
            Map<MaterialIdentity, Long> transferred = new LinkedHashMap<MaterialIdentity, Long>();
            boolean complete = true;
            for (Map.Entry<club.heiqi.qz_architect.blueprint.projection.MaterialRequirement, Long> entry : missing.entrySet()) {
                lastRequestedTotal = Math.addExact(lastRequestedTotal, entry.getValue().longValue());
                MaterialIdentity key = entry.getKey().sample();
                long amount = skippedKey != null && skippedKey.equals(key) ? 0L
                    : Math.min(entry.getValue().longValue(), bufferCap);
                if (amount > 0L) {
                    transferred.put(key, Long.valueOf(amount));
                }
                complete &= amount == entry.getValue().longValue();
            }
            escrowedTotal = Math.addExact(escrowedTotal, lastRequestedTotal);
            // 替身只交出实际来源回执；S/B 必须由真实统一供料提交写入，不能由夹具预先造账。
            return new Escrow(complete ? InventoryVerdict.sufficient()
                : InventoryVerdict.shortage("partial test source"), transferred, () -> { });
        }

        @Override
        public boolean restoreTileEntityData(Block block, int metadata, ComponentData tileEntityData, boolean classifiedContainer) {
            restoreCalls++;
            return true;
        }

        @Override
        public String modeName() {
            return "recording";
        }
    }

    /** 终态端口的记录器（见 {@link #recorder}）。 */
    private static final class Recorder implements ProjectionSettled {

        private Status status;
        private RunPhase phase;
        private long placedBlocks;
        private ResultDetail detail = ResultDetail.none();
        private int calls;
        private Runnable afterSettlement;

        @Override
        public void settled(Status status, RunPhase phase, long placedBlocks, ResultDetail detail) {
            this.status = status;
            this.phase = phase;
            this.placedBlocks = placedBlocks;
            this.detail = detail;
            this.calls++;
            if (afterSettlement != null) afterSettlement.run();
        }
    }

    private static Object readField(Object target, String name) throws Exception {
        return field(target.getClass(), name).get(target);
    }

    /**
     * 读作业的活动窗口里当前还登记着的区块列数（有界性的直接观测点）。
     *
     * <p>走反射而不是给生产加访问器：这是测试侧对生产私有结构的观测，不引入测试专用接缝。</p>
     */
    private static int outstandingDemands(BuildJob job) throws Exception {
        Object gate = readField(job, "chunks");
        Object forward = readField(gate, "forward");
        Object supply = readField(forward, "supply");
        return ((Number) supply.getClass().getMethod("outstandingDemands").invoke(supply)).intValue();
    }

    /** 同上：读供给层的五桶读数，用来在真实作业路径上钉住"各桶之和 == 选区列数"。 */
    private static ChunkSupply.Snapshot supplySnapshot(BuildJob job) throws Exception {
        Object gate = readField(job, "chunks");
        Object forward = readField(gate, "forward");
        Object supply = readField(forward, "supply");
        return (ChunkSupply.Snapshot) supply.getClass().getMethod("snapshot").invoke(supply);
    }

    // ------------------------------------------------------------------ 空壳

    public static final class ShellBlock extends Block {
        private boolean hasTile;

        private ShellBlock() {
            super(null);
        }

        @Override
        public boolean hasTileEntity(int metadata) {
            return hasTile;
        }
    }

    public static final class ShellWorld extends WorldServer {

        private IChunkProvider provider;
        private ISaveHandler saveHandler;
        /** 未记录过的位置是否算空气：全空世界为 true；CONFLICT 用例置 false。 */
        private boolean air;
        /** 写入是否被世界忽略（false ＝ 正常记录）：用于制造写入后失败、驱动回滚链。 */
        private boolean ignoreWrites;
        /** 元数据是否被世界忽略（方块照记、元数据始终为 0）：用于让「写后复查」通过而让收口相位抓到不一致。 */
        private boolean ignoreMetadata;
        private boolean rejectMetadata;
        private boolean forbidBlockRead;
        private boolean allowAirRemoval;
        private boolean forbidMetadataRead;
        /** 指定坐标拒绝精确 metadata，其余单元仍能成功。 */
        private String ignoredMetadataAt;
        private String rejectedWriteAt;
        private Runnable afterWrite;
        private Runnable afterMetadataWrite;
        /** 是否忽略「写空气」（回滚的还原动作）：用于制造「回滚跑了但世界没还原」。 */
        private boolean ignoreAirWrites;
        /** 内存方块表：写入记录下来，读回同一份，好让「校验」相位真的能通过。 */
        private java.util.Map<String, Block> blocks;
        private java.util.Map<String, Integer> metadata;
        private Runnable onBlockAccess;
        /** 读实体要抛的异常；null 表示正常返回 null（诊断故障面：Exception 与 Error 都要能压）。 */
        private Throwable tileEntityReadFailure;
        private TileEntity tileEntity;
        /** 写入顺序（"锚点先写"这类顺序判据靠它；null 时只记账不记序）。 */
        private java.util.List<String> writeOrder;
        private Set<String> notifications;

        private ShellWorld() {
            super(null, null, "", 0, null, null);
        }

        private static String at(int x, int y, int z) {
            return x + "," + y + "," + z;
        }

        @Override
        public IChunkProvider getChunkProvider() {
            return provider;
        }

        @Override
        public ISaveHandler getSaveHandler() {
            return saveHandler;
        }

        @Override
        public boolean isAirBlock(int x, int y, int z) {
            if (onBlockAccess != null) {
                onBlockAccess.run();
            }
            return blocks.get(at(x, y, z)) == null && air;
        }

        @Override
        public Block getBlock(int x, int y, int z) {
            if (forbidBlockRead) throw new AssertionError("写后不得回读方块");
            if (onBlockAccess != null) {
                onBlockAccess.run();
            }
            return blocks.get(at(x, y, z));
        }

        @Override
        public int getBlockMetadata(int x, int y, int z) {
            if (forbidMetadataRead) throw new AssertionError("短路比较不得读取 metadata");
            Integer recorded = metadata.get(at(x, y, z));
            return recorded == null ? 0 : recorded.intValue();
        }

        @Override
        public TileEntity getTileEntity(int x, int y, int z) {
            if (tileEntityReadFailure instanceof Error) {
                // 失败现场摘要要读世界（可能触发区块加载 / 实体反序列化），这条路径上的失败与"放置失败"
                // 是两回事；让它可以失败，才能证明诊断故障不会替换掉根因。Error 面单独构造：
                // 反序列化嵌套 NBT 会抛 StackOverflowError，而它不是 Exception
                throw (Error) tileEntityReadFailure;
            }
            if (tileEntityReadFailure != null) {
                throw (RuntimeException) tileEntityReadFailure;
            }
            return tileEntity;
        }

        @Override
        public boolean setBlock(int x, int y, int z, Block block) {
            write(x, y, z, block, 0);
            return true;
        }

        @Override
        public boolean setBlock(int x, int y, int z, Block block, int meta, int flags) {
            assertTrue("普通 APPLY 必须静默写方块，REMOVE 清除使用宿主 flags=3",
                flags == 0 || (allowAirRemoval && block == null && flags == 3));
            write(x, y, z, block, meta);
            if (afterWrite != null) {
                afterWrite.run();
            }
            return !at(x, y, z).equals(rejectedWriteAt);
        }

        @Override
        public boolean setBlockMetadataWithNotify(int x, int y, int z, int meta, int flags) {
            write(x, y, z, blocks.get(at(x, y, z)), meta);
            if (afterMetadataWrite != null) {
                afterMetadataWrite.run();
            }
            return !rejectMetadata;
        }

        private void write(int x, int y, int z, Block block, int meta) {
            if (ignoreWrites || (ignoreAirWrites && block == null)) {
                // 制造「写下去了但世界没变」：apply 会因此以 PLACEMENT_FAILED 收口并进入回滚链
                return;
            }
            if (block == null) {
                blocks.remove(at(x, y, z));
                metadata.remove(at(x, y, z));
                return;
            }
            blocks.put(at(x, y, z), block);
            metadata.put(at(x, y, z), Integer.valueOf(
                ignoreMetadata || at(x, y, z).equals(ignoredMetadataAt) ? 0 : meta));
            if (writeOrder != null) {
                writeOrder.add(at(x, y, z));
            }
        }

        @Override
        public void markBlockForUpdate(int x, int y, int z) {
            if (notifications != null) notifications.add(at(x, y, z));
            if (onBlockAccess != null) {
                onBlockAccess.run();
            }
        }
    }

    public static final class ShellServer extends MinecraftServer {

        private boolean singlePlayer;
        private String owner;
        private ShellConfigManager manager;

        private ShellServer() {
            super(null, null);
        }

        @Override
        public boolean isSinglePlayer() {
            return singlePlayer;
        }

        @Override
        public String getServerOwner() {
            return owner;
        }

        @Override
        public ServerConfigurationManager getConfigurationManager() {
            return manager;
        }

        @Override
        public String shareToLAN(WorldSettings.GameType type, boolean allowCommands) {
            return "";
        }

        @Override
        public boolean isCommandBlockEnabled() {
            return false;
        }

        @Override
        public boolean isDedicatedServer() {
            return false;
        }

        @Override
        public WorldSettings.GameType getGameType() {
            return WorldSettings.GameType.SURVIVAL;
        }

        @Override
        public int getOpPermissionLevel() {
            return 0;
        }

        @Override
        public boolean func_152363_m() {
            return false;
        }

        @Override
        public net.minecraft.world.EnumDifficulty func_147135_j() {
            return net.minecraft.world.EnumDifficulty.PEACEFUL;
        }

        @Override
        public boolean canStructuresSpawn() {
            return false;
        }

        @Override
        public boolean isHardcore() {
            return false;
        }

        @Override
        protected boolean startServer() {
            return false;
        }
    }

    public static final class ShellConfigManager extends ServerConfigurationManager {

        private ShellConfigManager() {
            super(null);
        }
    }

    public static final class ShellPlayer extends EntityPlayerMP {

        private String name;
        private UUID id;

        private ShellPlayer() {
            super(null, null, null, null);
        }

        @Override
        public String getCommandSenderName() {
            return name;
        }

        @Override
        public UUID getUniqueID() {
            return id;
        }
    }

    public static final class ShellItemManager extends ItemInWorldManager {

        private ShellItemManager() {
            super(null);
        }

        @Override
        public WorldSettings.GameType getGameType() {
            return WorldSettings.GameType.SURVIVAL;
        }
    }

    public static final class ShellProvider extends WorldProvider {

        @Override
        public String getDimensionName() {
            return "shell";
        }
    }

    private static ShellServer server(String owner) throws Exception {
        ShellServer server = shell(ShellServer.class);
        server.singlePlayer = true;
        server.owner = owner;
        ShellConfigManager manager = shell(ShellConfigManager.class);
        setField(manager, ServerConfigurationManager.class, "playerEntityList", new ArrayList<Object>());
        setField(server, MinecraftServer.class, "serverConfigManager", manager);
        server.manager = manager;
        return server;
    }

    private static ShellWorld world(int dimension, File dir) throws Exception {
        ShellWorld world = shell(ShellWorld.class);
        // Unsafe.allocateInstance 不执行字段初始化器：空壳的每个实例字段都必须在这里显式赋值
        // （本用例第一版就栽在这里——air 默认 false，预检直接以 CONFLICT 收口而成功路径永远走不到；
        //  第二次栽在同一个坑上：笔者的台账里早已写过这条，仍然漏了两个集合字段）
        world.air = true;
        world.blocks = new java.util.HashMap<String, Block>();
        world.metadata = new java.util.HashMap<String, Integer>();
        world.writeOrder = new java.util.ArrayList<String>();
        ShellProvider provider = new ShellProvider();
        provider.dimensionId = dimension;
        setField(world, World.class, "provider", provider);
        world.provider = chunkProvider();
        world.saveHandler = (ISaveHandler) Proxy.newProxyInstance(
            ISaveHandler.class.getClassLoader(),
            new Class<?>[] { ISaveHandler.class },
            (proxy, method, args) -> {
                if ("getWorldDirectory".equals(method.getName())) {
                    return dir;
                }
                Class<?> type = method.getReturnType();
                if (type == boolean.class) {
                    return Boolean.FALSE;
                }
                if (type == int.class) {
                    return Integer.valueOf(0);
                }
                return null;
            });
        return world;
    }

    private static ShellPlayer player(
        ShellServer server,
        ShellWorld world,
        String name,
        int dimension) throws Exception {
        ShellPlayer player = shell(ShellPlayer.class);
        player.name = name;
        player.id = UUID.nameUUIDFromBytes(name.getBytes("UTF-8"));
        setField(player, Entity.class, "worldObj", world);
        setField(player, Entity.class, "dimension", Integer.valueOf(dimension));
        setField(player, Entity.class, "isDead", Boolean.FALSE);
        setField(player, EntityPlayerMP.class, "mcServer", server);
        setField(player, EntityPlayerMP.class, "theItemInWorldManager", shell(ShellItemManager.class));
        InventoryPlayer inventory = shell(InventoryPlayer.class);
        setField(inventory, InventoryPlayer.class, "mainInventory", new ItemStack[36]);
        setField(inventory, InventoryPlayer.class, "armorInventory", new ItemStack[4]);
        setField(player, net.minecraft.entity.player.EntityPlayer.class, "inventory", inventory);
        server.manager.playerEntityList.add(player);
        return player;
    }

    private static IChunkProvider chunkProvider() {
        return (IChunkProvider) Proxy.newProxyInstance(
            IChunkProvider.class.getClassLoader(),
            new Class<?>[] { IChunkProvider.class },
            (proxy, method, args) -> {
                if ("chunkExists".equals(method.getName())) {
                    return Boolean.TRUE;
                }
                Class<?> type = method.getReturnType();
                if (type == boolean.class) {
                    return Boolean.FALSE;
                }
                if (type == int.class) {
                    return Integer.valueOf(0);
                }
                if (type == List.class) {
                    return Collections.emptyList();
                }
                return null;
            });
    }

    private static <T> T shell(Class<T> type) throws ReflectiveOperationException {
        return type.cast(U.allocateInstance(type));
    }

    private static void setField(Object target, Class<?> owner, String name, Object value) throws Exception {
        Field f = field(owner, name);
        long offset = U.objectFieldOffset(f);
        if (f.getType() == int.class) {
            U.putInt(target, offset, ((Integer) value).intValue());
        } else if (f.getType() == boolean.class) {
            U.putBoolean(target, offset, ((Boolean) value).booleanValue());
        } else {
            U.putObject(target, offset, value);
        }
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Class<?> type = owner;
        while (type != null) {
            try {
                Field f = type.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException missing) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(owner.getName() + "." + name);
    }

    private static Unsafe unsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }
}