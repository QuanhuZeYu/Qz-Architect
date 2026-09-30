package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.Proxy.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.After;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.library.BlueprintAccess;
import club.heiqi.qz_architect.blueprint.library.BlueprintEntry;
import club.heiqi.qz_architect.blueprint.library.BlueprintLibrary;
import club.heiqi.qz_architect.blueprint.library.Visibility;
import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;
import club.heiqi.qz_architect.blueprint.transfer.ShardRetryPolicy;
import club.heiqi.qz_architect.blueprint.transfer.ShardStore;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.client.capture.CaptureReception;
import club.heiqi.qz_architect.client.capture.ShardReceptionDriver;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;
import cpw.mods.fml.common.gameevent.TickEvent;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyProgress;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager.Completion;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager.Environment;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager.Result;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.ServerConfigurationManager;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.storage.ISaveHandler;
import sun.misc.Unsafe;

/**
 * <b>平台侧接线的仓内防线</b>——覆盖 {@code ServerBlueprintCaptureManager.environmentFor} 的四个返回语义与
 * {@code submit} 的作用域预检。
 *
 * <p><b>为什么必须有它</b>：第四十二轮独立审查实测，把 {@code environmentFor.chunkExists} 改成恒真、
 * {@code scopeFailure} 改成恒空、或删掉 {@code submit} 的作用域预检，<b>全仓 334 个用例零反应</b>，而真实
 * 后果是「区块没加载也照样读世界并产出蓝图」「推进中维度被改也照样完成」。那三个实现体是端口化之后
 * 唯一的 MC 触点，也是仓内唯一够不到的地方。</p>
 *
 * <p><b>怎么做到不跑 MC</b>：用 {@link Unsafe#allocateInstance} 分配 MC 空壳（构造器不执行），覆写捕获链
 * 会读到的方法（区块提供者、是否空气、方块、TE），并用 {@code Proxy} 造 {@code IChunkProvider} 接口实现，
 * 再通过字段偏移注入 {@code worldObj}/{@code dimension}/{@code isDead}/{@code mcServer}/{@code provider}/
 * {@code playerEntityList}。于是真实生产类 {@code submit}/ {@code environmentFor} 被原样执行；成功路径注册的是
 * <b>生产内置适配器</b> {@code VanillaWorldCaptureAdapter}，世界读取链（{@code MinecraftWorldCaptureSource} →
 * {@code MinecraftContentRules.capture} → 空壳的 {@code getBlock}）因此真的被走到。</p>
 *
 * <p><b>边界（如实声明）</b>：空壳世界一律回答「空气 / 无 TE」，因此不校验真实方块与 TE 的采集口径，
 * 也不覆盖真实注册表里「第三方先于内置被询问」的顺序（那条由 {@code BlueprintCaptureAdaptersTest} 覆盖）；
 * 捕获链是<b>进程级单例</b>且被其它用例填充过，本类用 {@link CaptureRegistry} 夹具先清空再还原，
 * 使成功路径断言与测试执行顺序无关。若 JDK 26 起 {@code sun.misc.Unsafe} 内存访问默认 deny，本类会
 * <b>响亮失败</b>（3 条用例全红），而不是静默变成空测试——届时应给 test 任务加
 * {@code --sun-misc-unsafe-memory-access=allow} 或改用其它分配手段。</p>
 */
public class CapturePlatformWiringTest {

    private static final Unsafe UNSAFE = unsafe();

    /** 与生产一样由全局队列推进，捕获事件只发布观察。 */
    private static void driveTick(ServerBlueprintCaptureManager manager, TickEvent.ServerTickEvent event) {
        ServerProjectionRegistry.getInstance().onServerTick(event);
        manager.onServerTick(event);
        // 真实worker独立推进，测试驱动不得把连续空转当作异步已经完成。
        java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L);
    }

    private static void awaitStop(ServerBlueprintCaptureManager manager) {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5L);
        do {
            manager.onServerStopping();
            if (manager.scheduledJob() == null) return;
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
        } while (System.nanoTime() < deadline);
        assertNull("停机资源必须在测试期限内收敛", manager.scheduledJob());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void emptyRegistryStillAdvancesObservationHeartbeat() throws Exception {
        ServerProjectionRegistry registry = ServerProjectionRegistry.getInstance();
        Field singleton = null;
        for (Field field : MinecraftServer.class.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) && field.getType() == MinecraftServer.class) { singleton = field; break; }
        }
        assertNotNull("原生 server 单例端口必须存在", singleton);
        singleton.setAccessible(true);
        Object previousServer = singleton.get(null);
        Field projectionField = ServerProjectionRegistry.class.getDeclaredField("projections");
        projectionField.setAccessible(true);
        java.util.Map<Object, Object> projections = (java.util.Map<Object, Object>) projectionField.get(registry);
        java.util.Map<Object, Object> previousProjections = new java.util.LinkedHashMap<Object, Object>(projections);
        Field tickField = ServerProjectionRegistry.class.getDeclaredField("observationTick");
        tickField.setAccessible(true);
        long previousTick = tickField.getLong(registry);
        java.lang.reflect.Method advance = ServerProjectionRegistry.class.getDeclaredMethod("advanceObservation");
        advance.setAccessible(true);
        try {
            ShellServer server = server(true, "Tester");
            singleton.set(null, server);
            assertSame(server, MinecraftServer.getServer());
            projections.clear();
            for (int tick = 0; tick < ServerProjectionRegistry.PROGRESS_TICKS_PER_FRAME; tick++) { advance.invoke(registry); }
            assertEquals("空表也要驱动授权清单心跳，不能保留已撤销的旧观察",
                previousTick + ServerProjectionRegistry.PROGRESS_TICKS_PER_FRAME, tickField.getLong(registry));
        } finally {
            singleton.set(null, previousServer);
            projections.clear();
            projections.putAll(previousProjections);
            tickField.setLong(registry, previousTick);
        }
    }

    @After
    public void clearActiveJob() {
        awaitStop(ServerBlueprintCaptureManager.getInstance());
    }

    /**
     * 供给层的<b>平台端口</b>必须照抄世界：提供者缺失 → 不可用；区块缺失 → 该区块不可读。
     *
     * <p>批次 157 起「区块可用性」不再直接挂在作业端口上，而是由供给层通过
     * {@link ChunkSupplyPlatform} 询问世界；这条用例守的就是那次搬迁之后接线还在。</p>
     */
    @Test
    public void supplyPlatformMirrorsWorldChunkAvailability() {
        Set<Long> missing = new HashSet<Long>();
        ShellWorld world = world(0, chunkProvider(missing));
        Environment environment = ServerBlueprintCaptureManager.getInstance()
            .environmentFor(player(server(true, "tester"), world, "tester", 0, false), request());

        ChunkSupplyPlatform platform = environment.chunkSupplyPlatform();
        assertNotNull("作业端口必须给出供给层平台（区块可用性的唯一 MC 触点）", platform);
        assertTrue("区块提供者在位时必须报告可用", platform.providerAvailable());
        assertTrue(platform.loaded(0, 0));

        missing.add(key(0, 0));
        assertFalse("世界说区块不在，端口就必须说不在", platform.loaded(0, 0));
        assertTrue("别的区块不受影响", platform.loaded(1, 0));

        world.withholdChunkProvider();
        assertFalse("提供者缺失必须报告不可用", platform.providerAvailable());
    }

    /** 作用域判定必须逐条照抄：合法返回 null，非法必须给出对应状态码而不是静默通过。 */
    @Test
    public void portReportsScopeFailuresInsteadOfSwallowingThem() {
        ShellServer server = server(true, "tester");
        ShellWorld world = world(0, chunkProvider(new HashSet<Long>()));

        assertNull("合法玩家必须放行", scope(server, world, "tester", 0, false, true));
        assertEquals("维度不符", Status.WORLD_CHANGED, scope(server, world, "tester", 1, false, true));
        assertEquals("非单人游戏", Status.OWNER_ONLY, scope(server(false, "tester"), world, "tester", 0, false, true));
        assertEquals("房主不符", Status.OWNER_ONLY, scope(server, world, "other", 0, false, true));
        assertEquals("玩家已死", Status.WORLD_CHANGED, scope(server, world, "tester", 0, true, true));
        assertEquals("不在玩家列表", Status.WORLD_CHANGED, scope(server, world, "tester", 0, false, false));

        world.forgetProvider();
        assertEquals("世界提供者缺失", Status.WORLD_CHANGED, scope(server, world, "tester", 0, false, true));
    }

    /**
     * <b>作用域预检必须在建作业之前生效</b>：拒绝是同步回执，且不会留下一个占用中的作业。
     *
     * <p>删掉 {@code submit} 里那次预检后本用例失败：拒绝会推迟到第一个 tick（或直接吞成 CAPTURE_FAILED），
     * 期间 {@code activeJob} 已被占用。</p>
     */
    @Test
    public void submitRejectsOutOfScopeRequestBeforeCreatingJob() {
        ShellServer server = server(true, "tester");
        ShellWorld world = world(0, chunkProvider(new HashSet<Long>()));
        EntityPlayerMP player = player(server, world, "tester", 1, false);
        Recorder recorder = new Recorder();

        ServerBlueprintCaptureManager.getInstance()
            .submit(player, request(), () -> false, recorder);

        assertEquals("拒绝必须同步回执", 1, recorder.calls);
        assertEquals(Status.WORLD_CHANGED, recorder.result.getStatus());

        driveTick(ServerBlueprintCaptureManager.getInstance(), tick());
        assertEquals("被拒绝的请求不得在 tick 里复活", 1, recorder.calls);
        assertEquals(Status.WORLD_CHANGED, recorder.result.getStatus());
    }

    private static Status scope(
        ShellServer server,
        ShellWorld world,
        String name,
        int dimension,
        boolean dead,
        boolean listed) {
        EntityPlayerMP player = player(server, world, name, dimension, dead);
        if (!listed) {
            server.manager().playerEntityList.clear();
        }
        return ServerBlueprintCaptureManager.getInstance().environmentFor(player, request()).scopeFailure();
    }

    /**
     * <b>注册表里一个创建适配器都没有时必须如实失败</b>，不得静默回落一个「全空气来源」。
     *
     * <p>独立审查实测：把平台 {@code source()} 里那句 {@code throw new IOException("No blueprint capture
     * adapter accepted the capture request")} 换成静默回落，全仓用例零反应——而契约写的是「如实报错，
     * 不猜一个来源」。静默回落的后果是玩家拿到一份全空气蓝图却以为捕获成功。</p>
     */
    @Test
    public void submitWithoutAnyAdapterReportsHonestFailure() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager.getInstance()
                .submit(validPlayer(), request(), () -> false, recorder);

            assertEquals("必须同步给出回执", 1, recorder.calls);
            assertEquals("无人接管必须如实失败", Status.CAPTURE_FAILED, recorder.result.getStatus());
        } finally {
            registry.restore();
        }
    }

    /**
     * <b>成功路径端到端</b>：注册生产内置适配器后，真实 {@code submit} 必须把作业推完成并交出可解码字节。
     *
     * <p>编码及文件 IO 由真实工作线程推进，空转 tick 数不能约束工作线程何时获得调度。
     * 用测试期限守住最终收敛，保留成功内容可解码及终态后不二次回执的断言；
     * 区块供给配额由 ChunkSupply 的共享预算回归独立验证。</p>
     */
    @Test
    public void registeredAdapterDrivesJobToSuccessWithinDeadline() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();

            EntityPlayerMP player = validPlayer();
            Request request = request(32);
            manager.submit(player, request, () -> false, recorder);
            assertEquals("受理后不得同步回执", 0, recorder.calls);

            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5L);
            while (recorder.calls == 0 && System.nanoTime() < deadline) {
                driveTick(manager, tick(TickEvent.Phase.START));
            }

            assertEquals("异步捕获必须在测试期限内给出唯一回执", 1, recorder.calls);
            assertEquals(Status.SUCCESS, recorder.result.getStatus());

            byte[] qzbp = assemble(player, manager, recorder.result.takeHeaderBytes());
            Blueprint decoded = QzbpCodec.read(
                new ByteArrayInputStream(qzbp), BlueprintDecodePolicy.permissive());
            assertEquals("解码尺寸必须与请求一致", 32L, decoded.getHeader().getSizeX());
            assertEquals("32 立方体是 8 个 cell", 8L, decoded.getCellCount());

            driveTick(manager, tick(TickEvent.Phase.START));
            assertEquals("终态后不得二次回执", 1, recorder.calls);
        } finally {
            registry.restore();
        }
    }

    /**
     * <b>非 START 相位不得推进作业</b>——作业每 tick 只在服务端 tick 的开头走一步。
     *
     * <p>为什么用 16³：这么小的作业三步就能完成，所以「连喂 3 个 END tick 也没有任何回执」足以证明
     * END 相位确实被忽略（审查实测：去掉相位判定后 END tick 也能推进，而只喂 1 个 END tick 是看不出来的）。</p>
     */
    @Test
    public void onServerTickIgnoresNonStartPhase() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();

            manager.submit(validPlayer(), request(), () -> false, recorder);
            for (int i = 0; i < 3; i++) {
                driveTick(manager, tick(TickEvent.Phase.END));
            }
            assertEquals("END 相位不得推进作业", 0, recorder.calls);

            for (int i = 0; i < 8 && recorder.calls == 0; i++) {
                driveTick(manager, tick(TickEvent.Phase.START));
            }
            assertEquals("START 相位必须正常推进", Status.SUCCESS, recorder.result.getStatus());
        } finally {
            registry.restore();
        }
    }

    /**
     * <b>服务器停止必须给在飞作业一个终态回执</b>。
     *
     * <p>独立审查实测：把 {@code CaptureJob.stop()} 改成空方法后全仓用例零反应，而真实后果是玩家等到流超时
     * 都拿不到任何回执。</p>
     */
    @Test
    public void serverStoppingReportsFailureForJobInFlight() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();

            manager.submit(validPlayer(), request(), () -> false, recorder);
            assertEquals("受理后不得同步回执", 0, recorder.calls);

            awaitStop(manager);

            assertEquals("停止必须回报终态", 1, recorder.calls);
            assertEquals(Status.CAPTURE_FAILED, recorder.result.getStatus());
        } finally {
            registry.restore();
        }
    }

    /**
     * <b>成功捕获不得在存档目录留下生成期临时件</b>（批次 148：片已入库，临时件当场回收）。
     *
     * <p>旧语义下成功路径必须「保留最后一次捕获的片存储」供逐片下载，于是存档目录里必然躺着一个
     * {@code .qzshards-*.tmp}；下载改按 id 从库读之后，这份第二真源必须消失——临时件残留既是文件句柄与
     * 空间泄漏，也让「库里那份才是真源」变得不可判定。</p>
     */
    @Test
    public void aSuccessfulCaptureLeavesNoShardTemporaryFile() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();
            EntityPlayerMP player = validPlayer();
            Request request = request(32);

            manager.submit(player, request, () -> false, recorder);
            drive(manager, recorder, 64);

            assertEquals(Status.SUCCESS, recorder.result.getStatus());
            assertEquals("入库后不得留下生成期临时件", 0, shardTempFiles(player));
            assertNotNull("成功捕获必须留下入库条目（下载的身份来源）", manager.storedEntry());

        } finally {
            registry.restore();
        }
    }

    /**
     * <b>成功捕获必须落进服务端蓝图库</b>（用户 2026-09-19 裁定 ①：蓝图是服务端持久实体）。
     *
     * <p>判据走「真作业 → 真库」：不伪造片、不手工构造库，直接驱动管理器跑完一次真实捕获，再从库根目录
     * 打开库核对元数据与片。入库接线一旦漏掉或错位（owner 取错、几何写反、片没搬过去），这条当场变红。</p>
     */
    @Test
    public void aSuccessfulCaptureIsPersistedIntoTheBlueprintLibrary() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();
            EntityPlayerMP player = validPlayer();
            Request request = request(32);

            manager.submit(player, request, () -> false, recorder);
            drive(manager, recorder, 64);

            assertEquals(Status.SUCCESS, recorder.result.getStatus());
            BlueprintEntry storedEntry = manager.storedEntry();
            assertNotNull("成功捕获必须留下入库条目", storedEntry);
            String id = storedEntry.id();

            Path worldDirectory = player.worldObj.getSaveHandler().getWorldDirectory().toPath();
            BlueprintAccess.Viewer viewer =
                new BlueprintAccess.Viewer(player.getUniqueID().toString(), false, false);
            BlueprintLibrary library = ServerBlueprintLibrary.libraryFor(worldDirectory);
            BlueprintEntry entry = library.findVisible(id, viewer);
            assertNotNull("库中必须能按 id 找到蓝图", entry);
            assertEquals(request.getBlueprintName(), entry.metadata().name());
            assertEquals(player.getUniqueID().toString(), entry.metadata().ownerId());
            assertEquals(Visibility.PRIVATE, entry.metadata().visibility());
            assertEquals("几何必须来自捕获请求", request.getMinX(), entry.metadata().bounds().minX());
            assertEquals(request.getOriginZ(), entry.metadata().bounds().originZ());
            assertEquals(1, entry.shardCount());
            byte[] frame = library.readShardFrame(id, 0, viewer);
            assertNotNull("库里的第 0 片必须可读（下载的唯一来源）", frame);
            assertEquals("读出的必须是带片头的完整帧", 0, ShardHeader.decode(frame).shardIndex());
            assertNull("未知 id 不得读到片", library.readShardFrame("no-such-blueprint", 0, viewer));
            assertThrows("越界片号必须明确拒绝（不是静默回 null）", IndexOutOfBoundsException.class,
                () -> library.readShardFrame(id, entry.shardCount(), viewer));
        } finally {
            registry.restore();
        }
    }

    /**
     * <b>入库失败必须按捕获失败收口，且不留生成期临时件</b>（第 69 路 R69-I3：这条收口此前零承重用例）。
     *
     * <p>把库根占成一个普通文件，入库必然失败。若在这里静默降级成成功，玩家收到的是 SUCCESS、却没有可
     * 下载的蓝图（重启即失）——所以终态必须是 {@code CAPTURE_FAILED}，临时件必须回收。</p>
     */
    @Test
    public void aFailedLibraryStoreEndsTheCaptureWithCaptureFailed() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();
            EntityPlayerMP player = validPlayer();
            Path libraryRoot = ServerBlueprintLibrary.libraryRoot(
                player.worldObj.getSaveHandler().getWorldDirectory().toPath());
            Files.createDirectories(libraryRoot.getParent());
            Files.write(libraryRoot, new byte[] { 1 });

            try {
                manager.submit(player, request(32), () -> false, recorder);
                drive(manager, recorder, 64);

                assertEquals("入库失败必须按捕获失败收口", Status.CAPTURE_FAILED, recorder.result.getStatus());
                assertEquals("失败捕获不得留下生成期临时件", 0, shardTempFiles(player));
                assertNull("失败捕获不得提供成功 header", recorder.result.takeHeaderBytes());
            } finally {
                Files.deleteIfExists(libraryRoot);
            }
        } finally {
            registry.restore();
        }
    }

    /**
     * <b>创建者身份缺失必须按捕获失败收口，且不入库</b>（第 69 路 R69-I4：这条收口此前零承重）。
     *
     * <p>空壳玩家 {@code getUniqueID() == null}（第 146 批的实测现场）。若把缺失身份降级成空串，
     * 条目会在下一次扫描时被判畸形而消失——玩家以为存下了，重启后蓝图没了。所以这里必须响亮失败。</p>
     */
    @Test
    public void aCreatorWithoutAUniqueIdEndsTheCaptureWithCaptureFailed() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();
            EntityPlayerMP player = validPlayer();
            setField(player, Entity.class, "entityUniqueID", null);
            assertNull("夹具前提：空壳玩家没有 UUID", player.getUniqueID());

            manager.submit(player, request(32), () -> false, recorder);
            drive(manager, recorder, 64);

            assertEquals("身份缺失必须按捕获失败收口", Status.CAPTURE_FAILED, recorder.result.getStatus());
            assertEquals("失败捕获不得留下生成期临时件", 0, shardTempFiles(player));
            Path libraryRoot = ServerBlueprintLibrary.libraryRoot(
                player.worldObj.getSaveHandler().getWorldDirectory().toPath());
            if (Files.isDirectory(libraryRoot)) {
                assertEquals("身份缺失不得写入任何蓝图", 0, BlueprintLibrary.open(libraryRoot).size());
            }
        } finally {
            registry.restore();
        }
    }

    /**
     * <b>连续两次捕获是两份并存实体，不互相覆盖</b>（设计裁定 I1/I2：入库不因下一次捕获消失、id 稳定寻址）。
     *
     * <p>旧语义下新捕获会替换掉上一份片存储（第二真源只能留一份）；换成按 id 寻址的库之后，两次捕获各自
     * 入库。谁退回「单槽保留」，这里当场变红——同时按文件系统核对：每次捕获结束后都不该留下生成期临时件。</p>
     */
    @Test
    public void consecutiveCapturesAreBothStoredInsteadOfReplacingEachOther() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();
            EntityPlayerMP player = validPlayer();

            Recorder first = new Recorder();
            manager.submit(player, request(32), () -> false, first);
            drive(manager, first, 64);
            assertEquals(Status.SUCCESS, first.result.getStatus());
            String firstId = manager.storedEntry().id();
            assertEquals("首次捕获结束即回收生成期临时件", 0, shardTempFiles(player));

            Recorder second = new Recorder();
            manager.submit(player, request(32), () -> false, second);
            drive(manager, second, 64);
            assertEquals(Status.SUCCESS, second.result.getStatus());
            String secondId = manager.storedEntry().id();
            assertEquals("第二次捕获结束同样不留临时件", 0, shardTempFiles(player));
            assertNotEquals("两次捕获必须是两份不同实体", firstId, secondId);

            Path worldDirectory = player.worldObj.getSaveHandler().getWorldDirectory().toPath();
            BlueprintLibrary library = ServerBlueprintLibrary.libraryFor(worldDirectory);
            BlueprintAccess.Viewer viewer =
                new BlueprintAccess.Viewer(player.getUniqueID().toString(), false, false);
            assertNotNull("上一份不得被新捕获覆盖", library.findVisible(firstId, viewer));
            assertNotNull(library.findVisible(secondId, viewer));
            assertEquals("两份都必须留在库里", 2, library.visible(viewer).size());
        } finally {
            registry.restore();
        }
    }

    /**
     * <b>取消路径不得留下片存储临时件</b>（第 64 路 R64-I1）。
     *
     * <p>审查实测：取消分支直接迁 CANCELLED 而不 close() 片存储，每次取消（客户端 cancel / 流超时）
     * 在世界存档目录留下一个 {@code .qzshards-*.tmp}，文件句柄滞留到 GC。</p>
     */
    @Test
    public void aCancelledCaptureLeavesNoShardTemporaryFile() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();
            EntityPlayerMP player = validPlayer();
            final java.util.concurrent.atomic.AtomicBoolean cancelled =
                new java.util.concurrent.atomic.AtomicBoolean(false);

            manager.submit(player, request(32), cancelled::get, recorder);
            assertEquals("受理后不得同步回执", 0, recorder.calls);
            assertEquals("受理即落一份片存储临时件", 1, shardTempFiles(player));

            cancelled.set(true);
            // 片租约关闭由 worker 异步完成；单 tick 加固定休眠不是资源已收敛的事实。
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5L);
            do { driveTick(manager, tick(TickEvent.Phase.START)); }
            while (manager.scheduledJob() != null && System.nanoTime() < deadline);
            assertNull("取消责任必须在测试期限内收敛", manager.scheduledJob());

            assertEquals("取消仍是静默结束（本批口径）", 0, recorder.calls);
            assertEquals("取消必须回收片存储临时件", 0, shardTempFiles(player));
        } finally {
            registry.restore();
        }
    }

    /** <b>失败路径同样不得留下片存储临时件</b>（第 64 路 R64-I2 第二条变异：失败路径不回收）。 */
    @Test
    public void aFailedCaptureLeavesNoShardTemporaryFile() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();
            Set<Long> missing = new HashSet<Long>();
            missing.add(key(0, 0));
            EntityPlayerMP player =
                player(server(true, "tester"), world(0, chunkProvider(missing)), "tester", 0, false);

            manager.submit(player, request(32), () -> false, recorder);
            assertEquals("受理即落一份片存储临时件", 1, shardTempFiles(player));

            drive(manager, recorder, 64);

            // 状态码随批次 157 的语义变化：区块「不在内存」不再是失败（供给层会去准备它），
            // 桩世界里 loadChunk 永远不改变「在不在」，于是重试耗尽后落 CHUNK_READ_FAILED。
            // 本用例守的是失败路径的临时件回收，状态码取哪一个是次要的。
            assertEquals(Status.CHUNK_READ_FAILED, recorder.result.getStatus());
            assertEquals("失败必须回收片存储临时件", 0, shardTempFiles(player));
        } finally {
            registry.restore();
        }
    }

    /**
     * y=255 顶层必须被受理（审查实测：界判据收紧一格会静默拒掉整层合法请求）。
     *
     * <p>空注册表下继续走到「无人接管」即为通过界判据的证据——被界判据拦住会得到 INVALID_REQUEST。</p>
     */
    @Test
    public void submitAcceptsRequestAtTopLayer() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager.getInstance().submit(
                validPlayer(), bounds(0, 255, 0, 0, 255, 0), () -> false, recorder);

            assertEquals("y=255 必须被受理", Status.CAPTURE_FAILED, recorder.result.getStatus());
        } finally {
            registry.restore();
        }
    }

    /** 世界坐标下界（-30,000,000）必须被受理（收紧一格会把世界西/北边缘的合法请求全部拒掉）。 */
    @Test
    public void submitAcceptsRequestAtWorldCoordinateEdge() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager.getInstance().submit(
                validPlayer(),
                bounds(-30_000_000, 0, -30_000_000, -30_000_000, 0, -30_000_000),
                () -> false,
                recorder);

            assertEquals("世界坐标下界必须被受理", Status.CAPTURE_FAILED, recorder.result.getStatus());
        } finally {
            registry.restore();
        }
    }

    /** 同时越界且作用域不符时，必须报<b>作用域</b>码（审查实测：调换判据顺序可让回执从 WORLD_CHANGED 变 INVALID_REQUEST）。 */
    @Test
    public void submitChecksScopeBeforeBounds() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            ShellServer server = server(true, "tester");
            ShellWorld world = world(0, chunkProvider(new HashSet<Long>()));
            EntityPlayerMP player = player(server, world, "tester", 1, false);
            Recorder recorder = new Recorder();

            ServerBlueprintCaptureManager.getInstance()
                .submit(player, bounds(0, 0, 0, 30_000_000, 15, 15), () -> false, recorder);

            assertEquals(Status.WORLD_CHANGED, recorder.result.getStatus());
        } finally {
            registry.restore();
        }
    }

    /** 越界请求必须报 INVALID_REQUEST（此前全仓没有任何用例产生过这个状态码）。 */
    @Test
    public void submitRejectsOutOfBoundsRequestWithInvalidRequest() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager.getInstance()
                .submit(validPlayer(), bounds(0, 0, 0, 30_000_000, 15, 15), () -> false, recorder);

            assertEquals(Status.INVALID_REQUEST, recorder.result.getStatus());
        } finally {
            registry.restore();
        }
    }

    /**
     * {@code minY == 0} 是合法起点（审查实测：把界判据从 {@code >= 0} 改成 {@code > 0} 可静默拒掉整层 y=0 的请求）。
     *
     * <p>空注册表下继续走到「无人接管」即为通过界判据的证据——被界判据拦住会得到 INVALID_REQUEST。</p>
     */
    @Test
    public void submitAcceptsRequestStartingAtYZero() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager.getInstance()
                .submit(validPlayer(), bounds(0, 0, 0, 15, 15, 15), () -> false, recorder);

            assertEquals("y=0 起点必须被受理", Status.CAPTURE_FAILED, recorder.result.getStatus());
        } finally {
            registry.restore();
        }
    }

    /** 房主名比对忽略大小写（审查实测：改成 {@code equals} 会让单人房主大小写不同时被 OWNER_ONLY 拒掉）。 */
    @Test
    public void submitTreatsServerOwnerCaseInsensitively() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            ShellServer server = server(true, "Tester");
            ShellWorld world = world(0, chunkProvider(new HashSet<Long>()));
            EntityPlayerMP player = player(server, world, "tester", 0, false);
            Recorder recorder = new Recorder();

            ServerBlueprintCaptureManager.getInstance()
                .submit(player, request(), () -> false, recorder);

            assertEquals("房主名比对必须忽略大小写", Status.CAPTURE_FAILED, recorder.result.getStatus());
        } finally {
            registry.restore();
        }
    }

    private static EntityPlayerMP validPlayer() {
        return player(server(true, "tester"), world(0, chunkProvider(new HashSet<Long>())), "tester", 0, false);
    }

    /**
     * 捕获链夹具：清空进程级注册表，用完把快照原样写回。
     *
     * <p>为什么需要：注册表是进程级单例，{@code BlueprintCaptureAdaptersTest} 会往里塞「总是接管」的测试
     * 适配器；不隔离的话本类的成功路径断言会取决于测试执行顺序（顺序敏感的用例等于没有用例）。
     * 夹具只借用注册表的兜底列表并原样还原，与仓内「改全局状态必须回写」的既有口径一致。</p>
     */
    private static final class CaptureRegistry {
        private final club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport rules;
        private CaptureRegistry() throws Exception { rules = new club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport(); }
        private void publish() { rules.publish(); }
        private void restore() { rules.close(); }
    }

    // ------------------------------------------------------------------ 空壳

    /** 只覆写捕获链读到的方法；实例由 Unsafe 分配，MC 构造器不执行。 */
    private static final class ShellWorld extends WorldServer {

        private IChunkProvider provider;

        private ShellWorld() {
            super(null, null, "", 0, null, null);
        }

        @Override
        public IChunkProvider getChunkProvider() {
            return provider;
        }

        @Override
        public boolean isAirBlock(int x, int y, int z) {
            return true;
        }

        @Override
        public Block getBlock(int x, int y, int z) {
            return null;
        }

        @Override
        public int getBlockMetadata(int x, int y, int z) {
            return 0;
        }

        @Override
        public TileEntity getTileEntity(int x, int y, int z) {
            return null;
        }

        private void withholdChunkProvider() {
            provider = null;
        }

        private void forgetProvider() {
            setField(this, World.class, "provider", null);
        }
    }

    private static final class ShellServer extends MinecraftServer {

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

        // MinecraftServer 的抽象面必须补齐才能编译；本用例只走作用域判定，这些返回值不被读到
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

        private ShellConfigManager manager() {
            return manager;
        }
    }

    private static final class ShellConfigManager extends ServerConfigurationManager {

        private ShellConfigManager() {
            super(null);
        }
    }

    private static final class ShellPlayer extends EntityPlayerMP {

        private String name;

        private ShellPlayer() {
            super(null, null, null, null);
        }

        @Override
        public String getCommandSenderName() {
            return name;
        }
    }

    private static final class ShellProvider extends WorldProvider {

        @Override
        public String getDimensionName() {
            return "shell";
        }
    }

    private static ShellServer server(boolean singlePlayer, String owner) {
        ShellServer server = shell(ShellServer.class);
        server.singlePlayer = singlePlayer;
        server.owner = owner;
        ShellConfigManager manager = shell(ShellConfigManager.class);
        setField(manager, ServerConfigurationManager.class, "playerEntityList", new ArrayList<Object>());
        setField(server, MinecraftServer.class, "serverConfigManager", manager);
        server.manager = manager;
        return server;
    }

    private static ShellWorld world(int dimension, IChunkProvider provider) {
        ShellWorld world = shell(ShellWorld.class);
        ShellProvider worldProvider = new ShellProvider();
        worldProvider.dimensionId = dimension;
        setField(world, World.class, "provider", worldProvider);
        world.provider = provider;
        // S7-2a：捕获作业按片落临时文件，端口要拿到一个可写目录（空壳世界没有真实存档目录）
        setField(world, World.class, "saveHandler", saveHandler());
        return world;
    }

    /** 只实现 {@code getWorldDirectory} 的存档处理器代理：片存储需要一个可写目录。 */
    private static ISaveHandler saveHandler() {
        try {
            final java.io.File directory =
                java.nio.file.Files.createTempDirectory("qz-capture-platform").toFile();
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
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Could not create a capture platform directory", failure);
        }
    }

    private static EntityPlayerMP player(
        ShellServer server,
        ShellWorld world,
        String name,
        int dimension,
        boolean dead) {
        ShellPlayer player = shell(ShellPlayer.class);
        player.name = name;
        // 真玩家必有 UUID；空壳不给的话「创建者」这一列永远为 null，而权限判定全靠它。
        setField(player, Entity.class, "entityUniqueID", UUID.fromString("00000000-0000-0000-0000-0000000000a1"));
        setField(player, Entity.class, "worldObj", world);
        setField(player, Entity.class, "dimension", Integer.valueOf(dimension));
        setField(player, Entity.class, "isDead", Boolean.valueOf(dead));
        setField(player, EntityPlayerMP.class, "mcServer", server);
        server.manager().playerEntityList.add(player);
        return player;
    }

    /**
     * <b>片上界必须由配置驱动</b>（第 65 路 R65-I1 的 M16 防线：把 {@code submit} 写死成 64 时全仓 545 例
     * 零红）。这里把运行态字段设成 3，断言 8 cell 的捕获切成 3 片（末片 2 cell）——写死常量时会是 1 片。
     *
     * <p>用反射设 volatile 而不是走配置层：本类没有服务端配置权威（那是进程级单例、由别的测试类
     * bootstrap），而这条链要钉的正是「{@code submit} 读运行态而不是常量」。</p>
     */
    @Test
    public void theConfiguredCellsPerShardDrivesTheCaptureShardCount() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        int original = ServerPlacementConfig.getCellsPerShard();
        try {
            setStaticInt(ServerPlacementConfig.class, "cellsPerShard", 3);
            registry.publish();
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();
            EntityPlayerMP player = validPlayer();
            Request request = request(32);

            manager.submit(player, request, () -> false, recorder);
            drive(manager, recorder, 64);

            assertEquals(Status.SUCCESS, recorder.result.getStatus());
            BlueprintEntry stored = manager.storedEntry();
            assertNotNull("成功捕获必须入库", stored);
            assertEquals("8 cell / 每片 3 cell ⇒ 3 片", 3, stored.shardCount());
        } finally {
            registry.restore();
            setStaticInt(ServerPlacementConfig.class, "cellsPerShard", original);
        }
    }

    /**
     * <b>库内容缺失必须响亮失败，不得静默降级成「无效请求」</b>（批次 148 替换旧「保留件被提前关闭」用例）。
     *
     * <p>片文件被删掉是库损坏，不是客户端请求有问题：读取必须抛 {@link IOException} 交给端点层终结该次流，
     * 而不是回一个让客户端一直重试同一份坏数据的拒绝码（第 64 路 R64-I1 的同族教训）。</p>
     */
    @Test
    public void aMissingLibraryShardIsALoudFailure() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();
            EntityPlayerMP player = validPlayer();
            Request request = request(32);

            manager.submit(player, request, () -> false, recorder);
            drive(manager, recorder, 64);
            assertEquals(Status.SUCCESS, recorder.result.getStatus());

            Path worldDirectory = player.worldObj.getSaveHandler().getWorldDirectory().toPath();
            BlueprintLibrary library = ServerBlueprintLibrary.libraryFor(worldDirectory);
            BlueprintEntry stored = manager.storedEntry();
            BlueprintAccess.Viewer viewer =
                new BlueprintAccess.Viewer(player.getUniqueID().toString(), false, false);
            assertNotNull(library.readShardFrame(stored.id(), 0, viewer));

            Files.delete(ServerBlueprintLibrary.libraryRoot(worldDirectory)
                .resolve(stored.id())
                .resolve("shard-0.bin"));

            assertThrows("库内容缺失必须响亮失败", IOException.class,
                () -> library.readShardFrame(stored.id(), 0, viewer));
        } finally {
            registry.restore();
        }
    }

    /**
     * <b>S7 端到端判据：库里的片经接收编排组装回整份蓝图</b>（S7-5 的「假通道逐片往返」）。
     *
     * <p>通道不是伪造的字节流，而是库真实的按 id 取片——于是本条覆盖「逐 cell 编码 → 入库 → 按 id 取片 →
     * 客户端暂存 → 缺失片编排 → 整体摘要校验 → 生产解码器读回」的完整链路，全程不碰网络栈与 MC 渲染。
     * 它是第 66 路 R66-B1（摘要口径分裂）的长期防线：两侧摘要口径只要再分开，这里立刻变红。</p>
     */
    @Test
    public void theStoredShardsFlowThroughTheReceptionDriverIntoADecodableBlueprint() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            Recorder recorder = new Recorder();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();
            EntityPlayerMP player = validPlayer();
            Request request = request(32);

            manager.submit(player, request, () -> false, recorder);
            drive(manager, recorder, 64);
            assertEquals(Status.SUCCESS, recorder.result.getStatus());

            Path worldDirectory = player.worldObj.getSaveHandler().getWorldDirectory().toPath();
            BlueprintLibrary library = ServerBlueprintLibrary.libraryFor(worldDirectory);
            final BlueprintAccess.Viewer viewer =
                new BlueprintAccess.Viewer(player.getUniqueID().toString(), false, false);
            final BlueprintEntry stored = manager.storedEntry();
            assertNotNull("成功捕获必须入库", stored);
            final String blueprintId = stored.id();
            final int shardCount = stored.shardCount();
            assertTrue("成功捕获必须留下可读的片", shardCount > 0);
            final byte[] headerBytes = stored.headerBytes();
            final byte[] digest = stored.digestBytes();
            assertNotNull("整份摘要必须可读", digest);

            java.io.File gameDirectory = Files.createTempDirectory("qz-e2e-reception").toFile();
            CaptureReception reception = CaptureReception.open(gameDirectory, blueprintId, shardCount, headerBytes);
            assertEquals("暂存会话按蓝图 id 命名（同一 id 再次下载即续传）",
                "capture-" + blueprintId, reception.directory().getFileName().toString());
            final byte[][] assembled = new byte[1][];
            final Throwable[] failure = new Throwable[1];

            ShardReceptionDriver.start(
                reception,
                headerBytes,
                digest,
                ShardRetryPolicy.of(2, 0L, 1000L),
                new ShardReceptionDriver.Channel() {

                    @Override
                    public void request(int shardIndex, ShardReceptionDriver.Reply reply) {
                        try {
                            byte[] frame = library.readShardFrame(blueprintId, shardIndex, viewer);
                            if (frame == null) {
                                reply.failure(new IOException("no library shard " + shardIndex));
                            } else {
                                reply.frame(frame);
                            }
                        } catch (IOException unreadable) {
                            reply.failure(unreadable);
                        }
                    }
                },
                new ShardReceptionDriver.Delay() {

                    @Override
                    public void schedule(long delayMillis, Runnable task) {
                        task.run();
                    }
                },
                new ShardReceptionDriver.Outcome() {

                    @Override
                    public void assembled(byte[] bytes) {
                        assembled[0] = bytes;
                    }

                    @Override
                    public void failed(Throwable cause) {
                        failure[0] = cause;
                    }
                }, null);

            assertNull("端到端不得失败：" + failure[0], failure[0]);
            assertNotNull("端到端必须组装出整份字节", assembled[0]);

            Blueprint decoded = QzbpCodec.read(
                new ByteArrayInputStream(assembled[0]), BlueprintDecodePolicy.permissive());
            assertEquals("解码尺寸必须与请求一致", 32L, decoded.getHeader().getSizeX());
            assertEquals("32³ = 8 cell", 8L, decoded.getCellCount());
            assertFalse("交付完成后暂存必须清空", Files.exists(reception.directory()));
        } finally {
            registry.restore();
        }
    }

    /** 驱动作业到回执（或 tick 上限用尽）。终态后管理器在同一 tick 内清空 activeJob，故无需补 tick。 */
    private static void drive(ServerBlueprintCaptureManager manager, Recorder recorder, int limit) {
        for (int ticks = 0; ticks < limit && recorder.calls == 0; ticks++) {
            driveTick(manager, tick(TickEvent.Phase.START));
        }
    }

    /** 统计片存储仍持有或待清理的归属目录，避免只检查旧文件前缀而漏报泄漏。 */
    private static int shardTempFiles(EntityPlayerMP player) {
        java.io.File directory = player.worldObj.getSaveHandler().getWorldDirectory();
        String[] names = new java.io.File(directory, ".qz-architect-temporary").list();
        return names == null ? 0 : names.length;
    }

    /**
     * 组装整份 QZBP：走<b>库的按 id 取片</b>（下载的服务端一侧），而不是直接读 {@code Result} 里的片存储
     * ——完成回执只带元数据，走库同时覆盖「入库 + 按 id 寻址」这条链。
     */
    private static byte[] assemble(
        EntityPlayerMP player, ServerBlueprintCaptureManager manager, byte[] headerBytes) throws Exception {
        assertNotNull("成功结果必须带 header", headerBytes);
        BlueprintEntry stored = manager.storedEntry();
        assertNotNull("成功结果必须入库", stored);
        Path worldDirectory = player.worldObj.getSaveHandler().getWorldDirectory().toPath();
        BlueprintLibrary library = ServerBlueprintLibrary.libraryFor(worldDirectory);
        BlueprintAccess.Viewer viewer =
            new BlueprintAccess.Viewer(player.getUniqueID().toString(), false, false);
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        joined.write(headerBytes, 0, headerBytes.length);
        for (int shard = 0; shard < stored.shardCount(); shard++) {
            byte[] frame = library.readShardFrame(stored.id(), shard, viewer);
            assertNotNull("第 " + shard + " 片必须可读", frame);
            joined.write(ShardHeader.payloadOf(frame));
        }
        return joined.toByteArray();
    }

    /** 用接口代理造区块提供者：只有 {@code chunkExists} 有语义，其余方法返回类型默认值。 */
    private static IChunkProvider chunkProvider(final Set<Long> missing) {
        return (IChunkProvider) Proxy.newProxyInstance(
            IChunkProvider.class.getClassLoader(),
            new Class<?>[] { IChunkProvider.class },
            (proxy, method, args) -> {
                if ("chunkExists".equals(method.getName())) {
                    return Boolean.valueOf(!missing.contains(key((Integer) args[0], (Integer) args[1])));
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

    /**
     * <b>供给读数的推送节流必须「首次立即推、之后按秒推」</b>（第 79 路 M7 的防线）。
     *
     * <p>独立审查实测：把首次推送改成「先等一个间隔」，全仓 661 例零反应——而真实后果是短作业
     * （一秒内跑完的捕获）<b>一帧都收不到</b>，HUD 的供给读数整段不出现。这正是本通道存在的理由：
     * 生成新地形可能长到分钟级，没有屏上读数玩家只能以为卡死。</p>
     *
     * <p>驱动方式：走真实的 {@code submit} 建作业，然后直接喂时刻给
     * {@code pushSupplyProgress(now, sink)}——节流完全由时间决定，靠 sleep 在仓内无法稳定复现。</p>
     */
    @Test
    public void supplyProgressPushesImmediatelyThenThrottlesToOnePerInterval() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();
            EntityPlayerMP owner = validPlayer();
            manager.submit(owner, request(32), () -> false, new Recorder());

            List<SupplyProgress> pushed = new ArrayList<SupplyProgress>();
            // 记下实参而不只是帧数：读数必须发给<b>作业所有者</b>，发给别人等于把别人的捕获读数画到
            // 他身上（第 80 路 M21 实测：只断言 pushed.size() 时，把所有者换成 null 也全绿）
            List<Object> receivers = new ArrayList<Object>();
            ServerBlueprintCaptureManager.SupplySink sink = (target, progress) -> {
                receivers.add(target);
                pushed.add(progress);
            };

            long t0 = 1_000_000L;
            manager.pushSupplyProgress(t0, sink);
            assertEquals("首次推送必须立即发生（短作业只活得过一两个 tick）", 1, pushed.size());
            // 用 assertTrue 而不是 assertSame：断言失败时 JUnit 会 String.valueOf(expected)，
            // 而 MC 空壳的 toString() 会经 Entity.worldObj 触发 NPE，把真正的失败原因顶掉
            // （第 81 路 F81-7 实测：失败消息被 NPE 替换，诊断价值归零）
            assertTrue("读数必须发给本次作业的所有者", owner == receivers.get(0));

            manager.pushSupplyProgress(t0 + 100L, sink);
            assertEquals("间隔内不得重推（每 tick 一帧是白烧带宽）", 1, pushed.size());

            manager.pushSupplyProgress(t0 + 999L, sink);
            assertEquals("不足一秒仍然不推", 1, pushed.size());

            manager.pushSupplyProgress(t0 + 1000L, sink);
            assertEquals("满一秒必须再推一帧", 2, pushed.size());
            assertTrue("后续帧同样只发给所有者", owner == receivers.get(1));
        } finally {
            registry.restore();
        }
    }

    /** 推送出去的读数必须是<b>真实作业的读数</b>，而不是一份空壳：空白帧等于屏上没读数。 */
    @Test
    public void pushedSupplyProgressCarriesTheRealJobReadouts() throws Exception {
        CaptureRegistry registry = new CaptureRegistry();
        try {
            registry.publish();
            ServerBlueprintCaptureManager manager = ServerBlueprintCaptureManager.getInstance();
            manager.submit(validPlayer(), request(32), () -> false, new Recorder());

            // 刻意不先喂 onServerTick：那一步会用真实时钟推一帧并把 lastSupplyPushMillis 设成
            // 真实时刻，随后再喂一个小得多的假时刻就会被节流掉（首版用例正是这么写的，实测得 0 帧）。
            // 读数内容与「有没有推进过」无关——total 在作业构造期就由选区算出来了。
            List<SupplyProgress> pushed = new ArrayList<SupplyProgress>();
            manager.pushSupplyProgress(1_000_000L, (owner, progress) -> pushed.add(progress));

            assertEquals(1, pushed.size());
            SupplyProgress progress = pushed.get(0);
            assertEquals("读数必须对上本次作业的请求 id", 7L, progress.getRequestId());
            assertEquals("32³ 选区覆盖 4 个区块列", 4L, progress.getTotal());
            assertEquals("读数四类之和必须自洽",
                progress.getTotal(),
                progress.getReady() + progress.getLoading() + progress.getWaiting());
        } finally {
            registry.restore();
        }
    }

    private static Object playerField(ServerBlueprintCaptureManager manager, String name) throws Exception {
        Field field = field(ServerBlueprintCaptureManager.class, name);
        return UNSAFE.getObject(manager, UNSAFE.objectFieldOffset(field));
    }

    private static Request request() {
        return request(16);
    }

    private static Request request(int size) {
        return bounds(0, 0, 0, size - 1, size - 1, size - 1);
    }

    private static Request bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return new Request(
            7L,
            0,
            minX,
            minY,
            minZ,
            maxX,
            maxY,
            maxZ,
            "qz_architect:platform_wiring_test",
            "platform-wiring-test",
            0L,
            0L,
            0L);
    }

    private static TickEvent.ServerTickEvent tick() {
        return tick(TickEvent.Phase.START);
    }

    private static TickEvent.ServerTickEvent tick(TickEvent.Phase phase) {
        return new TickEvent.ServerTickEvent(phase);
    }

    private static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xffffffffL);
    }

    private static <T> T shell(Class<T> type) {
        try {
            return type.cast(UNSAFE.allocateInstance(type));
        } catch (InstantiationException failure) {
            throw new AssertionError("无法分配 MC 空壳：" + type.getName(), failure);
        }
    }

    private static void setField(Object target, Class<?> owner, String name, Object value) {
        try {
            Field field = field(owner, name);
            long offset = UNSAFE.objectFieldOffset(field);
            if (field.getType() == int.class) {
                UNSAFE.putInt(target, offset, ((Integer) value).intValue());
            } else if (field.getType() == boolean.class) {
                UNSAFE.putBoolean(target, offset, ((Boolean) value).booleanValue());
            } else {
                UNSAFE.putObject(target, offset, value);
            }
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("无法注入字段 " + owner.getSimpleName() + "." + name, failure);
        }
    }

    /** 注入静态字段：运行态快照是 {@code static volatile}，实例字段偏移不适用。 */
    private static void setStaticInt(Class<?> owner, String name, int value) {
        try {
            Field field = field(owner, name);
            Object base = UNSAFE.staticFieldBase(field);
            long offset = UNSAFE.staticFieldOffset(field);
            UNSAFE.putInt(base, offset, value);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("无法注入静态字段 " + owner.getSimpleName() + "." + name, failure);
        }
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Class<?> type = owner;
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException missing) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(owner.getName() + "." + name);
    }

    private static Unsafe unsafe() {
        try {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (Unsafe) field.get(null);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("本用例需要 sun.misc.Unsafe 分配 MC 空壳", failure);
        }
    }

    private static final class Recorder implements Completion {

        private Result result;
        private int calls;

        @Override
        public void complete(Result result) {
            this.result = result;
            calls++;
        }
    }
}
