package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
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
import club.heiqi.qz_architect.blueprint.placement.PlacementCancelPolicy;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Cancel;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Request;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Result;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.integration.minecraft.RollbackNoticeStore;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CancelRejected;
import club.heiqi.qz_architect.server.ServerBlueprintPlacementManager.CancelRejection;
import club.heiqi.qz_architect.server.ServerBlueprintPlacementManager.Completion;
import cpw.mods.fml.common.gameevent.PlayerEvent;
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
 * <b>放置受理级接线的仓内防线</b>——覆盖 {@code ServerBlueprintPlacementManager.submit} 的受理/拒绝语义。
 *
 * <p><b>为什么必须有它</b>：受理级此前在仓内<b>零覆盖</b>——回执（含拒绝码）全部在 {@code submit} 内部直连
 * 网络层，纯 JVM 里既没有通道也没有接缝，于是「作用域不符 / 队忙 / 超限 / 区块未加载 / 账本建不出来」
 * 这五条判据怎么改都不会有用例反应，而真实后果是「不该开工的请求被受理了」或「该拒绝的没拒绝」。
 * 捕获侧早就有同形的 {@code CapturePlatformWiringTest}，本类补上放置侧那一半。</p>
 *
 * <p><b>边界（如实声明）</b>：① 空壳世界一律空气、无 TE，因此不校验真实方块语义；② 纯 JVM 无方块注册表，
 * 生产状态解析器解不出目标状态 ⇒ 受理成功后的作业只会以 {@code PLACEMENT_FAILED} 收口，成功路径的终态码
 * 由 {@code PlacementJobTest}（注入解析端口）覆盖；③ 覆盖取消的「受理生效」与「id 不符不动作业」两条分支，**不覆盖**「越过写入边界后的取消拒绝」
 * （纯 JVM 走不到写入边界）与停机路径（后者由 {@code PlacementJobTest} 覆盖）；④ 空壳按本仓既有做法<b>每个
 * 接线用例自带一套</b>（{@code CapturePlatformWiringTest} 同款），不与作业级用例共享夹具。</p>
 */
public class PlacementPlatformWiringTest {

    private static final Unsafe U = unsafe();

    /** 每个用例开始前记下静态通道的原值（哑通道注入后必须还原，第 48 路审查 O4）。 */
    @Before
    public void captureChannel() throws Exception {
        channelBefore = channelField().get(null);
    }

    /** 每个用例结束都还原静态通道并释放在途作业与账本，避免状态串场。 */
    @After
    public void releaseActiveJob() throws Exception {
        channelField().set(null, channelBefore);
        manager().onServerStopping();
    }

    /**
     * 作用域不符必须在<b>建作业之前</b>拒绝：同步回执，且不留下占用的作业。
     *
     * <p>删掉 {@code submit} 里那次作用域预检后，本条会看到回执为 0 次或 {@code activeJob} 非空。</p>
     */
    @Test
    public void rejectsOutOfScopeRequestBeforeCreatingJob() throws Exception {
        ShellWorld world = world(0, temporaryDirectory());
        ShellPlayer player = player(server("tester"), world, "tester", 1);   // 请求维度 0、玩家维度 1
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Recorder recorder = new Recorder();

        manager().submit(player, request(0, false, qzbp()), recorder);

        assertEquals("拒绝必须同步回执", 1, recorder.calls);
        assertEquals("维度不符", Status.WORLD_CHANGED, recorder.result.getStatus());
        assertNull("被拒绝的请求不得留下在途作业", readField(manager(), "activeJob"));
    }

    /**
     * 队忙：一个在途作业期间必须拒绝第二条请求，且第一条真的被受理（不是「谁都没开工」）。
     *
     * <p>删掉队忙判据后，第二条会覆盖 {@code activeJob}——在途事务被顶掉，第一条的回滚依据再没人管。</p>
     */
    @Test
    public void rejectsBusyWhileAJobIsInFlight() throws Exception {
        installChannel();
        ShellWorld world = world(0, temporaryDirectory());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);

        Recorder first = new Recorder();
        manager().submit(player, request(0, true, qzbp()), first);
        assertNotNull("第一条请求必须真的被受理", readField(manager(), "activeJob"));
        assertEquals("受理本身不产生终态", 0, first.calls);

        Recorder second = new Recorder();
        manager().submit(player, request(0, true, qzbp()), second);

        assertEquals("队忙必须当场拒绝", 1, second.calls);
        assertEquals(Status.BUSY, second.result.getStatus());
    }

    /** 超过该玩家生效上限的载荷必须拒绝，且不得先建作业。 */
    @Test
    public void rejectsOversizedRequestBeforeCreatingJob() throws Exception {
        ShellWorld world = world(0, temporaryDirectory());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 16);
        Recorder recorder = new Recorder();

        manager().submit(player, request(0, true, qzbp()), recorder);

        assertEquals("超过生效上限必须拒绝", Status.BLUEPRINT_TOO_LARGE, recorder.result.getStatus());
        assertNull("被拒绝的请求不得留下在途作业", readField(manager(), "activeJob"));
    }

    /**
     * 解不开的载荷必须被拒绝，不得吞成空蓝图、更不得开工（服务器信任边界）。
     *
     * <p>实测口径：四个垃圾字节走的是解码器的通用失败路径 ⇒ {@code BLUEPRINT_INVALID}；
     * {@code MALFORMED_BLUEPRINT} 留给「头部能读、结构层判定畸形」的载荷（如 TE 载荷越界）。</p>
     */
    @Test
    public void rejectsUndecodablePayload() throws Exception {
        ShellWorld world = world(0, temporaryDirectory());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Recorder recorder = new Recorder();

        manager().submit(player, request(0, true, new byte[] { 1, 2, 3, 4 }), recorder);

        assertEquals("解不开的载荷必须被拒绝", Status.BLUEPRINT_INVALID, recorder.result.getStatus());
        assertNull("被拒绝的请求不得留下在途作业", readField(manager(), "activeJob"));
    }

    /** 区块没确认就不得开工：拒绝码必须是 CHUNK_UNLOADED。 */
    @Test
    public void rejectsWhenChunksAreNotLoaded() throws Exception {
        ShellWorld world = world(0, temporaryDirectory(), false);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Recorder recorder = new Recorder();

        manager().submit(player, request(0, true, qzbp()), recorder);

        assertEquals("区块没确认不得开工", Status.CHUNK_UNLOADED, recorder.result.getStatus());
        assertNull("被拒绝的请求不得留下在途作业", readField(manager(), "activeJob"));
    }

    /**
     * 回滚账本建不出来必须拒绝，并单独成码——此前它会被报成「蓝图无效」，玩家会反复缩小蓝图重试。
     *
     * <p>做法：把「世界目录」给成一个普通文件 ⇒ {@code qz_architect/} 建不出来 ⇒ 受理点必须拦下。</p>
     */
    @Test
    public void rejectsWhenTheRollbackLedgerCannotBeCreated() throws Exception {
        File notADirectory = File.createTempFile("placement-wiring", ".not-a-directory");
        ShellWorld world = world(0, notADirectory);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Recorder recorder = new Recorder();

        manager().submit(player, request(0, true, qzbp()), recorder);

        assertEquals("没有回滚依据就必须拒绝，且单独成码", Status.SERVER_STORAGE_UNAVAILABLE,
            recorder.result.getStatus());
        assertNull("被拒绝的请求不得留下在途作业", readField(manager(), "activeJob"));
    }

    /**
     * 受理后的终态必须经<b>调用方给的端口</b>回来，并且作业被释放。
     *
     * <p>本条钉的是「受理 → tick → 终态 → 端口 → 释放」这条接线：把 {@code submit} 里的端口绑定写错
     * （退回直连网络层、或忘了把它交给作业），本条会看到 0 次回执或作业不释放。终态码在纯 JVM 里只能是
     * {@code PLACEMENT_FAILED}（生产解析器要方块注册表，见类 javadoc 边界②），成功路径的终态码由
     * {@code PlacementJobTest} 覆盖。</p>
     */
    @Test
    public void acceptedRequestReportsItsTerminalThroughThePort() throws Exception {
        installChannel();
        ShellWorld world = world(0, temporaryDirectory());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Recorder recorder = new Recorder();

        manager().submit(player, request(0, true, qzbp()), recorder);
        assertNotNull("受理必须建起真实作业", readField(manager(), "activeJob"));

        for (int tick = 0; tick < 64 && recorder.calls == 0; tick++) {
            manager().onServerTick(tick());
        }

        assertEquals("终态必须恰好回报一次", 1, recorder.calls);
        assertEquals(Status.PLACEMENT_FAILED, recorder.result.getStatus());
        assertNull("终态后必须释放作业与账本", readField(manager(), "activeJob"));
    }

    /**
     * <b>回报端口抛异常不得改变作业终态，也不得让同一次作业重复回报。</b>
     *
     * <p>钉的是收口顺序（先落定终态、再回报）：把 {@code complete()} 里的回报提到 {@code stage = DONE}
     * 之前，端口异常会逃进 {@code step()} 的兜底、被当成失败再走一遍收口 ⇒ 本例会看到多次回报或异常穿出
     * tick 循环。真实后果是「玩家回执通道抖动，服务端把已收口的作业当成失败重做」。</p>
     */
    @Test
    public void throwingCompletionPortDoesNotResurrectTheJob() throws Exception {
        installChannel();
        ShellWorld world = world(0, temporaryDirectory());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        ThrowingRecorder recorder = new ThrowingRecorder();

        manager().submit(player, request(0, true, qzbp()), recorder);
        for (int tick = 0; tick < 64 && recorder.calls == 0; tick++) {
            manager().onServerTick(tick());
        }
        for (int tick = 0; tick < 8; tick++) {
            manager().onServerTick(tick());
        }

        assertEquals("终态只能回报一次", 1, recorder.calls);
        assertNull("回报端口抛异常不得把作业留在服务端", readField(manager(), "activeJob"));
    }

    /**
     * <b>受理过的取消必须在迁移点生效，并以 CANCELLED 经回报端口收口。</b>
     *
     * <p>控制域此前在仓内零覆盖：把 {@code cancel} 的受理分支写坏（例如恒走「已写入」拒绝），
     * 或让作业忽略 {@code cancelRequested}，本条都会看到作业照原样跑完（终态不是 CANCELLED）。</p>
     */
    @Test
    public void acceptedCancelEndsTheJobAsCancelledThroughThePort() throws Exception {
        installChannel();
        ShellWorld world = world(0, temporaryDirectory());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Recorder recorder = new Recorder();

        manager().submit(player, request(0, true, qzbp()), recorder);
        RejectionRecorder rejections = new RejectionRecorder();
        manager().cancel(player, new Cancel(11L), rejections);

        for (int tick = 0; tick < 64 && recorder.calls == 0; tick++) {
            manager().onServerTick(tick());
        }

        assertEquals("受理成功的取消不得发拒绝回执", 0, rejections.calls);
        assertEquals("取消必须收口成一次终态", 1, recorder.calls);
        assertEquals("受理过的取消必须以 CANCELLED 收口", Status.CANCELLED, recorder.result.getStatus());
        assertNull("取消后必须释放作业", readField(manager(), "activeJob"));
    }

    /**
     * <b>id 不符的取消不得动到在途作业</b>：作业必须照原样收口（不是 CANCELLED）。
     *
     * <p>删掉 {@code cancel} 里的 id 判据后，任何一条取消都会命中在途作业 ⇒ 本条会看到 CANCELLED。</p>
     */
    @Test
    public void mismatchedCancelIdDoesNotCancelTheRunningJob() throws Exception {
        installChannel();
        ShellWorld world = world(0, temporaryDirectory());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Recorder recorder = new Recorder();

        manager().submit(player, request(0, true, qzbp()), recorder);
        manager().cancel(player, new Cancel(12L), new RejectionRecorder());   // 请求 id 是 11L

        for (int tick = 0; tick < 64 && recorder.calls == 0; tick++) {
            manager().onServerTick(tick());
        }

        assertEquals("id 不符的取消不得改变作业结论", Status.PLACEMENT_FAILED, recorder.result.getStatus());
    }

    /**
     * <b>留痕投递失败不得把留痕弄丢</b>：{@code drainFor} 一取即从盘上删除，投递再失败就是永久静默。
     *
     * <p>做法：往世界目录写一条留痕，用「网络处理器为 null」的空壳玩家触发投递异常（真实路径上是断线 /
     * 发包失败），调真实登录入口 {@code onPlayerLoggedIn}。修复前异常直接穿出 FML 事件处理器，且该条留痕
     * 已被取走、玩家永远收不到；修复后单条失败只记 WARN 并写回，下次登录再试。</p>
     */
    @Test
    public void undeliverableRollbackNoticeIsKeptForTheNextLogin() throws Exception {
        File dir = temporaryDirectory();
        ShellWorld world = world(0, dir);
        ShellServer server = server("tester");
        ShellPlayer player = player(server, world, "tester", 0);
        server.overrideWorld = world;
        RollbackNoticeStore.append(dir,
            new RollbackNotice("tester", 0, 0, 64, 0, 1, 65, 1, 8L, false, 1L));
        RollbackNoticeStore.append(dir,
            new RollbackNotice("tester", 0, 2, 64, 2, 3, 65, 3, 4L, true, 2L));

        manager().onPlayerLoggedIn(new PlayerEvent.PlayerLoggedInEvent(player));

        // 两条都要写回：只把 try/catch 套在循环外的话，第一条失败会让第二条一起丢
        List<RollbackNotice> kept = RollbackNoticeStore.read(dir);
        assertEquals("投递失败必须把每条留痕都写回，不能静默丢掉", 2, kept.size());
        // 内容必须原样保留（只断条数会放过「写回了一条空/串味的留痕」）
        boolean sawIncomplete = false;
        boolean sawComplete = false;
        for (RollbackNotice notice : kept) {
            assertEquals("留痕必须仍记在发起玩家名下", "tester", notice.getPlayerName());
            if (notice.isIncomplete()) {
                sawIncomplete = true;
                assertEquals("不完整那条的作用域不能被改写", 2, notice.getMinX());
            } else {
                sawComplete = true;
                assertEquals("完整那条的作用域不能被改写", 0, notice.getMinX());
            }
        }
        assertTrue("两条留痕的完整性标记必须各自保留", sawIncomplete && sawComplete);
    }

    /**
     * <b>受理回执失败不得把请求变成「假拒绝」</b>（第 48 路审查 I1）。
     *
     * <p>做法：清掉静态通道（模拟通道未就绪）后提交一条合法请求。修复前 {@code sendAccepted} 的异常会被
     * submit 的兜底捕获成 {@code BLUEPRINT_INVALID}——玩家看到「蓝图无效」的假拒绝，而作业其实已经在队列里
     * 跑，随后还会再收到一条终态回执（审查实测 reports=[BLUEPRINT_INVALID, PLACEMENT_FAILED]、activeJob 非空）。
     * 修复后受理回执失败只记 ERROR，请求结论不变：没有拒绝回执、作业照常在队列里。</p>
     */
    @Test
    public void acceptanceFrameFailureDoesNotFakeARejection() throws Exception {
        removeChannel();
        ShellWorld world = world(0, temporaryDirectory());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Recorder recorder = new Recorder();

        manager().submit(player, request(0, true, qzbp()), recorder);

        assertEquals("受理回执失败不得产生拒绝回执", 0, recorder.calls);
        assertNotNull("作业必须照常受理（否则玩家等不到任何东西）", readField(manager(), "activeJob"));
    }

    /**
     * <b>没有在途作业时的取消必须报「无作业」</b>（第 48 路审查 I3：原因码此前零覆盖）。
     *
     * <p>把 {@code REASON_NO_JOB} 换成别的码后本条失败——真实后果是客户端按错误原因提示玩家。</p>
     */
    @Test
    public void cancelWithoutAJobReportsNoJobReason() throws Exception {
        ShellWorld world = world(0, temporaryDirectory());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        RejectionRecorder rejections = new RejectionRecorder();

        manager().cancel(player, new Cancel(11L), rejections);

        assertEquals("无在途作业必须当场拒绝", 1, rejections.calls);
        assertEquals("原因码必须是「无作业」", PlacementCancelPolicy.REASON_NO_JOB,
            rejections.rejected.getReason());
    }

    /**
     * <b>id 不符的取消必须报「id 不符」而不是「无作业」</b>——两者对玩家的下一步动作完全不同。
     */
    @Test
    public void mismatchedCancelIdReportsIdMismatchReason() throws Exception {
        installChannel();
        ShellWorld world = world(0, temporaryDirectory());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        manager().submit(player, request(0, true, qzbp()), new Recorder());
        RejectionRecorder rejections = new RejectionRecorder();

        manager().cancel(player, new Cancel(12L), rejections);   // 请求 id 是 11L

        assertEquals("id 不符必须当场拒绝", 1, rejections.calls);
        assertEquals("原因码必须是「id 不符」", PlacementCancelPolicy.REASON_ID_MISMATCH,
            rejections.rejected.getReason());
    }

    /**
     * <b>非发起者不得取消别人的在途作业</b>（第 49 路审查 I-3：既有越权缺陷）。
     *
     * <p>做法：房主 tester 受理一条请求，另一个玩家 bob 用同一个 requestId 发取消。修复前 bob 的取消会被
     * 受理（审查探针实测 rejectionCalls=0、终态 CANCELLED）；修复后 bob 拿到「无作业」拒绝，而房主的作业
     * 照原样收口（不是 CANCELLED）。</p>
     */
    @Test
    public void foreignPlayerCannotCancelSomeoneElsesJob() throws Exception {
        installChannel();
        ShellWorld world = world(0, temporaryDirectory());
        ShellServer server = server("tester");
        ShellPlayer owner = player(server, world, "tester", 0);
        ShellPlayer intruder = player(server, world, "bob", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(owner, 1 << 20);
        Recorder ownerReports = new Recorder();
        manager().submit(owner, request(0, true, qzbp()), ownerReports);
        RejectionRecorder rejections = new RejectionRecorder();

        manager().cancel(intruder, new Cancel(11L), rejections);

        assertEquals("非发起者的取消必须被拒绝", 1, rejections.calls);
        assertEquals("对外口径就是「没有在途作业」（不泄露别人有作业）",
            PlacementCancelPolicy.REASON_NO_JOB, rejections.rejected.getReason());

        for (int tick = 0; tick < 64 && ownerReports.calls == 0; tick++) {
            manager().onServerTick(tick());
        }
        assertEquals("房主的作业必须照原样收口，不能被越权取消", Status.PLACEMENT_FAILED,
            ownerReports.result.getStatus());
    }

    // ------------------------------------------------------------------ 装配

    private static ServerBlueprintPlacementManager manager() {
        return ServerBlueprintPlacementManager.getInstance();
    }

    private static File temporaryDirectory() throws Exception {
        return Files.createTempDirectory("placement-wiring").toFile();
    }

    private static Request request(int dimension, boolean force, byte[] qzbp) {
        return new Request(11L, dimension, 0, 64, 0, force, PlacementMode.STRICT,
            OrthogonalTransform.identity(), null, qzbp);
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

    private static Field channelField() throws Exception {
        Field channel = BlueprintPlacementNetwork.class.getDeclaredField("channel");
        channel.setAccessible(true);
        return channel;
    }

    /**
     * 注入一个哑网络通道：受理成功后 {@code sendAccepted} 会走生产发送路径，而纯 JVM 里没有通道。
     * 真发送在 {@code sendSafely} 的 catch 里被吞成一行 WARN。**用完必须还原**——它是进程级静态字段，
     * 不还原会让后面的用例（例如「通道未就绪」的假拒绝用例）读到别的用例留下的通道。
     */
    private static void installChannel() throws Exception {
        channelField().set(null, U.allocateInstance(Class.forName("club.heiqi.uilib.net.api.NetChannel")));
    }

    /** 模拟「通道未就绪」（未注册）：{@code requireRegistered()} 会抛。 */
    private static void removeChannel() throws Exception {
        channelField().set(null, null);
    }

    private static Object readField(Object target, String name) throws Exception {
        return field(target.getClass(), name).get(target);
    }

    private static TickEvent.ServerTickEvent tick() {
        return new TickEvent.ServerTickEvent(TickEvent.Phase.START);
    }

    /** 控制域拒绝回执的记录器（原因码可断言）。 */
    private static final class RejectionRecorder implements CancelRejection {

        private CancelRejected rejected;
        private int calls;

        @Override
        public void rejected(CancelRejected rejected) {
            this.rejected = rejected;
            this.calls++;
        }
    }

    /** 记录之后抛异常的回报端口：验证「端口异常不得改变作业终态」。 */
    private static final class ThrowingRecorder implements Completion {

        private int calls;

        @Override
        public void complete(Result result) {
            calls++;
            throw new IllegalStateException("回执通道抖了一下");
        }
    }

    /** 终态记录器（见 {@link Completion}）。 */
    private static final class Recorder implements Completion {

        private Result result;
        private int calls;

        @Override
        public void complete(Result result) {
            this.result = result;
            this.calls++;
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
