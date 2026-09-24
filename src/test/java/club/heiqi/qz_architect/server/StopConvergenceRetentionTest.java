package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprintTest;
import club.heiqi.qz_architect.blueprint.execution.WorkAdvance;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.placement.BlueprintStateCursor;
import club.heiqi.qz_architect.blueprint.placement.PagedRecordStore;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;
import club.heiqi.qz_architect.blueprint.placement.PlacementCursorSource;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.placement.ScopedPlacementCursor;
import club.heiqi.qz_architect.blueprint.projection.BudgetIdentity;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.integration.minecraft.BlockIdentityResolver;
import club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementStateResolver;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.BuildJob;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.MaterialEscrow;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.ProjectionJob;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.ProjectionSettled;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.world.storage.ISaveHandler;
import sun.misc.Unsafe;

/**
 * 停机 / 清理路径的<b>责任收敛防线</b>：释放失败的登记必须保留、可重试，<b>收敛成功才撤销登记</b>。
 *
 * <p><b>它防的真实回归</b>：{@code stopNow} 的 {@code jobs.clear()} 与 {@code clearBudgets} /
 * {@code clearSupplies} 的无条件 clear 会把「仍在 DRAINING / close 失败」的资源责任（定义租约、窗口列、
 * 预留）连同可追踪性一起丢弃；{@code BudgetComputation.releaseDefinition} 的 {@code finally}
 * 置 null 会在 close 失败时把租约责任丢掉。这些形态的共同特征是<b>用例全绿而责任无声泄漏</b>，
 * 因此断言的是行为：失败后登记还在、原因可查、异步重试收敛成功后才撤销。</p>
 *
 * <p><b>为什么是真实对象</b>：故障注入点在 {@code PagedRecordStore.PageSink}（整页溢出载体端口）——
 * 真实 {@link IndexedBlueprint} 租约、真实 {@link PagedRecordStore} 状态机、真实 {@link BuildJob} /
 * {@link BudgetComputation} 与真实 {@link ServerProjectionRegistry} 停机入口，只有载体 close 按开关
 * 抛 {@link IOException}（对应磁盘删除 / 句柄关闭失败）。{@code IndexedBlueprint.close} 幂等
 * （租约计数只扣一次、最后一份释放失败仍可重试），所以失败→重试→收敛走的是生产同一条链。</p>
 *
 * <p><b>线程口径</b>：预算场景的重试在<b>独立真实线程</b>异步执行（预算计算没有 owner 约束）；
 * BUILD 场景全程在作业的 owner 线程执行（{@code JobLifecycle} 的不变量：作业状态只在绑定线程迁移，
 * 测试不绕过它），重复触发的 {@code onServerStopping()} 就是既有的重试通道（与
 * {@code CaptureShutdownTest} 同款）——两条路径都不依赖「job 再 tick 才收敛」。</p>
 */
public class StopConvergenceRetentionTest {

    private ContentRulesTestSupport rulesScope;

    @Before
    public void freezeContentRules() throws Exception {
        // 预算环境指纹读规则门面（未 freeze 时拒绝给出）；与 BudgetComputationTest 同款会话夹具。
        rulesScope = new ContentRulesTestSupport();
        rulesScope.publish();
    }

    @After
    public void restoreContentRules() {
        if (rulesScope != null) {
            rulesScope.close();
        }
    }

    /** 释放失败时登记保留、原因可追踪；异步重试收敛成功后才撤销预算登记（任务第 2、3 条）。 */
    @Test
    public void budgetLeaseFailureKeepsTheRegistrationUntilAnAsyncConvergedRetry() throws Exception {
        File directory = Files.createTempDirectory("stop-converge-budget").toFile();
        byte[] qzbp = IndexedBlueprintTest.encodedCells(2);
        Projection projection = new Projection(31L, "owner", "Tester", 0, 0, 64, 0,
            OrthogonalTransform.identity(), null, PlacementMode.STRICT, false, qzbp, 0L);
        BudgetEnvironment environment = new BudgetEnvironment();
        BudgetEnvironment.Snapshot snapshot = environment.current();
        IndexedBlueprint indexed = PlacementBlueprints.openBuild(qzbp, BlueprintDecodePolicy.defaultPolicy());
        projection.beginBudget(BudgetIdentity.create(projection.getQzbpDigest(), projection.getTransform(),
            snapshot.policy, snapshot.fingerprint), new BlueprintStateCursor(indexed).getVolume());
        BudgetComputation computation = new BudgetComputation(projection, indexed, environment.current().rules,
            environment, environment.current());
        indexed.close(); // 只剩预算自己的定义租约（与生产「BUILD 先结束」同款语义）
        RejectingPageSink sink = installRejectingSink((IndexedBlueprint) readField(computation, "definition"));
        sink.rejectClose = true;
        ServerProjectionRegistry registry = registry(directory);
        Map<Long, BudgetComputation> budgets = budgets(registry);
        budgets.put(Long.valueOf(projection.getId()), computation);

        // 首次停机清理：close 失败 → 收敛不成立 → 登记与失败原因都保留（绝不 finally 置 null 丢责任）
        registry.onServerStopping();

        assertSame("释放失败的预算登记不得被清理路径丢弃", computation,
            budgets.get(Long.valueOf(projection.getId())));
        assertFalse("close 失败不得谎报收敛", computation.isConverged());
        assertNotNull("失败原因必须可追踪", computation.releaseFailure());
        assertNotNull("close 失败必须保留 definition 以便重试", readField(computation, "definition"));

        // 异步重试：独立线程反复触发清理入口（既有重试通道），收敛成功才撤销登记
        sink.rejectClose = false;
        Thread retry = new Thread(() -> {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L);
            while (!budgets.isEmpty() && System.nanoTime() < deadline) {
                registry.onServerStopping();
                LockSupport.parkNanos(1_000_000L);
            }
        }, "budget-converge-retry");
        retry.start();
        retry.join(TimeUnit.SECONDS.toNanos(30L));
        assertFalse("重试线程未在期限内收敛", retry.isAlive());

        assertTrue("异步重试收敛成功后才撤销登记", budgets.isEmpty());
        assertTrue(computation.isConverged());
        assertNull("收敛成功后失败原因清除", computation.releaseFailure());
        assertNull("close 成功才置 null", readField(computation, "definition"));
    }

    /**
     * stopNow 只撤销已收敛的作业登记（任务第 1 条）。
     *
     * <p>场景全程在 owner 线程执行：{@code JobLifecycle} 要求作业状态只在绑定线程迁移，本用例不绕过
     * 这条不变量；「异步重试」由重复触发的停机入口表达（停机后不会再有 tick，这也正是生产语义）。</p>
     */
    @Test
    public void stopNowKeepsJobsThatStillOwnResourcesUntilAConvergedRetry() throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        Thread owner = new Thread(() -> {
            try {
                runJobStopScenario();
            } catch (Throwable scenarioFailure) {
                failure.set(scenarioFailure);
            }
        }, "stop-converge-job-owner");
        owner.start();
        owner.join(TimeUnit.SECONDS.toNanos(30L));
        assertFalse("场景线程未在期限内结束", owner.isAlive());
        if (failure.get() != null) {
            throw new AssertionError("owner 线程上的场景断言失败", failure.get());
        }
    }

    private void runJobStopScenario() throws Exception {
        File directory = Files.createTempDirectory("stop-converge-job").toFile();
        PlacementJobTest.ShellWorld world = shellInstance(PlacementJobTest.ShellWorld.class);
        setField(world, "blocks", new HashMap<String, Block>());
        setField(world, "metadata", new HashMap<String, Integer>());
        setField(world, "air", Boolean.TRUE);
        setField(world, "saveHandler", worldDirectoryHandler(directory));
        PlacementJobTest.ShellPlayer player = shellInstance(PlacementJobTest.ShellPlayer.class);
        setField(player, "name", "Tester");
        byte[] qzbp = IndexedBlueprintTest.encodedCells(3);
        Projection projection = new Projection(21L, "owner", "Tester", 0, 0, 64, 0,
            OrthogonalTransform.identity(), null, PlacementMode.STRICT, true, qzbp, 0L);
        projection.setState(ProjectionState.BUILDING);
        IndexedBlueprint definition = PlacementBlueprints.openBuild(qzbp, BlueprintDecodePolicy.defaultPolicy());
        RejectingPageSink sink = installRejectingSink(definition);
        sink.rejectClose = true;
        int[] settledCalls = { 0 };
        BudgetEnvironment environment = new BudgetEnvironment();
        BuildJob job = new BuildJob(player, projection, world,
            new ScopedPlacementCursor(new TinyCursor(2, 1, 1), PlacementScope.full(2, 1, 1), null),
            RegionBounds.at(0, 64, 0, 2, 1, 1),
            new RunIdentity(1, projection.getId(), Operation.BUILD.getCode(), 1L),
            new ServerProjectionRegistry.ObservationClock(),
            new ShellIdentity(),
            content -> { throw new AssertionError("停机收敛不得解析状态"); },
            new MinecraftTileEntityDataAdapter(),
            new ShellMode(),
            new PlacementItemCostResolver(environment.current().rules),
            (target, required) -> { throw new AssertionError("停机收敛不得托管材料"); },
            (status, phase, placed, detail) -> settledCalls[0]++,
            BuildJob.Purpose.BUILD, definition);
        ServerProjectionRegistry registry = registry(directory);
        Map<Long, ProjectionJob> jobs = jobs(registry);
        jobs.put(Long.valueOf(projection.getId()), job);
        projections(registry).put(Long.valueOf(projection.getId()), projection);

        // 首次停机：定义租约 close 失败 → 作业仍欠收敛责任 → 登记保留、原因可追踪
        registry.onServerStopping();

        assertSame("释放失败（DRAINING 中）的作业责任不得被 stopNow 丢弃", job,
            jobs.get(Long.valueOf(projection.getId())));
        assertFalse("未收敛不得谎报收敛", job.converged());
        assertNotNull("失败原因必须可追踪", job.convergenceFailure());
        assertEquals("有界重试必须放行停机：投影仍按停机语义归一", ProjectionState.MARKED, projection.getState());

        // 故障恢复后由重复停机回调重试（既有重试通道；停机后不再依赖 tick）
        sink.rejectClose = false;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L);
        while (!jobs.isEmpty() && System.nanoTime() < deadline) {
            registry.onServerStopping();
            LockSupport.parkNanos(1_000_000L);
        }
        assertTrue("异步重试收敛成功后才撤销作业登记", jobs.isEmpty());
        assertTrue(job.converged());
        assertNull("收敛成功后失败原因清除", job.convergenceFailure());
        assertEquals("BUILD 停机放弃不发终态回执", 0, settledCalls[0]);
    }

    /**
     * <b>跨世界会话隔离</b>：停机未收敛、被保留下来的作业登记不得再被新世界会话推进。
     *
     * <p><b>它防的真实回归</b>：装载（{@code loadProjections}）只清 projections / runRecords /
     * budgets / supplies，{@code jobs} 里为责任保留的旧作业（owner 线程与旧 world / player 引用在构造时
     * 就已固定）会被 {@code tickNow} 的 {@code jobs.values()} 全量入队并 {@code step}——用户同 JVM
     * 重开世界后，新服务端线程推进旧作业会撞 {@code JobLifecycle} 的 owner 守卫，旧世界引用还长期参与
     * 新会话调度。这里断言调度行为本身：同一会话内登记必被推进，换会话后一次也不得再推进。</p>
     *
     * <p>用替身而不是真实 {@link BuildJob}：要断言的只是「注册表调度了谁」，计数是唯一不被别的失败分支
     * 掩盖的证据（真实 BuildJob 被误调度时先抛的是它自己的阶段异常）。</p>
     */
    @Test
    public void aJobLeftUnsettledByThePreviousWorldSessionIsNotScheduledAgain() throws Exception {
        File directory = Files.createTempDirectory("stop-converge-session").toFile();
        ServerProjectionRegistry registry = registry(directory);
        CountingJob job = new CountingJob(41L, directory);
        jobs(registry).put(Long.valueOf(job.requestId()), job);

        // 同一会话内：登记即活动项，tick 必须推进它（隔离不得误伤正常调度）
        registry.onServerTick(new TickEvent.ServerTickEvent(TickEvent.Phase.START));
        assertEquals("本会话登记的作业必须被调度", 1, job.steps);

        // 装载 = 换世界会话（唯一会话边界）：登记保留，但只欠收敛，不得再被当作可推进活动项
        invokeLoadProjections(registry);
        assertSame("换世界会话不得抹掉未收敛的作业登记", job,
            jobs(registry).get(Long.valueOf(job.requestId())));
        registry.onServerTick(new TickEvent.ServerTickEvent(TickEvent.Phase.START));
        assertEquals("新会话不得推进上一会话遗留的作业", 1, job.steps);
    }

    /** 只用于调度隔离断言的作业替身：{@code step} 计数，其余入口被走到即说明用例已偏离场景。 */
    private static final class CountingJob implements ProjectionJob {

        private final long requestId;
        private final File directory;
        int steps;

        CountingJob(long requestId, File directory) {
            this.requestId = requestId;
            this.directory = directory;
        }

        @Override
        public WorkAdvance step(CellWorkBudget work) {
            steps++;
            return WorkAdvance.yielded();
        }

        @Override
        public RunSnapshot snapshot(long revision) {
            throw new AssertionError("调度隔离用例只驱动 step");
        }

        @Override
        public void abortWithoutRollback() {
            throw new AssertionError("调度隔离用例只驱动 step");
        }

        @Override
        public RollbackNotice abortForTakeover() {
            throw new AssertionError("调度隔离用例只驱动 step");
        }

        @Override
        public void releaseResources() {
            throw new AssertionError("调度隔离用例只驱动 step");
        }

        @Override
        public long requestId() {
            return requestId;
        }

        @Override
        public String scopeDescription() {
            return "counting-stub";
        }

        @Override
        public RollbackNotice rollbackImmediatelyForServerStop() {
            throw new AssertionError("调度隔离用例只驱动 step");
        }

        @Override
        public RollbackNotice incompleteRollbackNotice() {
            throw new AssertionError("调度隔离用例只驱动 step");
        }

        @Override
        public boolean converged() {
            return false;
        }

        @Override
        public String convergenceFailure() {
            return "counting-stub still owns resources";
        }

        @Override
        public File worldDirectory() {
            return directory;
        }
    }

    /** 整页溢出载体端口：close 按开关抛出，模拟载体删除 / 句柄关闭失败（读写照常透传）。 */
    private static final class RejectingPageSink implements PagedRecordStore.PageSink {

        private final PagedRecordStore.PageSink delegate;
        private volatile boolean rejectClose;

        RejectingPageSink(PagedRecordStore.PageSink delegate) {
            this.delegate = delegate;
        }

        @Override
        public long append(long pageIndex, byte[] page) throws IOException {
            return delegate.append(pageIndex, page);
        }

        @Override
        public byte[] read(long pageIndex, long offset) throws IOException {
            return delegate.read(pageIndex, offset);
        }

        @Override
        public void close() throws IOException {
            if (rejectClose) {
                throw new IOException("injected page-sink close failure");
            }
            delegate.close();
        }
    }

    /** 把真实定义租约的溢出载体换成可注入故障的同构载体（真实索引状态机不变）。 */
    private static RejectingPageSink installRejectingSink(IndexedBlueprint lease) throws Exception {
        Object definition = readField(lease, "definition");
        PagedRecordStore<?> index = (PagedRecordStore<?>) readField(definition, "index");
        PagedRecordStore.PageSink original = (PagedRecordStore.PageSink) readField(index, "sink");
        RejectingPageSink injected = new RejectingPageSink(original);
        // PagedRecordStore.sink 是 final 字段：普通反射写不进去，与既有空壳夹具同款走 Unsafe。
        Field sink = field(index.getClass(), "sink");
        U.putObject(index, U.objectFieldOffset(sink), injected);
        return injected;
    }

    /** 1×1×1 单元的最小游标：停机收敛不读它，只满足作业构造的端口形状。 */
    private static final class TinyCursor implements PlacementCursorSource {

        private final long sizeX;
        private final long sizeY;
        private final long sizeZ;

        TinyCursor(long sizeX, long sizeY, long sizeZ) {
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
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
            return true;
        }

        @Override
        public PlacementSlot get(long index) {
            return PlacementSlot.supported(new BlueprintContent(BlueprintState.empty(), new ComponentData[0]));
        }
    }

    /** 账本身份端口替身：纯 JVM 里没有方块注册表，停机收敛路径也不记账。 */
    private static final class ShellIdentity implements BlockIdentityResolver {

        @Override
        public String nameOf(Block block) {
            return "qz_architect:shell";
        }

        @Override
        public boolean knows(String blockName) {
            return true;
        }

        @Override
        public Block blockOf(String blockName) {
            return null;
        }
    }

    /** 模式端口替身：停机收敛不得进入任何编辑 / 托管 / TE 判定。 */
    private static final class ShellMode implements PlacementModeAdapter {

        @Override
        public boolean canEditAt(EntityPlayerMP player, WorldServer world, int x, int y, int z) {
            throw new AssertionError("停机收敛不得判定编辑权限");
        }

        @Override
        public Escrow escrowMaterials(EntityPlayerMP player, Map<club.heiqi.qz_architect.blueprint.projection.MaterialRequirement, Long> missing) {
            throw new AssertionError("停机收敛不得托管材料");
        }

        @Override
        public boolean restoreTileEntityData(Block block, int metadata, ComponentData tileEntityData,
            boolean classifiedContainer) {
            throw new AssertionError("停机收敛不得恢复 TileEntity");
        }

        @Override
        public String modeName() {
            return "shell";
        }
    }

    private static ServerProjectionRegistry registry(File directory) throws Exception {
        Constructor<ServerProjectionRegistry> constructor = ServerProjectionRegistry.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        ServerProjectionRegistry registry = constructor.newInstance();
        setField(registry, "worldDirectory", directory);
        return registry;
    }

    /** 直调装载入口表达「换了一个世界会话」：生产侧由 {@code onServerStarted} 触发。 */
    private static void invokeLoadProjections(ServerProjectionRegistry registry) throws Exception {
        java.lang.reflect.Method method = ServerProjectionRegistry.class.getDeclaredMethod("loadProjections");
        method.setAccessible(true);
        method.invoke(registry);
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, BudgetComputation> budgets(ServerProjectionRegistry registry) throws Exception {
        return (Map<Long, BudgetComputation>) readField(registry, "budgets");
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, ProjectionJob> jobs(ServerProjectionRegistry registry) throws Exception {
        return (Map<Long, ProjectionJob>) readField(registry, "jobs");
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, Projection> projections(ServerProjectionRegistry registry) throws Exception {
        return (Map<Long, Projection>) readField(registry, "projections");
    }

    /** 只给出世界目录的存档句柄代理：停机留痕与落盘只要这一件事。 */
    private static ISaveHandler worldDirectoryHandler(File directory) {
        return (ISaveHandler) Proxy.newProxyInstance(
            ISaveHandler.class.getClassLoader(),
            new Class<?>[] { ISaveHandler.class },
            (proxy, method, args) -> {
                if ("getWorldDirectory".equals(method.getName())) {
                    return directory;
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
    }

    /**
     * 与既有空壳夹具同款：{@code Unsafe.allocateInstance} 不执行字段初始化器与超类构造
     *（{@code PlacementJobTest.ShellWorld} 的私有构造器会走 {@code World} 构造并要求真实存档句柄），
     * 每个实例字段都由用例显式赋值。
     */
    private static <T> T shellInstance(Class<T> type) throws Exception {
        return type.cast(U.allocateInstance(type));
    }

    private static Object readField(Object target, String name) throws Exception {
        Field field = field(target.getClass(), name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = field(target.getClass(), name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException missing) {
                // 继续向父类找
            }
        }
        throw new NoSuchFieldException(owner.getName() + "." + name);
    }

    private static final Unsafe U = unsafe();

    private static Unsafe unsafe() {
        try {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (Unsafe) field.get(null);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }
}
