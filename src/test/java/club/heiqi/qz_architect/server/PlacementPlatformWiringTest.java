package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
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
import java.util.UUID;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.job.BlueprintJobStage;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;
import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.PlacementCursorSource;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.blueprint.placement.ScopedPlacementCursor;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.ProjectionCodec;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.BlockIdentityResolver;
import club.heiqi.qz_architect.integration.minecraft.CostSeamTestBridge;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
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
    @Before
    public void captureChannel() throws Exception {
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
        manager().operate(player, OperationRequest.of(id, Operation.CANCEL), cancelled);

        assertEquals(Status.SUCCESS, cancelled.status());
        assertTrue("取消后投影必须离开投影表", projectionsOf(manager()).isEmpty());
        assertEquals("取消后世界必须零改动", blocksBefore, world.blocks.size());
        assertTrue("取消后存档文件必须消失（否则重启会复活）", ProjectionStore.loadAll(dir).isEmpty());
        assertTrue("删除必须取消预算队列", budgetTasks.isEmpty());
        assertFalse("被删除任务的迟到执行不能提交", retainedBudget.step(0L));
        manager().onServerTick(tick());
        assertTrue("迟到任务与周期保存均不能复活存档", ProjectionStore.loadAll(dir).isEmpty());
    }

    /** 签名回调重入 CANCEL 只排队；BUILD 受理离开临界段后删除且不能复活。 */
    @Test
    public void buildCannotResurrectProjectionDeletedInsideBudgetSignature() throws Exception {
        BudgetComputationTest.RegistrySnapshot snapshot = new BudgetComputationTest.RegistrySnapshot(
            club.heiqi.qz_architect.integration.minecraft.material.MaterialCostAdapters.class);
        try {
            File dir = temporaryDirectory();
            ShellWorld world = world(0, dir);
            ShellPlayer player = player(server("tester"), world, "tester", 0);
            ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
            useWorldDirectory(dir);
            ReceiptRecorder created = new ReceiptRecorder();
            manager().create(player, createRequest(0, false), created);
            long id = created.receipt.getProjectionId();
            ReceiptRecorder cancelled = new ReceiptRecorder();
            club.heiqi.qz_architect.integration.minecraft.material.MaterialCostAdapters.register(
                Collections.singletonList("budget_test:signature-throws"),
                new club.heiqi.qz_architect.integration.minecraft.material.MaterialCostAdapter() {
                    @Override public String id() { return "budget_test:throws"; }
                    @Override public String budgetSemanticSignature() {
                        manager().operate(player, OperationRequest.of(id, Operation.CANCEL), cancelled);
                        assertEquals("重入不能在签名回调内同步删除", 0, cancelled.calls);
                        throw new IllegalStateException("signature computation failed");
                    }
                    @Override public Result resolve(ResolvedState state) { return Result.free(); }
                });
            ReceiptRecorder build = new ReceiptRecorder();
            manager().operate(player, OperationRequest.build(id, 1L), build);
            // 预算签名抛异常会让 activateBudget 内部 catch，不影响 BUILD 受理继续
            assertEquals("BUILD 受理状态", Status.SUCCESS, build.status());
            assertEquals("回调入队留到下一材料安全点，不能无界排空", 0, cancelled.calls);
            manager().onServerTick(tick());
            assertEquals(Status.SUCCESS, cancelled.status());
            assertTrue("CANCEL 后投影必须消失", projectionsOf(manager()).isEmpty());
            assertTrue("CANCEL 后不能留下孤立 BUILD 执行器", jobsOf(manager()).isEmpty());
            assertTrue("CANCEL 后不能留下被删除投影的预算任务", ((java.util.Map<?, ?>) readField(manager(), "budgets")).isEmpty());
            manager().onServerTick(tick());
            assertTrue("周期保存不得复活已删投影", ProjectionStore.loadAll(dir).isEmpty());
        } finally {
            snapshot.restore();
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
        Method advance = ServerProjectionRegistry.class.getDeclaredMethod("advanceSupplies");
        advance.setAccessible(true);
        // 单独推进真实供料服务以模拟独立预算尚未完成；不伪造 D，也不推进世界安装。
        // 纯 JVM 未引导原版注册表，Blocks.air 为 null；补平台事实后完整走真实准备器，finally 还原。
        Field airField = net.minecraft.init.Blocks.class.getDeclaredField("air");
        Object airBase = U.staticFieldBase(airField);
        long airOffset = U.staticFieldOffset(airField);
        Object originalAir = U.getObject(airBase, airOffset);
        U.putObject(airBase, airOffset, shell(ShellBlock.class));
        try {
            for (int i = 0; i < 128 && !dynamic.receipt.isSettled(); i++) advance.invoke(manager());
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
        projection.advanceBudget(generation, 0L, 1L, Collections.<MaterialKey, Long>emptyMap());
        advance.invoke(manager());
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
        MaterialKey key = MaterialIdentities.keyOf(required);
        PendingMaterialDemand demand = new PendingMaterialDemand();
        demand.add(10L, required);
        demand.add(11L, required);
        demand.add(10L, required);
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

    /** 真实 CANCEL 等跨 tick 结算后才回执、删档、释放；P2 仍销毁最终余额，不发物。 */
    @Test
    public void cancelWaitsForPendingBuildSettlementBeforeDeletingOrReleasing() throws Exception {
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
        MaterialKey key = MaterialIdentities.keyOf(RequiredItemStack.of(item, 0, null));
        projection.getBuffer().deposit(key, 2L);
        projection.setSuppliedTotals(Collections.singletonMap(key, Long.valueOf(7L)));
        Block block = shell(ShellBlock.class);
        PlacementCursorSource source = new PlacementCursorSource() {
            public TransformedDimensions getDimensions() { return new TransformedDimensions(2, 1, 1); }
            public long getVolume() { return 2L; }
            public long localX(long index) { return index; }
            public long localY(long index) { return 0L; }
            public long localZ(long index) { return 0L; }
            public PlacementSlot get(long index) { return PlacementSlot.supported(BlueprintState.empty(), null); }
        };
        BuildJob job = new BuildJob(player, projection, world,
            new ScopedPlacementCursor(source, PlacementScope.full(2, 1, 1)),
            PlacementBounds.at(0, 64, 0, 2, 1, 1),
            new RunIdentity(1, id, Operation.BUILD.getCode(), 1L),
            new ServerProjectionRegistry.ObservationClock(), shellIdentity(block),
            state -> new ResolvedState(block, 0), new MinecraftTileEntityDataAdapter(),
            PlacementModeAdapterFactory.forPlayer(player), CostSeamTestBridge.resolverWithItem(item),
            (target, required) -> null,
            (status, phase, placed, detail) -> { throw new AssertionError("接管不能额外发送 BUILD 终态"); });
        jobsOf(manager()).put(Long.valueOf(id), job);
        projection.setState(ProjectionState.BUILDING);
        assertTrue(ProjectionStore.save(dir, projection));
        for (int tick = 0; tick < 64 && readField(job, "stage") != Stage.FINALIZE; tick++) {
            job.step();
        }
        assertEquals(Stage.FINALIZE, readField(job, "stage"));
        assertEquals(2L, job.counters().getCharged());
        Path archive = ProjectionStore.directoryOf(dir).resolve(id + ".qzproj");
        byte[] beforeCancel = Files.readAllBytes(archive);
        ReceiptRecorder cancelled = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.CANCEL), receipt -> {
            assertEquals("必须先退失败单元再给取消结果", 1L, job.counters().getRefunded());
            assertEquals("完整单元仍保留净消费", 1L, job.counters().getNetConsumed());
            cancelled.receipt(receipt);
        });
        assertEquals("未决时不能假报取消完成", 0, cancelled.calls);
        assertEquals(Stage.SETTLING, readField(job, "stage"));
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
        ReceiptRecorder competing = new ReceiptRecorder();
        manager().operate(player, OperationRequest.supply(id, 99L, club.heiqi.qz_architect.blueprint.projection.SupplyMode.REPLENISH), competing);
        assertEquals("结算期拒绝新的材料/安装操作", Status.STATE_NOT_ALLOWED, competing.status());
        // 请求取消后、判定前外界拆掉第二格：应按这一次读数退第二格，第一格不退。
        world.blocks.remove("1,64,0");
        for (int tick = 0; tick < 64 && cancelled.calls == 0; tick++) {
            manager().onServerTick(tick());
        }
        assertEquals(Status.SUCCESS, cancelled.status());
        assertEquals(1, cancelled.calls);
        assertFalse(jobsOf(manager()).containsKey(Long.valueOf(id)));
        assertFalse(projectionsOf(manager()).containsKey(Long.valueOf(id)));
        assertFalse(Files.exists(archive));
        assertEquals("结算完成后才释放窗口", 0, supply.outstandingDemands());
        assertEquals("退款不改 S", Long.valueOf(7L), projection.getSuppliedTotals().get(key));
        assertEquals("旧 CANCEL 销毁最终 B，不向玩家发物", 0, world.spawnedEntities.size());
        assertEquals("保留完整单元现场", 1, world.blocks.size());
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
        manager().operate(stranger, OperationRequest.of(created.receipt.getProjectionId(), Operation.CANCEL), rejected);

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
        manager().operate(player, OperationRequest.of(4242L, Operation.CANCEL), recorder);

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
            RollbackNotice.Kind.ROLLBACK_COMPLETE, Operation.REMOVE, RunPhase.CANCELLED, null, 0L));

        // 让投递必定失败：玩家是 Unsafe 造出来的空壳，addChatComponentMessage 会 NPE
        manager().onPlayerLoggedIn(new PlayerEvent.PlayerLoggedInEvent(player));

        List<RollbackNotice> remaining = RollbackNoticeStore.read(dir);
        assertEquals("投递失败后必须把留痕写回，等下次登录", 1, remaining.size());
        assertEquals("tester", remaining.get(0).getPlayerName());
    }

    /**
     * <b>三种世界处置都要经同一条登录投递链写回</b>（Q17）：MOVE / REMOVE 的"已还原 / 回滚不完整"
     * 原义不变，BUILD 的"中断未回滚"绝不显示成"已回滚"；投递失败时逐条写回，不互相覆盖。
     */
    @Test
    public void undeliverableNoticesKeepEveryDispositionAcrossTheDeliveryFailure() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        useWorldDirectory(dir);

        RollbackNoticeStore.append(dir, new RollbackNotice("tester", 0, 0, 64, 0, 1, 64, 1, 1L,
            RollbackNotice.Kind.ROLLBACK_COMPLETE, Operation.REMOVE, RunPhase.CANCELLED, null, 1L));
        RollbackNoticeStore.append(dir, new RollbackNotice("tester", 0, 0, 64, 0, 1, 64, 1, 1L,
            RollbackNotice.Kind.ROLLBACK_INCOMPLETE, Operation.MOVE, RunPhase.FAILED, null, 2L));
        RollbackNoticeStore.append(dir, new RollbackNotice("tester", 0, 0, 64, 0, 1, 64, 1, 5L,
            RollbackNotice.Kind.INTERRUPTED_NOT_ROLLED_BACK, Operation.BUILD, RunPhase.INTERRUPTED,
            "disk full", 3L));

        manager().onPlayerLoggedIn(new PlayerEvent.PlayerLoggedInEvent(player));

        List<RollbackNotice> remaining = RollbackNoticeStore.read(dir);
        assertEquals("投递失败后三条必须全部写回", 3, remaining.size());
        assertEquals(RollbackNotice.Kind.ROLLBACK_COMPLETE, remaining.get(0).getKind());
        assertEquals(RollbackNotice.Kind.ROLLBACK_INCOMPLETE, remaining.get(1).getKind());
        assertEquals(RollbackNotice.Kind.INTERRUPTED_NOT_ROLLED_BACK, remaining.get(2).getKind());
        assertTrue("MOVE / REMOVE 的\u300c回滚不完整\u300d原义保留", remaining.get(1).isIncomplete());
        assertFalse("BUILD 绝不显示已回滚", remaining.get(2).isIncomplete());
        assertEquals("存储故障事实随告知一起写回", "disk full", remaining.get(2).getStorageFailure());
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
        manager().create(player, createRequest(0, false), created);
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
        manager().create(player, createRequest(0, false), created);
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
        assertFalse("无处置不得谎称回滚不完整", notices.get(0).isIncomplete());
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

        RollbackNoticeStore.append(dir, new RollbackNotice("tester", 0, 0, 64, 0, 1, 64, 1, 1L,
            RollbackNotice.Kind.ROLLBACK_COMPLETE, Operation.REMOVE, RunPhase.CANCELLED, null, 1L));
        RollbackNoticeStore.append(dir, new RollbackNotice("tester", 0, 0, 64, 0, 1, 64, 1, 1L,
            RollbackNotice.Kind.ROLLBACK_INCOMPLETE, Operation.MOVE, RunPhase.FAILED, null, 2L));
        RollbackNoticeStore.append(dir, new RollbackNotice("tester", 0, 0, 64, 0, 1, 64, 1, 5L,
            RollbackNotice.Kind.INTERRUPTED_NOT_ROLLED_BACK, Operation.BUILD, RunPhase.INTERRUPTED,
            null, 3L));
        RollbackNoticeStore.append(dir, new RollbackNotice("tester", 0, 0, 64, 0, 1, 64, 1, 7L,
            RollbackNotice.Kind.NONE, Operation.BUILD, RunPhase.DONE, "disk full", 4L));

        manager().onPlayerLoggedIn(new PlayerEvent.PlayerLoggedInEvent(player));

        assertEquals(Arrays.asList(
            "qz_architect.placement.rollback.notice",
            "qz_architect.placement.rollback.notice_incomplete",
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
        MaterialKey stone = new MaterialKey("minecraft:stone", 0, null);
        MaterialKey leftover = new MaterialKey("minecraft:dirt", 0, null);
        long generation = projection.beginBudget("readout-fixture", 128L);
        projection.advanceBudget(generation, 0L, 128L, Collections.singletonMap(stone, Long.valueOf(128L)));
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
        java.util.Map<MaterialKey, Long> contributions = new java.util.LinkedHashMap<MaterialKey, Long>();
        for (int index = 0; index < oversized; index++) {
            contributions.put(new MaterialKey("test:item" + index, 0, null), Long.valueOf(1L));
        }
        long generation = projection.beginBudget("readout-fixture", oversized);
        projection.advanceBudget(generation, 0L, oversized, contributions);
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
        manager().create(player, createRequest(0, false), created);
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
        // 纯 JVM 里没有方块注册表：逐格状态解析解不出目标状态，建造只能以解析失败收口
        //（「全空气 ⇒ 没有可放置内容」由 PlacementJobTest 注入状态解析端口覆盖）
        assertEquals("建造失败必须以真实失败码收口到终态帧",
            Status.PLACEMENT_FAILED, terminal.receipt.getStatus());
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
        manager().create(player, createRequest(0, false), created);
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

        // 移除：同样是成功异步受理，必须与填充共用同一个受理形态
        TerminalRecorder removeTerminal = new TerminalRecorder();
        setTerminalReceipt(removeTerminal);
        ReceiptRecorder removeAccept = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removeAccept);
        assertEquals(Status.SUCCESS, removeAccept.status());
        assertFalse("移除的成功受理同样不是终态帧", removeAccept.receipt.isSettled());
        RunIdentity removeRun = removeAccept.receipt.getRun();
        assertNotNull("移除的成功受理同样必须带身份", removeRun);
        assertEquals(Operation.REMOVE.getCode(), removeRun.getOperation());
        assertFalse("移除与填充不得共用同一个运行身份", removeRun.sameRun(secondRun));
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
        manager().create(player, createRequest(0, false), created);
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
        // 纯 JVM 里没有方块注册表：逐格状态解析解不出目标状态，建造只能以解析失败收口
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
     * （{@code MovingJob} 的禁半搬契约），所以参数一旦开始建造就冻结。</p>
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
            player, OperationRequest.move(id, 64, 64, 64, OrthogonalTransform.identity()), move);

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

    /**
     * <b>交付不完整时投影必须留在表里、余额留在容器里</b>（F3 核心），且移除仍是归属者专属。
     *
     * <p><b>行为规格</b>：本例用的是<b>未注册</b>的身份（{@code test:escrowed} 不在用例注册表里），
     * 因此 {@code MaterialIdentities.toStack} 对它返回 null。旧实现的交付是"先清空容器并落盘、再发物"
     * ——这条解不出的余额被清空后无声消失，删档照做、投影照删。修复后身份解不出的条目<b>不扣账</b>：
     * 责任留在容器（内存与磁盘都在），本次移除如实按可重试的失败收口，投影保留。用例同时钉住受理、
     * 状态跃迁与归属者专属这几段接线。</p>
     */
    @Test
    public void removalKeepsUndeliverableMaterialsInTheContainerInsteadOfDeletingThem() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ShellPlayer stranger = player(server("tester"), world, "stranger", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(stranger, 1 << 20);
        useWorldDirectory(dir);
        TerminalRecorder terminal = new TerminalRecorder();
        setTerminalReceipt(terminal);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();
        Projection stored = projectionsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：投影必须在表里", stored);
        MaterialKey escrowed = new MaterialKey("test:escrowed", 0, null);
        stored.getBuffer().deposit(escrowed, 3L);

        ReceiptRecorder foreign = new ReceiptRecorder();
        manager().operate(stranger, OperationRequest.of(id, Operation.REMOVE), foreign);
        assertEquals("移除是归属者专属（破坏性操作）", Status.OWNER_ONLY, foreign.status());

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("移除必须被受理", Status.SUCCESS, removed.status());
        assertFalse("异步移除刚接下时不能宣称已完成", removed.receipt.isSettled());
        assertEquals("受理后投影进入移除中", ProjectionState.REMOVING,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
        assertFalse("受理后必须有在途作业", jobsOf(manager()).isEmpty());

        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        assertNotNull("必须有终态回执", terminal.receipt);
        assertEquals(Operation.REMOVE, terminal.receipt.getOperation());
        assertTrue("移除作业结束后才发终态", terminal.receipt.isSettled());
        assertEquals("身份解不出 ⇒ 不得宣称交付成功，按可重试的失败如实收口",
            Status.SERVER_STORAGE_UNAVAILABLE, terminal.receipt.getStatus());
        assertEquals("投影必须留在表里（删档会连同未交付余额一起销毁）", 1,
            projectionsOf(manager()).size());
        assertEquals("投影退回待填充", ProjectionState.MARKED,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
        assertEquals("未交付的余额必须原样留在内存容器里", 3L,
            projectionsOf(manager()).get(Long.valueOf(id)).getBuffer().amountOf(escrowed));
        List<Projection> onDisk = ProjectionStore.loadAll(dir);
        assertEquals("存档文件必须还在（余额随它跨重启）", 1, onDisk.size());
        assertEquals("磁盘上的容器同样必须保留余额：重载既不复活已交付部分、也不丢未交付部分",
            3L, onDisk.get(0).getBuffer().amountOf(escrowed));
        assertTrue("纯 JVM 里身份解不出 ⇒ 一件都不该落", world.spawnedEntities.isEmpty());
    }

    /**
     * <b>清扫差额的部分交付：已发的已扣、未发的留在容器，重试不重发</b>（F3 核心）。
     *
     * <p>做法：受理之后往真实 {@code RemovalJob} 的「清扫成本」里注入两件身份不同的需求（等价于
     * 「清扫掉了两格」），并让空壳世界<b>只收下第一件</b>（{@code acceptedSpawns = 1}，复现 1.7.10
     * {@code World.spawnEntityInWorld} 在目标列不可用时返回 false）。驱动到终态后断言：①第一件真的落了
     * 世界并从容器扣掉；②第二件没落下，责任仍在容器——内存与磁盘都要在；③本次不移出投影表
     *（交付未完成不删档），终态按可重试的失败如实成码。随后的第二次 REMOVE 只再驱动一遍：
     * <b>落物总数不变</b>（已发的第一件不重发），容器里仍只有第二件。</p>
     *
     * <p><b>身份还原走真实注册表</b>：本用例在自己换入的物品注册表里登记了两件自造物品，因此
     * {@code MaterialIdentities.toStack} 真的解得出它们——生产里也是这条路径，没有绕开注册表的直通旁路。
     * 第二件在第二次重试里仍发不出去，是因为世界被设成落物即抛异常，而不是身份解不出。</p>
     */
    @Test
    public void aPartiallyDroppedRemovalKeepsTheUndeliveredMaterialsForARetry() throws Exception {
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

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);

        Item first = registeredItem("test:drop-first");
        Item second = registeredItem("test:drop-second");
        MaterialRequirements swept = (MaterialRequirements) readField(job, "dropped");
        swept.add(RequiredItemStack.of(first, 0, null));
        swept.add(RequiredItemStack.of(second, 0, null));
        MaterialKey firstKey = MaterialIdentities.keyOf(RequiredItemStack.of(first, 0, null));
        MaterialKey secondKey = MaterialIdentities.keyOf(RequiredItemStack.of(second, 0, null));
        // 世界只收下第一件：第二件的 spawnEntityInWorld 必然返回 false
        world.acceptedSpawns = 1;

        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        assertNotNull("必须有终态回执", terminal.receipt);
        assertEquals("部分交付不得宣称成功", Status.SERVER_STORAGE_UNAVAILABLE, terminal.receipt.getStatus());
        assertEquals("只发出去一件（第二件被世界拒绝）", 1, world.spawnedEntities.size());
        assertEquals("发出去的必须是第一件", first,
            ((EntityItem) world.spawnedEntities.get(0)).getEntityItem().getItem());
        Projection kept = projectionsOf(manager()).get(Long.valueOf(id));
        assertNotNull("投影必须保留（未交付的部分还欠着）", kept);
        assertEquals("已发的第一件必须已从容器扣除（不重发的前提）", 0L, kept.getBuffer().amountOf(firstKey));
        assertEquals("未发的第二件必须留在容器里", 1L, kept.getBuffer().amountOf(secondKey));
        List<Projection> onDisk = ProjectionStore.loadAll(dir);
        assertEquals("存档必须还在", 1, onDisk.size());
        assertEquals("磁盘上不得复活已发的第一件", 0L, onDisk.get(0).getBuffer().amountOf(firstKey));
        assertEquals("磁盘上必须保留未发的第二件（重载后继续欠着）", 1L,
            onDisk.get(0).getBuffer().amountOf(secondKey));

        // 清内存重载：交付事实只能由磁盘回答——已发的第一件不得复活、未发的第二件必须还在
        invokeLoadProjections();
        Projection reloaded = projectionsOf(manager()).get(Long.valueOf(id));
        assertNotNull("重载后投影必须还在（这次没有删档）", reloaded);
        assertEquals("重载不得复活已发的第一件", 0L, reloaded.getBuffer().amountOf(firstKey));
        assertEquals("重载必须保留未发的第二件", 1L, reloaded.getBuffer().amountOf(secondKey));

        // 第二次 REMOVE：已发的部分绝不能再发一次；这一轮让落物**抛异常**（而不是返回 false），
        // 把「发物异常」与「发物被拒」两条可感知失败都钉在同一处回退上
        world.throwOnSpawn = true;
        world.acceptedSpawns = Integer.MAX_VALUE;
        ReceiptRecorder again = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), again);
        assertEquals("前置：第二次移除必须被受理", Status.SUCCESS, again.status());
        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        assertEquals("已发出的第一件不得被重发（落物总数必须还是 1）", 1, world.spawnedEntities.size());
        Projection stillKept = projectionsOf(manager()).get(Long.valueOf(id));
        assertNotNull("第二件仍解不出 ⇒ 投影继续保留", stillKept);
        assertEquals("未发的第二件仍留在容器里", 1L, stillKept.getBuffer().amountOf(secondKey));
        assertEquals("第一件仍不得复活", 0L, stillKept.getBuffer().amountOf(firstKey));
    }

    /**
     * <b>玩家容器内容物按精确堆身份随投影落盘，发不出去不丢、重载后补发且 NBT 完整</b>（A 的核心验证）。
     *
     * <p>做法：受理后把一件带自身 NBT（自定义名 + 附魔列表）的玩家物品注入真实 {@code RemovalJob} 的
     * 清扫暂存（纯 JVM 里状态解析要方块注册表，走不到真实容器清扫），再让空壳世界拒收落物。断言：
     * ①责任已经真的落到 {@code ProjectionStore} 的容器里，而不是只活在作业内存；②从磁盘身份还原出的堆与
     * 原堆逐字段相等，且 NBT 在<b>物品根</b>而非被误包进 {@code BlockEntityTag}；③清内存重载并允许发放后，
     * 再次 REMOVE 恰好补发这一件、数量与 NBT 完整、不重复；④补发成功后投影真正删档。</p>
     */
    @Test
    public void removalPersistsPlayerContainerContentsWithTheirOwnNbtAndPaysThemBackOnce() throws Exception {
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

        Item stored = registeredItem("test:stored");
        ItemStack exact = new ItemStack(stored, 5, 0);
        NBTTagCompound tag = new NBTTagCompound();
        NBTTagCompound display = new NBTTagCompound();
        display.setString("Name", "玩家的东西");
        tag.setTag("display", display);
        NBTTagList enchantments = new NBTTagList();
        NBTTagCompound enchantment = new NBTTagCompound();
        enchantment.setShort("id", (short) 16);
        enchantment.setShort("lvl", (short) 5);
        enchantments.appendTag(enchantment);
        tag.setTag("ench", enchantments);
        exact.setTagCompound(tag);
        MaterialKey exactKey = MaterialIdentities.keyOf(exact);

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);
        @SuppressWarnings("unchecked")
        List<ItemStack> staged = (List<ItemStack>) readField(job, "containerContents");
        staged.add(exact);
        // 世界拒收：普通落物失败（1.7.10 spawnEntityInWorld 在目标列不可用时返回 false）
        world.acceptedSpawns = 0;

        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        assertNotNull("必须有终态回执", terminal.receipt);
        assertEquals("有未交付内容物不得宣称成功", Status.SERVER_STORAGE_UNAVAILABLE,
            terminal.receipt.getStatus());
        assertTrue("世界拒收 ⇒ 一件都不该落下", world.spawnedEntities.isEmpty());
        // ① 责任必须已经落进 ProjectionStore（作业内存不是真源）
        List<Projection> onDisk = ProjectionStore.loadAll(dir);
        assertEquals("投影必须留在磁盘上等重试", 1, onDisk.size());
        assertEquals("容器内容物必须按精确堆身份落盘，数量取堆大小", 5L,
            onDisk.get(0).getBuffer().amountOf(exactKey));
        // ② 磁盘身份能还原成完整 NBT 的堆，且 NBT 在物品根、不误包 BlockEntityTag
        ItemStack restored = MaterialIdentities.toStack(exactKey, 5L);
        assertNotNull("磁盘上的精确堆身份必须能还原", restored);
        assertEquals(stored, restored.getItem());
        assertEquals(5, restored.stackSize);
        assertEquals("还原出的堆必须与原堆 NBT 完全一致（附魔 / 自定义名不丢）", tag, restored.getTagCompound());
        assertFalse("玩家物品自身 NBT 不得被当成方块实体数据包进 BlockEntityTag",
            restored.getTagCompound().hasKey(RequiredItemStack.BLOCK_ENTITY_TAG));
        // 精确堆指纹损坏时必须拒绝还原，不得降级成无 NBT 的堆（那会把附魔 / 名字丢掉还当已交付）
        assertNull("损坏的精确堆指纹必须返回 null（调用方据此不扣账）",
            MaterialIdentities.toStack(new MaterialKey("test:stored", 0, "stack:not-base64!"), 1L));
        // 需求侧（TE）指纹损坏仍是既有取舍：降级为无 NBT 的堆，不连整条材料一起丢
        ItemStack degraded = MaterialIdentities.toStack(
            new MaterialKey("test:stored", 0, "not-base64!"), 1L);
        assertNotNull("TE 指纹损坏仍降级为无 NBT 的堆（既有取舍）", degraded);
        assertFalse("降级结果不带任何 NBT", degraded.hasTagCompound());

        // ③ 清内存重载（作业对象与它的内存暂存一起消失），允许发放，再 REMOVE 只补这一件
        invokeLoadProjections();
        Projection reloaded = projectionsOf(manager()).get(Long.valueOf(id));
        assertNotNull("重载后投影必须还在", reloaded);
        assertEquals("重载读到的只有未交付的那一份责任", 5L, reloaded.getBuffer().amountOf(exactKey));
        world.acceptedSpawns = Integer.MAX_VALUE;
        ReceiptRecorder again = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), again);
        assertEquals("前置：第二次移除必须被受理", Status.SUCCESS, again.status());
        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        assertEquals("重载后必须恰好补发这一件，不多不少", 1, world.spawnedEntities.size());
        ItemStack delivered = ((EntityItem) world.spawnedEntities.get(0)).getEntityItem();
        assertEquals("补发的数量必须与暂存时一致", 5, delivered.stackSize);
        assertEquals("补发的 NBT 必须完整", tag, delivered.getTagCompound());
        assertFalse("补发也不得误包 BlockEntityTag",
            delivered.getTagCompound().hasKey(RequiredItemStack.BLOCK_ENTITY_TAG));
        // ④ 全部交付成功 ⇒ 删档
        assertTrue("补发完成后投影必须移出表", projectionsOf(manager()).isEmpty());
        assertTrue("补发完成后存档必须被删除", ProjectionStore.loadAll(dir).isEmpty());
    }

    /**
     * <b>发放成功之后删档失败：投影必须留表，且第二次 REMOVE 不得重复返还</b>。
     *
     * <p>做法：受理后往容器里存一份可交付的材料，并让空壳世界在收下第一件落物那一刻摘掉注册表的存档
     * 目录（等价于"材料已发出、落盘②与删档失败"，生产里对应目录不可写 / 磁盘故障）。断言：①材料已经
     * 发出、内存余额已按"发成功才扣账"扣掉；②终态如实成码、投影退回"待填充"且存档仍在；③恢复目录后
     * 第二次 REMOVE 只做删档与收口，<b>一件都不再返还</b>。变异实测：把"发成功才扣账"改成不扣账，
     * 第二次 REMOVE 会再落一件、本条立即变红。</p>
     *
     * <p><b>已知残余窗口（此处不重载，故不覆盖）</b>：落盘②失败时磁盘仍停在落盘① 的整份责任上，
     * 此时若重启重载再 REMOVE，已发部分会被重发——只多给不吞，源码注释已如实登记。</p>
     */
    @Test
    public void removalKeepsTheProjectionWhenTheArchiveCannotBeDeleted() throws Exception {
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
        Item stored = registeredItem("test:archive");
        MaterialKey kept = MaterialIdentities.keyOf(new ItemStack(stored, 1, 0));
        projectionsOf(manager()).get(Long.valueOf(id)).getBuffer().deposit(kept, 2L);

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());

        // 世界收下落物之后摘掉存档目录：发放已完成，此后落盘②与删档必然失败
        world.onSpawnAccepted = () -> {
            try {
                useWorldDirectory(null);
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        };
        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        assertNotNull("必须有终态回执", terminal.receipt);
        assertEquals("删档失败必须如实成码", Status.SERVER_STORAGE_UNAVAILABLE, terminal.receipt.getStatus());
        assertEquals("材料必须已经发出", 1, world.spawnedEntities.size());
        assertEquals("投影必须留在表里", 1, projectionsOf(manager()).size());
        assertEquals("投影退回待填充", ProjectionState.MARKED,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
        assertEquals("内存余额必须已按发成功才扣账扣掉", 0L,
            projectionsOf(manager()).get(Long.valueOf(id)).getBuffer().amountOf(kept));

        // 第二次 REMOVE：责任已扣完，只能收口与删档，绝不能再返还一次
        useWorldDirectory(dir);
        ReceiptRecorder again = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), again);
        assertEquals("第二次移除必须被受理", Status.SUCCESS, again.status());
        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        assertEquals("第二次 REMOVE 不得重复返还", 1, world.spawnedEntities.size());
        assertTrue("再次删档成功 ⇒ 投影移出表", projectionsOf(manager()).isEmpty());
        assertTrue("再次删档成功 ⇒ 存档删除", ProjectionStore.loadAll(dir).isEmpty());
    }

    /**
     * <b>移动投影：不重叠的目标必须被受理，并在跑完后更新锚点</b>（蓝图 §1.2）。
     *
     * <p>纯 JVM 里没有格"匹配"（状态解析要方块注册表），因此搬运体不动——本用例钉的是受理、
     * `MOVING` 状态、以及终态把新锚点写回投影表。</p>
     */
    @Test
    public void moveIsAcceptedToANonOverlappingTargetAndUpdatesTheAnchor() throws Exception {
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

        ReceiptRecorder moved = new ReceiptRecorder();
        manager().operate(player, OperationRequest.move(
            id, 64, 64, 64, OrthogonalTransform.identity()), moved);
        assertEquals("不重叠的移动必须被受理", Status.SUCCESS, moved.status());
        assertFalse("异步移动刚接下时不能宣称已完成", moved.receipt.isSettled());
        assertEquals("受理后投影进入移动中", ProjectionState.MOVING,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());

        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        Projection after = projectionsOf(manager()).get(Long.valueOf(id));
        assertNotNull("移动成功后投影必须留在表里", after);
        assertEquals("移动成功后锚点必须更新", 64, after.getOriginX());
        assertEquals("移动前是待填充，移动后仍是待填充", ProjectionState.MARKED, after.getState());
        assertNotNull("必须有终态回执", terminal.receipt);
        assertEquals(Operation.MOVE, terminal.receipt.getOperation());
        assertTrue("移动作业结束后才发终态", terminal.receipt.isSettled());
        assertEquals(Status.SUCCESS, terminal.receipt.getStatus());
    }

    /**
     * <b>重叠的移动必须被拒绝，且不动投影</b>。
     *
     * <p>搬运是逐格进行的：重叠时"先搬哪一格"会改变结果（把 A 格搬到 B 格、而 B 格还没搬走 ⇒ B 的
     * 内容被覆盖）。给不出单一正确解的操作不该被受理——拒绝比"随便选一种顺序"诚实。</p>
     */
    @Test
    public void moveIsRejectedWhenTheTargetOverlaps() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder overlap = new ReceiptRecorder();
        manager().operate(player, OperationRequest.move(
            id, 8, 64, 8, OrthogonalTransform.identity()), overlap);

        assertEquals("重叠必须如实拒绝", Status.MOVE_OVERLAP, overlap.status());
        assertEquals("被拒绝的移动不得改变投影状态", ProjectionState.MARKED,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
        assertEquals("被拒绝的移动不得改变锚点", 0,
            projectionsOf(manager()).get(Long.valueOf(id)).getOriginX());
        assertTrue("被拒绝的移动不得留下在途作业", jobsOf(manager()).isEmpty());
    }

    /**
     * <b>装载时在途态一律退回待填充</b>：执行器不跨重启，磁盘上的 {@code BUILDING} /
     * {@code REMOVING} / {@code MOVING} 只说明"上次没走正常停机"。原样装载会让投影停在一个
     * 既没有执行器推进、又过不了填充闸门的状态上（独立审查探针实测：REMOVING 装载后仍 REMOVING、
     * 在途作业 0、填充被拒）。
     */
    @Test
    public void inFlightStatesAreResetToMarkedOnLoad() throws Exception {
        File dir = temporaryDirectory();
        useWorldDirectory(dir);
        for (ProjectionState state : new ProjectionState[] {
            ProjectionState.BUILDING, ProjectionState.REMOVING, ProjectionState.MOVING }) {
            Projection projection = new Projection(
                5L, "00000000-0000-0000-0000-0000000000aa", "Tester", 0, 0, 64, 0,
                OrthogonalTransform.identity(), null, PlacementMode.STRICT, false, qzbp(), 0L);
            projection.setState(state);
            assertTrue("前置：磁盘上要有一份在途态投影", ProjectionStore.save(dir, projection));

            invokeLoadProjections();

            Projection loaded = projectionsOf(manager()).get(Long.valueOf(5L));
            assertNotNull("投影必须被装载", loaded);
            assertEquals("在途态必须退回待填充：" + state, ProjectionState.MARKED, loaded.getState());
        }
    }

    /**
     * <b>移动是归属者专属</b>——与移除同形的判定。
     *
     * <p>此前这条没有任何防线：独立审查变异实测，删掉移动的归属判定后全仓用例全绿（移除的那条有防线）。
     * 破坏性操作限归属者是不变量 P2 的另一面，缺防线意味着它可以被静默改掉。</p>
     */
    @Test
    public void moveIsRejectedForNonOwners() throws Exception {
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

        ReceiptRecorder foreign = new ReceiptRecorder();
        manager().operate(stranger, OperationRequest.move(
            id, 64, 64, 64, OrthogonalTransform.identity()), foreign);

        assertEquals("移动只限归属者", Status.OWNER_ONLY, foreign.status());
        assertEquals("被拒绝的移动不得改变锚点", 0,
            projectionsOf(manager()).get(Long.valueOf(id)).getOriginX());
        assertEquals("被拒绝的移动不得改变状态", ProjectionState.MARKED,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
        assertTrue("被拒绝的移动不得留在途作业", jobsOf(manager()).isEmpty());
    }

    /**
     * <b>在途作业被另一个投影级操作接管：投影退回可操作态，作业被作废</b>。
     *
     * <p>独立审查实测过：REMOVING 中受理 MOVE 会留下"锚点已改、状态仍是移除中、作业为空"的投影，
     * 而 fill 又被状态闸门拒掉，玩家只能靠再编辑脱身。现在中止走 abortForTakeover()：动过世界的作业
     * 同步回滚并落一条留痕（移除与移动），建造则按既定裁定保留已写的部分。</p>
     */
    @Test
    public void reeditTakesOverARemovalInFlight() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        assertEquals("前置：投影进入移除中", ProjectionState.REMOVING,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
        assertFalse("前置：必须有在途作业", jobsOf(manager()).isEmpty());

        ReceiptRecorder reedit = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REEDIT), reedit);

        assertEquals("接管必须成功", Status.SUCCESS, reedit.status());
        assertEquals("投影必须退回可操作态（此后 fill 不再被状态闸门拒绝）", ProjectionState.MARKED,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
        assertTrue("被接管的作业必须移出在途表", jobsOf(manager()).isEmpty());
        assertEquals("投影必须留在表里", 1, projectionsOf(manager()).size());
    }

    /**
     * <b>被拒绝的移动不得动在途作业</b>：接管必须发生在全部校验之后。
     *
     * <p>第 58 路审查实测：受理 MOVE 时先 {@code abortInFlight} 再校验，于是<b>一次被拒绝的
     * MOVE_OVERLAP</b> 也会把正在跑的移除 / 建造作业拔掉——投影停在 REMOVING / BUILDING 而
     * {@code jobs} 已空、填充又被状态闸门拒掉，玩家只能靠再编辑或重启脱身。</p>
     */
    @Test
    public void rejectedMoveDoesNotAbortAnInFlightJob() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        assertFalse("前置：必须有在途作业", jobsOf(manager()).isEmpty());

        ReceiptRecorder overlap = new ReceiptRecorder();
        manager().operate(player, OperationRequest.move(
            id, 8, 64, 8, OrthogonalTransform.identity()), overlap);

        assertEquals("重叠必须如实拒绝", Status.MOVE_OVERLAP, overlap.status());
        assertEquals("被拒绝的移动不得改变投影状态", ProjectionState.REMOVING,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
        assertFalse("被拒绝的移动不得拔掉在途作业", jobsOf(manager()).isEmpty());
    }

    /**
     * <b>接管之后状态跟着事实走</b>：投影不能停在"有执行器在动它"的状态上。
     *
     * <p>第 58 路审查实测：{@code REMOVING} 中受理 MOVE 会留下"锚点已改、状态仍是移除中、作业为空"
     * 的投影，而 fill 又被状态闸门拒掉。接管把在途态归一为"待填充"，移动成功后就落在这一档
     * ——而不是回到被中止的 REMOVING。</p>
     */
    @Test
    public void takeoverOfAnInFlightJobNormalizesTheState() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        assertEquals("前置：投影进入移除中", ProjectionState.REMOVING,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());

        ReceiptRecorder moved = new ReceiptRecorder();
        manager().operate(player, OperationRequest.move(
            id, 64, 64, 64, OrthogonalTransform.identity()), moved);
        assertEquals("接管后的移动必须被受理", Status.SUCCESS, moved.status());
        assertEquals("受理后投影进入移动中", ProjectionState.MOVING,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());

        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        Projection after = projectionsOf(manager()).get(Long.valueOf(id));
        assertNotNull("移动成功后投影必须留在表里", after);
        assertEquals("被中止的在途作业不得把状态带回来：移动成功后是待填充", ProjectionState.MARKED,
            after.getState());
        assertEquals("移动成功后锚点必须更新", 64, after.getOriginX());
    }

    /**
     * <b>被拒绝的移除不得动在途作业</b>：接管必须发生在全部校验之后（与移动同形的另一半）。
     *
     * <p>第 59 路审查实测：把 {@code remove} 的接管还原成"归属判定后立刻接管"的真实旧形态后，
     * 全仓 472 例仍然全绿——只有它的私有探针变红。这条把它钉进仓内。</p>
     */
    @Test
    public void rejectedRemovalDoesNotAbortAnInFlightJob() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer owner = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(owner, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(owner, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(owner, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        assertFalse("前置：必须有在途作业", jobsOf(manager()).isEmpty());

        // 同一名归属者（UUID 同名同值）、但维度不同：维度校验落在接管之前
        ShellPlayer elsewhere = player(server("tester"), world, "tester", 1);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(elsewhere, 1 << 20);
        ReceiptRecorder rejected = new ReceiptRecorder();
        manager().operate(elsewhere, OperationRequest.of(id, Operation.REMOVE), rejected);

        assertEquals("维度不符必须如实拒绝", Status.WORLD_CHANGED, rejected.status());
        assertEquals("被拒绝的移除不得改变投影状态", ProjectionState.REMOVING,
            projectionsOf(manager()).get(Long.valueOf(id)).getState());
        assertFalse("被拒绝的移除不得拔掉在途作业", jobsOf(manager()).isEmpty());
    }

    /**
     * <b>停机把在途态（不只是建造）归一</b>：状态与磁盘都必须跟着事实走。
     *
     * <p>第 59 路审查实测：把 {@code rollbackOnServerStop} 改回只认 {@code BUILDING} 后全仓全绿
     * （只有探针变红）。这条钉住"内存与磁盘都归一、进度同时清零"。</p>
     */
    @Test
    public void serverStopNormalizesARemovalInFlight() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        Projection before = projectionsOf(manager()).get(Long.valueOf(id));
        assertEquals("前置：投影进入移除中", ProjectionState.REMOVING, before.getState());
        // 给一个非零进度读数：归一必须连它一起清掉（否则这条断言恒真、没有区分力）
        before.setProgress(128L, 4096L);

        manager().onServerStopping();

        Projection after = projectionsOf(manager()).get(Long.valueOf(id));
        assertNotNull("停机不销毁投影（不变量 P1）", after);
        assertEquals("停机回滚后状态必须归一为待填充（不能只认构建中）", ProjectionState.MARKED,
            after.getState());
        assertEquals("归一必须同时清掉进度读数", 0L, after.getDone());

        Projection onDisk = null;
        for (Projection projection : ProjectionStore.loadAll(dir)) {
            if (projection.getId() == id) {
                onDisk = projection;
            }
        }
        assertNotNull("磁盘上必须仍有一份投影", onDisk);
        assertEquals("磁盘上不得留下在途态", ProjectionState.MARKED, onDisk.getState());
    }

    /**
     * <b>移动只改位置</b>：目标姿态与层序取投影自己的值，请求不接受层配置。
     *
     * <p>第 59 路审查实测：把 {@code move} 改回消费请求值后全仓全绿（只有探针变红）。这条用
     * "投影带非恒等姿态 + 内部层序、请求带另一姿态"钉住服务端权威。</p>
     */
    @Test
    public void moveKeepsTheProjectionsOwnTransformAndLayer() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        // 内部层序随投影保存，但当前阶段不对客户端回显为有效方向。
        Projection projection = projectionsOf(manager()).get(Long.valueOf(id));
        OrthogonalTransform ownTransform = OrthogonalTransform.quarterTurnX();
        LayerOrder ownLayer = new LayerOrder(1, LayerOrder.Direction.DESCENDING);
        projection.moveTo(0, 64, 0, ownTransform, ownLayer, PlacementBounds.at(0, 64, 0, 1, 1, 1));

        ReceiptRecorder moved = new ReceiptRecorder();
        manager().operate(player, OperationRequest.move(
            id, 64, 64, 64, OrthogonalTransform.identity()), moved);
        assertEquals("移动必须被受理", Status.SUCCESS, moved.status());

        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        Projection after = projectionsOf(manager()).get(Long.valueOf(id));
        assertNotNull(after);
        assertEquals("移动不得顺带换姿态：必须保持投影自己的值", ownTransform, after.getTransform());
        assertEquals("移动不得顺带换层：必须保持投影自己的值", ownLayer, after.getLayer());
        assertEquals("锚点必须更新到请求的新位置", 64, after.getOriginX());
        // 世界里的框要跟着一起走：范围没更新的话，块搬过去了、框还留在原处
        assertNotNull("移动必须同时更新世界范围", after.getBounds());
        assertEquals("范围的锚点必须与锚点同源", after.getOriginX(), after.getBounds().minX());
    }

    /**
     * <b>已建造的投影被拒绝移动时必须零副作用</b>：档位、进度、锚点、在途执行器一个都不动。
     *
     * <p>旧版这条钉的是"移动成功后仍是完成"（{@code onMoveSettled} 不得把 COMPLETE 降级）；参数冻结
     * （用户 2026-09-20 裁定）之后那条分支不可达——凡是有 {@code COMPLETE} 的投影必然
     * {@code buildAccepted}，移动在受理点就被拒。这里改为钉住真正成立的契约：<b>拒绝零副作用</b>。</p>
     *
     * <p><b>为什么档位是手工置入的</b>：纯 JVM 里没有方块注册表，「真实成功填充 → COMPLETE」不可达
     * （同 {@code settlingABuildPersistsTheTerminalState} 的说明）。但判据 {@code hasBeenBuilt} 只看受理批次、
     * 与档位无关——"已建造"这一前置由<b>真实受理</b>提供，档位只用来验证"拒绝不会改它"。</p>
     *
     * <p><b>刻意不驱动 tick</b>：移动是即时拒绝、不存在 move 作业；受理填充留下的那个 BuildJob 与本契约无关，
     * 驱动它只会让用例依赖一份在纯 JVM 里注定读不到实体数据的作业（旧版正是这样，还顺带把断言变成
     * "人工状态保持人工状态"）。</p>
     */
    @Test
    public void rejectingAMoveOfABuiltProjectionHasNoSideEffects() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        Projection before = projectionsOf(manager()).get(Long.valueOf(id));
        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, OperationRequest.build(id, 5L), accepted);
        assertEquals("前置：填充必须被受理", Status.SUCCESS, accepted.status());
        assertTrue("前置：受理后必须算作已建造", before.isBuildAccepted());
        before.setState(ProjectionState.COMPLETE);
        before.setProgress(4096L, 4096L);
        int originX = before.getOriginX();
        int originY = before.getOriginY();
        int originZ = before.getOriginZ();
        long done = before.getDone();
        long total = before.getTotal();

        ReceiptRecorder moved = new ReceiptRecorder();
        manager().operate(player, OperationRequest.move(
            id, 64, 64, 64, OrthogonalTransform.identity()), moved);

        assertEquals("已经开始过建造的投影不能再移动", Status.ALREADY_BUILT, moved.status());
        assertTrue("拒绝同样是即时终态帧", moved.receipt.isSettled());
        Projection after = projectionsOf(manager()).get(Long.valueOf(id));
        assertNotNull("拒绝不得把投影从表里拿掉", after);
        assertEquals("被拒绝的移动不得改变建造档位", ProjectionState.COMPLETE, after.getState());
        assertEquals("被拒绝的移动不得动进度", done, after.getDone());
        assertEquals("被拒绝的移动不得动进度总量", total, after.getTotal());
        assertEquals("被拒绝的移动不得改锚点 X", originX, after.getOriginX());
        assertEquals("被拒绝的移动不得改锚点 Y", originY, after.getOriginY());
        assertEquals("被拒绝的移动不得改锚点 Z", originZ, after.getOriginZ());
        assertFalse("被拒绝的移动不得拔掉在途执行器", jobsOf(manager()).isEmpty());
    }

    /**
     * <b>取消在途投影不得被接管归一的落盘写回</b>：取消之后磁盘上必须没有档案。
     *
     * <p>第 59 路审查实测：接管归一里的 {@code persist} 会把刚被删掉的档案重建为 {@code MARKED}
     * ——重启后投影复活，不变量 P4「取消 ＝ 投影消失」被撤销（上一提交不存在这条回归）。
     * 这条用它给出的同一形态钉住：受理移除（有在途作业）→ 取消 → 目录必须为空。</p>
     */
    @Test
    public void cancelOfAnInFlightProjectionLeavesNoArchive() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        assertFalse("前置：必须有在途作业", jobsOf(manager()).isEmpty());
        assertEquals("前置：盘上必须有一份档案（否则这条断言没有区分力）", 1,
            ProjectionStore.loadAll(dir).size());

        ReceiptRecorder cancelled = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.CANCEL), cancelled);

        assertEquals("取消必须成功", Status.SUCCESS, cancelled.status());
        assertTrue("投影必须从表里消失", projectionsOf(manager()).isEmpty());
        assertTrue("取消后不得留下在途作业", jobsOf(manager()).isEmpty());
        // 驱动一段 tick：**当前无现存区分力**（第 61 路 O4 实测：取消后 jobs / projections 已空，循环是 no-op），
        // 保留是为将来"写回挪到异步收口路径"预留的探针
        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }
        assertTrue("磁盘上不得留下档案（否则重启后复活）",
            ProjectionStore.loadAll(dir).isEmpty());
    }


    /**
     * <b>成功收口的统一生命周期终态由真实执行体承重</b>。
     *
     * <p>第 61 路审查实测：只重放迁移序列的用例挡不住"settle 分支写错"（把 ABANDONED 记成 DONE
     * 后全仓 484 例仍绿）。这里读<b>运行中作业</b>的 {@code lifecycle} 字段（与建造侧
     * {@code PlacementJobTest} 同形的反射读法），断言的是真实接线。</p>
     */
    @Test
    public void aCompletedRemovalSettlesItsLifecycleAsDone() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);
        assertEquals("受理后统一生命周期停在受理档（首个 tick 才进入写世界档）",
            BlueprintJobStage.SCANNING, lifecycleOf(job).stage());

        manager().onServerTick(tick());
        BlueprintJobStage afterFirstTick = lifecycleOf(job).stage();
        assertTrue("首个 tick 必须离开受理档（step 入口对齐的唯一保证）：" + afterFirstTick,
            afterFirstTick != BlueprintJobStage.SCANNING);
        for (int tick = 1; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        assertEquals("成功收口必须把统一生命周期推到 DONE",
            BlueprintJobStage.DONE, lifecycleOf(job).stage());
    }

    /**
     * <b>被接管的作业把统一生命周期收口到 CANCELLED</b>（不是 DONE）。
     *
     * <p>第 61 路变异 M4 实测：把 {@code settle} 的 ABANDONED 分支改成 {@code finish(true)}
     * 后全仓全绿——只有读真实作业 lifecycle 的断言能杀掉它。</p>
     */
    @Test
    public void aTakenOverRemovalSettlesItsLifecycleAsCancelled() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);

        ReceiptRecorder reedit = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REEDIT), reedit);
        assertEquals("前置：接管必须成功", Status.SUCCESS, reedit.status());

        assertEquals("接管中止必须收口到 CANCELLED（不是 DONE）",
            BlueprintJobStage.CANCELLED, lifecycleOf(job).stage());
    }

    /**
     * <b>回滚相位必须在有限 tick 内收口</b>：第 61 路 I1 的防线。
     *
     * <p>{@code fail()} 在回滚相位会早退（回滚要么做完、要么如实报告不完整），因此回滚链上的
     * 任何异常都必须由 {@code failAndEnsureSettled} 兜住——否则相位不动、永不结算，投影永远停在
     * "移除中"（第 61 路实测：注入非法迁移后全仓 484 例全绿，只有这条形态的探针变红）。</p>
     */
    @Test
    public void aRemovalInTheRollbackPhaseSettlesWithinBoundedTicks() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);
        // 合成回滚相位（纯 JVM 里没有格匹配，走不到真实回滚）：这正是第 61 路探针的形态
        setField(job, RemovalJob.class, "stage", RemovalJob.Stage.ROLLBACK);

        for (int tick = 0; tick < 32; tick++) {
            manager().onServerTick(tick());
        }

        assertTrue("回滚相位必须在有限 tick 内收口（否则作业永久卡死）", jobsOf(manager()).isEmpty());
        assertEquals("回滚收口必须落到 FAILED（回滚链的出口只有失败或取消）",
            BlueprintJobStage.FAILED, lifecycleOf(job).stage());
    }

    /** 读真实作业的统一生命周期（与建造侧 PlacementJobTest 同形的反射读法）。 */
    private static JobLifecycle lifecycleOf(ProjectionJob job) throws Exception {
        Field field = field(job.getClass(), "lifecycle");
        field.setAccessible(true);
        return (JobLifecycle) field.get(job);
    }

    /**
     * <b>受理档下的失败必须收口，不得卡死</b>（第 62 路 O2 的防线）。
     *
     * <p>受理后、首个 tick 的入口对齐之前若走到 {@code fail()} 且"已开始清扫"为真，进回滚链的迁移
     * （{@code SCANNING → ROLLING_BACK}）非法——真实路径里 {@code sweepStarted} 只在入口对齐之后
     * 才置位（故不可达），但 {@code fail} 自身抛出会穿出 tick 循环、把作业永久留在在途表里。
     * 这条用合成态钉住"照旧收口"。</p>
     */
    @Test
    public void aRemovalThatFailsBeforeTheEntryAlignmentSettlesInsteadOfHanging() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);
        // 纯 JVM 里没有格匹配（扫不到真实格子），因此把"已开始清扫"置位，再让作用域校验失败——
        // 走的正是"清扫中途失败"这条路径
        setField(job, RemovalJob.class, "sweepStarted", Boolean.TRUE);
        setField(player, Entity.class, "dimension", Integer.valueOf(1));

        manager().onServerTick(tick());

        assertEquals("合成态下的失败必须如实收口（fail 自身抛出不得穿出 tick 循环）",
            BlueprintJobStage.FAILED, lifecycleOf(job).stage());
        assertTrue("作业必须移出在途表（不得卡死）", jobsOf(manager()).isEmpty());
    }

    /** <b>移动侧成功收口 → DONE</b>（第 62 路 I2：三条防线此前只覆盖移除侧）。 */
    @Test
    public void aCompletedMoveSettlesItsLifecycleAsDone() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder moved = new ReceiptRecorder();
        manager().operate(player, OperationRequest.move(
            id, 64, 64, 64, OrthogonalTransform.identity()), moved);
        assertEquals("前置：移动必须被受理", Status.SUCCESS, moved.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);
        assertEquals("受理后统一生命周期停在受理档", BlueprintJobStage.SCANNING, lifecycleOf(job).stage());

        for (int tick = 0; tick < 64; tick++) {
            manager().onServerTick(tick());
        }

        assertEquals("成功收口必须把统一生命周期推到 DONE",
            BlueprintJobStage.DONE, lifecycleOf(job).stage());
    }

    /** <b>移动侧被接管 → CANCELLED</b>（杀掉"ABANDONED 记成 DONE"的移动侧变异）。 */
    @Test
    public void aTakenOverMoveSettlesItsLifecycleAsCancelled() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder moved = new ReceiptRecorder();
        manager().operate(player, OperationRequest.move(
            id, 64, 64, 64, OrthogonalTransform.identity()), moved);
        assertEquals("前置：移动必须被受理", Status.SUCCESS, moved.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);

        ReceiptRecorder reedit = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REEDIT), reedit);
        assertEquals("前置：接管必须成功", Status.SUCCESS, reedit.status());

        assertEquals("接管中止必须收口到 CANCELLED（不是 DONE）",
            BlueprintJobStage.CANCELLED, lifecycleOf(job).stage());
    }

    /** <b>移动侧回滚相位必须在有限 tick 内收口</b>（同形防线，杀移动侧收口分支变异）。 */
    @Test
    public void aMoveInTheRollbackPhaseSettlesWithinBoundedTicks() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder moved = new ReceiptRecorder();
        manager().operate(player, OperationRequest.move(
            id, 64, 64, 64, OrthogonalTransform.identity()), moved);
        assertEquals("前置：移动必须被受理", Status.SUCCESS, moved.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);
        setField(job, MovingJob.class, "stage", MovingJob.Stage.ROLLBACK);

        for (int tick = 0; tick < 32; tick++) {
            manager().onServerTick(tick());
        }

        assertTrue("回滚相位必须在有限 tick 内收口（否则作业永久卡死）", jobsOf(manager()).isEmpty());
        assertEquals("回滚收口必须落到 FAILED", BlueprintJobStage.FAILED, lifecycleOf(job).stage());
    }

    /**
     * <b>接管中止的还原不完整时：留痕标记不完整、生命周期收口为 FAILED</b>（F1 修复要点）。
     *
     * <p>做法：受理后推进一 tick（让清扫真的开始过，否则接管本来就不必留痕），把作业账本换成
     * 「纯 JVM 里也能记账」的一份并写入一格已改动的记录，再把区块提供者换成「列永远备不出来」
     *（{@code chunkExists} 恒 false ⇒ {@code restoreReadyNow} 必失败）。修复前 {@code abortForTakeover}
     * 无论还原成败都按 {@code Settlement.ABANDONED} 收口，于是「回滚没做完」被记成 CANCELLED。
     * 现在与 {@code BuildJob.abandonForServerStop(boolean)} 同口径：不完整 = FAILURE（FAILED）。</p>
     */
    @Test
    public void aTakeoverWhoseRestoreIsIncompleteSettlesAsFailedWithAnIncompleteNotice() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);
        manager().onServerTick(tick());

        installSweptRecords(job, world, dir, 1);
        setField(world, ShellWorld.class, "provider", chunkProvider(false));

        RollbackNotice notice = job.abortForTakeover();

        assertNotNull("动过世界的接管中止必须留痕", notice);
        assertTrue("列备不出来 ⇒ 留痕必须标记回滚不完整", notice.isIncomplete());
        assertEquals("还原不完整必须按 FAILED 收口（不能记成 CANCELLED）",
            BlueprintJobStage.FAILED, lifecycleOf(job).stage());
        job.releaseResources();
    }

    /** <b>停机回滚的还原不完整时：留痕标记不完整、生命周期收口为 FAILED</b>（与上一条同一判据）。 */
    @Test
    public void aServerStopWhoseRestoreIsIncompleteSettlesAsFailedWithAnIncompleteNotice() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);
        manager().onServerTick(tick());

        installSweptRecords(job, world, dir, 1);
        setField(world, ShellWorld.class, "provider", chunkProvider(false));

        RollbackNotice notice = job.rollbackImmediatelyForServerStop();

        assertNotNull("动过世界的停机回滚必须留痕", notice);
        assertTrue("列备不出来 ⇒ 停机留痕必须标记回滚不完整", notice.isIncomplete());
        assertEquals("停机还原不完整同样必须按 FAILED 收口（不能记成 CANCELLED）",
            BlueprintJobStage.FAILED, lifecycleOf(job).stage());
        // 兜底分支（停机回滚**本身抛异常**时注册表走的那条）也必须如实标记不完整
        RollbackNotice fallback = ServerProjectionRegistry.incompleteStopNotice(
            job, new IllegalStateException("simulated stop-rollback failure"));
        assertNotNull("兜底留痕不得为 null", fallback);
        assertTrue("兜底留痕必须标记回滚不完整（P3）", fallback.isIncomplete());
        job.releaseResources();
    }

    /**
     * <b>移动回滚必须按格子预算真实分片，且两遍都正确还原</b>（F1 修复要点）。
     *
     * <p>修复前 {@code MovingJob.rollback} 收下 {@code budget} 却整个忽略：一次调用把两遍（方块本体 +
     * metadata/TE）在同一 tick 里全量做完。这条逐次调用 {@code rollback(1)} 并断言"一次只还原一条"：
     * 三格分三次还原，之后第二遍同样按预算推进，最终世界整份还原。变异（去掉预算）会让第一次调用后
     * 三格同时出现，断言当场变红。</p>
     */
    @Test
    public void aMoveRollbackIsSlicedByTheBudgetAndStillRestoresEverything() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder moved = new ReceiptRecorder();
        manager().operate(player, OperationRequest.move(
            id, 64, 64, 64, OrthogonalTransform.identity()), moved);
        assertEquals("前置：移动必须被受理", Status.SUCCESS, moved.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);

        RollbackLedger ledger = installSweptRecords(job, world, dir, 3);
        setField(job, MovingJob.class, "stage", MovingJob.Stage.ROLLBACK);
        setField(job, MovingJob.class, "moveStarted", Boolean.TRUE);
        setField(job, MovingJob.class, "originalIndex", Long.valueOf(ledger.size() - 1L));

        Method rollback = MovingJob.class.getDeclaredMethod("rollback", long.class);
        rollback.setAccessible(true);
        // 本条直接验证格数上界：显式启动宽裕时间预算；到期边界由 step 级用例覆盖。
        ((CellWorkBudget) readField(job, "workBudget")).start(java.util.concurrent.TimeUnit.MINUTES.toNanos(1));
        rollback.invoke(job, Long.valueOf(1L));
        assertEquals("一次 rollback(1) 只允许还原一条（预算必须真的限制分片）", 1, world.blocks.size());
        rollback.invoke(job, Long.valueOf(1L));
        assertEquals("第二次再还原一条", 2, world.blocks.size());
        rollback.invoke(job, Long.valueOf(1L));
        assertEquals("第三次还原最后一条，随后才进入第二遍", 3, world.blocks.size());
        rollback.invoke(job, Long.valueOf(1L));
        assertEquals("第二遍同样按预算推进，世界不再变化（三格已还原）", 3, world.blocks.size());
        rollback.invoke(job, Long.valueOf(1L));
        rollback.invoke(job, Long.valueOf(1L));
        assertEquals("两遍跑完后世界整份还原", 3, world.blocks.size());
        assertEquals("回滚必须收口到终态", "DONE", String.valueOf(readField(job, "stage")));
    }

    @Test
    public void costlyRemovalRollbackCellsYieldAndRestoreWorldAndMaterials() throws Exception {
        assertCostlyTraversalRollback(false);
    }

    @Test
    public void costlyMoveRollbackCellsYieldAndRestoreWorldAndMaterials() throws Exception {
        assertCostlyTraversalRollback(true);
    }

    private void assertCostlyTraversalRollback(boolean moving) throws Exception {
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
        Projection projection = projectionsOf(manager()).get(Long.valueOf(id));
        MaterialKey material = new MaterialKey("test:budgeted", 0, null);
        projection.getBuffer().deposit(material, 3L);
        ReceiptRecorder accepted = new ReceiptRecorder();
        manager().operate(player, moving
            ? OperationRequest.move(id, 64, 64, 64, OrthogonalTransform.identity())
            : OperationRequest.of(id, Operation.REMOVE), accepted);
        assertEquals(Status.SUCCESS, accepted.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        RollbackLedger ledger = installSweptRecords(job, world, dir, 3);
        // 复用既有账本夹具，只替代纯 JVM 无注册表的记账；失败与两遍恢复仍由真实执行器推进。
        lifecycleOf(job).advanceTo(BlueprintJobStage.ENCODING);
        setField(job, job.getClass(), moving ? "moveStarted" : "sweepStarted", Boolean.TRUE);
        Method fail = job.getClass().getDeclaredMethod("fail", Status.class, ResultDetail.class);
        fail.setAccessible(true);
        fail.invoke(job, Status.PLACEMENT_FAILED, ResultDetail.none());
        world.onBlockAccess = PlacementJobTest.expireBudgetOnAccess(job);
        for (long index = ledger.size() - 1L; index >= 0L; index--) {
            job.step();
            assertEquals("昂贵还原之后本 tick 不得继续下一条", ledger.size() - index, world.blocks.size());
            assertEquals("首遍结束只切换遍次，不执行数据还原", index == 0L,
                readField(job, "rollbackDataPass"));
        }
        assertEquals("第二遍必须从账本末尾开始", ledger.size() - 1L, readField(job, "originalIndex"));
        // 制造仍待终局化的 metadata，证明第二遍不是只移动游标。
        world.metadata.replaceAll((position, metadata) -> Integer.valueOf(7));
        for (long index = ledger.size() - 1L; index >= 0L; index--) {
            job.step();
            assertEquals("数据还原同样逐格让出", index - 1L, readField(job, "originalIndex"));
        }
        assertEquals("两遍完整收敛", "DONE", String.valueOf(readField(job, "stage")));
        assertNotNull(terminal.receipt);
        assertEquals("完整回滚保留原失败码", Status.PLACEMENT_FAILED, terminal.receipt.getStatus());
        for (int index = 0; index < 3; index++) {
            assertNotNull(world.getBlock(10 + index, 64, 10));
            assertEquals("metadata 完整还原", 0, world.getBlockMetadata(10 + index, 64, 10));
        }
        assertEquals("回滚不交付任何落物", 0, world.spawnedEntities.size());
        assertEquals("材料完整保留", 3L, projection.getBuffer().amountOf(material));
    }

    /** <b>移动侧接管中止的还原不完整同样收口为 FAILED</b>（三条作业同一口径）。 */
    @Test
    public void aTakenOverMoveWhoseRestoreIsIncompleteSettlesAsFailed() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        useWorldDirectory(dir);

        ReceiptRecorder created = new ReceiptRecorder();
        manager().create(player, createRequest(0, false), created);
        long id = created.receipt.getProjectionId();

        ReceiptRecorder moved = new ReceiptRecorder();
        manager().operate(player, OperationRequest.move(
            id, 64, 64, 64, OrthogonalTransform.identity()), moved);
        assertEquals("前置：移动必须被受理", Status.SUCCESS, moved.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);

        installSweptRecords(job, world, dir, 1);
        setField(world, ShellWorld.class, "provider", chunkProvider(false));

        RollbackNotice notice = job.abortForTakeover();

        if (notice != null) {
            assertTrue("有留痕时必须标记回滚不完整", notice.isIncomplete());
        }
        assertEquals("移动侧还原不完整同样必须按 FAILED 收口（不能记成 CANCELLED）",
            BlueprintJobStage.FAILED, lifecycleOf(job).stage());
        RollbackNotice fallback = ServerProjectionRegistry.incompleteStopNotice(
            job, new IllegalStateException("simulated stop-rollback failure"));
        assertTrue("移动侧兜底留痕同样必须标记回滚不完整（P3）", fallback.isIncomplete());
        job.releaseResources();
    }

    /** 只认一种合成方块身份的解析器：让真实账本在纯 JVM 里也能记账（与 {@code PlacementJobTest} 同一边界）。 */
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

    /**
     * 把在途作业的回滚账本换成「纯 JVM 里也能记账」的一份，并写入 {@code count} 格已经改动的记录。
     *
     * <p>生产账本用 {@code Block.blockRegistry} 解析方块名，而仓内用例的注册表是空的（探针实测
     * {@code MinecraftBlockIdentity.nameOf} 返回 null）——这正是 {@code PlacementJobTest} 要注入
     * {@code FakeBlockIdentity} 的同一条边界；本条只借用同一手法，不改生产路径。</p>
     */
    private static RollbackLedger installSweptRecords(
        ProjectionJob job, ShellWorld world, File dir, int count) throws Exception {
        Block block = shell(ShellBlock.class);
        RollbackLedger ledger = new RollbackLedger(dir.toPath(), shellIdentity(block));
        for (int index = 0; index < count; index++) {
            world.setBlock(10 + index, 64, 10, block, 0, 0);
            ledger.capture(world, 10 + index, 64, 10);
            world.setBlock(10 + index, 64, 10, null, 0, 0);
        }
        RollbackLedger previous = (RollbackLedger) readField(job, "originals");
        previous.close();
        setField(job, job.getClass(), "originals", ledger);
        return ledger;
    }

    /**
     * <b>清扫中途失败必须保留自己的失败码</b>（第 63 路 R63-I1 的防线）。
     *
     * <p>{@code step()} 入口的 {@code enterStage(stage)} 是"清扫中途失败能进回滚链"的唯一保证：
     * 删掉它之后，失败会因 {@code SCANNING -> ROLLING_BACK} 非法而被收口成 {@code ROLLBACK_FAILED}，
     * <b>回滚链一步不跑</b>、已清扫的格不再还原。首 tick 断言杀不掉它（空壳世界一 tick 扫完，
     * 两种代码都到 FINALIZING），本用例用终态码区分。</p>
     */
    @Test
    public void aRemovalThatFailsMidSweepKeepsItsOwnFailureCode() throws Exception {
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

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        // 制造"清扫中途失败"：把区块提供者换成「这一列给不出来」——失败发生在入口对齐已经把生命周期
        // 推到写世界档**之后**，因此回滚链可达（P3b 形态，第 63 路建议的修法）。
        // 判据从「逐格 blockExists」换成「区块供给层备不齐列」：清扫现在问的是闸门，不再直接问世界。
        world.provider = chunkProvider(false);

        for (int tick = 0; tick < 32; tick++) {
            manager().onServerTick(tick());
        }

        assertNotNull("必须有终态回执", terminal.receipt);
        assertEquals("清扫中途失败必须保留自己的失败码（回滚链真的跑过；删掉入口对齐会退化成 ROLLBACK_FAILED）",
            Status.CHUNK_READ_FAILED, terminal.receipt.getStatus());
        assertTrue("作业必须结算", jobsOf(manager()).isEmpty());
    }

    /**
     * <b>catch 块内 fail 自身抛出也必须收口</b>（第 63 路 R63-I2 的防线）。
     *
     * <p>形态：生命周期被合成到受理前（{@code CREATED}）+ 已开始清扫 ⇒ {@code fail} 的
     * {@code enterStage(ROLLBACK)} 必抛（{@code CREATED -> ROLLING_BACK} 非法）。去掉
     * {@code failAndEnsureSettled} 的 try/catch 后异常会直接穿出本测试方法；收口码必须是
     * {@code ROLLBACK_FAILED}（世界停在半写态，不得报成普通放置失败）。</p>
     */
    @Test
    public void aFailureWhoseOwnTransitionThrowsStillSettles() throws Exception {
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

        ReceiptRecorder removed = new ReceiptRecorder();
        manager().operate(player, OperationRequest.of(id, Operation.REMOVE), removed);
        assertEquals("前置：移除必须被受理", Status.SUCCESS, removed.status());
        ProjectionJob job = jobsOf(manager()).get(Long.valueOf(id));
        assertNotNull("前置：必须有在途作业", job);
        setField(job, RemovalJob.class, "lifecycle", new JobLifecycle(BlueprintJobStage.CREATED));
        setField(job, RemovalJob.class, "sweepStarted", Boolean.TRUE);

        Method fail = RemovalJob.class.getDeclaredMethod(
            "failAndEnsureSettled", Status.class, ResultDetail.class);
        fail.setAccessible(true);
        fail.invoke(job, Status.CHUNK_UNLOADED, ResultDetail.none());

        assertTrue("catch 内抛出也必须收口（不得穿出、不得留在途表）", jobsOf(manager()).isEmpty());
        assertNotNull("必须有终态回执", terminal.receipt);
        assertEquals("收口码必须是 ROLLBACK_FAILED（世界停在半写态，不是普通放置失败）",
            Status.ROLLBACK_FAILED, terminal.receipt.getStatus());
    }

    /** 终态回执端口的记录器。 */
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
        /** 收到的本地化键（Q17：三种世界处置 + 无处置 + 存储健康各自映射到哪一键）。 */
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
