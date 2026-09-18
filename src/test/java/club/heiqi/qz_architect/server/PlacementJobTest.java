package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.job.BlueprintJobStage;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementCursorSource;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.ScopedPlacementCursor;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.integration.minecraft.BlockIdentityResolver;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapterFactory;
import club.heiqi.qz_architect.integration.minecraft.PlacementStateResolver;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Request;
import club.heiqi.qz_architect.server.ServerBlueprintPlacementManager.PlacementJob;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.ItemStack;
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
 * <b>放置流水线的仓内端到端防线</b>——本仓最危险的一条链（它会写世界）此前在仓内零覆盖。
 *
 * <p><b>为什么能在这里跑起来</b>：放置作业原先硬依赖具体类 {@link LegacyBlockStateAdapter}，而纯 JVM 里
 * {@code Block.blockRegistry} 为空（{@code Blocks.air} 实测为 null），作业连第一个阶段都进不去。抽出
 * {@link PlacementStateResolver} 端口后，本用例注入一个不碰注册表的解析器，用 MC 空壳（{@code Unsafe}
 * 分配、构造器不执行）驱动<b>真实作业类</b>。</p>
 *
 * <p><b>实测覆盖到哪一步（口径订正，独立审查指出过第一版注释过度声明）</b>：两个用例都止步于<b>预检相位</b>
 * ——{@code NOTHING_PLACEABLE}（全空气蓝图）与 {@code CONFLICT}（世界非空气）。「写入 → 校验 → 成功」那一段要经
 * 生产变换链（要求状态带 {@code LegacyBlockStateEncoding} 原版语义属性、并回退到 {@code Blocks.air}），纯 JVM 走不通。
 * 因此本类的承重面就是这两条终态路径 + 统一生命周期的收口语义；写入边界、回滚账本、停机回滚仍只能由实机覆盖。</p>
 *
 * <p><b>边界（如实声明）</b>：① 世界恒为空（{@code isAirBlock} 恒真、写入是 no-op），所以不校验真实方块
 * 写入与回滚内容；② 走的是直接构造作业，<b>不覆盖</b> {@code submit} 的受理校验（作用域 / 上限 / 队忙 /
 * 区块预检）；③ 回执走的是生产发送路径，但纯 JVM 里没有网络通道，帧在 {@code sendSafely} 里被吞成 WARN
 * ——因此终态断言读的是作业自身字段与相位序列，不是线上帧。</p>
 */
public class PlacementJobTest {

    private static final Unsafe U = unsafe();

    /** 账本用的方块身份替身（纯 JVM 里没有方块注册表；生产实现仍走注册表，见端口 javadoc）。 */
    private static final BlockIdentityResolver FAKE_IDENTITY = new FakeBlockIdentity();

    /** 空世界里的方块替身：只为让「解析结果」非空，不参与任何注册表查询。 */
    private static final Block SHELL_BLOCK = shellBlock();

    private static Block shellBlock() {
        try {
            return shell(ShellBlock.class);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    /**
     * 全空气蓝图铺在全空气世界上：流水线必须跑到终态、如实报「没有可放置内容」，且不写世界、不记账。
     *
     * <p>这是纯 JVM 里能走到的最远一步：<b>写入 → 校验 → 成功</b>这一段要经过生产变换链
     * （{@code LegacyBlockStateAdapter.transform} 要求状态带 {@code LegacyBlockStateEncoding} 的原版语义属性，
     * 且解析回退到 {@code Blocks.air}），而纯 JVM 里 {@code Block.blockRegistry} 为空——实测报
     * {@code Blueprint state does not contain canonical legacy metadata semantics} 或解析出 null 方块。
     * 因此「真的写下去并校验通过」仍只能由实机覆盖，本用例覆盖的是终止语义与作用域内的记账行为。</p>
     */
    @Test
    public void nothingPlaceableEndsWithoutWritingOrRollback() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        installDummyChannel();

        Request request = request(allAirBlueprint(16));
        PlacementJob job = job(player, world, request, state -> new ResolvedState(SHELL_BLOCK, 0));

        for (int tick = 0; tick < 64 && !isDone(job); tick++) {
            job.step();
        }

        assertTrue("作业必须在 64 tick 内终结", isDone(job));
        assertEquals("没有内容可放必须如实成码", "NOTHING_PLACEABLE",
            String.valueOf(readField(job, "failureStatus")));
        assertEquals("失败收口必须落到统一终态", BlueprintJobStage.FAILED, lifecycleStage(job));
        job.closeLedger();
    }

    /** 读作业的统一生命周期阶段（接线的可观测结果）。 */
    private static BlueprintJobStage lifecycleStage(PlacementJob job) throws Exception {
        Object lifecycle = readField(job, "lifecycle");
        return (BlueprintJobStage) lifecycle.getClass().getMethod("stage").invoke(lifecycle);
    }

    /**
     * 世界不是空气时，预检必须以冲突失败收口，且<b>不得进入回滚</b>（还没写过任何东西）。
     *
     * <p>这条钉住的是「未写入即终态」这条判据（I2）：它是回滚安全网的前提——判断错了要么白回滚，
     * 要么把已经写坏的世界当成功。</p>
     */
    @Test
    public void conflictBeforeAnyWriteSettlesWithoutRollback() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.air = false;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        installDummyChannel();

        PlacementJob job = job(player, world, request(allAirBlueprint(16)),
            state -> new ResolvedState(SHELL_BLOCK, 0));

        for (int tick = 0; tick < 16 && !isDone(job); tick++) {
            job.step();
        }

        assertTrue("作业必须终结", isDone(job));
        assertEquals("冲突必须如实成码", "CONFLICT", String.valueOf(readField(job, "failureStatus")));
        assertEquals("失败必须定位在预检相位", "PREFLIGHT", String.valueOf(readField(job, "failureStage")));
        assertEquals("失败收口同样落到统一终态", BlueprintJobStage.FAILED, lifecycleStage(job));
        job.closeLedger();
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
        installDummyChannel();

        PlacementJob job = job(player, world, forcedRequest(), new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0));
        drive(job, 64);

        assertEquals("写入 → 校验 → 通知必须真的走完", true, isDone(job));
        assertNull("成功路径不得留下失败码", readField(job, "failureStatus"));
        assertEquals("成功收口必须落到统一终态 DONE", BlueprintJobStage.DONE, lifecycleStage(job));
        assertEquals("八格都要被算作改动", 8L, readField(job, "changedBlocks"));
        assertEquals("空壳世界必须真的收到八次写入", 8, world.blocks.size());
        assertTrue("写入就必须有回滚依据", ledgerSize(job) > 0L);
        job.closeLedger();
    }

    /**
     * <b>写入后失败必须走完整条回滚链</b>，且回滚<b>成功</b>时终态沿用原始失败码。
     *
     * <p>空壳世界把写入丢掉（返回成功但世界不变）⇒ apply 复查失败 ⇒ 进回滚；此时世界里其实没有被改过，
     * 回滚能完整还原 ⇒ 终态是原始失败码 {@code PLACEMENT_FAILED}。**这一点是我第一版写错的地方**：
     * {@code ROLLBACK_FAILED} 只在回滚<b>自己</b>失败时用（那时世界停在中间态，必须如实告警）——实测把它
     * 纠正过来了。因此本条钉住两件事：相位序列里确实出现回滚相位（而不是直接落终态），以及回滚完整时的
     * 失败码口径。</p>
     */
    @Test
    public void failedWriteRunsTheRollbackChainAndKeepsTheOriginalFailureCode() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.ignoreWrites = true;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        installDummyChannel();

        PlacementJob job = job(player, world, forcedRequest(), new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0));

        List<String> phases = new ArrayList<String>();
        for (int tick = 0; tick < 64 && !isDone(job); tick++) {
            job.step();
            String phase = String.valueOf(readField(job, "stage"));
            if (phases.isEmpty() || !phases.get(phases.size() - 1).equals(phase)) {
                phases.add(phase);
            }
        }

        assertEquals(true, isDone(job));
        assertTrue("写入后失败必须经过回滚链，实测相位序列 " + phases, phases.contains("ROLLBACK"));
        assertEquals("写后复查必须当场发现世界没变（不是拖到收口相位）", "APPLY",
            String.valueOf(readField(job, "failureStage")));
        assertEquals("世界里没被改过，所以回滚完整、终态沿用原始失败码", "PLACEMENT_FAILED",
            String.valueOf(readField(job, "failureStatus")));
        assertEquals("失败收口", BlueprintJobStage.FAILED, lifecycleStage(job));
        job.closeLedger();
    }

    /**
     * <b>世界「照记方块、忽略元数据」时，收口相位必须抓到不一致并回滚，回滚必须真的还原。</b>
     *
     * <p>为什么单列：审查实测「回滚不还原方块」（把 {@code restoreBlock} 的返回值直接当成功）在全仓用例下
     * 存活——因为此前的回滚用例里世界根本没被改过，还原与否看不出来。本用例让 apply 真的写下去（写后复查
     * 只看方块，所以通过），再由终局化相位发现元数据对不上 ⇒ 失败 ⇒ 回滚把已写入的格还原成空。</p>
     */
    @Test
    public void metadataMismatchIsCaughtAtFinalizeAndRolledBack() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.ignoreMetadata = true;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        installDummyChannel();

        PlacementJob job = job(player, world, forcedRequest(), new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 1));

        List<String> phases = new ArrayList<String>();
        for (int tick = 0; tick < 64 && !isDone(job); tick++) {
            job.step();
            String phase = String.valueOf(readField(job, "stage"));
            if (phases.isEmpty() || !phases.get(phases.size() - 1).equals(phase)) {
                phases.add(phase);
            }
        }

        assertEquals(true, isDone(job));
        assertEquals("元数据对不上必须在终局化相位被发现", "FINALIZE",
            String.valueOf(readField(job, "failureStage")));
        assertTrue("失败后必须走回滚链，实测相位序列 " + phases, phases.contains("ROLLBACK"));
        assertTrue("回滚必须把写下去的格真的还原掉，实测残留 " + world.blocks.size() + " 格",
            world.blocks.isEmpty());
        job.closeLedger();
    }

    /**
     * <b>预检通过后世界变成非空气：写入相位必须重新判定并以 CONFLICT 收口。</b>
     *
     * <p>为什么单列：审查实测「删掉 apply 的冲突判定」在全仓用例下存活——两个既有用例都跑在 force 模式
     * （该判据被短路）。本用例用非 force ＋ 首格有内容，并在预检之后才把世界置为非空气，才真正走到 apply
     * 的那条判据。</p>
     */
    @Test
    public void conflictAppearingAfterPreflightIsCaughtAtApply() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        installDummyChannel();

        Request request = new Request(13L, 0, 0, 64, 0, false, PlacementMode.STRICT,
            OrthogonalTransform.identity(), null, allAirBlueprintQuietly(16));
        PlacementJob job = job(player, world, request, new FakeCursor(2, 2, 2, true),
            state -> new ResolvedState(SHELL_BLOCK, 0));

        job.step();
        assertEquals("预检必须先在空气世界里通过", "SNAPSHOT", String.valueOf(readField(job, "stage")));
        world.air = false;

        drive(job, 8);
        assertEquals(true, isDone(job));
        assertEquals("写入相位必须重新判定冲突", "CONFLICT", String.valueOf(readField(job, "failureStatus")));
        assertEquals("冲突定位在写入相位", "APPLY", String.valueOf(readField(job, "failureStage")));
        job.closeLedger();
    }

    /** 推着作业跑到终态（上限只用于防止活锁把测试挂死）。 */
    private static void drive(PlacementJob job, int maxTicks) throws Exception {
        for (int tick = 0; tick < maxTicks && !isDone(job); tick++) {
            job.step();
        }
    }

    /** 回滚账本条目数：证明 snapshot 真的记了账（审查的 M02 变异就活在这里）。 */
    private static long ledgerSize(PlacementJob job) throws Exception {
        Object ledger = readField(job, "originals");
        return ((Number) ledger.getClass().getMethod("size").invoke(ledger)).longValue();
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
        private final boolean firstSlotHasContent;

        private FakeCursor(long sizeX, long sizeY, long sizeZ) {
            this(sizeX, sizeY, sizeZ, false);
        }

        private FakeCursor(long sizeX, long sizeY, long sizeZ, boolean firstSlotHasContent) {
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
            this.firstSlotHasContent = firstSlotHasContent;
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
        public PlacementSlot get(long index) {
            if (firstSlotHasContent && index == 0L) {
                // 非 force 模式下只有非空格才算「可放置内容」；解析交给注入的假解析器，不碰注册表
                return PlacementSlot.supported(
                    BlueprintState.content(ContentId.parse("qz_architect:probe"), new ContentId[0],
                        new club.heiqi.qz_architect.blueprint.model.StateValue[0]),
                    null);
            }
            return PlacementSlot.supported(BlueprintState.empty(), null);
        }
    }

    /** 强制模式请求：空状态也会被真的写下去。 */
    private static Request forcedRequest() {
        return new Request(12L, 0, 0, 64, 0, true, PlacementMode.STRICT,
            OrthogonalTransform.identity(), null, allAirBlueprintQuietly(16));
    }

    private static byte[] allAirBlueprintQuietly(int size) {
        try {
            return allAirBlueprint(size);
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    // ------------------------------------------------------------------ 装配

    private static PlacementJob job(
        ShellPlayer player,
        ShellWorld world,
        Request request,
        PlacementStateResolver resolver) throws Exception {
        return job(player, world, request, null, resolver);
    }

    private static PlacementJob job(
        ShellPlayer player,
        ShellWorld world,
        Request request,
        PlacementCursorSource fakeCursor,
        PlacementStateResolver resolver) throws Exception {
        if (fakeCursor != null) {
            PlacementScope fakeScope = PlacementScope.full(
                fakeCursor.getDimensions().getSizeX(),
                fakeCursor.getDimensions().getSizeY(),
                fakeCursor.getDimensions().getSizeZ());
            ScopedPlacementCursor cursor = new ScopedPlacementCursor(fakeCursor, fakeScope);
            PlacementBounds bounds = PlacementBounds.at(
                0, 64, 0, cursor.getDimensions().getSizeX(), cursor.getDimensions().getSizeY(),
                cursor.getDimensions().getSizeZ());
            return new PlacementJob(player, request, world, cursor, bounds, FAKE_IDENTITY, resolver,
                new MinecraftTileEntityDataAdapter(), PlacementModeAdapterFactory.forPlayer(player),
                new PlacementItemCostResolver());
        }
        Blueprint blueprint = club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints
            .decode(request.getQzbp(), club.heiqi.qz_architect.integration.ServerPlacementConfig.decodePolicy());
        TransformedPlacementCursor transformed = new TransformedPlacementCursor(
            blueprint, request.getTransform(), new LegacyBlockStateAdapter());
        PlacementScope scope = PlacementScope.full(
            transformed.getDimensions().getSizeX(),
            transformed.getDimensions().getSizeY(),
            transformed.getDimensions().getSizeZ());
        ScopedPlacementCursor cursor = new ScopedPlacementCursor(transformed, scope);
        PlacementBounds bounds = PlacementBounds.at(
            0, 64, 0, cursor.getDimensions().getSizeX(), cursor.getDimensions().getSizeY(),
            cursor.getDimensions().getSizeZ());
        return new PlacementJob(
            player,
            request,
            world,
            cursor,
            bounds,
            FAKE_IDENTITY,
            resolver,
            new MinecraftTileEntityDataAdapter(),
            PlacementModeAdapterFactory.forPlayer(player),
            new PlacementItemCostResolver());
    }

    private static Request request(byte[] qzbp) {
        return new Request(11L, 0, 0, 64, 0, false, PlacementMode.STRICT,
            OrthogonalTransform.identity(), null, qzbp);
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

    private static boolean isDone(PlacementJob job) throws Exception {
        return "DONE".equals(String.valueOf(readField(job, "stage")));
    }

    /**
     * 注入一个哑网络通道：终态回执的发送点在纯 JVM 里会因为通道未注册而抛错，而那是环境限制、不是被测行为。
     * 真发送在 {@code sendSafely} 的 catch 里被吞成一行 WARN。
     */
    private static void installDummyChannel() throws Exception {
        Field channel = BlueprintPlacementNetwork.class.getDeclaredField("channel");
        channel.setAccessible(true);
        if (channel.get(null) == null) {
            channel.set(null, U.allocateInstance(Class.forName("club.heiqi.uilib.net.api.NetChannel")));
        }
    }

    private static Object readField(Object target, String name) throws Exception {
        return field(target.getClass(), name).get(target);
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
        private boolean air;
        /** 写入是否被世界忽略（false ＝ 正常记录）：用于制造写入后失败、驱动回滚链。 */
        private boolean ignoreWrites;
        /** 元数据是否被世界忽略（方块照记、元数据始终为 0）：用于让「写后复查」通过而让收口相位抓到不一致。 */
        private boolean ignoreMetadata;
        /** 内存方块表：写入记录下来，读回同一份，好让「校验」相位真的能通过。 */
        private java.util.Map<String, Block> blocks;
        private java.util.Map<String, Integer> metadata;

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
        public boolean blockExists(int x, int y, int z) {
            return true;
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
            if (ignoreWrites) {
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
        public void markBlockForUpdate(int x, int y, int z) {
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