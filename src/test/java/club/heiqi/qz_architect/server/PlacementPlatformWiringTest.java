package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.job.JobState;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;
import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.PlacementCursorSource;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.blueprint.placement.ScopedPlacementCursor;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.ProjectionCodec;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.BlockIdentityResolver;
import club.heiqi.qz_architect.integration.minecraft.CostSeamTestBridge;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapterFactory;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.BuildJob;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.BuildJob.Stage;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import club.heiqi.qz_architect.integration.minecraft.RollbackNoticeStore;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.OperationRequest;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.ProjectionJob;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.ReceiptSink;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.registry.FMLControlledNamespacedRegistry;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.ItemInWorldManager;
import net.minecraft.server.management.ServerConfigurationManager;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.storage.ISaveHandler;
import sun.misc.Unsafe;

/**
 * <b>投影受理级接线的仓内防线</b>——覆盖 {@code ServerProjectionRegistry.create} / {@code operate} 的
 * 受理、拒绝与投影表语义。
 *
 * <p><b>为什么必须有它</b>：受理级此前在仓内<b>零覆盖</b>——回执（含拒绝码）全部在受理方法内部直连
 * 网络层，纯 JVM 里既没有通道也没有接缝，于是「作用域不符 / 超限 / 解码失败 / 投影不存在 / 非归属者 /
 * 批次过期」这些判据怎么改都不会有用例反应，而真实后果是「不该创建的创建了」或「该拒绝的没拒绝」。
 * 本类同时钉住<b>投影表</b>本身：多投影并存、取消后世界零变动、取消后文件真的消失。</p>
 *
 * <p><b>边界（如实声明）</b>：① 空壳世界一律空气、无 TE，因此不校验真实方块语义；② 纯 JVM 无方块注册表，
 * 生产状态解析器解不出目标状态 ⇒ 填充后的建造只会以失败收口并让投影退回"待填充"（成功路径由
 * {@code PlacementJobTest} 注入解析端口覆盖）；物品注册表虽只有一份空的 FML 注册表且不能就地撤销，
 * 但本类在 {@code @Before}/{@code @After} 里快照/清空/恢复注册表内容，因此材料身份的编解码在本类里
 * 走的是真实注册表路径，生产不为测试留旁路；③ <b>不覆盖</b>网络收发本身（通道在纯 JVM 里不存在，
 * 这里注入哑通道只为走通生产发送路径）；④ 空壳按本仓既有做法<b>每个接线用例自带一套</b>，
 * 不与作业级用例共享夹具。</p>
 */
public class PlacementPlatformWiringTest {

    private static final Unsafe U = unsafe();

    /**
     * 每个用例开始前记下静态通道与存档目录的原值。
     *
     * <p><b>口径订正</b>：这里不再"注入哑通道"——纯 JVM 里拿不到 {@code NetChannel} 的实现
     *（它是类不是接口，Proxy 代理不了），静默发送路径一律靠 {@code channel == null} 短路。
     * 需要断言发送内容的链路走各自的端口（如终态回执的 {@code TerminalReceipt}）。</p>
     */
    private club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport contentRules;

    @Before
    public void captureChannel() throws Exception {
        contentRules = new club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport();
        contentRules.publish();
        channelBefore = channelField().get(null);
        worldDirectoryBefore = registryWorldDirectory();
        installedRegistry = itemRegistryField().get(null);
        itemRegistryBefore = freshItemRegistry();
        copyItemRegistry(itemRegistryBefore, installedRegistry);
        copyItemRegistry(installedRegistry, freshItemRegistry());
        // H6 的运行期集合与节拍计数器不跨用例：否则前一个用例的 dirty / 节拍偏移会污染下一个
        dirtyProjectionsOf(manager()).clear();
        storageFailuresOf(manager()).clear();
        setField(manager(), ServerProjectionRegistry.class, "ticksSinceDirtyFlush", Integer.valueOf(0));
    }

    /** 每个用例结束都还原静态通道、物品注册表、终态回执端口、投影表与在途执行器，避免状态串场。 */
    @After
    public void releaseActiveJob() throws Exception {
        // 退出时仍让停机路径使用本次已绑定规则。
        channelField().set(null, channelBefore);
        resetTerminalReceipt();
        try {
            manager().onServerStopping();
        } finally {
            copyItemRegistry(installedRegistry, itemRegistryBefore);
        }
        projectionsOf(manager()).clear();
        jobsOf(manager()).clear();
        setField(manager(), ServerProjectionRegistry.class, "worldDirectory", worldDirectoryBefore);
        if (contentRules != null) contentRules.close();
        setField(manager(), ServerProjectionRegistry.class, "nextProjectionId", Long.valueOf(1L));
        dirtyProjectionsOf(manager()).clear();
        storageFailuresOf(manager()).clear();
        setField(manager(), ServerProjectionRegistry.class, "ticksSinceDirtyFlush", Integer.valueOf(0));
    }

    @SuppressWarnings("unchecked")
    private static java.util.Set<Long> dirtyProjectionsOf(ServerProjectionRegistry registry) throws Exception {
        Field field = ServerProjectionRegistry.class.getDeclaredField("dirtyProjections");
        field.setAccessible(true);
        return (java.util.Set<Long>) field.get(registry);
    }

    /**
     * 作用域不符必须在<b>建投影之前</b>拒绝：同步回执，且投影表里不留东西。
     *
     * <p>删掉 {@code create} 里那次作用域预检后，本条会看到回执不是 WORLD_CHANGED、或投影表非空。</p>
     */
    @Test
    public void rejectsOutOfScopeCreateBeforeCreatingAProjection() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 1);   // 请求维度 0、玩家维度 1
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder recorder = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), recorder);

        assertEquals("维度不符必须回 WORLD_CHANGED", Status.WORLD_CHANGED, recorder.status());
        assertTrue("被拒绝的请求不得留下投影", projectionsOf(manager()).isEmpty());
        assertEquals("被拒绝的请求只回一帧", 1, recorder.calls);
    }

    /**
     * 超过该玩家生效上限的蓝图必须在<b>解码之前</b>拒绝。
     *
     * <p>这条同时是"错误提示即操作指南"的落点：超限与"蓝图损坏"对玩家的下一步动作完全不同。</p>
     */
    @Test
    public void rejectsOversizedCreateBeforeDecoding() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 8);   // 远小于蓝图
        useWorldDirectory(dir);

        ReceiptRecorder recorder = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), recorder);

        assertEquals(Status.BLUEPRINT_TOO_LARGE, recorder.status());
        assertTrue("超限请求不得留下投影", projectionsOf(manager()).isEmpty());
    }

    /** 解不开的蓝图载荷必须如实成码，而不是落成"内部错误"。 */
    @Test
    public void rejectsUndecodablePayload() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder recorder = new ReceiptRecorder();
        manager().create(player, createRequest(0, false, new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }), recorder);

        // 解不开的载荷落 BLUEPRINT_INVALID：MalformedBlueprintException 只覆盖"结构合法但内容非法"，
        // 魔数不符属格式级失败（与旧受理口径一致，本次整族替换刻意不改这条分类）
        assertEquals(Status.BLUEPRINT_INVALID, recorder.status());
        assertTrue(projectionsOf(manager()).isEmpty());
    }

    /**
     * 创建成功：投影进入投影表、回执带上新 id、<b>并且真的落了盘</b>。
     *
     * <p>落盘断言是这条用例的重点：创建的全部意义就是"服务端持久化标记"。把 {@code ProjectionStore.save}
     * 换成 {@code true} 之后，本条会看到世界目录下没有投影文件。</p>
     */
    @Test
    public void createdProjectionIsPersistedAndReported() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder recorder = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), recorder);

        assertEquals(Status.SUCCESS, recorder.status());
        assertTrue("回执必须带上新投影 id", recorder.receipt.getProjectionId() > 0L);
        assertEquals("创建回执必须能对上发起请求", 11L, recorder.receipt.getRequestId());
        Projection created = projectionsOf(manager()).get(Long.valueOf(recorder.receipt.getProjectionId()));
        assertNotNull("投影必须进入投影表", created);
        assertEquals(ProjectionState.MARKED, created.getState());
        assertEquals("投影必须记下归属者", player.getCommandSenderName(), created.getOwnerName());
        assertEquals("投影必须落盘", 1, ProjectionStore.loadAll(dir).size());

        View view = manager().buildView();
        assertEquals("视图必须包含这份投影", 1, view.getProjections().size());
        assertEquals(recorder.receipt.getProjectionId(), view.getProjections().get(0).getId());
        // 世界里的那个框就是靠这一项：范围必须随视图下发，不能是 null（null ＝ 客户端不画框）
        ProjectionBox box = view.getProjections().get(0).getBox();
        assertNotNull("视图必须带上投影的世界范围，否则世界里没有框", box);
        assertEquals("范围的锚点就是投影的锚点（无层规格时偏移为 0）", created.getOriginX(), box.getMinX());
        assertEquals(created.getOriginY(), box.getMinY());
        assertEquals(created.getOriginZ(), box.getMinZ());
        assertEquals("创建范围必须覆盖完整蓝图 X", 16L, created.getBounds().sizeX());
        assertEquals("创建范围必须覆盖完整蓝图 Y", 16L, created.getBounds().sizeY());
        assertEquals("创建范围必须覆盖完整蓝图 Z", 16L, created.getBounds().sizeZ());
    }

    /** 全域不能靠裁掉高层绕过世界边界；拒绝时不创建任何资产。 */
    @Test
    public void creationChecksTheWholeBlueprintAgainstWorldHeight() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);
        ReceiptRecorder recorder = new ReceiptRecorder();
        manager().create(player, new CreateRequest(11L, 0, 0, 250, 0, false, PlacementMode.STRICT,
            OrthogonalTransform.identity(), qzbp()), recorder);
        assertEquals(Status.OUT_OF_BOUNDS, recorder.status());
        assertTrue(projectionsOf(manager()).isEmpty());
        assertTrue(ProjectionStore.loadAll(dir).isEmpty());
    }

    /**
     * <b>多投影并存</b>：两个玩家各建一份，互不覆盖（旧模型的全局唯一 activeJob 正是在这里退场）。
     *
     * <p>把投影表换回"单字段"后本条会看到第二份覆盖第一份。</p>
     */
    @Test
    public void multipleProjectionsCoexist() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer first = player(server("tester"), world, "tester", 0);
        ShellPlayer second = player(server("tester"), world, "other", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(first, 1 << 20);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(second, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder firstRecorder = new ReceiptRecorder();
        manager().create(first, createRequest(0, false), firstRecorder);
        ReceiptRecorder secondRecorder = new ReceiptRecorder();
        manager().create(second, createRequest(0, false), secondRecorder);

        assertEquals(Status.SUCCESS, firstRecorder.status());
        assertEquals(Status.SUCCESS, secondRecorder.status());
        assertTrue("两份投影的 id 必须不同",
            firstRecorder.receipt.getProjectionId() != secondRecorder.receipt.getProjectionId());
        assertEquals("两份投影必须同时在表里", 2, projectionsOf(manager()).size());
        assertEquals("两份投影都要落盘", 2, ProjectionStore.loadAll(dir).size());
    }

    /**
     * <b>取消投影：投影消失，世界里一个方块都不动</b>（不变量 P4）。
     *
     * <p>本条同时钉住"文件也删了"：只从内存表里移除会让投影在下次启动时复活。</p>
     */
    @Test
    public void cancelRemovesTheProjectionWithoutTouchingTheWorld() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();
        int blocksBefore = world.blocks.size();
        Field budgetField = ServerProjectionRegistry.class.getDeclaredField("budgets");
        budgetField.setAccessible(true);
        java.util.Map<?, ?> budgetTasks = (java.util.Map<?, ?>) budgetField.get(manager());
        BudgetComputation retainedBudget = (BudgetComputation) budgetTasks.get(Long.valueOf(id));
        assertNotNull("创建持久受理后立即排独立预算", retainedBudget);

        ReceiptRecorder cancelled = new ReceiptRecorder();
        manager().operate(player, OperationRequest.cancel(id, 1L), cancelled);

        assertEquals(Status.SUCCESS, cancelled.status());
        assertTrue("取消后投影必须离开投影表", projectionsOf(manager()).isEmpty());
        assertEquals("取消后世界必须零改动", blocksBefore, world.blocks.size());
        assertTrue("取消后存档文件必须消失（否则重启会复活）", ProjectionStore.loadAll(dir).isEmpty());
        assertTrue("删除必须取消预算队列", budgetTasks.isEmpty());
        assertFalse("被删除任务的迟到执行不能提交", retainedBudget.step(PlacementJobTest.tickBudget()));
        manager().onServerTick(tick());
        assertTrue("迟到任务与周期保存均不能复活存档", ProjectionStore.loadAll(dir).isEmpty());
    }

    /** 规则绑定回调重入 CANCEL 只排队；BUILD 受理离开临界段后删除且不能复活。 */
    @Test
    public void buildCannotResurrectProjectionDeletedInsideBudgetSignature() throws Exception {
        try (club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport scope =
            new club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport()) {
            File dir = temporaryDirectory();
            ShellWorld world = world(0, dir);
            ShellPlayer player = player(server("tester"), world, "tester", 0);
            ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
            useWorldDirectory(dir);
            long[] id = { 0L };
            ReceiptRecorder cancelled = new ReceiptRecorder();
            club.heiqi.qz_architect.blueprint.model.ContentId owner = club.heiqi.qz_architect.blueprint.model.ContentId.parse("budget_test:reentrant");
            club.heiqi.qz_architect.integration.minecraft.MinecraftContributions.register(owner,
                club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities.COST, () -> {
                    if (id[0] != 0L) {
                        manager().operate(player, OperationRequest.cancel(id[0], 1L), cancelled);
                        assertEquals("重入不能在绑定回调内同步删除", 0, cancelled.calls);
                    }
                    return new club.heiqi.qz_architect.blueprint.adapter.BoundContribution<>(
                        new club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor<>(owner,
                            club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities.COST,
                            club.heiqi.qz_architect.blueprint.adapter.ContentSelection.indexed(Collections.singletonList(owner)),
                            club.heiqi.qz_architect.blueprint.adapter.SchemaRange.exactly(club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding.SCHEMA),
                            0, "reentrant-v1", club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor.ExecutionDomain.OWNER_THREAD),
                        (content, resolved) -> club.heiqi.qz_architect.blueprint.adapter.ConversionResult.supported(
                            club.heiqi.qz_architect.integration.minecraft.MaterialPrice.free()));
                });
            scope.publish();
            ReceiptRecorder created = new ReceiptRecorder();
            manager().create(player, createRequest(0, false), created);
            id[0] = created.receipt.getProjectionId();
            club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters.invalidate();
            ReceiptRecorder build = new ReceiptRecorder();
            manager().operate(player, OperationRequest.build(id[0], 1L), build);
            assertEquals(Status.SUCCESS, build.status());
            assertEquals(0, cancelled.calls);
            id[0] = 0L;
            manager().onServerTick(tick());
            assertEquals(Status.SUCCESS, cancelled.status());
            assertTrue(projectionsOf(manager()).isEmpty());
            assertTrue(jobsOf(manager()).isEmpty());
            assertTrue(((java.util.Map<?, ?>) readField(manager(), "budgets")).isEmpty());
            manager().onServerTick(tick());
            assertTrue(ProjectionStore.loadAll(dir).isEmpty());
        }
    }

    /** NORMAL 使用完整来源预算；目标已匹配也必须实际取料，消费 B 后重复请求仍按 S 抵扣。 */
    @Test
    public void normalFluidSupplyUsesSourceBudgetAndCumulativeSupply() throws Exception {
        try (club.heiqi.qz_architect.integration.minecraft.FluidPlacementFixture host =
                 new club.heiqi.qz_architect.integration.minecraft.FluidPlacementFixture();
             club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport scope =
                 new club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport()) {
            ContentId sourceId = ContentId.parse("normal_test:water_source");
            ContentId water = ContentId.parse("minecraft:water");
            Block source = new Block(net.minecraft.block.material.Material.water) {};
            Method raw = FMLControlledNamespacedRegistry.class.getDeclaredMethod(
                "addObjectRaw", int.class, String.class, Object.class);
            raw.setAccessible(true);
            raw.invoke(Block.blockRegistry, 20, sourceId.toString(), source);
            club.heiqi.qz_architect.integration.minecraft.MinecraftContributions.register(sourceId,
                club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities.COST, () ->
                    new club.heiqi.qz_architect.blueprint.adapter.BoundContribution<>(
                        new club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor<>(sourceId,
                            club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities.COST,
                            club.heiqi.qz_architect.blueprint.adapter.ContentSelection.indexed(Collections.singletonList(sourceId)),
                            club.heiqi.qz_architect.blueprint.adapter.SchemaRange.exactly(LegacyBlockStateEncoding.SCHEMA),
                            10, "normal-fluid-cost-v1",
                            club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor.ExecutionDomain.OWNER_THREAD),
                        (content, resolved) -> club.heiqi.qz_architect.blueprint.adapter.ConversionResult.supported(
                            club.heiqi.qz_architect.integration.minecraft.MaterialPrice.ofFluid(
                                new club.heiqi.qz_architect.blueprint.fluid.FluidRequirement(water, 1000L,
                                    ContentId.parse("qz_architect:fluid_units"))))));
            club.heiqi.qz_architect.integration.minecraft.MinecraftContributions.register(sourceId,
                club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities.FLUID_SOURCE, () ->
                    new club.heiqi.qz_architect.blueprint.adapter.BoundContribution<>(
                        new club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor<>(sourceId,
                            club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities.FLUID_SOURCE,
                            club.heiqi.qz_architect.blueprint.adapter.ContentSelection.indexed(Collections.singletonList(sourceId)),
                            club.heiqi.qz_architect.blueprint.adapter.SchemaRange.exactly(
                                club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities.OBSERVATION),
                            10, "normal-fluid-source-v1",
                            club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor.ExecutionDomain.OWNER_THREAD),
                        observation -> club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation.source(
                            water, new club.heiqi.qz_architect.blueprint.model.StateValue[0])));
            club.heiqi.qz_architect.integration.minecraft.MinecraftContributions.register(
                club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaFluidContainerAdapter.contributionId(),
                club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities.FLUID_CONTAINER,
                club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaFluidContainerAdapter::binding);
            scope.publish();
            BlueprintHeader header = new BlueprintHeader(sourceId, "normal-fluid", 1, 1, 1);
            PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
            for (int i = 0; i < CubicCell.VOLUME; i++) ids.append(i == 0 ? 1 : 0);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            QzbpCodec.write(Blueprint.builder(header).append(new CubicCell(new BlueprintState[] {
                BlueprintState.empty(), LegacyBlockStateEncoding.opaque(sourceId, 0) }, ids.freeze())).build(), bytes);
            File dir = temporaryDirectory();
            ShellWorld world = world(0, dir);
            ShellPlayer player = player(server("tester"), world, "tester", 0);
            setField(player, net.minecraft.entity.player.EntityPlayer.class, "capabilities",
                new net.minecraft.entity.player.PlayerCapabilities());
            Item waterBucket = (Item) Item.itemRegistry.getObject("minecraft:water_bucket");
            player.inventory.mainInventory[0] = new ItemStack(waterBucket, 2, 0);
            world.setBlock(0, 64, 0, source, 0, 2);
            ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
            useWorldDirectory(dir);
            ReceiptRecorder created = new ReceiptRecorder();
            manager().create(player, createRequest(0, false, bytes.toByteArray()), created);
            assertEquals(Status.SUCCESS, created.status());
            long id = created.receipt.getProjectionId();
            Projection projection = projectionsOf(manager()).get(Long.valueOf(id));
            ReceiptRecorder normal = new ReceiptRecorder();
            manager().operate(player, OperationRequest.supply(id, 1L,
                club.heiqi.qz_architect.blueprint.projection.SupplyMode.NORMAL), normal);
            for (int i = 0; i < 256 && !normal.receipt.isSettled(); i++) manager().onServerTick(tick());
            assertTrue("NORMAL 必须收敛", normal.receipt.isSettled());
            assertEquals(BudgetStatus.VALID, projection.getBudget().getStatus());
            assertEquals(Status.SUCCESS, normal.status());
            assertFalse("纯流体来源预算不能表示成空需求", projection.getManifest().isEmpty());
            assertEquals(1, projection.getManifest().fluidRequirements().size());
            MaterialIdentity bucket = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity(
                "minecraft:water_bucket", 0, null);
            assertEquals("来源流体预算必须实际取走主栏一桶", 1, player.inventory.mainInventory[0].stackSize);
            assertEquals(1L, projection.getBuffer().amountOf(bucket));
            assertEquals(Long.valueOf(1L), projection.getSuppliedTotals().get(bucket));
            Projection restored = ProjectionStore.loadAll(dir).get(0);
            assertEquals(Long.valueOf(1L), restored.getSuppliedTotals().get(bucket));
            assertFalse("持久格式未包含流体正文，恢复后必须重算", restored.hasSemanticBudget());
            long generation = restored.getBudget().getGeneration();
            projectionsOf(manager()).put(Long.valueOf(id), restored);
            projection = restored;
            assertTrue(projection.getBuffer().withdraw(bucket, 1L));
            ReceiptRecorder repeat = new ReceiptRecorder();
            manager().operate(player, OperationRequest.supply(id, 2L,
                club.heiqi.qz_architect.blueprint.projection.SupplyMode.NORMAL), repeat);
            for (int i = 0; i < 256 && !repeat.receipt.isSettled(); i++) manager().onServerTick(tick());
            assertTrue(repeat.receipt.isSettled());
            assertEquals(Status.SUCCESS, repeat.status());
            assertTrue(projection.getBudget().getGeneration() > generation);
            assertFalse(projection.getManifest().fluidRequirements().isEmpty());
            assertEquals("B 已消费，NORMAL 仍按累计 S 防止过供", 1, player.inventory.mainInventory[0].stackSize);
            assertEquals(0L, projection.getBuffer().amountOf(bucket));
        }
    }

    /** 等待完整预算的正常请求占满配额，也不能阻塞动态；高请求号完成不作废已受理低号。 */
    @Test
    public void dynamicSupplyPassesAFullNormalQueueWithoutInvalidatingOlderRequests() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);
        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();
        Projection projection = projectionsOf(manager()).get(Long.valueOf(id));
        List<ReceiptRecorder> normals = new ArrayList<ReceiptRecorder>();
        Field limitField = ServerProjectionRegistry.class.getDeclaredField("MAX_NORMAL_PENDING_PER_PROJECTION");
        limitField.setAccessible(true);
        int limit = limitField.getInt(null);
        for (int i = 0; i < limit; i++) {
            ReceiptRecorder recorder = new ReceiptRecorder();
            normals.add(recorder);
            manager().operate(player, OperationRequest.supply(id, i + 1L,
                club.heiqi.qz_architect.blueprint.projection.SupplyMode.NORMAL), recorder);
            assertEquals(Status.SUCCESS, recorder.status());
            assertFalse(recorder.receipt.isSettled());
        }
        ReceiptRecorder dynamic = new ReceiptRecorder();
        manager().operate(player, OperationRequest.supply(id, limit + 1L,
            club.heiqi.qz_architect.blueprint.projection.SupplyMode.REPLENISH), dynamic);
        assertEquals("动态受理拥有独立配额", Status.SUCCESS, dynamic.status());
        Method advance = ServerProjectionRegistry.class.getDeclaredMethod("advanceSupply",
            Class.forName(ServerProjectionRegistry.class.getName() + "$SupplyRun"), CellWorkBudget.class, java.util.Set.class);
        advance.setAccessible(true);
        // 单独推进真实供料服务以模拟独立预算尚未完成；不伪造 D，也不推进世界安装。
        // 纯 JVM 未引导原版注册表，Blocks.air 为 null；补平台事实后完整走真实准备器，finally 还原。
        Field airField = net.minecraft.init.Blocks.class.getDeclaredField("air");
        Object airBase = U.staticFieldBase(airField);
        long airOffset = U.staticFieldOffset(airField);
        Object originalAir = U.getObject(airBase, airOffset);
        U.putObject(airBase, airOffset, shell(ShellBlock.class));
        try {
            for (int i = 0; i < 128 && !dynamic.receipt.isSettled(); i++) {
                CellWorkBudget work = PlacementJobTest.tickBudget();
                java.util.Set<BuildJob> prepared = new java.util.HashSet<BuildJob>();
                for (Object run : new ArrayList<Object>((java.util.Collection<?>) readField(manager(), "pendingSupplies"))) {
                    advance.invoke(manager(), run, work, prepared);
                }
            }
        } finally {
            U.putObject(airBase, airOffset, originalAir);
        }
        assertTrue("空蓝图也必须完成有界需求准备", dynamic.receipt.isSettled());
        assertEquals(Status.SUCCESS, dynamic.status());
        assertFalse("供料不冻结为已建造", projection.isBuildAccepted());
        assertTrue(world.blocks.isEmpty());
        assertTrue(((java.util.Map<?, ?>) readField(manager(), "demandPreparations")).isEmpty());
        for (ReceiptRecorder recorder : normals) assertFalse(recorder.receipt.isSettled());
        long generation = projection.beginBudget("queue-test", 1L);
        projection.advanceBudget(generation, 0L, 1L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(Collections.<MaterialIdentity, Long>emptyMap()));
        for (int tick = 0; tick < 128 && !((List<?>) readField(manager(), "pendingSupplies")).isEmpty(); tick++) {
            CellWorkBudget work = PlacementJobTest.tickBudget();
            java.util.Set<BuildJob> prepared = new java.util.HashSet<BuildJob>();
            for (Object run : new ArrayList<Object>((java.util.Collection<?>) readField(manager(), "pendingSupplies"))) {
                advance.invoke(manager(), run, work, prepared);
            }
        }
        for (ReceiptRecorder recorder : normals) {
            assertTrue(recorder.receipt.isSettled());
            assertEquals("已受理低号不受动态高号水位误杀", Status.SUCCESS, recorder.status());
        }
        assertEquals(ProjectionState.MARKED, projection.getState());
        assertTrue(((List<?>) readField(manager(), "pendingSupplies")).isEmpty());
    }

    /** 异步等待期间玩家失效，不得继续使用旧玩家对象扣来源。 */
    @Test
    public void waitingSupplyRejectsAPlayerWhoDiedBeforeExecution() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);
        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();
        ReceiptRecorder normal = new ReceiptRecorder();
        manager().operate(player, OperationRequest.supply(id, 1L,
            club.heiqi.qz_architect.blueprint.projection.SupplyMode.NORMAL), normal);
        assertFalse(normal.receipt.isSettled());
        player.isDead = true;
        manager().onServerTick(tick());
        assertTrue(normal.receipt.isSettled());
        assertEquals(Status.WORLD_CHANGED, normal.status());
        Projection projection = projectionsOf(manager()).get(Long.valueOf(id));
        assertTrue(projection.getSuppliedTotals().isEmpty());
        assertTrue(projection.getBuffer().isEmpty());
        ReceiptRecorder dynamic = new ReceiptRecorder();
        manager().operate(player, OperationRequest.supply(id, 2L,
            club.heiqi.qz_architect.blueprint.projection.SupplyMode.REPLENISH), dynamic);
        assertEquals("失效玩家也不得受理新供料", Status.WORLD_CHANGED, dynamic.status());
    }

    /** 停机回调产生的旧请求不得延迟到另一世界的同 id 投影。 */
    @Test
    @SuppressWarnings("unchecked")
    public void stoppingDiscardsChangesEnqueuedDuringItsOwnSettlement() throws Exception {
        java.util.ArrayDeque<Runnable> queue =
            (java.util.ArrayDeque<Runnable>) readField(manager(), "materialChanges");
        int[] executed = { 0 };
        // 外层快照只消费已有动作；模拟结算回调重入，把新动作留到 stopNow 后方。
        queue.add(() -> queue.add(() -> executed[0]++));
        manager().onServerStopping();
        assertTrue(queue.isEmpty());
        manager().onServerTick(tick());
        assertEquals(0, executed[0]);
    }

    /** D 保留预留义务，已消费和匹配撤销按安装单元恰好扣一次。 */
    @Test
    public void pendingDemandResolvesUnitsOnceAndReleasesItsGeneration() throws Exception {
        RequiredItemStack required = RequiredItemStack.of(registeredItem("test:pending_demand"), 0, null);
        club.heiqi.qz_architect.blueprint.projection.MaterialRequirement key = MaterialIdentities.requirementOf(required);
        PendingMaterialDemand demand = new PendingMaterialDemand();
        club.heiqi.qz_architect.integration.minecraft.MaterialPrice price =
            club.heiqi.qz_architect.integration.minecraft.MaterialPrice.ofItems(Collections.singletonList(required));
        demand.add(10L, price);
        demand.add(11L, price);
        demand.add(10L, price);
        demand.complete();
        assertEquals(Long.valueOf(2L), demand.amounts().get(key));
        long revision = demand.revision();
        demand.resolve(10L);
        demand.resolve(10L);
        assertEquals(Long.valueOf(1L), demand.amounts().get(key));
        assertTrue(demand.revision() > revision);
        demand.clear();
        assertFalse(demand.isComplete());
        assertTrue(demand.amounts().isEmpty());
    }

    /** 真实 CANCEL 等跨 tick 结算后才交付最终 B、回执、删档与释放。 */
    @Test
    public void cancelWaitsForPendingBuildSettlementBeforeDeletingOrReleasing() throws Exception {
        cancelPendingBuild(false, false, false);
    }

    @Test
    public void acceptedCancelKeepsClosingWhenPlayerDiesDuringSettlement() throws Exception {
        cancelPendingBuild(true, false, false);
    }

    @Test
    public void acceptedCancelKeepsClosingWhenPlayerChangesDimensionDuringSettlement() throws Exception {
        cancelPendingBuild(false, true, false);
    }

    @Test
    public void acceptedCancelPersistsClosingOnServerStopWithoutDelivering() throws Exception {
        cancelPendingBuild(false, false, true);
    }

    private void cancelPendingBuild(boolean dies, boolean changesDimension, boolean stops) throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);
        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, true), created);
        long id = created.receipt.getProjectionId();
        Projection projection = projectionsOf(manager()).get(Long.valueOf(id));
        Item item = registeredItem("test:cancel_pending");
        MaterialIdentity key = MaterialIdentities.requirementOf(RequiredItemStack.of(item, 0, null)).sample();
        projection.getBuffer().deposit(key, 2L);
        projection.setSuppliedTotals(Collections.singletonMap(key, Long.valueOf(7L)));
        Block block = shell(ShellBlock.class);
        PlacementCursorSource source = new PlacementCursorSource() {
            public TransformedDimensions getDimensions() { return new TransformedDimensions(2, 1, 1); }
            public long getVolume() { return 2L; }
            public long localX(long index) { return index; }
            public long localY(long index) { return 0L; }
            public long localZ(long index) { return 0L; }
            public boolean isEmpty(long index) { return true; }
            public PlacementSlot get(long index) { return PlacementSlot.supported(new BlueprintContent(BlueprintState.empty(), new ComponentData[0])); }
        };
        BuildJob job = new BuildJob(player, projection, world,
            new ScopedPlacementCursor(source, PlacementScope.full(2, 1, 1)),
            RegionBounds.at(0, 64, 0, 2, 1, 1),
            new RunIdentity(1, id, Operation.BUILD.getCode(), 1L),
            new ServerProjectionRegistry.ObservationClock(), shellIdentity(block),
            state -> new ResolvedBlockState(block, 0), new MinecraftTileEntityDataAdapter(),
            PlacementModeAdapterFactory.forPlayer(player), CostSeamTestBridge.resolverWithItem(item),
            (target, required) -> null,
            (status, phase, placed, detail) -> { throw new AssertionError("接管不能额外发送 BUILD 终态"); });
        jobsOf(manager()).put(Long.valueOf(id), job);
        projection.setState(ProjectionState.BUILDING);
        assertTrue(ProjectionStore.save(dir, projection));
        for (int tick = 0; tick < 64 && ((JobLifecycle<?>) readField(job, "lifecycle")).state().phase() != Stage.FINALIZE; tick++) {
            job.step(PlacementJobTest.tickBudget());
        }
        assertEquals(Stage.FINALIZE, ((JobLifecycle<?>) readField(job, "lifecycle")).state().phase());
        assertEquals(2L, job.counters().getCharged());
        assertEquals("两个独立单元均尚未完成FINALIZE", 2,
            ((Map<?, ?>) readField(job, "pendingUnits")).size());
        assertEquals("尚无安装单元成功结算", 0L, job.counters().getPlaced());
        assertEquals("两份材料均已扣出容器", 0L, projection.getBuffer().amountOf(key));
        Path archive = ProjectionStore.directoryOf(dir).resolve(id + ".qzproj");
        ReceiptRecorder queuedSupply = new ReceiptRecorder();
        manager().operate(player, OperationRequest.supply(id, 98L,
            club.heiqi.qz_architect.blueprint.projection.SupplyMode.REPLENISH), queuedSupply);
        assertFalse("结算前已受理的供料尚未执行", queuedSupply.receipt.isSettled());
        byte[] beforeCancel = Files.readAllBytes(archive);
        ReceiptRecorder cancelled = new ReceiptRecorder();
        manager().operate(player, OperationRequest.cancel(id, 1L), receipt -> {
            assertEquals("必须先退两个未完成单元再给取消结果", 2L, job.counters().getRefunded());
            assertEquals("世界仍有方块也不能补判未完成单元成功", 0L, job.counters().getNetConsumed());
            cancelled.receipt(receipt);
        });
        assertEquals("未决时不能假报取消完成", 0, cancelled.calls);
        assertEquals(Stage.SETTLING, ((JobLifecycle<?>) readField(job, "lifecycle")).state().phase());
        assertTrue(jobsOf(manager()).containsKey(Long.valueOf(id)));
        assertTrue(projectionsOf(manager()).containsKey(Long.valueOf(id)));
        PlacementChunkGate gate = (PlacementChunkGate) readField(job, "chunks");
        ChunkSupply supply = (ChunkSupply) readField(readField(gate, "forward"), "supply");
        assertTrue("结算未完必须持有窗口需求", supply.outstandingDemands() > 0);
        manager().markDirty(id);
        Method flush = ServerProjectionRegistry.class.getDeclaredMethod("flushDirty");
        flush.setAccessible(true);
        flush.invoke(manager());
        assertArrayEquals("退款尚未收敛不得保存收尾中间态", beforeCancel, Files.readAllBytes(archive));
        Method supplyStep = ServerProjectionRegistry.class.getDeclaredMethod("advanceSupply",
            Class.forName(ServerProjectionRegistry.class.getName() + "$SupplyRun"),
            CellWorkBudget.class, java.util.Set.class);
        supplyStep.setAccessible(true);
        for (Object run : new ArrayList<Object>((java.util.Collection<?>) readField(manager(), "pendingSupplies"))) {
            supplyStep.invoke(manager(), run, PlacementJobTest.tickBudget(), new java.util.HashSet<BuildJob>());
        }
        assertFalse("已排队供料必须等待未决账收敛", queuedSupply.receipt.isSettled());
        assertArrayEquals("供料等待不能提前持久化未决材料", beforeCancel, Files.readAllBytes(archive));
        ReceiptRecorder competing = new ReceiptRecorder();
        manager().operate(player, OperationRequest.supply(id, 99L, club.heiqi.qz_architect.blueprint.projection.SupplyMode.REPLENISH), competing);
        assertEquals("结算期拒绝新的材料/安装操作", Status.STATE_NOT_ALLOWED, competing.status());
        // 两个单元都只完成APPLY：外界拆走第二格不改变结算，两份未完成恢复的扣款都退回B。
        world.blocks.remove("1,64,0");
        player.isDead = dies;
        if (changesDimension) player.dimension = 1;
        if (stops) {
            manager().onServerStopping();
            assertEquals("停机不发送旧会话取消回执", 0, cancelled.calls);
            assertEquals("停机先收敛两个未决退款", 2L, job.counters().getRefunded());
            assertEquals(0L, job.counters().getNetConsumed());
        } else {
            for (int tick = 0; tick < 64 && cancelled.calls == 0; tick++) {
                manager().onServerTick(tick());
            }
        }
        if (dies || changesDimension || stops) {
            if (!stops) {
                assertEquals(Status.WORLD_CHANGED, cancelled.status());
                assertEquals(1, cancelled.calls);
            }
            assertEquals(ProjectionState.CLOSING, projection.getState());
            assertEquals(2L, projection.getBuffer().amountOf(key));
            assertTrue(world.spawnedEntities.isEmpty());
            // 实读档案验证责任已落盘，不能仅凭内存 CLOSING 冒称持久。
            invokeLoadProjections();
            Projection restored = projectionsOf(manager()).get(Long.valueOf(id));
            assertEquals(ProjectionState.CLOSING, restored.getState());
            assertEquals(player.getUniqueID().toString(), restored.getClosingRecipient());
            assertEquals(1L, restored.getClosingRequestId());
            assertEquals(Long.valueOf(2L), restored.getClosingOpeningBalance().get(key));
            assertEquals(2L, restored.getBuffer().amountOf(key));
            player.isDead = false;
            player.dimension = 0;
            for (OperationRequest request : new OperationRequest[] { OperationRequest.build(id, 2L),
                OperationRequest.supply(id, 100L, club.heiqi.qz_architect.blueprint.projection.SupplyMode.NORMAL),
                OperationRequest.move(id, 50, 64, 0) }) {
                ReceiptRecorder denied = new ReceiptRecorder();
                manager().operate(player, request, denied);
                assertEquals(Status.STATE_NOT_ALLOWED, denied.status());
            }
            manager().onServerTick(tick());
            assertTrue("返回后也不得自动发物", world.spawnedEntities.isEmpty());
            ReceiptRecorder retried = new ReceiptRecorder();
            manager().operate(player, OperationRequest.cancel(id, 3L), retried);
            assertEquals(Status.SUCCESS, retried.status());
            assertTrue(restored.getBuffer().isEmpty());
        } else {
            assertEquals(Status.SUCCESS, cancelled.status());
            assertEquals(0L, projection.getBuffer().amountOf(key));
        }
        assertEquals(stops ? 0 : 1, cancelled.calls);
        assertFalse(jobsOf(manager()).containsKey(Long.valueOf(id)));
        assertFalse(projectionsOf(manager()).containsKey(Long.valueOf(id)));
        assertFalse(Files.exists(archive));
        assertEquals("结算完成后才释放窗口", 0, supply.outstandingDemands());
        assertEquals("退款不改 S", Long.valueOf(7L), projection.getSuppliedTotals().get(key));
        assertEquals("内部返 B 只按最终余额交付一次，不按 lost 再提取", 1, world.spawnedEntities.size());
        assertEquals("唯一交付包含两份最终余额", 2, ((EntityItem) world.spawnedEntities.get(0)).getEntityItem().stackSize);
        assertEquals("退款不拆世界，外界未拆走的第一格仍保留", 1, world.blocks.size());
        for (int tick = 0; tick < 24; tick++) {
            manager().onServerTick(tick());
        }
        assertFalse("dirty 或迟到回调不得复活删档", Files.exists(archive));
    }

    /** 非归属者不能取消别人的投影：默认开放的权限也不包括"终结别人的投影"。 */
    @Test
    public void foreignPlayerCannotCancelSomeoneElsesProjection() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer owner = player(server("tester"), world, "tester", 0);
        ShellPlayer stranger = player(server("tester"), world, "stranger", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(owner, 1 << 20);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(stranger, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(owner, createRequest(0, false), created);

        ReceiptRecorder rejected = new ReceiptRecorder();
        manager().operate(stranger, OperationRequest.cancel(created.receipt.getProjectionId(), 1L), rejected);

        assertEquals(Status.OWNER_ONLY, rejected.status());
        assertEquals("被拒绝后投影必须还在", 1, projectionsOf(manager()).size());
    }

    /** 未知投影 id 必须回 PROJECTION_NOT_FOUND，而不是静默成功。 */
    @Test
    public void unknownProjectionIsRejectedWithAReason() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        useWorldDirectory(dir);

        ReceiptRecorder recorder = new ReceiptRecorder();
        manager().operate(player, OperationRequest.cancel(4242L, 1L), recorder);

        assertEquals(Status.PROJECTION_NOT_FOUND, recorder.status());
    }

    /**
     * 填充批次号必须严格递增：重复投递的旧批次不产生第二次建造。
     *
     * <p>幂等键是"投影 id + 批次号"，网络层不保证去重，因此这条只能在业务侧钉。</p>
     */
    @Test
    public void staleFillBatchIsRejected() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder first = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 7L), first);
        assertEquals(Status.SUCCESS, first.status());

        // 纯 JVM 里没有方块注册表，建造必定以"没有可放置内容"失败收口，投影因此退回待填充。
        // 这正好是本条需要的复现前置：只有回到 MARKED，同批次的重复投递撞上的才是幂等判据，
        // 而不是"建造中的投影不能再填充"这条状态判据。
        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
            Projection current = projectionsOf(manager()).get(Long.valueOf(id));
            if (current != null && current.getState() == ProjectionState.MARKED && jobsOf(manager()).isEmpty()) {
                break;
            }
        }
        assertEquals("前置：建造必须已收口并让投影退回待填充", ProjectionState.MARKED,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());

        ReceiptRecorder replay = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 7L), replay);
        assertEquals("同一批次不得二次受理", Status.STALE_BATCH, replay.status());
        assertTrue("被拒绝的填充必须是终态帧——受理帧只留给「已接下并开始执行」那一帧",
            replay.receipt.isSettled());
    }

    /** 回执端口的异常不得改变业务结论（受理已经成立，端口只是通知）。 */
    @Test
    public void throwingReceiptSinkDoesNotBreakTheCreate() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        try {
            manager().create(player, createRequest(0, false), new ReceiptSink() {

                @Override
                public void receipt(Receipt receipt) {
                    throw new IllegalStateException("回执通道抖了一下");
                }
            });
        } catch (RuntimeException failure) {
            throw new AssertionError("回执端口的异常不得穿出受理点", failure);
        }
        assertEquals("端口抛异常也必须先把投影建好", 1, projectionsOf(manager()).size());
    }

    /**
     * <b>投递不出去的停机留痕必须留在盘上等下次登录</b>（第 50 路审查 O-2 的定点防线）。
     *
     * <p>渠道：登录处理器逐个投递留痕，投递抛异常时把它写回存储；把写回换成丢弃，本条会看到
     * 存储里少了那一条——玩家永远收不到"地形被改回去过"的告知。</p>
     */
    @Test
    public void undeliverableRollbackNoticeIsKeptForTheNextLogin() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        useWorldDirectory(dir);

        RollbackNoticeStore.append(dir, new RollbackNotice("tester", 0, 0, 64, 0, 1, 64, 1, 1L,
            RollbackNotice.Kind.INTERRUPTED_NOT_ROLLED_BACK, Operation.BUILD, RunPhase.CANCELLED, null, 0L));

        // 让投递必定失败：玩家是 Unsafe 造出来的空壳，addChatComponentMessage 会 NPE
        manager().onPlayerLoggedIn(new PlayerEvent.PlayerLoggedInEvent(player));

        List<RollbackNotice> remaining = RollbackNoticeStore.read(dir);
        assertEquals("投递失败后必须把留痕写回，等下次登录", 1, remaining.size());
        assertEquals("tester", remaining.get(0).getPlayerName());
    }

    /** BUILD 中断与存储健康告知沿同一可靠登录通道投递，失败保留到下次登录。 */
    @Test
    public void undeliverableNoticesKeepEveryDispositionAcrossTheDeliveryFailure() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        useWorldDirectory(dir);

        RollbackNoticeStore.append(dir, new RollbackNotice("tester", 0, 0, 64, 0, 1, 64, 1, 5L,
            RollbackNotice.Kind.INTERRUPTED_NOT_ROLLED_BACK, Operation.BUILD, RunPhase.INTERRUPTED,
            "disk full", 3L));

        manager().onPlayerLoggedIn(new PlayerEvent.PlayerLoggedInEvent(player));

        List<RollbackNotice> remaining = RollbackNoticeStore.read(dir);
        assertEquals("投递失败必须保留 BUILD 中断告知", 1, remaining.size());
        assertEquals(RollbackNotice.Kind.INTERRUPTED_NOT_ROLLED_BACK, remaining.get(0).getKind());
        assertEquals("存储故障事实随告知一起写回", "disk full", remaining.get(0).getStorageFailure());
    }

    /**
     * <b>终态保存失败必须进独立诊断通道，并随可靠回执 / 可靠查询可见</b>（Q8 / Q16）。
     *
     * <p>做法：受理成立后把存档目录换成一个普通文件，于是随后每一次保存都失败。断言终态 outcome 的
     * {@code warnings.storageFailure} 非空、可靠视图查得到同一条事实；恢复可写目录后一次成功保存把它清除。</p>
     */
    @Test
    public void aFailedTerminalSaveSurfacesAsStorageFailureOnTheReliableOutcome() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);
        TerminalRecorder terminal = new TerminalRecorder();
        setTerminalReceipt(terminal);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false, unresolvableQzbp()), created);
        long id = created.receipt.getProjectionId();
        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 1L), accepted);
        assertEquals("前置：填充必须被受理", Status.SUCCESS, accepted.status());

        File unwritable = Files.createTempFile("projection-unwritable", ".dir").toFile();
        useWorldDirectory(unwritable);
        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        assertNotNull("前置：这次填充必须收口", terminal.receipt);
        RunOutcome outcome = terminal.receipt.getOutcome();
        assertNotNull(outcome);
        assertNotNull("终态保存失败必须进独立诊断通道", outcome.getWarnings().getStorageFailure());
        assertTrue(outcome.getWarnings().isPersistentlyUnreliable());

        RunOutcome queried = readoutOf(manager().buildView(), id).getOutcome();
        assertNotNull("可靠查询必须答得出来", queried);
        assertTrue("可靠查询必须看到同一条存储故障",
            queried.getWarnings().isPersistentlyUnreliable());

        // 恢复可写目录：一次成功的保存必须清除这条健康事实（Q16：终态 run 的存储健康可更新）
        useWorldDirectory(dir);
        ReceiptRecorder refill = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 2L), refill);
        assertEquals("恢复目录后补建必须被受理", Status.SUCCESS, refill.status());
        assertFalse("保存成功后存储故障事实必须被清除",
            storageFailuresOf(manager()).containsKey(Long.valueOf(id)));
    }

    /**
     * <b>Q16/Q17：终态保存失败必须留下一条"无世界处置"的跨会话告知。</b>
     *
     * <p>安装本身已完成、世界没有被回滚，因此 kind 是 {@link RollbackNotice.Kind#NONE} 并携带
     * storageFailure——绝不借用"已还原 / 中断未回滚"。做法：先让 create / 受理在可写目录上成立，
     * 再把 {@code projections} 目录位置换成普通文件，于是投影落盘必失败、而告知存储仍在可写的
     * {@code qz_architect} 下。</p>
     */
    @Test
    public void aFailedTerminalSaveLeavesANoDispositionNoticeForTheNextLogin() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false, unresolvableQzbp()), created);
        long id = created.receipt.getProjectionId();
        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 1L), accepted);
        assertEquals("前置：填充必须被受理", Status.SUCCESS, accepted.status());

        // 让投影落盘从此必失败：projections 目录位置换成普通文件
        Path projections = ProjectionStore.directoryOf(dir);
        File[] children = projections.toFile().listFiles();
        if (children != null) {
            for (File child : children) {
                Files.delete(child.toPath());
            }
        }
        Files.delete(projections);
        assertTrue("前置：projections 位置已换成普通文件", projections.toFile().createNewFile());

        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        List<RollbackNotice> notices = RollbackNoticeStore.read(dir);
        assertEquals("终态保存不可靠必须留下一条跨会话告知", 1, notices.size());
        assertEquals("无世界处置事件的结论是 Kind.NONE", RollbackNotice.Kind.NONE,
            notices.get(0).getKind());
        assertNotNull("告知必须携带持久化不可靠事实", notices.get(0).getStorageFailure());
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<Long, String> storageFailuresOf(ServerProjectionRegistry registry)
        throws Exception {
        Field field = ServerProjectionRegistry.class.getDeclaredField("storageFailures");
        field.setAccessible(true);
        return (java.util.Map<Long, String>) field.get(registry);
    }

    /**
     * <b>Q11 端到端防覆盖：被拒的旧版本档必须原路径、原字节保留，且它的 id 被占用。</b>
     *
     * <p>这是数据破坏级防线：{@code ProjectionStore.save} 用 {@code REPLACE_EXISTING}，若 {@code create}
     * 复用被拒档的 id，新建投影会静默覆盖那份"我们承诺不删"的存档。既有用例只测了
     * {@code ProjectionStore} 的 helper，没走 {@code ServerProjectionRegistry.create()} 的真实分配链。</p>
     */
    @Test
    public void createNeverOverwritesARejectedProjectionFile() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        useWorldDirectory(dir);

        // 使用真正旧布局（含余额）的字节，不能把 v3 改个版本头就冒称 v2 资产。
        byte[] encoded = club.heiqi.qz_architect.blueprint.projection.ProjectionModelTest.versionTwoFile(5L);
        Path rejectedPath = ProjectionStore.directoryOf(dir).resolve("5.qzproj");
        Files.createDirectories(rejectedPath.getParent());
        Files.write(rejectedPath, encoded);
        byte[] before = Files.readAllBytes(rejectedPath);

        invokeLoadProjections();

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        assertEquals("前置：新投影必须创建成功", Status.SUCCESS, created.status());
        long id = created.receipt.getProjectionId();
        assertTrue("新分配 id 必须跳过被占用的 5，实测 " + id, id > 5L);
        assertArrayEquals("被拒档必须原路径、原字节保留（不得被新 id 覆盖）",
            before, Files.readAllBytes(rejectedPath));
    }

    /**
     * <b>Q11 路径兜底：占用扫描看不见、但目标路径已存在的 id 必须被跳过。</b>
     *
     * <p>{@code ProjectionStore.occupiedIds} 只认普通文件；一条 id 若被<b>目录</b>占住，扫描看不见它，
     * 而 {@code ProjectionStore.save} 的 {@code REPLACE_EXISTING} 也覆盖不了目录。既有用例的"被拒档"
     * 是普通文件，占用扫描与 {@code exists} 两条防线<b>互为遮蔽</b>——只有把两条同时去掉才会变红。
     * 本条用一个非空目录 + 一个普通档把分配水位顶到 5，专测 {@code exists} 这一条兜底。</p>
     */
    @Test
    public void createSkipsAPathThatTheOccupiedScanCannotSee() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        useWorldDirectory(dir);

        // 分配水位：普通档 4.qzproj 扫描看得见 ⇒ nextProjectionId 从 5 起
        Projection visible = new Projection(
            4L, "00000000-0000-0000-0000-0000000000aa", "Tester", 0, 0, 64, 0,
            OrthogonalTransform.identity(), null, PlacementMode.STRICT, false, qzbp(), 0L);
        Path store = ProjectionStore.directoryOf(dir);
        Files.createDirectories(store);
        Files.write(store.resolve("4.qzproj"), ProjectionCodec.encode(visible));
        // 5.qzproj 放一个非空目录：占用扫描（只认普通文件）看不见，exists 看得见
        Path hidden = store.resolve("5.qzproj");
        Files.createDirectories(hidden);
        Files.write(hidden.resolve("keep.txt"), new byte[] { 1, 2, 3 });

        invokeLoadProjections();

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        assertEquals("前置：新投影必须创建成功", Status.SUCCESS, created.status());
        long id = created.receipt.getProjectionId();
        assertTrue("新分配 id 必须跳过 exists 看得见、扫描看不见的 5，实测 " + id, id > 5L);
        assertTrue("被目录占住的路径必须原样保留", Files.isDirectory(hidden));
    }

    /**
     * <b>§13#12：jobs 已空但仍有 dirty，必须在周期节拍到期时被 flush。</b>
     *
     * <p>旧实现 {@code onServerTick} 在 jobs 为空时整方法早退，这条路径永远走不到。同时钉住节拍：
     * 未到期不得保存（H6 的周期合并，不是每 tick 一份完整 encode + 写盘）。</p>
     *
     * <p><b>tick 上界写死字面量 19</b>：此前用 {@code DIRTY_FLUSH_PERIOD_TICKS - 1} 自我引用，
     * 常量取 1 或 1000 都会通过——§10 / Q16 的"20 tick"在 JVM 层等于无判据。19 与第 20 tick 一起
     * 双向钉住：未到期不得落盘、到期必须落盘。</p>
     */
    @Test
    public void dirtyIsFlushedOnThePeriodicBeatEvenWhenJobsAreEmpty() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();
        assertTrue("前置：受理后没有在途作业", jobsOf(manager()).isEmpty());

        Projection projection = projectionsOf(manager()).get(Long.valueOf(id));
        // P3 创建后有独立预算，它收敛时必须立即保存，不能算成 H6 周期提前写。
        // 先让预算自然收敛，再从真实节拍零点建立本用例唯一的 dirty 责任。
        for (int tick = 0; tick < 4096 && projection.getBudget().getStatus() == BudgetStatus.PARTIAL; tick++) {
            manager().onServerTick(tick());
        }
        assertTrue("预算必须已收敛，避免独立完成保存混入周期断言",
            projection.getBudget().getStatus() == BudgetStatus.VALID
                || projection.getBudget().getStatus() == BudgetStatus.FAILED);
        assertTrue("预算收敛后仍没有 BUILD 作业", jobsOf(manager()).isEmpty());
        setField(manager(), ServerProjectionRegistry.class, "ticksSinceDirtyFlush", Integer.valueOf(0));
        projection.setState(ProjectionState.COMPLETE);
        manager().markDirty(id);

        // 上界写死字面量 19/20，**不得引用被测常量自身**：自我引用会让常量取 1 或 1000 都通过。
        for (int tick = 0; tick < 19; tick++) {
            manager().onServerTick(tick());
        }
        assertEquals("节拍未到不得落盘（磁盘仍是创建时的 MARKED）", ProjectionState.MARKED,
            ProjectionStore.loadAll(dir).get(0).getState());

        manager().onServerTick(tick());
        assertEquals("jobs 为空但仍有 dirty 必须在节拍到期时落盘", ProjectionState.COMPLETE,
            ProjectionStore.loadAll(dir).get(0).getState());
        assertFalse("落盘成功后必须清 dirty",
            dirtyProjectionsOf(manager()).contains(Long.valueOf(id)));
    }

    /**
     * <b>Q17：每种世界处置（含"无处置"）各自映射到正确的语言键，存储健康另起一条。</b>
     *
     * <p>此前 {@code Kind.NONE} 被归到"已回滚"文案——一旦它有产生点就会输出"世界已回滚"的假话。
     * 本条走真实的登录投递链，逐条断言键。</p>
     */
    @Test
    public void everyDispositionDeliversItsOwnLanguageKey() throws Exception {
        File dir = temporaryDirectory();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        server.overrideWorld = world;
        ShellPlayer player = player(server, world, "tester", 0);
        player.failChatDelivery = false;
        useWorldDirectory(dir);

        RollbackNoticeStore.append(dir, new RollbackNotice("tester", 0, 0, 64, 0, 1, 64, 1, 5L,
            RollbackNotice.Kind.INTERRUPTED_NOT_ROLLED_BACK, Operation.BUILD, RunPhase.INTERRUPTED,
            null, 3L));
        RollbackNoticeStore.append(dir, new RollbackNotice("tester", 0, 0, 64, 0, 1, 64, 1, 7L,
            RollbackNotice.Kind.NONE, Operation.BUILD, RunPhase.DONE, "disk full", 4L));

        manager().onPlayerLoggedIn(new PlayerEvent.PlayerLoggedInEvent(player));

        assertEquals(Arrays.asList(
            "qz_architect.placement.rollback.notice_interrupted",
            "qz_architect.placement.rollback.notice_no_disposition",
            "qz_architect.placement.rollback.notice_storage"), player.chatKeys);
        assertTrue("投递成功必须取走留痕", RollbackNoticeStore.read(dir).isEmpty());
    }

    /**
     * <b>装载时把"建造中"退回"待填充"</b>（第 53 路审查 I1 的定点防线）。
     *
     * <p>建造执行器<b>不跨重启</b>（它绑着世界、回滚账本与发起玩家），所以磁盘上的 BUILDING 只说明
     * "上次没走正常停机"。若原样装载，那份投影既没有执行器推进、又过不了 fill 的状态闸门，
     * 玩家只能取消它——而取消按不变量 P4 保留已放置的方块、不退材料。</p>
     *
     * <p>用反射直调 {@code loadProjections} 而不是 {@code onServerStarted}：后者还要从
     * {@code MinecraftServer.worldServers} 取世界目录，空壳服务端上那条路依赖更多夹具；
     * 本用例要钉的是装载这一步的降级判据本身。</p>
     */
    @Test
    public void interruptedBuildsAreResetToMarkedOnLoad() throws Exception {
        File dir = temporaryDirectory();
        Projection projection = new Projection(
            5L, "00000000-0000-0000-0000-0000000000aa", "Tester", 0, 0, 64, 0,
            OrthogonalTransform.identity(), null, PlacementMode.STRICT, false, qzbp(), 0L);
        projection.setState(ProjectionState.BUILDING);
        projection.setProgress(128L, 4096L);
        assertTrue("前置：磁盘上要有一份建造中的投影", ProjectionStore.save(dir, projection));
        useWorldDirectory(dir);

        invokeLoadProjections();

        Projection loaded = projectionsOf(manager()).get(Long.valueOf(5L));
        assertNotNull("投影必须被装载", loaded);
        assertEquals("建造中必须退回待填充", ProjectionState.MARKED, loaded.getState());
        assertEquals("运行态进度必须归零", 0L, loaded.getDone());
        assertEquals("重写后的状态必须落盘", ProjectionState.MARKED,
            ProjectionStore.loadAll(dir).get(0).getState());
    }

    /** 未知范围只在首次主动 FILL 补齐；装载与列表查询不解码非活跃投影。 */
    @Test
    public void firstFillBackfillsUnknownBoundsWhileLoadingAndListingStayPassive() throws Exception {
        File dir = temporaryDirectory();
        Projection unbounded = new Projection(
            7L, "00000000-0000-0000-0000-0000000000aa", "Tester", 0, 10, 64, -20,
            OrthogonalTransform.identity(), null, PlacementMode.STRICT, false, qzbp(), 0L);
        assertNull("前置：这份投影没有世界范围（当前格式的合法状态）", unbounded.getBounds());
        assertTrue("前置：磁盘上要有一份说不上范围的投影", ProjectionStore.save(dir, unbounded));
        useWorldDirectory(dir);

        invokeLoadProjections();

        Projection loaded = projectionsOf(manager()).get(Long.valueOf(7L));
        assertNotNull("投影必须被装载", loaded);
        assertNull("装载不解码非活跃投影", loaded.getBounds());
        manager().buildView();
        assertNull("看列表也不触发补框", loaded.getBounds());
        assertEquals(BudgetStatus.UNKNOWN, loaded.getBudget().getStatus());
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("Tester"), world, "Tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        ReceiptRecorder receipt = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(7L, 1L), receipt);
        assertNotNull("首次主动 FILL 补算世界范围", loaded.getBounds());
        assertEquals("补算的锚点就是投影自己的锚点（无层规格时偏移为 0）", 10, loaded.getBounds().minX());
        assertEquals(64, loaded.getBounds().minY());
        assertEquals(-20, loaded.getBounds().minZ());
        assertTrue("尺寸来自蓝图，不能退化成 0", loaded.getBounds().sizeX() > 0L);
        Projection reread = ProjectionStore.loadAll(dir).get(0);
        assertNotNull("补算结果必须落盘，否则每次启动都要重算一遍", reread.getBounds());
        assertEquals(loaded.getBounds().minZ(), reread.getBounds().minZ());
    }

    /**
     * <b>蓝图读不回来的投影仍留在表里，只是没有框</b>：降级不能变成"这份投影没了"。
     *
     * <p>它是玩家资产——材料容器、进度、归属都还在磁盘上；而补算失败只该影响"世界里画不画得出框"。
     * 抛出去的话 {@code loadProjections} 会停在装了一半的状态。</p>
     */
    @Test
    public void aProjectionWhoseBlueprintCannotBeReadKeepsAnUnknownBox() throws Exception {
        File dir = temporaryDirectory();
        Projection broken = new Projection(
            8L, "00000000-0000-0000-0000-0000000000aa", "Tester", 0, 0, 64, 0,
            OrthogonalTransform.identity(), null, PlacementMode.STRICT, false, new byte[] { 9, 9, 9 }, 0L);
        assertTrue(ProjectionStore.save(dir, broken));
        useWorldDirectory(dir);

        invokeLoadProjections();

        Projection loaded = projectionsOf(manager()).get(Long.valueOf(8L));
        assertNotNull("读不出蓝图的投影仍然是玩家资产，必须留在表里", loaded);
        assertNull("但它的世界范围只能保持未知（视图里因此没有框）", loaded.getBounds());
    }

    private static void invokeLoadProjections() throws Exception {
        java.lang.reflect.Method method =
            ServerProjectionRegistry.class.getDeclaredMethod("loadProjections");
        method.setAccessible(true);
        method.invoke(manager());
    }

    /**
     * <b>视图里的材料读数：清单与容器按身份取并集</b>。
     *
     * <p>只列清单会让"需求变小之后容器里多出来的存量"在界面上凭空消失——而它恰恰是玩家取消投影时
     * 能拿回来的东西；只列容器则看不出还缺多少。两条都要出现，且清单里的条目排在前面。</p>
     */
    @Test
    public void viewPairsManifestNeedsWithContainerAmounts() throws Exception {
        useWorldDirectory(temporaryDirectory());
        Projection projection = new Projection(
            6L, "owner", "Owner", 0, 0, 64, 0,
            OrthogonalTransform.identity(), null, PlacementMode.STRICT, false, qzbp(), 0L);
        MaterialIdentity stone = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:stone", 0, null);
        MaterialIdentity leftover = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("minecraft:dirt", 0, null);
        long generation = projection.beginBudget("readout-fixture", 128L);
        projection.advanceBudget(generation, 0L, 128L,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(Collections.singletonMap(stone, Long.valueOf(128L))));
        projection.getBuffer().deposit(stone, 64L);
        projection.getBuffer().deposit(leftover, 5L);
        projectionsOf(manager()).put(Long.valueOf(6L), projection);

        ProjectionReadout readout = manager().buildView().getProjections().get(0);
        List<ProjectionReadout.MaterialLine> lines = readout.getMaterials();

        assertEquals("清单 1 条 + 容器独有 1 条", 2, lines.size());
        assertEquals("minecraft:stone", lines.get(0).getName());
        assertEquals("需求来自清单", 128L, lines.get(0).getBudgetTotal());
        assertEquals("存量来自容器", 64L, lines.get(0).getHave());
        assertEquals("minecraft:dirt", lines.get(1).getName());
        assertEquals("清单里没有的身份需求量为 0", 0L, lines.get(1).getBudgetTotal());
        assertEquals(5L, lines.get(1).getHave());
        assertFalse("没有超界就不该置截断位", readout.isTruncated());
    }

    /**
     * <b>材料读数有条数上界</b>：超过 {@code VIEW_MAX_MATERIAL_ENTRIES} 时截断并如实置位，
     * 而不是把一帧撑到客户端接不住。
     */
    @Test
    public void viewTruncatesOversizedMaterialReadouts() throws Exception {
        useWorldDirectory(temporaryDirectory());
        Projection projection = new Projection(
            7L, "owner", "Owner", 0, 0, 64, 0,
            OrthogonalTransform.identity(), null, PlacementMode.STRICT, false, qzbp(), 0L);
        int oversized = BlueprintPlacementProtocol.VIEW_MAX_MATERIAL_ENTRIES + 3;
        java.util.Map<MaterialIdentity, Long> contributions = new java.util.LinkedHashMap<MaterialIdentity, Long>();
        for (int index = 0; index < oversized; index++) {
            contributions.put(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("test:item" + index, 0, null), Long.valueOf(1L));
        }
        long generation = projection.beginBudget("readout-fixture", oversized);
        projection.advanceBudget(generation, 0L, oversized,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(contributions));
        projectionsOf(manager()).put(Long.valueOf(7L), projection);

        ProjectionReadout readout = manager().buildView().getProjections().get(0);

        assertEquals("必须截到上界", BlueprintPlacementProtocol.VIEW_MAX_MATERIAL_ENTRIES,
            readout.getMaterials().size());
        assertTrue("截断必须如实置位", readout.isTruncated());
    }

    /**
     * <b>终态回执必须真的发出去</b>：受理帧只说"已请求"，玩家要知道这次填充最终怎么了
     *（建成 / 材料不足 / 没有可放置内容 / 回滚失败），只能靠这一帧。
     *
     * <p>纯 JVM 里没有网络通道，生产出口会抛异常并被吞掉。变异实测：把发送那一行删掉，
     * 全仓用例全绿——出口做成端口后这条链路才可断言。</p>
     */
    @Test
    public void terminalReceiptCarriesTheFillOutcome() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);
        TerminalRecorder terminal = new TerminalRecorder();
        setTerminalReceipt(terminal);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false, unresolvableQzbp()), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 9L), accepted);
        assertEquals("前置：填充必须被受理", Status.SUCCESS, accepted.status());
        assertFalse("受理帧不是终态帧", accepted.receipt.isSettled());

        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        assertNotNull("建造跑到终态必须回一帧", terminal.receipt);
        assertTrue("必须是终态帧", terminal.receipt.isSettled());
        assertEquals(Operation.BUILD, terminal.receipt.getOperation());
        assertEquals("终态帧必须指向这次填充的投影", id, terminal.receipt.getProjectionId());
        // wire 合法但该内容没有恢复能力；预算不能提前把可诊断的跳过变成硬失败。
        assertEquals(Status.SUCCESS, terminal.receipt.getStatus());
        assertEquals(club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase.COMPLETE_WITH_SKIPS,
            terminal.receipt.getOutcome().getPhase());
        assertTrue(terminal.receipt.getOutcome().getWarnings().getSkippedCount() > 0L);
    }

    /**
     * <b>三次真实受理各自拿到一个身份，且受理帧与终态帧同源</b>。
     *
     * <p>手工填写 attempt 的用例只能证明"不同 attempt 不相等"，证明不了服务端真的在受理点分配，
     * 也证明不了移除 / 移动的成功受理带身份（它们曾经走的是"没有身份"的另一条出口）。
     * 这里走真实的 operate → 受理 → 执行器 → 收口路径，读的是回执上真正流动的身份。</p>
     */
    @Test
    public void realAcceptanceGivesEveryRunItsOwnIdentity() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false, unresolvableQzbp()), created);
        long id = created.receipt.getProjectionId();

        TerminalRecorder firstTerminal = new TerminalRecorder();
        setTerminalReceipt(firstTerminal);
        ReceiptRecorder firstAccept = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 1L), firstAccept);
        assertEquals("前置：第一次填充必须被受理", Status.SUCCESS, firstAccept.status());
        assertFalse("受理帧不是终态帧", firstAccept.receipt.isSettled());
        RunIdentity firstRun = firstAccept.receipt.getRun();
        assertNotNull("成功受理必须带运行身份", firstRun);
        assertEquals(Operation.BUILD.getCode(), firstRun.getOperation());
        assertEquals(id, firstRun.getProjectionId());
        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }
        assertNotNull("收口必须回一帧终态", firstTerminal.receipt);
        assertNotNull("终态帧也必须带身份", firstTerminal.receipt.getRun());
        assertTrue("受理帧与终态帧必须是同一次运行",
            firstRun.sameRun(firstTerminal.receipt.getRun()));
        assertNotNull("终态帧必须带终态载荷", firstTerminal.receipt.getOutcome());

        // 第二次填充：另一次运行，必须是另一个受理序号
        TerminalRecorder secondTerminal = new TerminalRecorder();
        setTerminalReceipt(secondTerminal);
        ReceiptRecorder secondAccept = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 2L), secondAccept);
        assertEquals(Status.SUCCESS, secondAccept.status());
        RunIdentity secondRun = secondAccept.receipt.getRun();
        assertNotNull(secondRun);
        assertFalse("同一投影的第二次填充必须是另一次运行", firstRun.sameRun(secondRun));

    }

    /**
     * <b>终态之后，查询仍要答得出"这次是怎么结束的"</b>。
     *
     * <p>作业一收口就被从在途表摘掉，旧实现的视图因此只剩"没有在途运行"——身份、终态原因与首失败
     * 只在那一帧回执里存在过，玩家关掉界面就再也查不到。服务端的每投影运行记录就是为这条路存在的。</p>
     */
    @Test
    public void terminalRunStaysQueryableThroughTheView() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);
        TerminalRecorder terminal = new TerminalRecorder();
        setTerminalReceipt(terminal);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false, unresolvableQzbp()), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 1L), accepted);
        RunIdentity run = accepted.receipt.getRun();
        assertNotNull(run);

        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }
        assertNotNull("前置：这次填充必须已经收口", terminal.receipt);

        ProjectionReadout readout = readoutOf(manager().buildView(), id);
        assertNotNull("收口之后投影仍应在视图里", readout);
        assertNull("这次运行已经结束，不该再报在途快照", readout.getRun());
        RunOutcome outcome = readout.getOutcome();
        assertNotNull("收口之后视图必须给出这次运行的终态", outcome);
        assertTrue("终态身份必须与受理时冻结的那一个同源", run.sameRun(outcome.getIdentity()));
        assertEquals("终态码必须与终态回执一致", terminal.receipt.getStatus(), outcome.getStatus());
    }


    /**
     * 运行记录必须随<b>世界会话</b>结束而清空。
     *
     * <p>注册表是静态单例。同 JVM 换世界时只清投影表与在途作业表、留着上一世界的运行记录，
     * 新世界里复用的投影 id 就会继承旧世界的运行身份、终态原因与首失败。</p>
     */
    @Test
    public void stoppingClearsTheRunRecords() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);
        TerminalRecorder terminal = new TerminalRecorder();
        setTerminalReceipt(terminal);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();
        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 1L), accepted);
        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }
        assertNotNull("前置：这次填充必须已经收口", terminal.receipt);
        assertFalse("前置：这次运行必须已经留下记录", runRecordsOf(manager()).isEmpty());

        manager().onServerStopping();

        assertTrue("停机是世界会话的终点：运行记录必须随之清空",
            runRecordsOf(manager()).isEmpty());
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<Long, ?> runRecordsOf(ServerProjectionRegistry registry) throws Exception {
        Field field = ServerProjectionRegistry.class.getDeclaredField("runRecords");
        field.setAccessible(true);
        return (java.util.Map<Long, ?>) field.get(registry);
    }

    private static ProjectionReadout readoutOf(View view, long id) {
        for (ProjectionReadout row : view.getProjections()) {
            if (row.getId() == id) {
                return row;
            }
        }
        return null;
    }

    /**
     * <b>受理期不得再按「目标区块全在内存」一票否决</b>。
     *
     * <p>实机回归：501×92×501 的投影覆盖 1024 个区块列，而玩家周围只加载了 625 列，旧实现在受理点
     * 直接回 {@code CHUNK_UNLOADED}——巨构永远放不下。缺列不是「拒绝受理」的理由，而是「还没轮到」：
     * 区块由 {@code PlacementChunkGate} 在执行期备齐（下一条用例钉它真的会等而不是失败）。</p>
     */
    @Test
    public void fillIsAcceptedEvenWhenTheTargetChunksAreNotLoaded() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir, false);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 9L), accepted);
        assertEquals("目标区块没在内存里不是拒绝受理的理由", Status.SUCCESS, accepted.status());
        assertEquals("受理后必须进入建造中（区块准备是建造过程的一部分）",
            ProjectionState.BUILDING, projectionsOf(manager()).get(Long.valueOf(id)).getState());
    }

    /**
     * <b>建造作业会等区块供给，而不是失败</b>：供给层还没备齐时每 tick 让出（游标不动、不发终态帧），
     * 一旦列可读就自己接着跑到终态。
     *
     * <p>这条替代一次实机验证：真实服务端上「区块本来没加载 → 服务端自己加载 → 建造继续」要跑几分钟
     * 才能确认，这里用提供者的开关在毫秒级钉住同一条语义（把它改回「一让出就失败」的写法，本用例会在
     * 第 2 tick 就看到终态帧）。</p>
     */
    @Test
    public void theJobWaitsUntilTheChunkSupplyPreparesTheFootprint() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir, false);
        // 故障发生在列就绪后的世界读取，不能让坏定义在 chunkReady 之前抢先收口。
        world.onBlockAccess = () -> { throw new IllegalStateException("simulated target read failure"); };
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);
        TerminalRecorder terminal = new TerminalRecorder();
        setTerminalReceipt(terminal);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, true), created);
        long id = created.receipt.getProjectionId();
        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 9L), accepted);
        assertEquals("前置：填充必须被受理", Status.SUCCESS, accepted.status());

        // 2 tick 的窗口对着「首次触碰才登记」这一条：第 1 tick 只登记需求（那时供给层还是空的），
        // 之后每 tick 重试一次，而供给层要到第 chunkLoadRetries+2 次 advance 才判 READ_FAILED
        // （默认 3 ⇒ 第 5 tick）。实测口径：把 DEFAULT_CHUNK_LOAD_RETRIES 改成 1（配置层允许的最小值）
        // 本条仍绿，改成 0（低于配置下限、真实路径不可达）才红——所以窗口不依赖默认值，只依赖下限 ≥ 1。
        for (int tick = 0; tick < 2; tick++) {
            manager().onServerTick(tick());
        }
        assertNull("区块还没备齐时不得收口（让出不是失败）", terminal.receipt);
        assertFalse("作业必须还在途", jobsOf(manager()).isEmpty());

        // 等价于「服务端把这一列真正加载出来了」：提供者开始报「在内存里」
        world.provider = chunkProvider(true);
        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }
        assertNotNull("列可读之后必须自己跑到终态，而不是等玩家再点一次", terminal.receipt);
        // 即使原版空气身份被其他夹具预热，列就绪后的读取故障也会确定进入失败终态。
        assertEquals(Status.PLACEMENT_FAILED, terminal.receipt.getStatus());
    }

    /**
     * <b>区块真的给不出来时必须报它自己的细分码</b>。
     *
     * <p>旧实现把「没加载 / 读不出 / 等超时 / 超生成限额」全塞进 {@code CHUNK_UNLOADED} 一个码里，
     * 玩家只能翻日志才知道是哪一种（裁定 ③「需要报告失败和原因，追踪它」）。本用例钉住兜底映射：
     * 供给层反复加载不成 ⇒ {@code CHUNK_READ_FAILED}，而不是笼统的 {@code CHUNK_UNLOADED}。</p>
     */
    @Test
    public void anUnpreparableChunkIsReportedWithItsOwnCode() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir, false);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);
        TerminalRecorder terminal = new TerminalRecorder();
        setTerminalReceipt(terminal);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();
        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 9L), accepted);
        assertEquals("前置：填充必须被受理", Status.SUCCESS, accepted.status());

        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }
        assertNotNull("区块给不出来必须收口", terminal.receipt);
        assertEquals(Status.CHUNK_READ_FAILED, terminal.receipt.getStatus());
        assertTrue("收口后不得留在途作业", jobsOf(manager()).isEmpty());
    }

    /**
     * <b>曾填充建造过的投影不能再编辑</b>（用户 2026-09-20 裁定）。
     *
     * <p>再编辑会把投影参数（锚点 / 姿态 / 层规格）搬到「已经写出去的块」旁边，世界里的已建部分与
     * 新的定义对不上。收紧后这条路径整条不存在：要改位置与姿态只能重新投影。</p>
     *
     * <p>它同时钉住「建造中不再有『退回待填充』这个出口」：在途执行器不会因为再编辑被拔掉——
     * 想停下正在跑的建造只能取消投影（P4：世界不动）后重新投影。</p>
     */
    @Test
    public void reeditIsRejectedOnceTheProjectionHasBeenBuilt() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ShellPlayer stranger = player(server("tester"), world, "stranger", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(stranger, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 3L), accepted);
        assertEquals("前置：填充必须被受理", Status.SUCCESS, accepted.status());
        assertEquals("前置：投影进入建造中", ProjectionState.BUILDING,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
        assertFalse("前置：在途执行器必须存在", jobsOf(manager()).isEmpty());

        ReceiptRecorder foreign = new ReceiptRecorder();
        manager().operate(stranger, OperationRequest.of(id, Operation.REEDIT), foreign);
        assertEquals("再编辑是归属者专属", Status.OWNER_ONLY, foreign.status());

        int blocksBefore = world.blocks.size();
        ReceiptRecorder reedit = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REEDIT), reedit);

        assertEquals("已经开始过建造的投影不能再编辑", Status.ALREADY_BUILT, reedit.status());
        assertTrue("拒绝同样是即时终态帧", reedit.receipt.isSettled());
        assertEquals("投影状态必须原样留在建造中", ProjectionState.BUILDING,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
        assertFalse("被拒绝的再编辑不得拔掉在途执行器", jobsOf(manager()).isEmpty());
        assertEquals("世界必须零改动", blocksBefore, world.blocks.size());
        assertEquals("投影必须留在表里", 1, projectionsOf(manager()).size());
        assertTrue("存档文件必须还在", !ProjectionStore.loadAll(dir).isEmpty());

        ReceiptRecorder again = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REEDIT), again);
        assertEquals("重复请求仍是同一条拒绝", Status.ALREADY_BUILT, again.status());
    }

    /**
     * <b>还没填充过的投影仍然可以再编辑</b>：参数冻结只针对「已经开始过建造」的那些。
     *
     * <p>判据是受理过的填充批次（不变量 P3 不追踪已放置块，服务端没有更细的事实），因此这里用一份
     * 从未 fill 过的投影钉住「冻结没有误伤正常编辑」。</p>
     */
    @Test
    public void reeditStillWorksBeforeAnyFill() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder reedit = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REEDIT), reedit);

        assertEquals("从未填充过的投影可以再编辑", Status.SUCCESS, reedit.status());
        assertEquals("再编辑后仍是待填充", ProjectionState.MARKED,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
    }

    /**
     * <b>曾填充建造过的投影不能再移动</b>（用户 2026-09-20 裁定）。
     *
     * <p>移动会把锚点搬到新位置，而世界里已经写出去的那部分留在原地——单锚点表达不了这种分叉
     * 所以参数受理 BUILD 后就持续冻结。</p>
     */
    @Test
    public void moveIsRejectedOnceTheProjectionHasBeenBuilt() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 3L), accepted);
        assertEquals("前置：填充必须被受理", Status.SUCCESS, accepted.status());

        ReceiptRecorder move = new ReceiptRecorder();
        manager().operate(
            player, OperationRequest.move(id, 64, 64, 64), move);

        assertEquals("已经开始过建造的投影不能再移动", Status.ALREADY_BUILT, move.status());
        assertEquals("投影状态必须原样留在建造中", ProjectionState.BUILDING,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
        assertFalse("被拒绝的移动不得拔掉在途执行器", jobsOf(manager()).isEmpty());
    }

    /**
     * <b>建造终态必须落盘</b>：磁盘上停在 {@code BUILDING} 的投影，重启时会按
     * {@code loadProjections} 的口径退回"待填充"——世界已经建好而投影显示还在建造中，玩家会再填充
     * 一次，收口就再扣一次材料。变异实测：把终态那次落盘删掉，本条会看到文件仍是 BUILDING。
     */
    @Test
    public void settlingABuildPersistsTheTerminalState() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 4L), accepted);
        assertEquals("前置：填充必须被受理", Status.SUCCESS, accepted.status());
        assertEquals("前置：受理时把 BUILDING 落盘", ProjectionState.BUILDING,
            ProjectionStore.loadAll(dir).get(0).getState());
        // 主动制造真实运行失效，不依赖纯 JVM 注册表偶然为空或平台空气常量的初始化顺序。
        player.isDead = true;

        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        ProjectionState inMemory = projectionsOf(manager()).get(Long.valueOf(id)).getState();
        assertFalse("前置：玩家死亡后建造必须以失败收口",
            inMemory == ProjectionState.BUILDING);
        assertEquals("终态必须落盘：磁盘状态要与内存一致",
            inMemory, ProjectionStore.loadAll(dir).get(0).getState());
    }

    /** 纯平移与终结都不触碰手放建筑；账只交最终 B。 */
    @Test
    public void moveAndClosingKeepHandPlacedWorldAndMaterialHistory() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        useWorldDirectory(dir);
        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();
        Projection projection = projectionsOf(manager()).get(Long.valueOf(id));
        MaterialIdentity key = MaterialIdentities.keyOf(new ItemStack(registeredItem("test:balance"), 1, 0));
        projection.getBuffer().deposit(key, 73L);
        projection.setSuppliedTotals(Collections.singletonMap(key, Long.valueOf(100L)));
        Object budget = projection.getBudget();
        Block handPlaced = shell(ShellBlock.class);
        world.blocks.put("0,64,0", handPlaced);
        world.blocks.put("1,64,0", handPlaced);
        world.onBlockAccess = () -> { throw new AssertionError("纯 MOVE/终结不得读世界匹配"); };
        int writes = world.writeCalls;
        ReceiptRecorder moved = new ReceiptRecorder();
        // 原地提交也是合法纯平移，不能沿用世界搬运的相交拒绝。
        manager().operate(player, OperationRequest.move(id, 0, 64, 0), moved);
        assertEquals(Status.SUCCESS, moved.status());
        manager().operate(player, OperationRequest.move(id, 1, 64, 0), moved);
        assertEquals(Status.SUCCESS, moved.status());
        assertEquals(1, projection.getOriginX());
        assertEquals(1, projection.getBounds().minX());
        assertEquals(73L, projection.getBuffer().amountOf(key));
        assertEquals(Long.valueOf(100L), projection.getSuppliedTotals().get(key));
        assertSame(budget, projection.getBudget());
        assertTrue(jobsOf(manager()).isEmpty());
        ReceiptRecorder ended = new ReceiptRecorder();
        manager().operate(player, OperationRequest.cancel(id, 21L), ended);
        assertEquals(Status.SUCCESS, ended.status());
        assertEquals(1, world.spawnedEntities.size());
        assertEquals(73, ((EntityItem) world.spawnedEntities.get(0)).getEntityItem().stackSize);
        assertEquals(writes, world.writeCalls);
        assertSame(handPlaced, world.blocks.get("0,64,0"));
        assertSame(handPlaced, world.blocks.get("1,64,0"));
        assertEquals(0L, projection.getBuffer().amountOf(key));
        assertTrue(projectionsOf(manager()).isEmpty());
        assertTrue(ProjectionStore.loadAll(dir).isEmpty());
    }

    @Test
    public void failedMoveSaveRestoresAnchorAndBounds() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        useWorldDirectory(dir);
        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();
        Projection projection = projectionsOf(manager()).get(Long.valueOf(id));
        RegionBounds bounds = projection.getBounds();
        useWorldDirectory(null);
        ReceiptRecorder moved = new ReceiptRecorder();
        manager().operate(player, OperationRequest.move(id, 90, 64, 90), moved);
        assertEquals(Status.SERVER_STORAGE_UNAVAILABLE, moved.status());
        assertEquals(0, projection.getOriginX());
        assertEquals(0, projection.getOriginZ());
        assertSame(bounds, projection.getBounds());
        assertEquals(0, world.writeCalls);
    }

    /** 拒收、无法还原、超 int 都保留同一取消者责任；重启不会自动再发。 */
    @Test
    public void partialClosingKeepsIdentityDebtAcrossRestart() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        useWorldDirectory(dir);
        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();
        Projection projection = projectionsOf(manager()).get(Long.valueOf(id));
        MaterialIdentity paid = MaterialIdentities.keyOf(new ItemStack(registeredItem("test:paid"), 1, 0));
        MaterialIdentity rejected = MaterialIdentities.keyOf(new ItemStack(registeredItem("test:rejected"), 1, 0));
        MaterialIdentity missing = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("test:missing", 0, null);
        MaterialIdentity huge = MaterialIdentities.keyOf(new ItemStack(registeredItem("test:huge"), 1, 0));
        projection.getBuffer().deposit(paid, 4L);
        projection.getBuffer().deposit(rejected, 5L);
        projection.getBuffer().deposit(missing, 6L);
        projection.getBuffer().deposit(huge, (long) Integer.MAX_VALUE + 1L);
        world.acceptedSpawns = 1;
        ReceiptRecorder ended = new ReceiptRecorder();
        manager().operate(player, OperationRequest.cancel(id, 31L), ended);
        assertEquals(Status.SERVER_STORAGE_UNAVAILABLE, ended.status());
        assertEquals(1, world.spawnedEntities.size());
        assertEquals(0L, projection.getBuffer().amountOf(paid));
        assertEquals(5L, projection.getBuffer().amountOf(rejected));
        assertEquals(6L, projection.getBuffer().amountOf(missing));
        assertEquals((long) Integer.MAX_VALUE + 1L, projection.getBuffer().amountOf(huge));
        invokeLoadProjections();
        projection = projectionsOf(manager()).get(Long.valueOf(id));
        assertEquals(ProjectionState.CLOSING, projection.getState());
        assertEquals(player.getUniqueID().toString(), projection.getClosingRecipient());
        assertEquals(31L, projection.getClosingRequestId());
        assertEquals(Long.valueOf(4L), projection.getClosingOpeningBalance().get(paid));
        assertEquals(0L, projection.getBuffer().amountOf(paid));
        manager().onServerTick(tick());
        assertEquals("重启后不自动交付", 1, world.spawnedEntities.size());
        for (OperationRequest request : new OperationRequest[] { OperationRequest.build(id, 32L),
            OperationRequest.supply(id, 32L, club.heiqi.qz_architect.blueprint.projection.SupplyMode.NORMAL),
            OperationRequest.move(id, 50, 64, 0), OperationRequest.of(id, Operation.REEDIT) }) {
            ReceiptRecorder denied = new ReceiptRecorder();
            manager().operate(player, request, denied);
            assertEquals(Status.STATE_NOT_ALLOWED, denied.status());
        }
        ShellPlayer stranger = player(server("tester"), world, "stranger", 0);
        manager().operate(stranger, OperationRequest.cancel(id, 32L), ended);
        assertEquals(Status.OWNER_ONLY, ended.status());
        world.acceptedSpawns = Integer.MAX_VALUE;
        manager().operate(player, OperationRequest.cancel(id, 33L), ended);
        assertEquals(Status.SERVER_STORAGE_UNAVAILABLE, ended.status());
        assertEquals(2, world.spawnedEntities.size());
        assertEquals(31L, projection.getClosingRequestId());
        assertEquals(0, world.writeCalls);
    }

    /** 交付前保存失败零发物；交付后保存失败保扣账且禁止再 BUILD。 */
    @Test
    public void closingSaveFailuresKeepDebtAndNeverRepayDeliveredBalance() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        useWorldDirectory(dir);
        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();
        Projection projection = projectionsOf(manager()).get(Long.valueOf(id));
        MaterialIdentity key = MaterialIdentities.keyOf(new ItemStack(registeredItem("test:save"), 1, 0));
        projection.getBuffer().deposit(key, 2L);
        useWorldDirectory(null);
        ReceiptRecorder ended = new ReceiptRecorder();
        manager().operate(player, OperationRequest.cancel(id, 41L), ended);
        assertEquals(Status.SERVER_STORAGE_UNAVAILABLE, ended.status());
        assertTrue(world.spawnedEntities.isEmpty());
        assertEquals(2L, projection.getBuffer().amountOf(key));
        assertEquals(ProjectionState.CLOSING, projection.getState());
        useWorldDirectory(dir);
        world.onSpawnAccepted = () -> {
            try { useWorldDirectory(null); } catch (Exception failure) { throw new AssertionError(failure); }
        };
        manager().operate(player, OperationRequest.cancel(id, 42L), ended);
        assertEquals(Status.SERVER_STORAGE_UNAVAILABLE, ended.status());
        assertEquals(1, world.spawnedEntities.size());
        assertEquals(0L, projection.getBuffer().amountOf(key));
        assertEquals(ProjectionState.CLOSING, projection.getState());
        ReceiptRecorder build = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 43L), build);
        assertEquals(Status.STATE_NOT_ALLOWED, build.status());
        useWorldDirectory(dir);
        world.onSpawnAccepted = null;
        manager().operate(player, OperationRequest.cancel(id, 44L), ended);
        assertEquals(Status.SUCCESS, ended.status());
        assertEquals(1, world.spawnedEntities.size());
        assertFalse(projectionsOf(manager()).containsKey(Long.valueOf(id)));
        assertTrue(ProjectionStore.loadAll(dir).isEmpty());
    }

    /** 两次真实保存成功后只让删档命中非空目录；重试不能再保存或交付。 */
    @Test
    public void failedArchiveDeletionKeepsClosingAndRetriesOnlyDeletion() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        useWorldDirectory(dir);
        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();
        Projection projection = projectionsOf(manager()).get(Long.valueOf(id));
        MaterialIdentity key = MaterialIdentities.keyOf(new ItemStack(registeredItem("test:delete"), 1, 0));
        projection.getBuffer().deposit(key, 3L);
        File blocked = temporaryDirectory();
        Path obstacle = ProjectionStore.directoryOf(blocked).resolve(id + ".qzproj");
        Files.createDirectories(obstacle);
        Files.write(obstacle.resolve("keep"), new byte[] { 1 });
        int[] accesses = { 0 };
        // 两次持久化用真实目标，第三次目录解析（删档）落到非空目录，从真实 Files.delete 返回失败。
        useWorldDirectory(new File(dir.getPath()) {
            @Override public Path toPath() {
                return ++accesses[0] == 3 ? blocked.toPath() : dir.toPath();
            }
        });
        ReceiptRecorder ended = new ReceiptRecorder();
        manager().operate(player, OperationRequest.cancel(id, 51L), ended);
        assertEquals(Status.SERVER_STORAGE_UNAVAILABLE, ended.status());
        assertEquals(3, accesses[0]);
        assertEquals(ProjectionState.CLOSING, projection.getState());
        assertEquals(0L, projection.getBuffer().amountOf(key));
        assertEquals(1, world.spawnedEntities.size());
        Projection saved = ProjectionStore.loadAll(dir).get(0);
        assertEquals(ProjectionState.CLOSING, saved.getState());
        assertTrue(saved.getBuffer().isEmpty());
        ReceiptRecorder denied = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 52L), denied);
        assertEquals(Status.STATE_NOT_ALLOWED, denied.status());
        accesses[0] = 0;
        useWorldDirectory(new File(dir.getPath()) {
            @Override public Path toPath() {
                accesses[0]++;
                return dir.toPath();
            }
        });
        manager().operate(player, OperationRequest.cancel(id, 53L), ended);
        assertEquals(Status.SUCCESS, ended.status());
        assertEquals("只剩一次删档，不重写余额", 1, accesses[0]);
        assertEquals(1, world.spawnedEntities.size());
        assertTrue(ProjectionStore.loadAll(dir).isEmpty());
    }

    private static BlockIdentityResolver shellIdentity(final Block block) {
        return new BlockIdentityResolver() {
            @Override
            public String nameOf(Block candidate) {
                return candidate == null ? null : "test:shell";
            }

            @Override
            public boolean knows(String blockName) {
                return "test:shell".equals(blockName);
            }

            @Override
            public Block blockOf(String blockName) {
                return "test:shell".equals(blockName) ? block : null;
            }
        };
    }


    private static final class TerminalRecorder implements ServerProjectionRegistry.TerminalReceipt {

        private Receipt receipt;

        @Override
        public void send(EntityPlayerMP player, Receipt receipt) {
            this.receipt = receipt;
        }
    }

    private static void setTerminalReceipt(ServerProjectionRegistry.TerminalReceipt receipt) throws Exception {
        Field field = ServerProjectionRegistry.class.getDeclaredField("terminalReceipt");
        field.setAccessible(true);
        field.set(manager(), receipt);
    }

    private static void resetTerminalReceipt() throws Exception {
        // null ＝ 生产状态（不注入，走网络层兜底）
        setTerminalReceipt(null);
    }

    /**
     * <b>不注入时也一定有一个终态出口</b>。
     *
     * <p>独立审查实测：静态初始化顺序让注册表实例先构造，那一刻"默认出口"字段还是 null——生产里
     * 每次终态收口都抛 NPE 并被吞成 ERROR（材料不足 / 冲突 / 回滚失败永远到不了玩家），而所有用例
     * 都靠注入记录器，因此全绿。这条换一个可断言的形态：出口由
     * {@code effectiveTerminalReceipt()} 解析，未注入时回落网络层，恒不为 null。</p>
     */
    @Test
    public void theEffectiveTerminalReceiptIsNeverNull() throws Exception {
        resetTerminalReceipt();

        assertNotNull("不注入时也必须有一个出口：端口为 null 时每次终态收口都会抛 NPE 被吞成 ERROR",
            manager().effectiveTerminalReceipt());
    }

    // ------------------------------------------------------------------ 装配

    private static ServerProjectionRegistry manager() {
        return ServerProjectionRegistry.getInstance();
    }

    private File worldDirectoryBefore;

    private static File registryWorldDirectory() throws Exception {
        Field field = ServerProjectionRegistry.class.getDeclaredField("worldDirectory");
        field.setAccessible(true);
        return (File) field.get(manager());
    }

    /** 把投影存档目录指向本用例自己的临时目录（生产侧由 {@code onServerStarted} 装填）。 */
    private void useWorldDirectory(File directory) throws Exception {
        setField(manager(), ServerProjectionRegistry.class, "worldDirectory", directory);
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<Long, Projection> projectionsOf(ServerProjectionRegistry registry) throws Exception {
        Field field = ServerProjectionRegistry.class.getDeclaredField("projections");
        field.setAccessible(true);
        return (java.util.Map<Long, Projection>) field.get(registry);
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<Long, ServerProjectionRegistry.ProjectionJob> jobsOf(ServerProjectionRegistry registry)
        throws Exception {
        Field field = ServerProjectionRegistry.class.getDeclaredField("jobs");
        field.setAccessible(true);
        return (java.util.Map<Long, ServerProjectionRegistry.ProjectionJob>) field.get(registry);
    }

    private static File temporaryDirectory() throws Exception {
        return Files.createTempDirectory("projection-wiring").toFile();
    }

    private static CreateRequest createRequest(int dimension, boolean force) throws Exception {
        return createRequest(dimension, force, qzbp());
    }

    private static CreateRequest createRequest(int dimension, boolean force, byte[] qzbp) {
        return new CreateRequest(11L, dimension, 0, 64, 0, force, PlacementMode.STRICT,
            OrthogonalTransform.identity(), qzbp);
    }

    /**
     * 需要确定失败终态的夹具：wire 合法，但内容缺少平台 metadata 语义。
     * 不能依赖 Blocks.air 恰为 null 来制造失败；其他用例曾临时写过该 static final，
     * JVM 热编译后即使还原字段，也不保证所有既编译调用点读取相同对象。
     */
    private static byte[] unresolvableQzbp() throws Exception {
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:invalid_target"), "invalid", 1, 1, 1);
        BlueprintState state = BlueprintState.content(LegacyBlockStateEncoding.SCHEMA, ContentId.parse("test:invalid_target"),
            new ContentId[0], new club.heiqi.qz_architect.blueprint.model.StateValue[0]);
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
        for (int i = 0; i < CubicCell.VOLUME; i++) ids.append(i == 0 ? 1 : 0);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        QzbpCodec.write(Blueprint.builder(header).append(new CubicCell(
            new BlueprintState[] { BlueprintState.empty(), state }, ids.freeze())).build(), out);
        return out.toByteArray();
    }

    /** 16 立方全空气蓝图：只用于让受理链走到底，内容不参与断言。 */
    private static byte[] qzbp() throws Exception {
        BlueprintHeader header = new BlueprintHeader(
            ContentId.parse("qz_architect:platform_wiring_test"), "platform-wiring-test", 16, 16, 16, 0, 0, 0);
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 1);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(0);
        }
        CubicCell cell = new CubicCell(new BlueprintState[] { BlueprintState.empty() }, ids.freeze());
        Blueprint blueprint = Blueprint.builder(header).append(cell).build();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        QzbpCodec.write(blueprint, out);
        return out.toByteArray();
    }

    /** 进程级静态通道字段；用例前后由 {@link #captureChannel()} / {@link #releaseActiveJob()} 快照还原。 */
    private Object channelBefore;

    /**
     * 原生注册表与用例前的内容快照。
     *
     * <p>不能用 Unsafe 替换 {@code static final Item.itemRegistry}：JIT 暖机后可能继续读取旧引用，
     * 注册写进新表、身份解析却读旧表，真实 REMOVE 用例便会误报物品无法还原。
     * 复用 FML 自己的 {@code set} 复制/清空/恢复内容，始终保留原表对象，既隔离用例也不改生产路径。</p>
     */
    private Object installedRegistry;
    private Object itemRegistryBefore;
    /** 本用例注册物品用的 id 计数器（空注册表里 id 只求唯一）。 */
    private int nextItemId = 4096;

    private static Field channelField() throws Exception {
        Field channel = BlueprintPlacementNetwork.class.getDeclaredField("channel");
        channel.setAccessible(true);
        return channel;
    }

    private static Object readField(Object target, String name) throws Exception {
        return field(target.getClass(), name).get(target);
    }

    private static TickEvent.ServerTickEvent tick() {
        return new TickEvent.ServerTickEvent(TickEvent.Phase.START);
    }

    /** 回执记录器：结果码、投影 id 与调用次数都可断言。 */
    private static final class ReceiptRecorder implements ReceiptSink {

        private Receipt receipt;
        private int calls;

        @Override
        public void receipt(Receipt receipt) {
            this.receipt = receipt;
            this.calls++;
        }

        private Status status() {
            return receipt == null ? null : receipt.getStatus();
        }
    }

    @Test
    public void productionRuleRevisionRebuildsTheActualObservationSnapshot() throws Exception {
        File dir = temporaryDirectory();
        Field singleton = null;
        for (Field field : MinecraftServer.class.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) && field.getType() == MinecraftServer.class) {
                singleton = field;
                break;
            }
        }
        assertNotNull(singleton);
        singleton.setAccessible(true);
        Object previousServer = singleton.get(null);
        try (club.heiqi.qz_architect.integration.minecraft.FluidPlacementFixture registry =
                 new club.heiqi.qz_architect.integration.minecraft.FluidPlacementFixture();
             club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport scope =
                 new club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport()) {
            ContentId id = ContentId.parse("observation_test:frozen_rules");
            Block block = shell(ShellBlock.class);
            Method raw = FMLControlledNamespacedRegistry.class.getDeclaredMethod(
                "addObjectRaw", int.class, String.class, Object.class);
            raw.setAccessible(true);
            raw.invoke(Block.blockRegistry, 20, id.toString(), block);
            java.util.concurrent.atomic.AtomicInteger wantedMetadata = new java.util.concurrent.atomic.AtomicInteger();
            club.heiqi.qz_architect.integration.minecraft.MinecraftContributions.register(id,
                club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities.RESOLVE, () -> {
                    int frozenMetadata = wantedMetadata.get();
                    return new club.heiqi.qz_architect.blueprint.adapter.BoundContribution<>(
                        new club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor<>(id,
                            club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities.RESOLVE,
                            club.heiqi.qz_architect.blueprint.adapter.ContentSelection.indexed(Collections.singletonList(id)),
                            club.heiqi.qz_architect.blueprint.adapter.SchemaRange.exactly(LegacyBlockStateEncoding.SCHEMA),
                            10, "frozen-rules-" + frozenMetadata,
                            club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor.ExecutionDomain.OWNER_THREAD),
                        content -> club.heiqi.qz_architect.blueprint.adapter.ConversionResult.supported(
                            new club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState(block, frozenMetadata)));
                });
            scope.publish();
            BlueprintHeader header = new BlueprintHeader(id, "frozen-rules", 1, 1, 1);
            PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
            for (int i = 0; i < CubicCell.VOLUME; i++) ids.append(i == 0 ? 1 : 0);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            QzbpCodec.write(Blueprint.builder(header).append(new CubicCell(new BlueprintState[] {
                BlueprintState.empty(), LegacyBlockStateEncoding.opaque(id, 0) }, ids.freeze())).build(), bytes);
            ShellWorld world = world(0, dir);
            world.setBlock(0, 64, 0, block, 0, 2);
            ShellServer server = server("rule-revision");
            server.overrideWorld = world;
            ShellPlayer player = player(server, world, "rule-revision", 0);
            player.posY = 64;
            ServerSessionRegistry.getInstance().begin(player.id, player);
            singleton.set(null, server);
            ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
            useWorldDirectory(dir);
            ReceiptRecorder created = new ReceiptRecorder();
            manager().create(player, createRequest(0, false, bytes.toByteArray()), created);
            assertEquals(Status.SUCCESS, created.status());
            long projectionId = created.receipt.getProjectionId();
            Method advance = ServerProjectionRegistry.class.getDeclaredMethod("advanceObservation");
            advance.setAccessible(true);
            Field serviceField = ServerProjectionRegistry.class.getDeclaredField("projectionObservations");
            serviceField.setAccessible(true);
            ProjectionObservationService observations = (ProjectionObservationService) serviceField.get(manager());
            for (int tick = 0; tick < 64; tick++) advance.invoke(manager());
            assertTrue(observations.isInstalled(projectionId));
            ObservedTargetState before = observations.snapshot(projectionId);
            assertEquals("初始真实解释必须满足", 1, before.getSatisfiedCount());
            wantedMetadata.set(1);
            club.heiqi.qz_architect.integration.minecraft.MinecraftContributions.invalidate();
            for (int tick = 0; tick < 64; tick++) advance.invoke(manager());
            ObservedTargetState after = observations.snapshot(projectionId);
            assertTrue(after.generation().ruleGeneration() > before.generation().ruleGeneration());
            assertEquals("新代必须使用重新绑定的解释器", 0, after.getSatisfiedCount());
            assertEquals(1, after.getMissingCount());
            ServerSessionRegistry.getInstance().end(player.id, player);
        } finally {
            manager().onServerStopping();
            singleton.set(null, previousServer);

        }
    }

    // ------------------------------------------------------------------ 空壳

    public static final class ShellBlock extends Block {

        private ShellBlock() {
            super(null);
        }

        @Override
        public boolean hasTileEntity(int metadata) {
            return false;
        }
    }

    public static final class ShellWorld extends WorldServer {

        private IChunkProvider provider;
        private ISaveHandler saveHandler;
        /** 未记录过的位置是否算空气：全空世界为 true；CONFLICT 用例置 false。 */
        boolean air;
        /** 写入是否被世界忽略（false ＝ 正常记录）：用于制造写入后失败、驱动回滚链。 */
        boolean ignoreWrites;
        /** 元数据是否被世界忽略（方块照记、元数据始终为 0）：用于让「写后复查」通过而让收口相位抓到不一致。 */
        boolean ignoreMetadata;
        /** 是否忽略「写空气」（回滚的还原动作）：用于制造「回滚跑了但世界没还原」。 */
        boolean ignoreAirWrites;
        /** 内存方块表：写入记录下来，读回同一份，好让「校验」相位真的能通过。 */
        java.util.Map<String, Block> blocks;
        java.util.Map<String, Integer> metadata;
        Runnable onBlockAccess;
        /**
         * 还愿意收下几件落物；0 表示世界从此拒绝（F3 的「发物失败」可控点）。
         *
         * <p>1.7.10 的 {@code World.spawnEntityInWorld} 在目标列不在内存时返回 false，这里把那条
         * 返回值变成可控：修正后的交付必须据此回退责任，而不是把「没落下」当成「已交付」。</p>
         */
        int acceptedSpawns;
        /** 落物时是否抛异常（F3 的「发物异常」可控点，与返回值拒绝分开覆盖）。 */
        boolean throwOnSpawn;
        /** 世界收下一件落物之后的回调：用例用它制造"发放成功之后"的故障（如摘掉存档目录）。 */
        Runnable onSpawnAccepted;
        /** 被世界收下的落物（断言「发了什么、有没有重发」）。 */
        java.util.List<Entity> spawnedEntities;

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
            return blocks.get(at(x, y, z)) == null && air;
        }

        @Override
        public Block getBlock(int x, int y, int z) {
            if (onBlockAccess != null) {
                onBlockAccess.run();
            }
            return blocks.get(at(x, y, z));
        }

        @Override
        public int getBlockMetadata(int x, int y, int z) {
            Integer recorded = metadata.get(at(x, y, z));
            return recorded == null ? 0 : recorded.intValue();
        }

        @Override
        public TileEntity getTileEntity(int x, int y, int z) {
            return null;
        }

        @Override
        public boolean setBlock(int x, int y, int z, Block block) {
            write(x, y, z, block, 0);
            return true;
        }

        @Override
        public boolean setBlock(int x, int y, int z, Block block, int meta, int flags) {
            write(x, y, z, block, meta);
            return true;
        }

        @Override
        public boolean setBlockMetadataWithNotify(int x, int y, int z, int meta, int flags) {
            write(x, y, z, blocks.get(at(x, y, z)), meta);
            return true;
        }

        int writeCalls;

        private void write(int x, int y, int z, Block block, int meta) {
            writeCalls++;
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
            metadata.put(at(x, y, z), Integer.valueOf(ignoreMetadata ? 0 : meta));
        }

        @Override
        public boolean spawnEntityInWorld(Entity entity) {
            if (throwOnSpawn) {
                throw new IllegalStateException("simulated spawn failure");
            }
            if (acceptedSpawns <= 0) {
                return false;
            }
            acceptedSpawns--;
            spawnedEntities.add(entity);
            if (onSpawnAccepted != null) {
                onSpawnAccepted.run();
            }
            return true;
        }

        @Override
        public void markBlockForUpdate(int x, int y, int z) {
        }
    }

    public static final class ShellServer extends MinecraftServer {

        private boolean singlePlayer;
        private String owner;
        private ShellConfigManager manager;
        /** 覆写 worldServerForDimension 的返回值：纯 JVM 里 FML 的 DimensionManager 没有已加载维度。 */
        private WorldServer overrideWorld;

        private ShellServer() {
            super(null, null);
        }

        @Override
        public WorldServer worldServerForDimension(int dimension) {
            return overrideWorld;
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
        /** BUILD 中断与存储健康告知沿同一可靠登录通道投递，失败保留到下次登录。 */
        private java.util.List<String> chatKeys;
        /** 是否让聊天投递失败；默认 true —— 既有用例靠空壳 NPE 制造"投递失败"。 */
        private boolean failChatDelivery = true;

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

        @Override
        public void addChatComponentMessage(net.minecraft.util.IChatComponent component) {
            if (chatKeys != null) {
                chatKeys.add(component instanceof net.minecraft.util.ChatComponentTranslation
                    ? ((net.minecraft.util.ChatComponentTranslation) component).getKey()
                    : component.getUnformattedText());
            }
            if (failChatDelivery) {
                throw new NullPointerException("simulated chat delivery failure");
            }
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
        return world(dimension, dir, true);
    }

    private static ShellWorld world(int dimension, File dir, boolean chunksLoaded) throws Exception {
        ShellWorld world = shell(ShellWorld.class);
        // Unsafe.allocateInstance 不执行字段初始化器：空壳的每个实例字段都必须在这里显式赋值
        // （本用例第一版就栽在这里——air 默认 false，预检直接以 CONFLICT 收口而成功路径永远走不到；
        //  第二次栽在同一个坑上：笔者的台账里早已写过这条，仍然漏了两个集合字段）
        world.air = true;
        world.blocks = new java.util.HashMap<String, Block>();
        world.metadata = new java.util.HashMap<String, Integer>();
        world.acceptedSpawns = Integer.MAX_VALUE;
        world.throwOnSpawn = false;
        world.spawnedEntities = new ArrayList<Entity>();
        ShellProvider provider = new ShellProvider();
        provider.dimensionId = dimension;
        setField(world, World.class, "provider", provider);
        world.provider = chunkProvider(chunksLoaded);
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
        player.chatKeys = new ArrayList<String>();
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

    private static IChunkProvider chunkProvider(final boolean exists) {
        return (IChunkProvider) Proxy.newProxyInstance(
            IChunkProvider.class.getClassLoader(),
            new Class<?>[] { IChunkProvider.class },
            (proxy, method, args) -> {
                if ("chunkExists".equals(method.getName())) {
                    return Boolean.valueOf(exists);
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

    private static Field itemRegistryField() throws Exception {
        Field field = Item.class.getDeclaredField("itemRegistry");
        field.setAccessible(true);
        return field;
    }

    /** 测试反射调用 FML 自身的内容复制入口，不更换任何静态 final 引用。 */
    private static void copyItemRegistry(Object target, Object source) throws Exception {
        Method set = FMLControlledNamespacedRegistry.class.getDeclaredMethod(
            "set", FMLControlledNamespacedRegistry.class);
        set.setAccessible(true);
        set.invoke(target, source);
    }

    /**
     * 造一份空的 FML 物品注册表（与 {@code GameData} 用的同类实例）。
     *
     * <p>构造器是包内可见的，因此只能反射构造；参数与 {@code GameData} 自己的物品注册表一致
     * （maxId 31999、minId 4096、物品判别符 0x02）。</p>
     */
    private static Object freshItemRegistry() throws Exception {
        Constructor<?> constructor = FMLControlledNamespacedRegistry.class.getDeclaredConstructor(
            String.class, int.class, int.class, Class.class, char.class);
        constructor.setAccessible(true);
        return constructor.newInstance(null, Integer.valueOf(31999), Integer.valueOf(4096),
            Item.class, Character.valueOf('\u0002'));
    }

    /**
     * 往用例注册表里登记一个自造物品，返回它。
     *
     * <p>名字即 {@code MaterialIdentities} 记账与还原用的注册名；不登记的物品走未本地化名兜底，
     * 且还原时解不出（{@code toStack} 返回 null）。</p>
     */
    private Item registeredItem(String name) throws Exception {
        Item item = new Item().setUnlocalizedName(name);
        Method raw = FMLControlledNamespacedRegistry.class.getDeclaredMethod(
            "addObjectRaw", int.class, String.class, Object.class);
        raw.setAccessible(true);
        // 直接走包内私有的 addObjectRaw：公开 addObject 会把条目写进全局 GameData，与本用例的隔离相悖
        raw.invoke(installedRegistry, Integer.valueOf(nextItemId++), name, item);
        return item;
    }

    private static void setField(Object target, Class<?> owner, String name, Object value) throws Exception {
        Field f = field(owner, name);
        long offset = U.objectFieldOffset(f);
        if (f.getType() == int.class) {
            U.putInt(target, offset, ((Integer) value).intValue());
        } else if (f.getType() == long.class) {
            U.putLong(target, offset, ((Long) value).longValue());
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
