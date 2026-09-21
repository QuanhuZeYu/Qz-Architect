package club.heiqi.qz_architect.server;

import java.io.File;
import java.io.IOException;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.job.BlueprintJobStage;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.blueprint.placement.ScopedPlacementCursor;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.integration.minecraft.BlockIdentityResolver;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementStateResolver;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.network.BlueprintPlacementNetwork;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Operation;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunCounters;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWait;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProgressStage;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunPhase;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.ProjectionJob;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.ProjectionSettled;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.Settlement;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.world.WorldServer;

/**
 * 移动执行器：把这份投影<b>连同它已经建造出来的块</b>一起搬到新位置（蓝图 §1.2）。
 *
 * <p><b>谁算"它建造出来的块"</b>：与移除同一套判据——服务端不追踪已放置的块（用户裁定），
 * 因此按匹配式遍历：源格当前状态与蓝图期望一致即视为这份投影建的。代价同样已由用户裁定接受
 *（玩家手放的、恰好与蓝图相同的方块也会被一起搬走）。</p>
 *
 * <p><b>相位</b>：</p>
 * <ol>
 * <li>{@code CHECK}：逐格预检——源格与目标格都要在已加载区块里；{@code force} 关闭时目标格必须是空气。
 * 预检放在执行器里而不是受理点，是因为逐格遍历可能几十万格，放在受理点会卡住主线程；</li>
 * <li>{@code MOVE}：逐格搬运——读源格（方块 + metadata + TE）→ 写目标格 → 清源格。
 * <b>每一格都先记两份回滚依据</b>（源格原状 + 目标格原状），失败时逆序还原；</li>
 * <li>{@code ROLLBACK}：逆序还原。搬运失败绝不留半搬状态——那会让玩家得到"一半在新位置、
 * 一半在旧位置"的建筑，而且投影锚点只能指向其中一个。</li>
 * </ol>
 *
 * <p><b>与 {@link RemovalJob} 的关系</b>：两者共用"匹配式遍历 + 边搬边记账本"的骨架，
 * 差别只在收尾动作（清空 vs 写新位）；两者都已接入 {@code JobLifecycle}（S9 覆盖缺口收口：
 * 相位经 {@link Stage#unifiedProgress()} 投影、终态经 {@link Settlement} 表达）。</p>
 *
 * <p><b>剩余重复与抽取时机</b>：与 {@link RemovalJob} 的<b>整份还原</b>（停机回滚与接管中止）已抽到
 * {@link TraversalRestore}；时间预算共用 {@link CellWorkBudget}，阶段机与终态端口仍是各自一份。
 * 完整骨架抽取需要同时重写两个约 500 行的类，而当前纯 JVM 覆盖不到执行体内部（空壳世界覆写了 {@code setBlock}，走不到真实 Chunk 逻辑），
 * 重构缺少验证手段——等有了实机回归手段再做，届时把本类与 {@link RemovalJob} 一起改。</p>
 */
final class MovingJob implements ProjectionJob {

    enum Stage {
        /** 逐格预检（不写世界）。 */
        CHECK,
        /** 逐格搬运。 */
        MOVE,
        /** 失败回滚。 */
        ROLLBACK,
        /** 终态。 */
        DONE;

        /**
         * 本相位投影到统一生命周期的哪个阶段（与建造侧 {@code BuildJob.Stage.unifiedProgress()} 同形）。
         *
         * <p>预检是"读世界"＝ {@link BlueprintJobStage#SCANNING}；搬运是"写世界"
         * ＝ {@link BlueprintJobStage#ENCODING}；回滚是 {@link BlueprintJobStage#ROLLING_BACK}。
         * {@code DONE} 不在这张表里：它只说明"结束了"，以什么方式结束由 {@link Settlement} 表达。</p>
         */
        BlueprintJobStage unifiedProgress() {
            switch (this) {
                case CHECK:
                    return BlueprintJobStage.SCANNING;
                case MOVE:
                    return BlueprintJobStage.ENCODING;
                case ROLLBACK:
                    return BlueprintJobStage.ROLLING_BACK;
                case DONE:
                    throw new IllegalStateException(
                        "DONE is a terminal phase: settle with a Settlement instead of projecting it");
                default:
                    throw new IllegalStateException("Unmapped move phase: " + this);
            }
        }
    }

    private final EntityPlayerMP player;
    private final Projection projection;
    private final WorldServer world;
    /** 源作用域（投影当前的位置）。 */
    private final PlacementBounds sourceBounds;
    private final ScopedPlacementCursor sourceCursor;
    /** 目标作用域（这次要搬到的位置）。 */
    private final PlacementBounds targetBounds;
    /** 区块闸门：源与目标两份足迹先备齐再碰世界（理由见 PlacementChunkGate 类注释）。 */
    private final PlacementChunkGate chunks;
    private final ScopedPlacementCursor targetCursor;
    private final PlacementStateResolver stateAdapter;
    private final MinecraftTileEntityDataAdapter tileEntityAdapter;
    private final ProjectionSettled settled;
    private final RollbackLedger originals;

    /**
     * 统一生命周期：迁移矩阵是流水线唯一控制面（S9 覆盖缺口收口）。
     *
     * <p>初值 {@link BlueprintJobStage#CREATED}，构造末尾（受理点）迁到 {@link BlueprintJobStage#SCANNING}
     * ——与建造侧同形，让"受理"这一跳在迁移矩阵上真实存在（第 61 路 O5）。{@code SCANNING} 在这里
     * 就是逐格预检（{@code CHECK}）这一档。
     * 投影到 {@link BlueprintJobStage#SCANNING}、搬运到 {@link BlueprintJobStage#ENCODING}、回滚到
     * {@link BlueprintJobStage#ROLLING_BACK}，终态由 {@link Settlement} 表达。</p>
     */
    private final JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);

    private Stage stage = Stage.CHECK;
    private Status failureStatus;
    private ResultDetail failureDetail = ResultDetail.none();
    private boolean aborted;
    private boolean moveStarted;
    private boolean rollbackFailed;
    private long positionIndex;
    /**
     * 回滚游标：进入还原相位时置到账本末条，逐条递减。
     *
     * <p>它必须是<b>字段</b>而不是局部量：还原链会因列不可用而在中途让出本 tick，游标要跨 tick 保持
     * 进度（重置会让作业每次从头发起，永远过不去那一列）。</p>
     */
    private long originalIndex;
    /**
     * 还原第二遍（metadata 与 TE）是否已开始。
     *
     * <p>第一遍还原方块本体（逆序），第二遍还原 metadata / TE（同样逆序）。两遍都可能因为列不可用而
     * 让出本 tick，因此需要显式记住"现在在哪一遍"——只看 {@code originalIndex} 分不出两遍。</p>
     */
    private boolean rollbackDataPass;
    private long movedBlocks;
    private long stageBudgetNanos = ServerProjectionRegistry.STAGE_BUDGET_NANOS;
    private final CellWorkBudget workBudget = new CellWorkBudget();
    /** 进度帧节流计数（阶段未变化时每 PROGRESS_TICKS_PER_FRAME tick 才广播一次）。 */
    private int progressTicks;
    private ProgressStage lastProgressStage;
    private boolean lastProgressWaiting;
    /** 本批未推进一格：区块供给还没轮到（供 step 的推进循环提前退出用）。 */
    private boolean stalled;
    /** 这次运行的身份：受理时冻结，实时读数与终态回执都靠它归属（见 {@link RunIdentity}）。 */
    private final RunIdentity identity;
    /** 观测序号来源：可靠视图与 realtime 共用同一水位（见 ObservationClock）。 */
    private final ServerProjectionRegistry.ObservationClock observations;

    MovingJob(
        EntityPlayerMP player,
        Projection projection,
        WorldServer world,
        PlacementBounds sourceBounds,
        ScopedPlacementCursor sourceCursor,
        PlacementBounds targetBounds,
        ScopedPlacementCursor targetCursor,
        RunIdentity identity,
        ServerProjectionRegistry.ObservationClock observations,
        BlockIdentityResolver blockIdentity,
        PlacementStateResolver stateAdapter,
        MinecraftTileEntityDataAdapter tileEntityAdapter,
        ProjectionSettled settled) throws IOException {
        this.player = player;
        this.projection = projection;
        this.world = world;
        this.sourceBounds = sourceBounds;
        this.sourceCursor = sourceCursor;
        this.targetBounds = targetBounds;
        this.identity = identity;
        this.observations = observations;
        this.chunks = PlacementChunkGate.open(world, sourceBounds, targetBounds);
        this.targetCursor = targetCursor;
        this.stateAdapter = stateAdapter;
        this.tileEntityAdapter = tileEntityAdapter;
        this.settled = settled;
        // 账本在受理点就要能建出来：建不出来 = 这次搬运没有安全网
        this.originals = new RollbackLedger(world.getSaveHandler().getWorldDirectory().toPath(), blockIdentity);
        // 受理这一跳（与建造侧同形）：初值 CREATED，受理点迁到 SCANNING——SCANNING 在这里就是
        // 逐格预检（CHECK）这一档（本作业的读世界相位）。
        // 不直接以 SCANNING 起手，是为了让"受理"在迁移矩阵上真实存在（独立审查第 61 路 O5）。
        this.lifecycle.advanceTo(BlueprintJobStage.SCANNING);
    }

    @Override
    public void setStageBudgetNanos(long budgetNanos) {
        this.stageBudgetNanos = Math.max(ServerProjectionRegistry.MIN_STAGE_BUDGET_NANOS, budgetNanos);
    }

    @Override
    public void step() {
        workBudget.start(stageBudgetNanos);
        try {
            if (aborted || stage == Stage.DONE) {
                return;
            }
            // 区块供给每 tick 恰好推进一次（限额按 tick 计）；回滚相位同样要读世界，所以放在守卫之前。
            // 还原链走**恢复侧**需求：前向侧对失败过的列是终态，复用它会让"一次前向失败"永久堵死回滚
            //（见 PlacementChunkGate 类注释「两套需求侧」）。
            chunks.advance(restoring());
            if (stage == Stage.ROLLBACK) {
                Status restoreFailure = chunks.failureStatus(true);
                if (restoreFailure != null) {
                    QzArchitect.LOG.error("Move of projection " + projection.getId()
                        + " could not prepare a chunk for its rollback: " + restoreFailure);
                    complete(Status.ROLLBACK_FAILED);
                    return;
                }
            } else {
                // 区块给不出来只在前向相位里算失败：回滚相位必须能跑完（见 RemovalJob 同款说明）
                Status chunkFailure = chunks.failureStatus(false);
                if (chunkFailure != null) {
                    failAt(chunkFailure, chunks.failureX(false), sourceBounds.minY(), chunks.failureZ(false));
                    return;
                }
                Status scopeFailure = ServerProjectionRegistry.scopeFailure(player, projection.getDimension());
                if (scopeFailure != null) {
                    fail(scopeFailure, ResultDetail.none());
                    return;
                }
                if (player.worldObj != world) {
                    fail(Status.WORLD_CHANGED, ResultDetail.none());
                    return;
                }
            }
            // 相位 → 统一阶段的唯一迁移点：相位在推进中变更时由 enterStage 当场迁移，这里兜住
            // "相位没变但阶段尚未对齐"的入口（例如受理后的第一次 tick）。
            enterStage(stage);
            Stage entered = stage;
            boolean enteredDataPass = rollbackDataPass;
            do {
                stalled = false;
                advanceStageOnce();
            } while (stage == entered && rollbackDataPass == enteredDataPass
                && !stalled && workBudget.hasTimeLeft());
            publishProgress();
        } catch (IOException failure) {
            QzArchitect.LOG.error("Move of projection " + projection.getId()
                + " failed on rollback-ledger I/O", failure);
            failAndEnsureSettled(Status.SERVER_STORAGE_UNAVAILABLE, ResultDetail.none());
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Move of projection " + projection.getId() + " failed", failure);
            failAndEnsureSettled(Status.PLACEMENT_FAILED, ResultDetail.none());
        }
    }

    private void advanceStageOnce() throws IOException {
        switch (stage) {
            case CHECK:
                check(ServerProjectionRegistry.VERIFY_PER_TICK);
                return;
            case MOVE:
                move(ServerProjectionRegistry.APPLY_PER_TICK);
                return;
            case ROLLBACK:
                rollback(ServerProjectionRegistry.ROLLBACK_PER_TICK);
                return;
            default:
                return;
        }
    }

    /**
     * 进入一个推进相位：相位照常记录，同时把统一生命周期推到对应阶段。
     *
     * <p>终态相位（{@code DONE}）不从这里进——它只说明「结束了」，以什么方式结束由
     * {@link Settlement} 决定。</p>
     */
    private void enterStage(Stage next) {
        if (next == Stage.DONE) {
            throw new IllegalStateException("Terminal phase must be settled, not entered: " + next);
        }
        stage = next;
        BlueprintJobStage unified = next.unifiedProgress();
        if (lifecycle.stage() != unified) {
            lifecycle.advanceTo(unified);
        }
    }

    /**
     * 终止语义 → 统一终态。同一语义重复结算是幂等的；语义不一致则如实报错。
     */
    private void settle(Settlement settlement) {
        // 作业到此结束：把为它加载过的列标记卸载（幂等；只碰本作业自己加载的列）
        chunks.releaseAll();
        BlueprintJobStage terminal = ServerProjectionRegistry.terminalStage(settlement);
        if (lifecycle.isTerminal()) {
            if (lifecycle.stage() != terminal) {
                throw new IllegalStateException(
                    "Job already settled as " + lifecycle.stage() + ", cannot settle as " + settlement);
            }
            return;
        }
        if (terminal == BlueprintJobStage.DONE) {
            lifecycle.finish(true);
        } else if (terminal == BlueprintJobStage.FAILED) {
            lifecycle.finish(false);
        } else {
            lifecycle.advanceTo(terminal);
        }
    }

    /** @return 当前相位是否是失败回滚（本作业唯一会读写世界的还原相位）。 */
    private boolean restoring() {
        return stage == Stage.ROLLBACK;
    }

    /**
     * 有界预取：缺列让出时，把紧跟其后的若干格子的<b>源与目标</b>列都提前登记，好让下一 tick 的
     * {@code chunksPerTick} 预算被真正用满（见 {@link PlacementChunkGate} 类注释「有界预取」）。
     * 只登记需求，不读世界、不推进游标。
     */
    private void prefetch(int sourceBlockX, int sourceBlockZ, int targetBlockX, int targetBlockZ) {
        int window = ServerPlacementConfig.getChunksPerTick();
        // 源与目标各预取一份：两份足迹的列在多数情况下不重合，只预取一侧会让另一侧仍卡在每 tick 一列
        chunks.prefetch(sourceBounds, sourceBlockX, sourceBlockZ, window);
        chunks.prefetch(targetBounds, targetBlockX, targetBlockZ, window);
    }

    /**
     * 逐格预检：不写世界，只回答"这次搬运能不能整份做成"。
     *
     * <p>判据放在执行器里而不是受理点：逐格遍历可能几十万格，放受理点会卡住主线程——
     * 这与建造把逐格冲突检查放在 PREFLIGHT 相位是同一条理由。</p>
     */
    private void check(long budget) throws IOException {
        long limit = Math.min(sourceCursor.getVolume(), positionIndex + budget);
        while (positionIndex < limit && workBudget.tryStartCell()) {
            int sx = sourceX(positionIndex);
            int sy = sourceY(positionIndex);
            int sz = sourceZ(positionIndex);
            int tx = targetX(positionIndex);
            int ty = targetY(positionIndex);
            int tz = targetZ(positionIndex);
            // 源与目标必须**分别**登记：`||` 的短路会让"源还没就绪"时目标列永不进需求量，
            // 预取窗口也就跟着漏掉它（F5）。两侧都问一遍，再统一判定。
            boolean sourceReady = chunks.ready(sx, sz);
            boolean targetReady = chunks.ready(tx, tz);
            if (!sourceReady || !targetReady) {
                // 源或目标列还没轮到（或刚发现已被原版卸掉并退回重新登记）：本 tick 让出，游标不动。
                // 顺带把后面的格子的源与目标都预取进来，下一 tick 才能用满 chunksPerTick 预算
                prefetch(sx, sz, tx, tz);
                stalled = true;
                return;
            }
            PlacementSlot slot = slot(positionIndex);
            if (slot.isSupported() && matchesDesired(slot, sx, sy, sz) && !projection.isForce()
                && !world.isAirBlock(tx, ty, tz)) {
                // 目标位置已有东西：与建造同码（玩家可以先清出场地，或开启强制覆盖）
                failAt(Status.CONFLICT, tx, ty, tz);
                return;
            }
            positionIndex++;
        }
        if (positionIndex == sourceCursor.getVolume()) {
            positionIndex = 0L;
            enterStage(Stage.MOVE);
        }
    }

    /**
     * 逐格搬运：读源格 → 写目标格 → 清源格。
     *
     * <p><b>回滚依据是两份</b>：源格原状（要还原回去）与目标格原状（要还原成空的/原来的东西）。
     * 逆序还原时先还原目标格再还原源格，顺序天然正确。</p>
     */
    private void move(long budget) throws IOException {
        moveStarted = true;
        long limit = Math.min(sourceCursor.getVolume(), positionIndex + budget);
        while (positionIndex < limit && workBudget.tryStartCell()) {
            PlacementSlot slot = slot(positionIndex);
            int sx = sourceX(positionIndex);
            int sy = sourceY(positionIndex);
            int sz = sourceZ(positionIndex);
            int tx = targetX(positionIndex);
            int ty = targetY(positionIndex);
            int tz = targetZ(positionIndex);
            // 源与目标必须**分别**登记：`||` 的短路会让"源还没就绪"时目标列永不进需求量，
            // 预取窗口也就跟着漏掉它（F5）。两侧都问一遍，再统一判定。
            boolean sourceReady = chunks.ready(sx, sz);
            boolean targetReady = chunks.ready(tx, tz);
            if (!sourceReady || !targetReady) {
                // 源或目标列还没轮到（或刚发现已被原版卸掉并退回重新登记）：本 tick 让出，游标不动。
                // 顺带把后面的格子的源与目标都预取进来，下一 tick 才能用满 chunksPerTick 预算
                prefetch(sx, sz, tx, tz);
                stalled = true;
                return;
            }
            if (slot.isSupported() && matchesDesired(slot, sx, sy, sz)) {
                Block block = world.getBlock(sx, sy, sz);
                int metadata = world.getBlockMetadata(sx, sy, sz);
                // TE 必须在源格被清空之前读
                TileEntityData data = tileEntityAdapter.capture(world, sx, sy, sz);
                originals.capture(world, sx, sy, sz);
                originals.capture(world, tx, ty, tz);
                // 摘掉目标格原有的 TE（force 覆盖时）：方块替换同样会走原版 breakBlock 把原内容物
                // 掉出来，而回滚又会按账本把容器连内容一起还原 —— 掉落物与还原内容是同一批。
                world.removeTileEntity(tx, ty, tz);
                // flags=0：不触发邻居级联。级联破坏（火把 / 沙 / 流体）不在账本里，回滚不回来，
                // 因此搬运主动把级联关掉，客户端通知在下面补。
                world.setBlock(tx, ty, tz, block, metadata, 0);
                if (world.getBlock(tx, ty, tz) != block) {
                    failAt(Status.PLACEMENT_FAILED, tx, ty, tz);
                    return;
                }
                if (data != null && !tileEntityAdapter.apply(world, tx, ty, tz, data)) {
                    failAt(Status.PLACEMENT_FAILED, tx, ty, tz);
                    return;
                }
                world.markBlockForUpdate(tx, ty, tz);
                // 源格：**先摘 TE 再置空**。直接置空会让原版 breakBlock（箱子 / 熔炉…）把容器内容物
                // 掉出来，而内容物刚刚已经复制到目标格 —— 一次搬运等于复制一份
                //（独立审查 javap 实证：Chunk.func_150807_a 先 breakBlock 再 removeTileEntity）。
                world.removeTileEntity(sx, sy, sz);
                world.setBlock(sx, sy, sz, Blocks.air, 0, 0);
                world.markBlockForUpdate(sx, sy, sz);
                movedBlocks++;
            }
            positionIndex++;
        }
        if (positionIndex == sourceCursor.getVolume()) {
            complete(Status.SUCCESS);
        }
    }

    /**
     * 逆序还原：先还原目标格（清掉刚搬过去的东西），再还原源格。
     *
     * <p><b>为什么必须是"真实预算内的分片"（F1 修复要点）</b>：搬运的账本是<b>每格两条</b>（源格 +
     * 目标格），一份巨构的还原量是普通移除的两倍。旧实现收下 {@code budget} 却整个忽略：一次调用把
     * 两遍还原在同一 tick 里全量做完——巨构进回滚就等于把服务端主线程按住不放，与"异步默认、按 tick
     * 推进"的既定语义不符（审查 P2）。现在两遍都按格分片：</p>
     * <ul>
     *   <li>第一遍（方块本体）每批至多 {@code budget} 条，逐格检查本 tick 的 deadline；</li>
     *   <li>第一遍跑完后才进第二遍（metadata / TE），同样按计数与时间预算让出——
     *       两遍的先后顺序不能变，否则第二遍会在方块还没还原回去的位置上恢复 metadata；</li>
     *   <li>列不可用时 {@code stalled} 让出本 tick、<b>游标不动</b>（读账本失败才前进，
     *       因为它不可能自愈），跨 tick 的进度由 {@code originalIndex} / {@code rollbackDataPass} 保持。</li>
     * </ul>
     */
    private void rollback(long budget) throws IOException {
        if (rollbackDataPass) {
            restoreBlockData(budget);
            return;
        }
        // 第一遍：方块本体，逆序。每一条都先确认它的列可用；不可用则让出本 tick，**游标不动**（F1）。
        // 游标在进入本相位时（fail）就已置到末条，因此这里不再重置——重置会让"卡在某条上"的让出
        // 变成每次从头再来。
        int processed = 0;
        while (originalIndex >= 0L && processed < budget && workBudget.tryStartCell()) {
            long readIndex = originalIndex;
            RollbackLedger.Record original;
            try {
                original = originals.get(readIndex);
            } catch (IOException | RuntimeException | LinkageError failure) {
                rollbackFailed = true;
                QzArchitect.LOG.error("Move rollback could not process ledger record " + readIndex, failure);
                // 读不回来的记录没法还原，游标只能前进——否则会永远卡在同一条上（移除侧同款）
                originalIndex--;
                processed++;
                continue;
            }
            if (!chunks.readyForRestore(original.getX(), original.getZ())) {
                stalled = true;
                return;
            }
            originalIndex--;
            try {
                if (!original.restoreBlock(world)) {
                    rollbackFailed = true;
                }
                // 还原走的是 flags=0：不补通知的话，客户端会一直显示"已搬走"的样子
                world.markBlockForUpdate(original.getX(), original.getY(), original.getZ());
            } catch (RuntimeException | LinkageError failure) {
                rollbackFailed = true;
                QzArchitect.LOG.error("Move rollback could not process ledger record " + readIndex, failure);
            }
            processed++;
        }
        if (originalIndex < 0L) {
            // 第一遍全部完成才进第二遍，切换后立即让出，下一 tick 再恢复 metadata / TE。
            rollbackDataPass = true;
            originalIndex = originals.size() - 1L;
        }
    }

    /** 还原第二遍：metadata 与 TE（同样逆序、同样等列可用、游标不动，且同样受本 tick 的格预算约束）。 */
    private void restoreBlockData(long budget) {
        int processed = 0;
        while (originalIndex >= 0L && processed < budget && workBudget.tryStartCell()) {
            long readIndex = originalIndex;
            RollbackLedger.Record original;
            try {
                original = originals.get(readIndex);
            } catch (IOException | RuntimeException | LinkageError failure) {
                rollbackFailed = true;
                QzArchitect.LOG.error("Move rollback finalization failed at record " + readIndex, failure);
                originalIndex--;
                processed++;
                continue;
            }
            if (!chunks.readyForRestore(original.getX(), original.getZ())) {
                stalled = true;
                return;
            }
            originalIndex--;
            try {
                if (!original.restoreData(world)) {
                    rollbackFailed = true;
                }
            } catch (RuntimeException | LinkageError failure) {
                rollbackFailed = true;
                QzArchitect.LOG.error("Move rollback finalization failed at record " + readIndex, failure);
            }
            processed++;
        }
        if (originalIndex >= 0L) {
            // 本 tick 的格预算用完：让出，下一 tick 从当前游标继续（相位与统一阶段都不动）
            return;
        }
        QzArchitect.LOG.info("Move rollback restored {} ledger record(s) for projection {}",
            Long.valueOf(originals.size()), Long.valueOf(projection.getId()));
        complete(rollbackFailed ? Status.ROLLBACK_FAILED : failureStatus);
    }

    /**
     * 观测域进度：阶段变化必发，阶段内每 {@link ServerProjectionRegistry#PROGRESS_TICKS_PER_FRAME}
     * tick 发一次——逐 tick 广播会把包量顶到 20/s，而进度是可丢的观测事件（与 BuildJob 同口径）。
     */
    private void publishProgress() {
        // 终态由可靠回执和视图收口，不在其后补发会重新点亮 HUD 的运行帧。
        if (stage == Stage.DONE) {
            return;
        }
        boolean restoring = stage == Stage.ROLLBACK;
        ProgressStage phase = restoring
            ? (rollbackDataPass ? ProgressStage.ROLLBACK_FINALIZE : ProgressStage.ROLLBACK)
            : (stage == Stage.CHECK ? ProgressStage.PREFLIGHT : ProgressStage.MOVE);
        long total = restoring ? originals.size() : sourceCursor.getVolume();
        long done = restoring ? total - originalIndex - 1L : positionIndex;
        projection.setProgress(done, total);
        if (phase == lastProgressStage && stalled == lastProgressWaiting
            && ++progressTicks < ServerProjectionRegistry.PROGRESS_TICKS_PER_FRAME) {
            return;
        }
        progressTicks = 0;
        lastProgressStage = phase;
        lastProgressWaiting = stalled;
        try {
            BlueprintPlacementNetwork.broadcastProgress(snapshot(observations.tick()));
        } catch (RuntimeException | LinkageError | StackOverflowError observationFailure) {
            // **观测失败只降级读数，绝不改变业务结论**：本方法在 step 的业务 try 之内，抛出去会被
            // 那里的 catch 当成作业失败（甚至触发恢复）。读数发不出去只是"这一次没看到进度"。
            QzArchitect.LOG.warn("Could not publish the reading of blueprint projection "
                + projection.getId() + "; the job keeps running", observationFailure);
        }
    }

    @Override
    public RunSnapshot snapshot(long revision) {
        boolean restoring = stage == Stage.ROLLBACK;
        ProgressStage phase = restoring
            ? (rollbackDataPass ? ProgressStage.ROLLBACK_FINALIZE : ProgressStage.ROLLBACK)
            : (stage == Stage.CHECK ? ProgressStage.PREFLIGHT : ProgressStage.MOVE);
        long total = restoring ? originals.size() : sourceCursor.getVolume();
        long done = restoring ? total - originalIndex - 1L : positionIndex;
        return new RunSnapshot(
            identity,
            ServerProjectionRegistry.runPhaseOf(lifecycle.stage()),
            phase,
            -1,
            done,
            total,
            stalled ? RunWait.CHUNKS : RunWait.NONE,
            waitedMillis(),
            // 搬运没有材料件数账：报未知而不是编一个 0
            RunCounters.unknown(),
            ResultDetail.none(),
            revision);
    }

    /**
     * 是否正处于连续等待中。
     *
     * <p><b>为什么不用"起点为负"表达"尚未开始等待"</b>：System.nanoTime() 的合法返回值本身可正可负
     * （JVM 不规定基准点），拿它的符号当哨兵会让起点被反复重置、等待时长永远显示 0。
     * 表达状态就用状态本身。</p>
     */
    private boolean waiting;
    /** 当前连续等待的起点纳秒；只在等待标记为真时有效。 */
    private long waitingSinceNanos;

    /**
     * 用单调时钟量等待时长。
     *
     * <p>墙上时钟会被校时回拨，回拨之后相减为负，而负时长过不了 {@code RunSnapshot} 的非负校验——
     * 一次校时就能让正常作业在观测层抛异常。单调时钟只保证不回退，正好只干"量一段持续时间"这件事。</p>
     */
    private long waitedMillis() {
        if (!stalled) {
            waiting = false;
            return 0L;
        }
        long now = System.nanoTime();
        if (!waiting) {
            waiting = true;
            waitingSinceNanos = now;
        }
        long elapsed = now - waitingSinceNanos;
        return elapsed <= 0L ? 0L : elapsed / 1_000_000L;
    }

    private boolean matchesDesired(PlacementSlot slot, int x, int y, int z) {
        club.heiqi.qz_architect.blueprint.model.BlueprintState targetState = slot.getState();
        if (targetState.isEmpty()) {
            // 蓝图这里是空的：空气不是"投影建出来的块"，没有东西可搬
            return false;
        }
        ResolvedState target = desired(slot);
        if (world.getBlock(x, y, z) != target.getBlock()
            || world.getBlockMetadata(x, y, z) != target.getMetadata()) {
            return false;
        }
        TileEntityData data = slot.getTileEntityData();
        // 宽松档：只比对"有没有 TE"，不比 NBT（箱子被装过东西也仍是这份投影建的）
        return (world.getTileEntity(x, y, z) != null) == (data != null);
    }

    private ResolvedState desired(PlacementSlot slot) {
        try {
            return stateAdapter.resolve(slot.getState());
        } catch (IOException failure) {
            throw new IllegalStateException("Move target state cannot be resolved", failure);
        }
    }

    private PlacementSlot slot(long index) {
        try {
            return sourceCursor.get(index);
        } catch (IOException failure) {
            throw new IllegalStateException("Move cursor cannot read slot " + index, failure);
        }
    }

    private int sourceX(long index) {
        return (int) ((long) sourceBounds.minX() + sourceCursor.domainX(index));
    }

    private int sourceY(long index) {
        return (int) ((long) sourceBounds.minY() + sourceCursor.domainY(index));
    }

    private int sourceZ(long index) {
        return (int) ((long) sourceBounds.minZ() + sourceCursor.domainZ(index));
    }

    private int targetX(long index) {
        return (int) ((long) targetBounds.minX() + targetCursor.domainX(index));
    }

    private int targetY(long index) {
        return (int) ((long) targetBounds.minY() + targetCursor.domainY(index));
    }

    private int targetZ(long index) {
        return (int) ((long) targetBounds.minZ() + targetCursor.domainZ(index));
    }

    private void failAt(Status status, int x, int y, int z) {
        fail(status, ResultDetail.position(x, y, z));
    }

    private void fail(Status status, ResultDetail detail) {
        if (stage == Stage.DONE || stage == Stage.ROLLBACK) {
            return;
        }
        failureStatus = status;
        failureDetail = detail;
        if (moveStarted) {
            // 回滚从账本末条开始（与移除侧同形）。游标只在进入本相位时置一次：还原相位会因为
            // 列不可用而在中途让出，重置游标会让它每次都从头再来、永远过不去那一列（F1）。
            originalIndex = originals.size() - 1L;
            enterStage(Stage.ROLLBACK);
            return;
        }
        complete(status);
    }

    /**
     * 失败 + **确保收口**。
     *
     * <p>{@link #fail} 在回滚相位会早退（回滚要么做完、要么如实报告不完整），而 {@code step()} 的
     * catch 正是调它——异常若发生在回滚链上（例如统一生命周期的非法迁移），早退会让作业永久卡死：
     * 相位不动、永不结算、投影永远停在"移动中"（独立审查第 61 路 I1 实证：注入非法迁移后全仓
     * 484 例全绿，只有"回滚相位必须在有限 tick 内收口"的探针变红）。这里补上收口。</p>
     */
    private void failAndEnsureSettled(Status status, ResultDetail detail) {
        if (stage == Stage.DONE) {
            return;
        }
        if (stage == Stage.ROLLBACK) {
            // **回滚自身抛出**（不是前向异常）：不能再让位——同一处每 tick 抛出会让作业永不结算。
            // 如实按不完整回滚收口（第 63 路 O2 的口径保留在这里）。
            QzArchitect.LOG.error("Move job " + projection.getId()
                + " could not finish its rollback (" + originals.size() + " ledger entries left);"
                + " the world stays partially written");
            complete(Status.ROLLBACK_FAILED);
            return;
        }
        boolean enteredRollback = false;
        try {
            fail(status, detail);
            enteredRollback = stage == Stage.ROLLBACK;
        } catch (RuntimeException | LinkageError failure) {
            // **迁移异常**：连"进入回滚"都没完成（enterStage 先改相位、再迁生命周期）。生命周期的唯一
            // 控制面已经坏了，回滚链上的相位迁移同样会抛——让位只会每 tick 重抛、永不结算，
            // 因此如实按不完整回滚收口（第 62 路 O2 的口径保留在这里）。
            QzArchitect.LOG.error("Move job " + projection.getId()
                + " failed to enter its failure path", failure);
            complete(Status.ROLLBACK_FAILED);
            return;
        }
        if (enteredRollback) {
            // **前向异常已成功进入回滚**：把推进权交还 tick 循环，让回滚真实执行。旧实现会在
            // 这里顺手 complete(ROLLBACK_FAILED)，等于一条都没还原就宣布回滚失败（F2）。
            return;
        }
        // 走到这里说明 fail() 判定无需回滚（尚未搬过 / 已交付），它已自行收口
    }

    private void complete(Status status) {
        stage = Stage.DONE;
        // 生命周期投影是内部记账、回报是作业结论：任何一方失败都不该吞掉另一方（建造侧同口径）
        try {
            settle(ServerProjectionRegistry.settlementOf(status));
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Move job " + projection.getId()
                + " could not project " + status + " onto the unified lifecycle", failure);
            forceTerminalStage();
        }
        try {
            settled.settled(status, status == Status.SUCCESS ? RunPhase.DONE : RunPhase.FAILED,
                movedBlocks, failureDetail);
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Could not report the terminal state of the move for projection "
                + projection.getId() + " (" + status + ")", failure);
        }
    }

    /**
     * 兜底把生命周期强制收口到 FAILED：作业已按结论回报，生命周期停在非终态会让"矩阵是唯一
     * 控制面"变成空话（第 61 路 I1）。从任何非终态到 FAILED 都在迁移矩阵内。
     *
     * <p><b>当前不可达</b>（第 62 路 O3 实测：换空实现后全仓 0 红）：{@code settle} 只在
     * {@code lifecycle.isTerminal()} 且语义不同时才抛，而那一刻本方法的 {@code isTerminal()}
     * 判断直接 no-op。它兜的是"未来某条会抛的结算路径"，保留是为了让"矩阵是唯一控制面"
     * 不依赖调用点的完备性。</p>
     */
    private void forceTerminalStage() {
        try {
            if (!lifecycle.isTerminal()) {
                lifecycle.advanceTo(BlueprintJobStage.FAILED);
            }
        } catch (RuntimeException | LinkageError nested) {
            QzArchitect.LOG.error("Move job " + projection.getId()
                + " could not be forced to a terminal stage", nested);
        }
    }

    /**
     * 接管中止与停机放弃的统一收口：{@code settle} 失败不得穿透——穿透会把调用方的操作
     * （取消 / 再编辑 / 移除 / 移动）改写成存储错误，并跳过 releaseResources 与状态归一（第 61 路 O3）。
     *
     * <p><b>还原不完整时不能记成"放弃"（F1 修复要点）</b>：{@code worldRestored == false} 意味着世界
     * 停在中间态，那与"已还原、只是没回执"是两回事——前者按 {@link Settlement#FAILURE} 收口，
     * 与 {@code ServerProjectionRegistry.BuildJob.abandonForServerStop(boolean)} 同口径。
     * 旧实现无论还原成败一律 {@link Settlement#ABANDONED}，于是"回滚没做完"被记成 CANCELLED。</p>
     *
     * @param worldRestored 世界是否已被完整还原
     */
    private void settleAbandonedFor(boolean worldRestored) {
        try {
            settle(worldRestored ? Settlement.ABANDONED : Settlement.FAILURE);
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Move job " + projection.getId()
                + " could not project its cancellation onto the unified lifecycle", failure);
            forceTerminalStage();
        }
    }

    /**
     * 被另一个投影级操作接管：<b>把已经动过的格子整份还原</b>并留下一条留痕。
     *
     * <p><b>为什么与建造不同</b>：建造中止时"已建造的块留在原地"是用户裁定；本作业中止时世界停在
     * "做了一半"的中间态——半清 / 半搬既不是任何人的目标状态，投影随后还会被别的操作改写锚点。
     * 因此接管中止必须回滚。</p>
     *
     * <p>回滚是<b>同步</b>的（与停机回滚同一条路径）：中止是低频的人工操作，代价可接受；
     * 异步分片回滚会让"作业已被移出 jobs 表"与"世界还在回滚"两件事同时成立。</p>
     */
    @Override
    public RollbackNotice abortForTakeover() {
        if (stage == Stage.DONE) {
            return null;
        }
        boolean failed = TraversalRestore.restoreAll(world, originals, chunks);
        stage = Stage.DONE;
        aborted = true;
        settleAbandonedFor(!failed);
        if (!moveStarted) {
            return null;
        }
        QzArchitect.LOG.warn("{} aborted by a new operation for projection {}; the swept/moved part"
            + " has been restored", new Object[] { getClass().getSimpleName(),
                Long.valueOf(projection.getId()) });
        // 被接管：还原完整 = INTERRUPTED（世界已还原成接管前事实），还原不完整 = FAILED（如实报告）
        return buildNotice(failed, failed ? RunPhase.FAILED : RunPhase.INTERRUPTED);
    }

    @Override
    public void abortWithoutRollback() {
        if (stage == Stage.DONE) {
            return;
        }
        stage = Stage.DONE;
        aborted = true;
        // 这条路径有意不回滚世界（调用方裁定），世界停在"已搬一半"的中间态——按 FAILURE 收口，
        // 不能记成"已还原、只是没回执"的 ABANDONED（与 BuildJob.abandonForServerStop 同一条判据）。
        settleAbandonedFor(false);
    }

    @Override
    public void releaseResources() {
        try {
            originals.close();
        } catch (IOException failure) {
            QzArchitect.LOG.warn("Could not release the move rollback ledger", failure);
        }
    }

    @Override
    public long requestId() {
        return projection.getId();
    }

    @Override
    public String scopeDescription() {
        return sourceBounds.minX() + "," + sourceBounds.minY() + "," + sourceBounds.minZ()
            + ".." + sourceBounds.maxX() + "," + sourceBounds.maxY() + "," + sourceBounds.maxZ();
    }

    @Override
    public File worldDirectory() {
        return world.getSaveHandler().getWorldDirectory();
    }

    /** 停机回滚：没开始搬就不需要回滚。 */
    @Override
    public RollbackNotice rollbackImmediatelyForServerStop() {
        if (!moveStarted) {
            stage = Stage.DONE;
            settleAbandonedFor(true);
            return null;
        }
        boolean failed = TraversalRestore.restoreAll(world, originals, chunks);
        stage = Stage.DONE;
        settleAbandonedFor(!failed);
        if (failed) {
            QzArchitect.LOG.error("Server-stop move rollback for projection {} was incomplete",
                Long.valueOf(projection.getId()));
        }
        // 停机：还原完整 = CANCELLED（放弃，世界未被改坏），还原不完整 = FAILED
        return buildNotice(failed, failed ? RunPhase.FAILED : RunPhase.CANCELLED);
    }

    /**
     * 停机回滚中途抛出时的兜底留痕：如实标记"回滚不完整"（P3 修复要点）。
     *
     * <p>走到这里说明已经可能改过世界、又没走完还原，作业没有正常留痕。旧实现返回
     * {@code buildNotice(false)}，于是"回滚途中抛异常、状态未知"会被当成"回滚完整"告知玩家。</p>
     */
    @Override
    public RollbackNotice incompleteRollbackNotice() {
        return buildNotice(true, RunPhase.FAILED);
    }

    /** 构造一条作业结果告知（停机回滚、接管中止与兜底都走这里，口径一致）。 */
    private RollbackNotice buildNotice(boolean incomplete, RunPhase phase) {
        return new RollbackNotice(
            player.getCommandSenderName(),
            projection.getDimension(),
            sourceBounds.minX(),
            sourceBounds.minY(),
            sourceBounds.minZ(),
            sourceBounds.maxX(),
            sourceBounds.maxY(),
            sourceBounds.maxZ(),
            movedBlocks,
            incomplete ? RollbackNotice.Kind.ROLLBACK_INCOMPLETE : RollbackNotice.Kind.ROLLBACK_COMPLETE,
            Operation.MOVE,
            phase,
            null,
            System.currentTimeMillis());
    }
}
