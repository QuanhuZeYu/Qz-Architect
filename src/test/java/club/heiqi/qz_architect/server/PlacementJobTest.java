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
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.BlockIdentityResolver;
import club.heiqi.qz_architect.integration.minecraft.CostSeamTestBridge;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.Escrow;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.InventoryVerdict;
import club.heiqi.qz_architect.integration.minecraft.RollbackNoticeStore;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapterFactory;
import club.heiqi.qz_architect.integration.minecraft.PlacementStateResolver;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ExpectedActual;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.FirstFailure;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProgressStage;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWait;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.ProjectionJob;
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
 * <b>放置流水线的仓内端到端防线</b>——本仓最危险的一条链（它会写世界）此前在仓内零覆盖。
 *
 * <p><b>为什么能在这里跑起来</b>：放置作业原先硬依赖具体类 {@link LegacyBlockStateAdapter}，而纯 JVM 里
 * {@code Block.blockRegistry} 为空（{@code Blocks.air} 实测为 null），作业连第一个阶段都进不去。抽出
 * {@link PlacementStateResolver} 端口后，本用例注入一个不碰注册表的解析器，用 MC 空壳（{@code Unsafe}
 * 分配、构造器不执行）驱动<b>真实作业类</b>。</p>
 *
 * <p><b>实测覆盖到哪一步（口径随能力订正过一次，以实测为准）</b>：第一版只有预检相位的两条终态路径；
 * 记账端口（{@link BlockIdentityResolver}）与游标端口（{@link PlacementCursorSource}）落地后，本类已能推着真实作业
 * 走完「预检 → 快照 → 写入 → 终局化 → 校验 → 通知 → 成功」，以及三条失败路径（写后冲突、终局化元数据不符、
 * 校验相位抓到世界又被改动）与整条回滚链（含回滚不完整、账本读失败）。<b>仍不由本类覆盖</b>：真实方块注册表 /
 * TE 语义（用 {@code FakeBlockIdentity} 与合成方块顶上）、{@code submit} 的受理校验、以及真实世界的持久化行为。</p>
 *
 * <p><b>边界（如实声明）</b>：① 世界是空壳（{@code isAirBlock} 默认恒真、写入可按开关丢弃，用来制造「写失败」），
 * 所以不校验真实方块写入与回滚内容；② 走的是直接构造作业，<b>不覆盖</b> {@code submit} 的受理校验
 * （作用域 / 上限 / 队忙 / 区块预检）；③ 终态断言读的是作业的终态回报端口（{@link ProjectionSettled}）——那正是生产侧接
 * 网络层的同一个端口，因此「作业报了什么终态」被真实覆盖，「这一帧怎么编码上线」不在本类覆盖面内。</p>
 */
public class PlacementJobTest {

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
     * 「回滚前的失败码」{@code failureStatus}，{@code ROLLBACK_FAILED} 这条分支怎么改都没反应。
     * 端口化之后，这里读到的就是生产路径上真实回报的那一份 {@link Result}。</p>
     */
    private final Recorder recorder = new Recorder();
    /** 作业用的计价器；用例可换成「每个方块都有物品形态」的版本（纯 JVM 里生产版对一切都是免费）。 */
    private PlacementItemCostResolver jobCostResolver = new PlacementItemCostResolver();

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
        Projection target = blueprintProjection(allAirBlueprint(16));
        BuildJob job = job(player, world, target, state -> new ResolvedState(SHELL_BLOCK, 0));

        for (int tick = 0; tick < 64 && !isDone(job); tick++) {
            job.step();
        }

        assertTrue("作业必须在 64 tick 内终结", isDone(job));
        assertEquals("没有内容可放必须如实成码", "NOTHING_PLACEABLE",
            String.valueOf(readField(job, "failureStatus")));
        assertEquals("失败收口必须落到统一终态", BlueprintJobStage.FAILED, lifecycleStage(job));
        // 用例名与 javadoc 声称「不写世界、不记账」，这里补上对应断言（第 47 路审查 F6：此前叙事大于断言）
        assertEquals("没有可放置内容时不得写世界", 0, world.blocks.size());
        assertEquals("没有可放置内容时不得记账", 0L, ledgerSize(job));
        assertEquals("回报的终态码", Status.NOTHING_PLACEABLE, recorder.status);
        job.closeLedger();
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
            state -> new ResolvedState(SHELL_BLOCK, 0));

        job.step();

        // 判据取"总量被写回 + 已完成格数与执行器游标一致"，不取"done > 0"：
        // 相位切换时执行器会把游标归零（PREFLIGHT 走完进 SNAPSHOT 就是这种情况），
        // 那一刻写回本来就是 0——用 done > 0 断言会把"相位边界"误判成"没写回"
        assertEquals("进度必须写回投影：总量 = 作用域体积", 8L, target.getTotal());
        assertEquals("写回的已完成格数必须与执行器游标同一时刻一致",
            ((Long) readField(job, "positionIndex")).longValue(), target.getDone());
        job.closeLedger();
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
        RequiredItemStack escrowed = RequiredItemStack.of(item, 0, null);
        // 需求必须由真实聚合产生（八格各一份）：扣减现在按「APPLY 实际动手的格」结算，
        // 手动塞进 requiredItems 的假需求不会再被扣——测试必须走真实链路才说明问题。
        jobCostResolver = CostSeamTestBridge.resolverWithItem(item);

        BuildJob job = job(player, world, projection, new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0), adapter);
        drive(job, 64);

        assertEquals("必须成功收口", Status.SUCCESS, recorder.status);
        assertEquals("填充只托管一次材料", 1, adapter.escrowCalls);
        assertEquals("托管必须带上作业自己聚合出的需求清单（八格各一份）",
            8L, adapter.escrowed.getTotalCount());
        assertTrue("收口必须把容器扣光", projection.getBuffer().isEmpty());
        assertEquals("材料清单必须留下来（玩家重登后要看需要什么）",
            1, projection.getManifest().size());
        assertEquals("清单里的需求量必须与需求一致",
            8L, projection.getManifest().needOf(MaterialIdentities.keyOf(escrowed)));
        jobCostResolver = new PlacementItemCostResolver();
        job.closeLedger();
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
            state -> new ResolvedState(SHELL_BLOCK, 0), adapter);
        drive(job, 64);

        MaterialRequirements required = (MaterialRequirements) readField(job, "requiredItems");
        assertEquals("八格里有两格已经建好：只该为其余六格计费", 6L, required.getTotalCount());
        jobCostResolver = new PlacementItemCostResolver();
        job.closeLedger();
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
            state -> new ResolvedState(SHELL_BLOCK, 0), adapter);
        drive(job, 64);

        assertEquals("世界已达成蓝图：这是一次无事可做的成功，不是 NOTHING_PLACEABLE",
            Status.SUCCESS, recorder.status);
        assertEquals("零写入：预置的那格必须原样留着", 1, world.blocks.size());
        job.closeLedger();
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
        MaterialKey heldKey = MaterialIdentities.keyOf(held);
        // 真实聚合出八份同身份需求，而替身每身份最多只记 3 份进容器 —— 收口预检必然失败
        jobCostResolver = CostSeamTestBridge.resolverWithItem(item);
        adapter.bufferCap = 3L;
        Projection projection = forcedProjection();

        BuildJob job = job(player, world, projection, new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0), adapter);
        drive(job, 64);

        assertEquals("容器不足必须以失败收口", Status.PLACEMENT_FAILED, recorder.status);
        assertEquals("预检失败时连已经备齐的也不能被扣（半扣的账对不上任何东西）",
            3L, projection.getBuffer().amountOf(heldKey));
        jobCostResolver = new PlacementItemCostResolver();
        job.closeLedger();
    }

    /**
     * <b>托管成功但容器落盘失败时，材料必须原样退回</b>。
     *
     * <p>材料在这两步之间已经离开玩家背包。落盘失败若不撤销，崩服或断电后重启按磁盘重建会得到
     * "材料既不在容器、也不在背包"的结果——玩家凭空损失。变异实测：把撤销那一行删掉，
     * 本条会看到容器里留着一份没落盘的材料。</p>
     *
     * <p>清单仍然要留下：它表达"这份投影需要什么"，与这次能不能搬动无关（缺料时玩家正是靠它
     * 在面板上看到还差多少）。</p>
     */
    @Test
    public void escrowPersistFailureUndoesTheTransferAndFailsTheFill() {
        Projection projection = forcedProjection();
        MaterialRequirements required = new MaterialRequirements();
        RequiredItemStack escrowed = RequiredItemStack.of(
            new Item().setUnlocalizedName("test:escrow"), 0, null);
        required.add(escrowed);
        RecordingModeAdapter adapter = new RecordingModeAdapter();

        // 玩家参数传 null：替身不碰物品栏（真实搬运由 PlacementInventoryLogicTest 覆盖）
        Status failed = ServerProjectionRegistry.escrowAndPersist(
            projection,
            required,
            (escrowPlayer, escrowRequired, escrowBuffer) ->
                adapter.escrowMaterials(escrowPlayer, escrowRequired, escrowBuffer),
            null,
            new PersistSink() {

                @Override
                public boolean persist(Projection ignored) {
                    return false;
                }
            });

        assertEquals(Status.SERVER_STORAGE_UNAVAILABLE, failed);
        assertEquals("托管必须真的发生过（否则撤销断言恒真）", 1, adapter.escrowCalls);
        assertTrue("材料必须原样退回", projection.getBuffer().isEmpty());
        assertEquals("清单必须留下", 1, projection.getManifest().size());

        // 对照：落盘成功时容器必须保留——否则"退回"这条断言可能只是因为托管压根没写进去
        Status accepted = ServerProjectionRegistry.escrowAndPersist(
            projection,
            required,
            (escrowPlayer, escrowRequired, escrowBuffer) ->
                adapter.escrowMaterials(escrowPlayer, escrowRequired, escrowBuffer),
            null,
            new PersistSink() {

                @Override
                public boolean persist(Projection ignored) {
                    return true;
                }
            });

        assertNull("落盘成功必须放行", accepted);
        assertEquals("落盘成功时材料留在容器里",
            1L, projection.getBuffer().amountOf(MaterialIdentities.keyOf(escrowed)));
    }

    /**
     * <b>失败路径不得消耗容器材料</b>：扣减点必须留在「终局化 + 校验都通过之后」，
     * 而托管发生在写入之前——失败时材料留在容器里等玩家补齐后重填（玩家不能从容器取物）。
     *
     * <p>做法同 {@code failedWriteRunsTheRollbackChain...}：写入被世界丢掉 ⇒ 写后复查失败 ⇒ 回滚链。
     * 把扣减提前到 APPLY/FINALIZE（或让回滚路径也扣）后，本条会看到容器被扣空。</p>
     */
    @Test
    public void failedPlacementKeepsTheEscrowedMaterialInTheContainer() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.ignoreWrites = true;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        Projection projection = forcedProjection();
        RequiredItemStack escrowed = RequiredItemStack.of(
            new Item().setUnlocalizedName("test:escrow"), 0, null);

        BuildJob job = job(player, world, projection, new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0), adapter);
        MaterialRequirements required = (MaterialRequirements) readField(job, "requiredItems");
        required.add(escrowed);
        drive(job, 64);

        assertEquals("失败必须如实成码", Status.PLACEMENT_FAILED, recorder.status);
        assertEquals("托管发生在写入之前，因此失败路径上它已经发生过一次", 1, adapter.escrowCalls);
        assertEquals("失败路径不得消耗容器材料",
            1L, projection.getBuffer().amountOf(MaterialIdentities.keyOf(escrowed)));
        job.closeLedger();
    }

    /**
     * <b>停机路径必须回滚、留痕并释放作业</b>——审查 46 记为缺口的「停机留痕」那一类。
     *
     * <p>做法：把已经写过 8 格的作业挂到单例的 {@code activeJob} 上（字段注入），再调真实停服入口
     * {@code onServerStopping()}：它逐行执行同步回滚 → {@code RollbackNoticeStore.append} → 释放账本与
     * {@code activeJob}。断言世界被还原、留痕真的落了盘（{@code incomplete=false}）、作业被释放。</p>
     */
    @Test
    public void serverStopRollsBackPersistsANoticeAndReleasesTheJob() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0));
        drive(job, 64);
        assertEquals("前置：作业必须真的写过世界", 8, world.blocks.size());

        ServerProjectionRegistry manager = ServerProjectionRegistry.getInstance();
        // 旧模型只有一个 activeJob 字段；投影模型是在途执行器的表（投影 id -> 执行器）。
        // 注入方式随之改为"往表里放一份"——jobs 是 final 字段，读引用后 put，不替换字段本身。
        Map<Long, ProjectionJob> jobs = jobsOf(manager);
        jobs.put(Long.valueOf(job.requestId()), job);
        try {
            manager.onServerStopping();
            // 断言必须在 try 内：finally 会清表，放在它之后就恒真了（第 50 路审查 O-1）
            assertTrue("停机后必须释放执行器", jobs.isEmpty());
        } finally {
            jobs.clear();
        }
        assertEquals("停机回滚必须把写入的格还原", 0, world.blocks.size());
        List<RollbackNotice> notices = RollbackNoticeStore.read(dir);
        assertEquals("停机路径必须留下一条留痕", 1, notices.size());
        assertEquals("回滚完整时留痕不得标记不完整", false, notices.get(0).isIncomplete());
        assertEquals("留痕必须记在发起玩家名下", "tester", notices.get(0).getPlayerName());
        job.closeLedger();
    }

    /**
     * <b>停机回滚抛出时的兜底留痕不得被吞成 null</b>（第 48 路审查 I2：该分支此前零覆盖——
     * 把 {@code incompleteRollbackNotice()} 换成 {@code null} 后全仓用例零反应）。
     *
     * <p>做法：造一个已经写过 8 格的作业（停机回滚的典型前置），直接调兜底方法本身。真实触发条件是
     * 「停机回滚抛出意料之外的运行时错误」，仓内无法自然构造（读取失败已被三处 try 兜住），因此这里
     * 驱动的是抽出来的那一步：它的产物必须是**标记为不完整**的留痕，而不是 null。</p>
     */
    @Test
    public void serverStopFallbackStillProducesAnIncompleteNotice() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0));
        drive(job, 64);
        assertEquals("前置：作业必须真的写过世界", 8, world.blocks.size());

        RollbackNotice notice = ServerProjectionRegistry.incompleteStopNotice(
            job, new IllegalStateException("停机回滚抛出"));

        assertNotNull("兜底分支必须仍然产出留痕，不能是 null", notice);
        assertEquals("兜底留痕必须如实标记回滚不完整", true, notice.isIncomplete());
        assertEquals("留痕必须记在发起玩家名下", "tester", notice.getPlayerName());
        assertEquals("留痕必须带上作用域坐标", 0, notice.getMinX());
        job.closeLedger();
    }

    /**
     * <b>兜底留痕必须真的接在停服入口上</b>（第 49 路审查 I-1：此前用例只直调静态方法，把
     * {@code onServerStopping} catch 里那次调用改成 {@code null} 后全仓 393 用例零失败）。
     *
     * <p>做法：造一个写过 8 格的作业挂到单例 {@code activeJob}，再把它的 {@code lifecycle} 字段注入为
     * {@code null}——停机回滚走到 {@code abandonForServerStop} 时会 NPE，正好落在 {@code onServerStopping}
     * 的兜底分支上（真实触发条件是「停机回滚抛出意料之外的运行时错误」，仓内无法自然构造）。断言留痕
     * 真的落了盘并标记为不完整。</p>
     */
    @Test
    public void serverStopFallbackIsWiredIntoTheStopEntryPoint() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0));
        drive(job, 64);
        assertEquals("前置：作业必须真的写过世界", 8, world.blocks.size());

        setField(job, BuildJob.class, "lifecycle", null);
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

        List<RollbackNotice> notices = RollbackNoticeStore.read(dir);
        assertEquals("兜底分支必须真的产出并落盘一条留痕", 1, notices.size());
        assertEquals("兜底留痕必须标记回滚不完整", true, notices.get(0).isIncomplete());
        job.closeLedger();
    }

    /** 读注册表的在途执行器表（final 字段，读引用后由调用方 put/clear）。 */
    @SuppressWarnings("unchecked")
    private static Map<Long, ProjectionJob> jobsOf(ServerProjectionRegistry manager) throws Exception {
        Field field = ServerProjectionRegistry.class.getDeclaredField("jobs");
        field.setAccessible(true);
        return (Map<Long, ProjectionJob>) field.get(manager);
    }

    /** 读作业的统一生命周期阶段（接线的可观测结果）。 */
    private static BlueprintJobStage lifecycleStage(BuildJob job) throws Exception {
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
        BuildJob job = job(player, world, blueprintProjection(allAirBlueprint(16)),
            state -> new ResolvedState(SHELL_BLOCK, 0));

        List<String> phases = new ArrayList<String>();
        for (int tick = 0; tick < 16 && !isDone(job); tick++) {
            job.step();
            String phase = String.valueOf(readField(job, "stage"));
            if (phases.isEmpty() || !phases.get(phases.size() - 1).equals(phase)) {
                phases.add(phase);
            }
        }

        assertTrue("作业必须终结", isDone(job));
        assertEquals("冲突必须如实成码", "CONFLICT", String.valueOf(readField(job, "failureStatus")));
        assertEquals("失败必须定位在预检相位", "PREFLIGHT", String.valueOf(readField(job, "failureStage")));
        assertEquals("失败收口同样落到统一终态", BlueprintJobStage.FAILED, lifecycleStage(job));
        // 用例 javadoc 声称「不得进入回滚」，这里补上对应断言（第 47 路审查 F6）
        assertFalse("未写入即终态，不得进入回滚链，实测相位序列 " + phases, phases.contains("ROLLBACK"));
        assertEquals("未写入时不得记账", 0L, ledgerSize(job));
        assertEquals("回报的终态码", Status.CONFLICT, recorder.status);
        // 现场两条支路都要能区分：这里 world.blocks 为空且 air=false——"读不出方块"与"是空气"必须分开报，
        // 把 unknown 改回 minecraft:air 这条就会红
        assertEquals(ResultDetail.Kind.FAILURE, recorder.detail.getKind());
        assertEquals("坐标必须指向冲突那一格", 0, recorder.detail.getX());
        assertEquals(64, recorder.detail.getY());
        assertEquals(0, recorder.detail.getZ());
        ExpectedActual conflictStates = recorder.detail.getFailure().getExpectedActual();
        assertNotNull("冲突现场必须采到", conflictStates);
        assertEquals("期望侧是蓝图要求的形态", "qz_architect:shell/0 te=none", conflictStates.getExpected());
        assertEquals("读不出方块时必须报 unknown，不得伪装成空气", "unknown", conflictStates.getActual());
        job.closeLedger();
    }

    /** 平台访问结束时把 deadline 置为到期，不靠睡眠或整体耗时上限判断是否逐格让出。 */
    @Test
    public void costlyBuildCellsYieldAndStillCommitWorldAndMaterials() throws Exception {
        runBuildWithExpiredCellBudget(false);
    }

    @Test
    public void costlyBuildRollbackCellsYieldAndStillRestoreEverything() throws Exception {
        runBuildWithExpiredCellBudget(true);
    }

    private void runBuildWithExpiredCellBudget(boolean failVerification) throws Exception {
        File dir = Files.createTempDirectory("placement-cell-budget").toFile();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        Projection projection = forcedProjection();
        RecordingModeAdapter adapter = new RecordingModeAdapter();
        jobCostResolver = CostSeamTestBridge.resolverWithItem(new Item().setUnlocalizedName("test:budgeted"));
        BuildJob job = job(player, world, projection, new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0), adapter);
        world.onBlockAccess = expireBudgetOnAccess(job);
        Set<Stage> yielded = java.util.EnumSet.noneOf(Stage.class);
        try {
            for (int tick = 0; tick < 128 && !isDone(job); tick++) {
                Stage entered = (Stage) readField(job, "stage");
                if (failVerification && entered == Stage.VERIFY) {
                    world.metadata.put("0,64,0", Integer.valueOf(1));
                }
                boolean reverse = entered == Stage.ROLLBACK || entered == Stage.ROLLBACK_FINALIZE;
                String index = entered == Stage.NOTIFY || entered.name().startsWith("ROLLBACK")
                    ? "originalIndex" : "positionIndex";
                long before = ((Number) readField(job, index)).longValue();
                long reportedBefore = job.progressReading(1L).getDone();
                job.step();
                if (readField(job, "stage") == entered) {
                    assertEquals("到期后只完成当前格：" + entered, before + (reverse ? -1L : 1L),
                        ((Number) readField(job, index)).longValue());
                    assertEquals("阶段处理量必须随真实工作前进，通知和反向回滚也不例外：" + entered,
                        reportedBefore + 1L, job.progressReading(1L).getDone());
                    assertEquals("读数属于当前真实阶段", entered.name(), job.progressReading(1L).getStage().name());
                    assertEquals("此夹具每阶段均处理完整作用域", 8L, job.progressReading(1L).getTotal());
                    if (job.progressReading(1L).getStage().isPreparing()) {
                        // 本批起 placed 恒为"未知"：执行器给不出真实成品数，扫描量不能冒充它
                        assertEquals("准备阶段不得把扫描量报成已放置",
                            RunCounters.UNKNOWN, job.progressReading(1L).getCounters().getPlaced());
                        assertTrue("准备阶段尚未写入世界", world.blocks.isEmpty());
                    }
                    yielded.add(entered);
                }
            }
            assertTrue("逐格让出仍必须收敛", isDone(job));
            for (Stage phase : new Stage[] { Stage.PREFLIGHT, Stage.SNAPSHOT, Stage.APPLY, Stage.FINALIZE }) {
                assertTrue("前向相位必须观测到格边界让出：" + phase, yielded.contains(phase));
            }
            for (Stage phase : failVerification
                ? new Stage[] { Stage.ROLLBACK, Stage.ROLLBACK_FINALIZE, Stage.ROLLBACK_VERIFY, Stage.ROLLBACK_NOTIFY }
                : new Stage[] { Stage.VERIFY, Stage.NOTIFY }) {
                assertTrue("收敛链必须观测到格边界让出：" + phase, yielded.contains(phase));
            }
            assertEquals(failVerification ? Status.PLACEMENT_FAILED : Status.SUCCESS, recorder.status);
            assertEquals("只结算一次", 1, recorder.calls);
            assertEquals("最终世界完整", failVerification ? 0 : 8, world.blocks.size());
            assertEquals("托管只发生一次", 1, adapter.escrowCalls);
            assertEquals("逐格让出不能漏算材料", 8L, adapter.escrowed.getTotalCount());
            long remaining = 0L;
            for (MaterialBuffer.Entry entry : projection.getBuffer().entries()) {
                remaining += entry.getAmount();
            }
            assertEquals("成功完整扣料；回滚材料完整留在容器", failVerification ? 8L : 0L, remaining);
        } finally {
            job.closeLedger();
        }
    }

    @Test
    public void supplyTimeCountsButAnExpiredBudgetStillAttemptsOneReadyCell() throws Exception {
        File dir = Files.createTempDirectory("placement-supply-budget").toFile();
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        UnloadingProvider provider = new UnloadingProvider();
        provider.missing = true;
        world.provider = provider.provider();
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0));
        provider.onLoad = expireBudgetOnAccess(job);
        try {
            job.step();
            assertEquals("PENDING 不推进游标", 0L, readField(job, "positionIndex"));
            assertSame("缺列必须显示等待区块",
                RunWait.CHUNKS, job.progressReading(1L).getWait());
            assertEquals("登记需求后不在同 tick 重复 advance", 0, provider.loadCalls);
            job.step();
            assertEquals("供给耗尽预算后仍允许一格最小进展", 1L, readField(job, "positionIndex"));
            assertEquals("本 tick 仅一次供给", 1, provider.loadCalls);
            assertSame("区块可用并开始工作后清除等待标记",
                RunWait.NONE, job.progressReading(1L).getWait());
            // 绕过配置下限只发生在测试侧：极小预算仍能逐格走完整条状态机。
            setField(job, BuildJob.class, "stageBudgetNanos", Long.valueOf(0L));
            drive(job, 128);
            assertTrue("极小预算不得活锁", isDone(job));
            assertEquals(Status.SUCCESS, recorder.status);
            assertEquals(8, world.blocks.size());
        } finally {
            job.closeLedger();
        }
    }

    /** 两套真实执行器夹具复用同一到期动作；只反射生产已有 deadline，不增加生产注入点。 */
    static Runnable expireBudgetOnAccess(ProjectionJob job) throws Exception {
        Object budget = readField(job, "workBudget");
        Field deadline = field(budget.getClass(), "deadline");
        return () -> {
            try {
                deadline.setLong(budget, System.nanoTime());
            } catch (IllegalAccessException failure) {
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
            state -> new ResolvedState(SHELL_BLOCK, 0));
        drive(job, 64);

        assertEquals("写入 → 校验 → 通知必须真的走完", true, isDone(job));
        assertNull("成功路径不得留下失败码", readField(job, "failureStatus"));
        assertEquals("成功必须恰好回报一次终态", 1, recorder.calls);
        assertEquals("回报的终态码必须是 SUCCESS", Status.SUCCESS, recorder.status);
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
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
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
        assertEquals("回报的终态码必须与回滚结论一致", Status.PLACEMENT_FAILED, recorder.status);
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
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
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
        Projection target = projection(13L, false, allAirBlueprintQuietly(16));
        BuildJob job = job(player, world, target, new FakeCursor(2, 2, 2, true),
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

    /**
     * <b>校验相位必须抓到「终局化之后世界又被改动」</b>（审查的 M11「校验全关」就活在这里）。
     *
     * <p>做法：推到 VERIFY 相位后清空空壳世界——终局化已经通过，只有校验相位能发现不一致。
     * 关掉校验后本用例会看到作业以成功收口，从而失败。</p>
     */
    @Test
    public void verifyCatchesWorldChangesMadeAfterFinalize() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0));
        for (int tick = 0; tick < 64 && !"VERIFY".equals(String.valueOf(readField(job, "stage"))); tick++) {
            job.step();
        }
        assertEquals("必须到达校验相位", "VERIFY", String.valueOf(readField(job, "stage")));

        world.blocks.clear();
        drive(job, 16);

        assertEquals(true, isDone(job));
        assertEquals("校验必须抓到世界被改动", "PLACEMENT_FAILED",
            String.valueOf(readField(job, "failureStatus")));
        assertEquals("失败必须定位在校验相位", "VERIFY", String.valueOf(readField(job, "failureStage")));
        assertEquals("回报的终态码", Status.PLACEMENT_FAILED, recorder.status);
        // 校验失败现在带得出完整根因：原始码 + 阶段 + 「哪一格」+ 现场（旧口径在这里只给"无定位"，
        // 玩家因此只能看到一个 PLACEMENT_FAILED，而那一格是要他自己去猜的）
        assertEquals("校验失败必须给出首失败载荷", ResultDetail.Kind.FAILURE, recorder.detail.getKind());
        FirstFailure root = recorder.detail.getFailure();
        assertEquals("原始码必须保留", Status.PLACEMENT_FAILED, root.getOriginalStatus());
        assertEquals("阶段必须是校验相位", ProgressStage.VERIFY, root.getStage());
        assertTrue("校验失败必须指向那一格", recorder.detail.isPositioned());
        assertEquals("坐标必须落到被改掉的那一格", 0, recorder.detail.getX());
        assertEquals(64, recorder.detail.getY());
        assertEquals(0, recorder.detail.getZ());
        ExpectedActual verifyStates = root.getExpectedActual();
        assertNotNull("校验失败的现场必须采到（期望是方块、实际是空气）", verifyStates);
        assertEquals("期望侧必须是蓝图要求的形态", "qz_architect:shell/0 te=none", verifyStates.getExpected());
        assertEquals("实际侧必须报出真空世界", "minecraft:air/0 te=none", verifyStates.getActual());
        job.closeLedger();
    }

    /**
     * <b>失败现场采集自己出错（Exception 面）时，根因一个字段都不能丢</b>。
     *
     * <p>现场摘要要读世界（可能触发区块加载、实体 NBT 反序列化），这条路径上的失败与"放置失败"是两回事：
     * 拿它当根因上报，会把真正的失败码换成一个诊断故障的栈——正是 2026-09-20 那次"原始失败全丢"的
     * 第二种形态。做法：让目标格被另一个方块占住（非 force 投影当场判 CONFLICT，这条判定本身不读实体），
     * 同时让世界的实体读取恒抛。</p>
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
    public void diagnosticAssertionErrorIsNotSwallowed() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.blocks.put("0,64,0", shellBlock());
        world.tileEntityReadFailure = new AssertionError("diagnostic assertion probe");
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, projection(13L, false, allAirBlueprintQuietly(16)),
            new FakeCursor(1, 1, 1, true), state -> new ResolvedState(SHELL_BLOCK, 0));

        assertThrows(AssertionError.class, () -> drive(job, 16));
        assertNull("放行时不得留下半置的相位", readField(job, "failureStage"));
        assertNull("放行时不得留下半置的首失败载荷", readField(job, "firstFailure"));
        job.closeLedger();
    }

    private void assertDiagnosticFailureKeepsTheRootCause(Throwable injected) throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.blocks.put("0,64,0", shellBlock());
        world.tileEntityReadFailure = injected;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, projection(13L, false, allAirBlueprintQuietly(16)),
            new FakeCursor(1, 1, 1, true), state -> new ResolvedState(SHELL_BLOCK, 0));
        drive(job, 16);

        assertEquals(true, isDone(job));
        assertEquals("根因必须是冲突，不能被诊断故障替换", Status.CONFLICT, recorder.status);
        assertEquals(ResultDetail.Kind.FAILURE, recorder.detail.getKind());
        FirstFailure root = recorder.detail.getFailure();
        assertEquals(Status.CONFLICT, root.getOriginalStatus());
        assertEquals(ProgressStage.PREFLIGHT, root.getStage());
        assertTrue("坐标必须照样带上", recorder.detail.isPositioned());
        assertEquals(0, recorder.detail.getX());
        assertEquals(64, recorder.detail.getY());
        assertEquals(0, recorder.detail.getZ());
        assertNull("现场采不到就必须是未采集，不得伪造", root.getExpectedActual());
        job.closeLedger();
    }

    /**
     * <b>世界停在中间态时必须以 ROLLBACK_FAILED 如实收口</b>，不得报成「回滚成功」的原失败码。
     *
     * <p>做法：写入被世界丢掉（{@code ignoreWrites}）⇒ 写后复查当场失败并进入回滚；同时让世界忽略
     * 「写空气」⇒ 回滚的还原动作返回「写了但世界没变」。<b>抓到它的是还原段自己</b>（{@code restoreBlock}
     * 写完复读方块、{@code restoreData} 末尾复读 metadata 与 TE，见 {@code RollbackLedger.Record.matchesExact}），
     * 回滚校验相位在这里只是一次冗余复查——「只有校验相位能发现」是我写第一版时想当然的口径。
     * 本用例钉的是<b>整条链的诚实收口</b>（终态码 + 世界确实停在写着 8 格的中间态）；只把校验相位关掉与否
     * 由下一条 {@code rollbackVerificationCatches...} 单独钉。</p>
     */
    @Test
    public void incompleteRollbackIsReportedAsRollbackFailed() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.ignoreMetadata = true;
        world.ignoreAirWrites = true;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 1));
        drive(job, 64);

        assertEquals(true, isDone(job));
        assertEquals("回滚没还原就必须恰好回报一次终态", 1, recorder.calls);
        assertEquals("回滚没还原就必须如实报 ROLLBACK_FAILED", Status.ROLLBACK_FAILED,
            recorder.status);
        assertEquals("世界仍留着写入的格", 8, world.blocks.size());

        // 终态码被回滚链改写成 ROLLBACK_FAILED，但「最初为什么失败」必须原样在载荷里
        assertEquals("终态载荷必须是首失败", ResultDetail.Kind.FAILURE, recorder.detail.getKind());
        FirstFailure root = recorder.detail.getFailure();
        assertEquals("回滚失败不得覆盖原始码", Status.PLACEMENT_FAILED, root.getOriginalStatus());
        assertEquals("原始失败阶段必须是终局化", ProgressStage.FINALIZE, root.getStage());
        assertTrue("首失败必须带坐标", recorder.detail.isPositioned());
        ExpectedActual states = root.getExpectedActual();
        assertNotNull("现场必须采到（期望写 metadata=1、实际被世界吞成 0）", states);
        assertEquals("期望侧必须是蓝图要求的形态", "qz_architect:shell/1 te=none", states.getExpected());
        assertEquals("实际侧必须是世界当前的样子", "qz_architect:shell/0 te=none", states.getActual());

        // 终态往返：可靠性由回执承载，编解码不得丢掉这些字段里的任何一个
        Receipt roundTripped = BlueprintPlacementProtocol.decodeReceipt(
            BlueprintPlacementProtocol.encodeReceipt(
                Receipt.settled(Operation.FILL, recorder.status, 1L, recorder.detail)));
        assertEquals(Status.ROLLBACK_FAILED, roundTripped.getStatus());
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
        job.closeLedger();
    }

    /**
     * <b>回滚校验相位必须抓到「还原之后世界又被改动」</b>（审查的 M26「回滚校验置假」的定点防线）。
     *
     * <p>为什么单列一条：{@code restoreBlock} / {@code restoreData} 自己都会复读世界，所以「还原失败」
     * 类缺陷在还原段就爆了（上一条用例）；校验相位真正独占的价值是<b>还原走完之后、收口之前的最后一次
     * 全量复查</b>——期间世界若被外部改动（别的玩家、别的模组、区块重载），只有它看得见。</p>
     *
     * <p>做法：写入被世界丢掉 ⇒ 回滚链在「世界本来就没被改过」的干净状态下推进到校验相位；此时恢复写入
     * 再往作用域里塞一格，随后驱动到终态。关掉校验相位后本用例会看到作业以原始失败码收口（实测过），
     * 因为其余相位都在校验相位之前就跑完了。</p>
     */
    @Test
    public void rollbackVerificationCatchesChangesMadeAfterRestore() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.ignoreWrites = true;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);

        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0));
        for (int tick = 0; tick < 64 && !"ROLLBACK_VERIFY".equals(String.valueOf(readField(job, "stage"))); tick++) {
            job.step();
        }
        assertEquals("必须到达回滚校验相位", "ROLLBACK_VERIFY", String.valueOf(readField(job, "stage")));

        // 还原已经走完（世界里本来就没被改过），此刻出现外部改动：只有校验相位能发现
        world.ignoreWrites = false;
        world.setBlock(0, 64, 0, SHELL_BLOCK);
        drive(job, 32);

        assertEquals(true, isDone(job));
        assertEquals("还原之后世界又变了，必须如实报回滚失败", Status.ROLLBACK_FAILED,
            recorder.status);
        job.closeLedger();
    }

    /**
     * <b>回滚期账本读取失败必须在批内处理，不得让回滚链退化成「每条记录一个 tick」</b>（P9 的定点防线）。
     *
     * <p>做法：进入回滚链后关掉账本，之后每次 {@code originals.get(...)} 都抛错（{@code PagedRecordStore}
     * 关掉后抛 {@code IllegalStateException}）。修复前该异常逃出相位方法、撞上 {@code step()} 的 catch →
     * {@code failWithDetail} 的回滚系早退，只置 {@code rollbackFailed} 就返回：游标虽前进一格，但相位方法的
     * 批次预算被彻底绕过。实测：8 条记录要 32 个 tick（4N）；本条用 <b>64 格作用域 + 32 tick 上限</b>
     * 把这条退化钉死——批内处理时整条回滚链在几个 tick 内走完，逐条退化的写法 64 tick 都到不了终态。</p>
     */
    @Test
    public void ledgerReadFailureDuringRollbackStillTerminatesTheJob() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.ignoreWrites = true;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(4, 4, 4),
            state -> new ResolvedState(SHELL_BLOCK, 0));
        for (int tick = 0; tick < 32 && !"ROLLBACK".equals(String.valueOf(readField(job, "stage"))); tick++) {
            job.step();
        }
        assertEquals("必须进入回滚链", "ROLLBACK", String.valueOf(readField(job, "stage")));
        assertEquals("账本是 64 格", 64L, ledgerSize(job));

        job.closeLedger();
        drive(job, 32);

        assertEquals("账本读失败不得把回滚链拖成每条记录一个 tick（也不能卡死）", true, isDone(job));
        assertEquals("读失败要如实报成回滚失败", Status.ROLLBACK_FAILED, recorder.status);
        assertEquals("终态必须只回报一次", 1, recorder.calls);
    }

    /**
     * <b>停机路径的账本读失败不得穿出停服流程</b>：必须变成「回滚不完整 + 如实留痕 + 失败收口」。
     *
     * <p>做法：作业推进到回滚链（写入已开始、账本已有记录），关掉账本后直接调停机回滚。修复前
     * {@code originals.get(...)} 在 try 外，关闭账本后的异常会直接抛给调用方——真实路径上那就是
     * 「停服失败」；修复后它与还原失败同等对待：留痕标记 {@code incomplete=true}，统一终态按失败收口。</p>
     */
    @Test
    public void serverStopRollbackTreatsLedgerReadFailureAsIncomplete() throws Exception {
        File dir = Files.createTempDirectory("placement-job-test").toFile();
        ShellServer server = server("tester");
        ShellWorld world = world(0, dir);
        world.ignoreWrites = true;
        ShellPlayer player = player(server, world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 2, 2),
            state -> new ResolvedState(SHELL_BLOCK, 0));
        for (int tick = 0; tick < 32 && !"ROLLBACK".equals(String.valueOf(readField(job, "stage"))); tick++) {
            job.step();
        }
        assertEquals("必须进入回滚链（写入已开始）", "ROLLBACK", String.valueOf(readField(job, "stage")));

        job.closeLedger();
        RollbackNotice notice = job.rollbackImmediatelyForServerStop();

        assertNotNull("停机回滚必须留下留痕", notice);
        assertEquals("账本读不回来时必须如实标记回滚不完整", true, notice.isIncomplete());
        assertEquals("不完整回滚按失败收口", BlueprintJobStage.FAILED, lifecycleStage(job));
        assertEquals("相位必须已落定", true, isDone(job));
    }

    /**
     * F1：还原链必须先等列可用——原版把已写过的列卸掉后，回滚不得跳过、不得推进游标。
     *
     * <p>修复前的实测（审查探针）：回滚直接对 {@code chunkExists} 为假的列调 {@code restoreBlock}
     * ⇒ 返回 false，游标照样前进，最后报 {@code ROLLBACK_FAILED}、世界留下 2 格改动、{@code loadChunk}
     * 调用 0 次。修复后：回滚在缺列处让出，供给层的<b>恢复侧</b>把列读回来，世界整份还原。</p>
     */
    @Test
    public void rollbackWaitsForUnloadedChunksInsteadOfSkippingThem() throws Exception {
        File dir = Files.createTempDirectory("placement-rollback-wait-").toFile();
        ShellWorld world = world(0, dir);
        UnloadingProvider provider = new UnloadingProvider();
        setField(world, ShellWorld.class, "provider", provider.provider());
        ShellPlayer player = player(server("tester"), world, "tester", 0);
        ServerBlueprintLimitRegistry.getInstance().acceptRequest(player, 1 << 20);
        BuildJob job = job(player, world, forcedProjection(), new FakeCursor(2, 1, 1),
            state -> new ResolvedState(SHELL_BLOCK, 0));
        for (int tick = 0; tick < 64 && !"FINALIZE".equals(String.valueOf(readField(job, "stage"))); tick++) {
            job.step();
        }
        assertEquals("两格必须已经写下去", 2, world.blocks.size());

        // 用真实失败入口模拟写入后的业务失败，再把列设为「已被原版卸掉」
        invoke(job, "fail", new Class<?>[] { Status.class, Throwable.class },
            new Object[] { Status.PLACEMENT_FAILED, null });
        provider.missing = true;

        drive(job, 32);

        assertEquals("回滚必须在有限 tick 内收口", true, isDone(job));
        assertEquals("列被卸掉不是回滚失败：世界必须整份还原", 0, world.blocks.size());
        assertEquals("恢复侧必须真的重新加载了这一列", true, provider.loadCalls > 0);
        assertEquals("终态应如实回报原始失败码，而不是回滚失败", Status.PLACEMENT_FAILED, recorder.status);
        job.closeLedger();
    }

    /**
     * F5：{@code chunksPerTick} 调大必须真的提高吞吐——缺列时按列预取，而不是每 tick 只提交一条需求。
     *
     * <p>修复前的实测：预算 1 与 8 的每 tick loadChunk 次数都是 {@code [0,1,1,1,1,1,1,1,1]}（共 8 次），
     * 配置旋钮在放置路径上无效。修复后：预算 8 时两 tick 内完成（每 tick 至多 8 次），预算 1 时仍是每 tick
     * 1 次；两者总调用都等于缺失列数，说明"提高吞吐"没有放大总调用上限。</p>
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
                    state -> new ResolvedState(SHELL_BLOCK, 0));

                int maxPerTick = 0;
                for (int tick = 0; tick < 64
                    && "PREFLIGHT".equals(String.valueOf(readField(job, "stage"))); tick++) {
                    int before = provider.loadCalls;
                    job.step();
                    maxPerTick = Math.max(maxPerTick, provider.loadCalls - before);
                }

                assertEquals("八列都要被真正加载（预算 1 与 8 的总量相同）", 8, provider.loadCalls);
                assertEquals("每 tick 发起的加载数不得超过配置值", true, maxPerTick <= budget);
                assertEquals("调大预算必须真的提高吞吐（每 tick 用满预算）", budget, maxPerTick);
                job.closeLedger();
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

        PlacementChunkGate gate = PlacementChunkGate.open(world,
            PlacementBounds.at(160, 64, 160, 1, 1, 1));
        assertFalse("缺列时不得直接放行", gate.ready(160, 160));
        gate.advance(false);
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
            job.step();
        }
    }

    /** 回滚账本条目数：证明 snapshot 真的记了账（审查的 M02 变异就活在这里）。 */
    private static long ledgerSize(BuildJob job) throws Exception {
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
     * 材料托管端口替身：与生产实现（{@code ServerProjectionRegistry.fill} 里的匿名端口）同形——
     * 先记清单，再让模式适配器把差额搬进容器。落盘不在这里做（纯 JVM 没有可用的世界存档语义）。
     */
    private static MaterialEscrow escrowPort(
        final ShellPlayer player, final PlacementModeAdapter modeAdapter) {
        return new MaterialEscrow() {

            @Override
            public Status escrow(Projection projection, MaterialRequirements required) {
                // 直接复用生产实现：清单登记、短缺判定与落盘撤销都在 escrowAndPersist 里，
                // 替身只提供一个"落盘恒成功"的入口
                return ServerProjectionRegistry.escrowAndPersist(
                    projection,
                    required,
                    (escrowPlayer, escrowRequired, escrowBuffer) ->
                        modeAdapter.escrowMaterials(escrowPlayer, escrowRequired, escrowBuffer),
                    player,
                    new PersistSink() {

                        @Override
                        public boolean persist(Projection ignored) {
                            return true;
                        }
                    });
            }
        };
    }

    /** 观测归属用的固定运行身份：attempt 必须为正、operation 必须是已知操作码。 */
    private static RunIdentity runIdentity(Projection projection) {
        return new RunIdentity(1, projection.getId(), Operation.FILL.getCode(), 1L);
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
            ScopedPlacementCursor cursor = new ScopedPlacementCursor(fakeCursor, fakeScope);
            PlacementBounds bounds = PlacementBounds.at(
                0, 64, 0, cursor.getDimensions().getSizeX(), cursor.getDimensions().getSizeY(),
                cursor.getDimensions().getSizeZ());
            // 运行身份只用于观测归属，纯 JVM 用例给一个固定值即可（attempt 必须为正、operation 必须是已知码）
            return new BuildJob(player, projection, world, cursor, bounds,
                runIdentity(projection), OBSERVATIONS, FAKE_IDENTITY, resolver,
                new MinecraftTileEntityDataAdapter(), modeAdapter,
                jobCostResolver, escrowPort(player, modeAdapter), recorder);
        }
        Blueprint blueprint = club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints
            .decode(projection.getQzbp(), club.heiqi.qz_architect.integration.ServerPlacementConfig.decodePolicy());
        TransformedPlacementCursor transformed = new TransformedPlacementCursor(
            blueprint, projection.getTransform(), new LegacyBlockStateAdapter());
        PlacementScope scope = PlacementScope.full(
            transformed.getDimensions().getSizeX(),
            transformed.getDimensions().getSizeY(),
            transformed.getDimensions().getSizeZ());
        ScopedPlacementCursor cursor = new ScopedPlacementCursor(transformed, scope);
        PlacementBounds bounds = PlacementBounds.at(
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
        return "DONE".equals(String.valueOf(readField(job, "stage")));
    }

    /**
     * 记录材料托管的模式适配器替身。
     *
     * <p>生产实现按 GameType 分创造 / 生存 / 冒险（{@code PlacementModeAdapterFactory}）；本替身做两件事：
     * 报告「托管充足」、记下 {@code escrowMaterials} 被调用的次数与需求清单，并<b>真的把材料记进容器</b>
     * ——收口是从容器扣的，容器空空如也时这条链会在提交点抛「does not cover」，
     * 那是替身造假而不是被测代码的问题。真实的物品栏搬运（{@code SurvivalModeAdapter.escrow}）由
     * {@code PlacementInventoryLogicTest} 覆盖。</p>
     */
    private static final class RecordingModeAdapter implements PlacementModeAdapter {

        private int escrowCalls;
        private MaterialRequirements escrowed;
        /** 每个身份最多记进容器的量（用于构造"收口时容器不足"的场景）。 */
        private long bufferCap = Long.MAX_VALUE;
        /** 故意不记进容器的身份（用于构造"多条需求里有一条缺货"的场景）。 */
        private MaterialKey skippedKey;

        @Override
        public boolean canEditAt(EntityPlayerMP player, WorldServer world, int x, int y, int z) {
            return true;
        }

        @Override
        public Escrow escrowMaterials(
            final EntityPlayerMP player,
            MaterialRequirements required,
            final MaterialBuffer buffer) {
            escrowCalls++;
            escrowed = required;
            final List<MaterialKey> keys = new ArrayList<MaterialKey>();
            final List<Long> amounts = new ArrayList<Long>();
            for (MaterialRequirements.Entry entry : required.entries()) {
                MaterialKey key = MaterialIdentities.keyOf(entry.getRequirement());
                if (skippedKey != null && skippedKey.equals(key)) {
                    continue;
                }
                long amount = Math.min(entry.getCount(), bufferCap);
                if (amount > 0L) {
                    buffer.deposit(key, amount);
                    keys.add(key);
                    amounts.add(Long.valueOf(amount));
                }
            }
            return new Escrow(InventoryVerdict.sufficient(), new Runnable() {

                @Override
                public void run() {
                    for (int index = keys.size() - 1; index >= 0; index--) {
                        buffer.withdraw(keys.get(index), amounts.get(index).longValue());
                    }
                }
            });
        }

        @Override
        public boolean restoreTileEntityData(Block block, int metadata, TileEntityData tileEntityData) {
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
        private long changedBlocks;
        private ResultDetail detail = ResultDetail.none();
        private int calls;

        @Override
        public void settled(Status status, long changedBlocks, ResultDetail detail) {
            this.status = status;
            this.changedBlocks = changedBlocks;
            this.detail = detail;
            this.calls++;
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
        /** 是否忽略「写空气」（回滚的还原动作）：用于制造「回滚跑了但世界没还原」。 */
        private boolean ignoreAirWrites;
        /** 内存方块表：写入记录下来，读回同一份，好让「校验」相位真的能通过。 */
        private java.util.Map<String, Block> blocks;
        private java.util.Map<String, Integer> metadata;
        private Runnable onBlockAccess;
        /** 读实体要抛的异常；null 表示正常返回 null（诊断故障面：Exception 与 Error 都要能压）。 */
        private Throwable tileEntityReadFailure;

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
            if (tileEntityReadFailure instanceof Error) {
                // 失败现场摘要要读世界（可能触发区块加载 / 实体反序列化），这条路径上的失败与"放置失败"
                // 是两回事；让它可以失败，才能证明诊断故障不会替换掉根因。Error 面单独构造：
                // 反序列化嵌套 NBT 会抛 StackOverflowError，而它不是 Exception
                throw (Error) tileEntityReadFailure;
            }
            if (tileEntityReadFailure != null) {
                throw (RuntimeException) tileEntityReadFailure;
            }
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
        public void markBlockForUpdate(int x, int y, int z) {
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