package club.heiqi.qz_architect.server;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.job.BlueprintJobStage;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.blueprint.placement.ScopedPlacementCursor;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.integration.minecraft.BlockIdentityResolver;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.PlacementStateResolver;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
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
import club.heiqi.qz_architect.server.ServerProjectionRegistry.PersistSink;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.ProjectionJob;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.ProjectionSettled;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.Settlement;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;

/**
 * 移除执行器：按匹配式遍历清扫这份投影已建造的块，并把材料掉落返还（蓝图 §1.2 / §1.5）。
 *
 * <p><b>为什么是"匹配式遍历"</b>：服务端不追踪"哪些块是这份投影放的"（用户 2026-09-18 裁定）。
 * 判据因此是「这一格当前的状态与蓝图期望一致」——与建造收口用的同一条判据。<b>代价</b>：玩家手放的、
 * 恰好与蓝图相同的方块也会被清掉并计入返还；用户明确裁定这个代价可以接受（匹配式判定），
 * 因此不引入弱追踪。</p>
 *
 * <p><b>两个相位 + 交付</b>：</p>
 * <ol>
 * <li>{@code SWEEP}：逐格判定匹配 → <b>只对确定要清扫的格子</b>记回滚依据 → 解析物品成本并累加 →
 * 置空；</li>
 * <li>{@code DELIVER}：把累加到的物品按身份合并，<b>每种一个堆</b>（允许超过组上限，用户裁定），
 * 掉在发起者当时的位置；容器里剩余的材料一并返还（投影马上消失，留着就是销毁）。</li>
 * </ol>
 *
 * <p><b>回滚依据为什么"边扫边记"而不是先全量快照</b>：移除只动匹配到的格子，其余格子从头到尾不变，
 * 给它们记账本是纯浪费——而且空气格在部分环境里根本取不到注册名（实测：全量快照会在空气格上抛
 * "Block has no registry name" 并让整次移除失败）。建造之所以要全量快照，是因为它在 force 模式下
 * 可能改动任意格。</p>
 *
 * <p><b>失败即回滚，掉落物一件不发</b>：清扫到一半失败会把已清扫的格子按账本逆序还原。
 * 先发一半再回滚等于凭空造物品——那是数据安全缺陷，不是体验问题。</p>
 *
 * <p><b>与 {@link ServerProjectionRegistry.BuildJob} 的关系</b>：本类是它的逆操作，骨架同构
 *（阶段机、时间预算、终态端口、回滚链），并<b>已接入</b> {@code JobLifecycle}（S9 覆盖缺口收口：
 * 相位经 {@link Stage#unifiedProgress()} 投影到统一阶段、终态经 {@link Settlement} 表达，
 * 迁移矩阵是唯一控制面）。</p>
 *
 * <p><b>剩余重复与抽取时机</b>：与 {@link MovingJob} 的<b>整份还原</b>（停机回滚与接管中止）已抽到
 * {@link TraversalRestore}；时间预算共用 {@link CellWorkBudget}，阶段机与终态端口仍是各自一份。
 * 完整骨架抽取需要同时重写两个约 500 行的类，而当前纯 JVM 覆盖不到执行体内部（空壳世界覆写了 {@code setBlock}，走不到真实 Chunk 逻辑），
 * 重构缺少验证手段——等有了实机回归手段再做，届时把本类与 {@link MovingJob} 一起改。</p>
 */
final class RemovalJob implements ProjectionJob {

    /**
     * 相位。
     *
     * <p>比建造少得多：移除没有"预检/终局化/校验"的必要——它把匹配到的格子置空，
     * 置空是否成功由随后的复查决定，不需要额外相位。</p>
     */
    enum Stage {
        /** 清扫匹配的格子：记回滚依据 → 置空（可失败，失败走回滚链）。 */
        SWEEP,
        /** 交付掉落物（一次性）。 */
        DELIVER,
        /** 失败回滚。 */
        ROLLBACK,
        /** 终态。 */
        DONE;

        /**
         * 本相位投影到统一生命周期的哪个阶段（与建造侧 {@code BuildJob.Stage.unifiedProgress()} 同形）。
         *
         * <p>清扫是"逐格写世界"＝ {@link BlueprintJobStage#ENCODING}；交付是收口
         * ＝ {@link BlueprintJobStage#FINALIZING}；回滚是 {@link BlueprintJobStage#ROLLING_BACK}。
         * {@code DONE} 不在这张表里：它只说明"结束了"，以什么方式结束由
         * {@link Settlement} 表达——把终态当普通相位投影会在真实路径上抛非法迁移（建造侧已有前车之鉴）。</p>
         */
        BlueprintJobStage unifiedProgress() {
            switch (this) {
                case SWEEP:
                    return BlueprintJobStage.ENCODING;
                case DELIVER:
                    return BlueprintJobStage.FINALIZING;
                case ROLLBACK:
                    return BlueprintJobStage.ROLLING_BACK;
                case DONE:
                    throw new IllegalStateException(
                        "DONE is a terminal phase: settle with a Settlement instead of projecting it");
                default:
                    throw new IllegalStateException("Unmapped removal phase: " + this);
            }
        }
    }

    private final EntityPlayerMP player;
    private final Projection projection;
    private final WorldServer world;
    private final PlacementBounds bounds;
    /** 区块闸门：整个足迹先备齐再碰世界（理由见 PlacementChunkGate 类注释）。 */
    private final PlacementChunkGate chunks;
    private final ScopedPlacementCursor cursor;
    private final PlacementStateResolver stateAdapter;
    private final PlacementItemCostResolver itemCostResolver;
    private final ProjectionSettled settled;
    /**
     * 落盘入口：<b>交付结算</b>要经它把"容器已清空"这一事实写进投影存档（见 {@link #deliver}）。
     *
     * <p>为什么交付必须落盘：材料返还的持久化真源就是投影容器。删档失败后玩家会重试移除，而重试时
     * 世界里已经没有可清扫的格子；此时"是否已经发过材料"只能由容器是否已清空来判断。不落盘的话，
     * 一次删档失败就会让同一份余额被反复发放。</p>
     */
    private final PersistSink persist;
    /** 回滚依据：整页溢出到临时文件的有界存储（与建造共用同一实现）。 */
    private final RollbackLedger originals;

    /**
     * 统一生命周期：迁移矩阵是流水线唯一控制面（S9 覆盖缺口收口）。
     *
     * <p>初值 {@link BlueprintJobStage#CREATED}，构造末尾（受理点）迁到 {@link BlueprintJobStage#SCANNING}
     * ——与建造侧同形，让"受理"这一跳在迁移矩阵上真实存在（第 61 路 O5）。逐格清扫投影到
     * {@link BlueprintJobStage#ENCODING}、交付到 {@link BlueprintJobStage#FINALIZING}、回滚到
     * {@link BlueprintJobStage#ROLLING_BACK}，终态由 {@link Settlement} 表达。</p>
     */
    private final JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);

    /** 累加到的掉落物（按身份聚合：与"每种物品合并成一个堆"直接对应）。 */
    private final MaterialRequirements dropped = new MaterialRequirements();

    /**
     * 被清扫容器里的内容物（玩家自己放进去的东西）的<b>清扫期暂存</b>。
     *
     * <p>清扫走"先摘 TE 再置空"，而原版 {@code BlockChest.breakBlock} 在 TE 已被摘掉时直接返回
     * （javap 实证 {@code getTileEntity} → {@code ifnull} 分支），内容物既不掉落也不报错。
     * 它们在清扫前被取出暂存，到交付阶段按<b>精确堆身份</b>并入容器责任（见 {@link #deliver}），
     * 随后随其他材料一起落盘与发放。量只与玩家实际放入量同阶，与蓝图体积无关。</p>
     *
     * <p><b>为什么清扫期不直接并账</b>：清扫还可能失败并进回滚链，而账本会把容器连内容物一起还原；
     * 那时若容器里已经记了这批东西，就与世界重复了。因此必须等过了落盘 ① 这个不可回滚的点。</p>
     */
    private final List<ItemStack> containerContents = new ArrayList<ItemStack>();

    private Stage stage = Stage.SWEEP;
    private Status failureStatus;
    private boolean aborted;
    private boolean sweepStarted;
    /** 交付结算是否已经落盘（落盘之后就不再回滚世界，见 deliver 与 fail）。 */
    private boolean deliverStarted;
    private boolean rollbackFailed;
    private long positionIndex;
    private long originalIndex;
    /**
     * 还原第二遍（metadata 与 TE）是否已开始。
     *
     * <p>第一遍还原方块本体（逆序），第二遍还原 metadata / TE（同样逆序）。两遍都可能因为列不可用而
     * 让出本 tick，因此需要显式记住"现在在哪一遍"——只看 {@code originalIndex} 分不出两遍（都在递减）。</p>
     */
    private boolean rollbackDataPass;
    private long sweptBlocks;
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

    RemovalJob(
        EntityPlayerMP player,
        Projection projection,
        WorldServer world,
        ScopedPlacementCursor cursor,
        PlacementBounds bounds,
        RunIdentity identity,
        ServerProjectionRegistry.ObservationClock observations,
        BlockIdentityResolver blockIdentity,
        PlacementStateResolver stateAdapter,
        PlacementItemCostResolver itemCostResolver,
        PersistSink persist,
        ProjectionSettled settled) throws IOException {
        this.player = player;
        this.projection = projection;
        this.world = world;
        this.cursor = cursor;
        this.bounds = bounds;
        this.identity = identity;
        this.observations = observations;
        this.chunks = PlacementChunkGate.open(world, bounds);
        this.stateAdapter = stateAdapter;
        this.itemCostResolver = itemCostResolver;
        this.persist = persist;
        this.settled = settled;
        // 账本必须在受理点就能建出来：建不出来 = 这次移除没有安全网（清掉的块还原不了）
        this.originals = new RollbackLedger(world.getSaveHandler().getWorldDirectory().toPath(), blockIdentity);
        // 受理这一跳（与建造侧同形）：初值 CREATED，受理点迁到 SCANNING——SCANNING 在这里只表示
        // "尚未写世界"的受理档（本作业没有独立的读世界相位，首个 tick 即离开）。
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
                    // 恢复侧给不出列 = 回滚确实做不下去：如实按不完整回滚收口，不无限等待、也不跳过
                    QzArchitect.LOG.error("Removal of projection " + projection.getId()
                        + " could not prepare a chunk for its rollback: " + restoreFailure);
                    complete(Status.ROLLBACK_FAILED);
                    return;
                }
            } else {
                // 区块给不出来只在前向相位里算失败：回滚相位必须能跑完（放在守卫之前时，失败成立后
                // 每 tick 都在这里早退，ROLLBACK 一次都不跑，作业永远结算不了）
                Status chunkFailure = chunks.failureStatus(false);
                if (chunkFailure != null) {
                    failAt(chunkFailure, chunks.failureX(false), bounds.minY(), chunks.failureZ(false));
                    return;
                }
                Status scopeFailure = ServerProjectionRegistry.scopeFailure(player, projection.getDimension());
                if (scopeFailure != null) {
                    fail(scopeFailure, null);
                    return;
                }
                if (player.worldObj != world) {
                    fail(Status.WORLD_CHANGED, null);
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
            QzArchitect.LOG.error("Removal of projection " + projection.getId()
                + " failed on rollback-ledger I/O", failure);
            failAndEnsureSettled(Status.SERVER_STORAGE_UNAVAILABLE, ResultDetail.none());
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Removal of projection " + projection.getId() + " failed", failure);
            failAndEnsureSettled(Status.PLACEMENT_FAILED, ResultDetail.none());
        }
    }

    private void advanceStageOnce() throws IOException {
        switch (stage) {
            case SWEEP:
                sweep(ServerProjectionRegistry.APPLY_PER_TICK);
                return;
            case DELIVER:
                deliver();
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
     * {@link Settlement} 决定（建造侧已有前车之鉴：把终态当普通相位投影会在真实路径上抛非法迁移）。</p>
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
     * 终止语义 → 统一终态。同一语义重复结算是幂等的；语义不一致则如实报错
     * （静默覆盖会让「这次到底是怎么结束的」永远查不出来）。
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
     * 有界预取：缺列让出时，把紧跟其后的若干格子的区块列提前登记，好让下一 tick 的 {@code chunksPerTick}
     * 预算被真正用满（见 {@link PlacementChunkGate} 类注释「有界预取」）。只登记需求，不读世界、不推进游标。
     */
    private void prefetch(int blockX, int blockZ) {
        chunks.prefetch(bounds, blockX, blockZ, ServerPlacementConfig.getChunksPerTick());
    }

    /**
     * 清扫：只动"当前状态与蓝图期望一致"的格子。
     *
     * <p>判据用<b>宽松档</b>（方块 + metadata + TE 存在性），不比 NBT：玩家往投影建出来的箱子里装了东西
     * 之后，那口箱子仍然该被移除——按内容比对会让它永远拆不掉。</p>
     */
    private void sweep(long budget) throws IOException {
        sweepStarted = true;
        long limit = Math.min(cursor.getVolume(), positionIndex + budget);
        while (positionIndex < limit && workBudget.tryStartCell()) {
            PlacementSlot slot = slot(positionIndex);
            int x = worldX(positionIndex);
            int y = worldY(positionIndex);
            int z = worldZ(positionIndex);
            if (!chunks.ready(x, z)) {
                // 这一列还没轮到（或刚发现已被原版卸掉并退回重新登记）：本 tick 让出，游标不动。
                // 顺带把后面的格子预取进来，下一 tick 才能用满 chunksPerTick 预算
                prefetch(x, z);
                stalled = true;
                return;
            }
            if (slot.isSupported() && matchesDesired(slot, x, y, z)) {
                // 只对确定要清扫的格子记依据：不动的格子不需要回滚依据（见类注释）
                originals.capture(world, x, y, z);
                RequiredItemStack cost = itemCostResolver.resolve(desired(slot), slot.getTileEntityData());
                if (cost != null) {
                    // 这一格当初是收过费的：清掉就要还（按格累计，最后按身份合并成每种一堆）
                    dropped.add(cost);
                }
                // 先摘 TE 再置空：直接置空会走原版 breakBlock（箱子 / 熔炉…）把容器内容物掉出来，
                // 而这类方块的材料成本已经计进本次返还 —— 等于多给玩家一份
                //（独立审查 javap 实证：Chunk.func_150807_a 先 breakBlock 再 removeTileEntity）。
                // 代价：摘掉 TE 之后原版 breakBlock 拿不到 TE（BlockChest 走 ifnull 直接返回），玩家自己
                // 放进容器的东西会静默消失——因此在摘之前先把内容物取出来暂存（第 58 路 I2）。
                collectContainerContents(x, y, z);
                world.removeTileEntity(x, y, z);
                // flags=0：不触发邻居级联——火把 / 沙 / 流体被连带破坏后不在账本里，回滚不回来
                world.setBlock(x, y, z, Blocks.air, 0, 0);
                // flags=0 同时不通知客户端，因此按本仓既有做法（BuildJob 有专门的 notify 相位）补通知
                world.markBlockForUpdate(x, y, z);
                if (!world.isAirBlock(x, y, z)) {
                    failAt(Status.PLACEMENT_FAILED, x, y, z);
                    return;
                }
                sweptBlocks++;
            }
            positionIndex++;
        }
        if (positionIndex == cursor.getVolume()) {
            enterStage(Stage.DELIVER);
        }
    }

    /**
     * 把一格容器里的内容物取出暂存（交付阶段一并返还）。
     *
     * <p><b>为什么必须先取</b>：清扫是"先摘 TE 再置空"，而原版 {@code BlockChest.breakBlock} 在 TE
     * 已被摘掉时直接返回（javap 实证 {@code ifnull} 分支）——内容物既不掉落也不报错，玩家放进去的
     * 东西会静默消失（独立审查第 58 路 I2，数据安全级）。</p>
     *
     * <p><b>为什么不在这里掉落、也不在这里并账</b>：清扫阶段还可能失败并进回滚链，而账本会把容器
     * 连内容一起还原（记的是整份 TE NBT）；若此刻已经掉过物品或把内容并进容器责任，就成了"物品发了 /
     * 账记了、世界还原"的凭空造物或重复。因此只暂存，到交付阶段（过了落盘 ① 这个不可回滚的点）
     * 才按堆侧身份并账并发放。</p>
     *
     * <p><b>覆盖边界</b>：只认 {@link IInventory}（原版箱子 / 熔炉 / 双箱等）。第三方模组自建的 TE
     * 若不走这个接口，其中的物品在"先摘 TE 再置空"下仍会静默消失——本方法不擅自猜测它们的取物方式
     * （那需要一层平台适配器），但会记一条 WARN 让运维可见（独立审查第 59 路 O5 登记的作用域边界）。</p>
     */
    private void collectContainerContents(int x, int y, int z) {
        TileEntity tileEntity = world.getTileEntity(x, y, z);
        if (tileEntity == null) {
            return;
        }
        if (!(tileEntity instanceof IInventory)) {
            // 有 TE 但取不出内容物：行为不变（仍会静默销毁），至少要让它可见（第 59 路 O5）
            QzArchitect.LOG.warn("{} at {},{},{} is not an IInventory; its contents will not be refunded",
                new Object[] { tileEntity.getClass().getName(),
                    Integer.valueOf(x), Integer.valueOf(y), Integer.valueOf(z) });
            return;
        }
        IInventory inventory = (IInventory) tileEntity;
        for (int slot = 0; slot < inventory.getSizeInventory(); slot++) {
            ItemStack stack = inventory.getStackInSlot(slot);
            if (stack == null) {
                continue;
            }
            // 取出即清槽：账本持有的原始 NBT 足以还原（回滚走 restoreData），留着会与暂存重复。
            // 暂存的堆保留自身的 NBT 引用，交付时经 MaterialIdentities.keyOf(ItemStack) 编成精确堆身份。
            inventory.setInventorySlotContents(slot, null);
            containerContents.add(stack);
        }
    }

    /**
     * 交付：把累计到的物品按身份合并成<b>每种一个堆</b>（允许超过单堆上限），掉在发起者位置。
     *
     * <p><b>返还的是什么</b>：每格发的是<b>蓝图侧</b>的 TE NBT（{@code slot.getTileEntityData()}），
     * 不是世界容器的当前内容——判定取宽松档（只比"有没有 TE"），因此玩家改装过的容器照样会被清扫。
     * 玩家后来放进容器的东西是<b>另一批</b>：清扫时由 {@link #collectContainerContents} 取出暂存，
     * 在这里按精确堆身份并账后原样返还（第 58 路 I2 之前它们被静默销毁——摘 TE 后原版
     * {@code breakBlock} 拿不到 TE）。</p>
     *
     * <p><b>退还输入（2B H4 / Q22）</b>：本次应发的材料责任 = <b>容器未消费余额（available）</b>
     * + <b>实际清扫回收（swept）</b>，容器剩下的余额照常全额返还（投影马上要从表里消失，留着就是销毁）。
     * 旧实现的 {@code extra = max(0, 清扫成本 − 容器余额)} 差额逻辑已删除：它的正确前提是"中止成品
     * 尚未扣款"，而 2B 的写前消费让这个前提不再成立——余额只记未消费部分，再取 max 就会少返。
     * 已耗损（{@code lost}）不进退款；{@code dropped} 只统计真的清扫到的方块成本。</p>
     *
     * <p>DELIVER 连同并账、发放与落盘保持一次完整结算，不在逐格 deadline 的可抢占边界内；
     * 不能在缺少持久化恢复协议时仅把发放循环拆到下一 tick。</p>
     *
     * <h3>交付责任的真源与四步排序（F3 修复要点）</h3>
     *
     * <p><b>真源</b>：本次要交付的<b>全部材料责任</b>都记在投影容器（{@link MaterialBuffer}）里，
     * 它随投影经 {@code PersistSink} 落盘。世界落物与磁盘写无法跨介质原子，因此排序的取舍是：
     * 「谁欠、欠多少」始终留在可持久化的容器里，而「发一件 = 从容器扣一件」。</p>
     * <ol>
     * <li><b>并账</b>：把清扫回收 {@code extra} 逐条 deposit 进容器——容器由此等于本次全部应发材料
     *（原余额 + 实际清扫回收，见 {@link #reconcileRefund} 的 H4 口径）；</li>
     * <li><b>落盘 ①</b>：成功之前<b>一件都不发</b>。失败即撤回并账、进普通失败回滚链（世界整份还原、
     * 容器回到调用前状态）——即「持久化失败在首次发物前完整回滚」；</li>
     * <li><b>发物 ↔ 扣账</b>：落盘 ① 成功后过点（{@link #deliverStarted}，此后不回滚世界）。逐条发放：
     * <b>发成功才</b>扣账；身份解不出（{@link MaterialIdentities#toStack} 返回 null，含精确堆指纹损坏）
     * 或世界拒收（{@code World.spawnEntityInWorld} 返回 false）的条目 <b>不扣账</b>，责任原样留在容器里。
     * 三个来源（容器原余额、清扫回收、玩家容器内容物）都已并账进容器，发放统一经 {@code toStack}，
     * 不再有"绕开物品注册表直通"的旁路；</li>
     * <li><b>落盘 ② → 删档</b>：发放结束后再落盘一次，把「已发的已扣、未发的仍在」固化；之后
     * {@code SUCCESS} 由注册表删档（删档仍在移出内存表之前，见
     * {@code ServerProjectionRegistry#onRemovalSettled}）。有未交付则按
     * {@link Status#SERVER_STORAGE_UNAVAILABLE} 收口：投影保留、可重试，重试只补容器里剩下的部分。</li>
     * </ol>
     *
     * <p><b>已发出的部分不会重发</b>：落盘 ② 已经把它们从容器里扣掉了，所以「删档失败后再 REMOVE」
     * 与「重启后重载再 REMOVE」读到的都只是未发部分。首轮的
     * {@code settleContainerBalance}（先清空容器 + 落盘、再发物）已删除：那版在发物失败或身份解不出时
     * 会把余额一并清掉，而且是为测试留的接缝。</p>
     *
     * <p><b>残余窗口（不假称 exactly-once）</b>：世界落物与磁盘写无法原子化，因此有两处精确窗口——
     * ①发放循环中途崩服：已发但尚未执行落盘 ②，重启后容器仍记着这一条，重试会再发一份；
     * ②落盘 ② 连续失败后作业按存储故障收口：内存已扣、磁盘仍是落盘 ① 的整份责任，此时重启同样会
     * 重发已发部分。可感知的普通失败（发物被拒 / 身份解不出 / 落盘失败）都能在上述排序里收敛到一致
     * 状态；两处窗口都只是「可能多给」，不会吞掉玩家材料。</p>
     *
     * <p><b>玩家容器内容物与 extra 走同一条责任链</b>：它们是带自身 NBT（附魔 / 自定义名）的
     * {@link ItemStack}，按 {@link MaterialIdentities#keyOf(ItemStack)} 的<b>精确堆身份</b>
     *（{@code stack:} 前缀，物品自身 NBT）并入容器，与 extra 一起落盘 ①、一起发放、发成功才扣。
     * 旧口径"内容物不进材料真源、发不出去只能留在作业内存里"已删除：作业对象在收口时会被注册表丢弃，
     * 留在内存等于一次普通失败（落物被拒）就把玩家的东西丢了。</p>
     */
    private void deliver() {
        MaterialBuffer buffer = projection.getBuffer();
        MaterialRequirements extra = reconcileRefund(dropped);
        // 1) 并账：把实际清扫回收全额并入容器责任 —— 容器由此等于本次全部应发材料
        //（返还 = 原余额 + 实际清扫回收，H4）。清扫回收原本只活在本作业的内存里：不并账的话，
        // 落盘 ① 之后它仍不在真源上，一次发物失败就会丢。
        for (MaterialRequirements.Entry entry : extra.entries()) {
            buffer.deposit(MaterialIdentities.keyOf(entry.getRequirement()), entry.getCount());
        }
        // 1b) 玩家容器内容物同样并入容器，但用**精确堆身份**：物品自身 NBT 完整编码（stack: 前缀），
        // 数量取堆大小。它们原先只在作业内存里，作业一销毁就彻底丢失（普通落物被拒即可触发）。
        // 这些堆是清扫阶段暂存下来的（那时还不能并账：清扫可能失败回滚，并账会让回滚后的世界与容器重复）。
        for (ItemStack stack : containerContents) {
            buffer.deposit(MaterialIdentities.keyOf(stack), stack.stackSize);
        }
        // 2) 落盘 ①：**一件未发之前**先把责任固化。失败 ⇒ 撤回本次全部并账（清扫回收 + 容器内容物）、
        // 走普通失败回滚链：世界整份还原（容器连内容物一起被账本还原）、容器回到调用前状态。
        if (!persist.persist(projection)) {
            for (MaterialRequirements.Entry entry : extra.entries()) {
                buffer.withdraw(MaterialIdentities.keyOf(entry.getRequirement()), entry.getCount());
            }
            for (ItemStack stack : containerContents) {
                buffer.withdraw(MaterialIdentities.keyOf(stack), stack.stackSize);
            }
            QzArchitect.LOG.error("Removal of projection " + projection.getId()
                + " could not persist the delivery settlement; nothing was dropped and the container"
                + " balance is kept for a retry");
            fail(Status.SERVER_STORAGE_UNAVAILABLE, ResultDetail.none());
            return;
        }
        // 3) 过点（deliverStarted）：责任已经在磁盘上。此后发出去的物品收不回来，再回滚世界就是
        // "物品发了、世界却还原"（凭空造物）——fail() 据此不再进回滚链。
        deliverStarted = true;
        boolean undelivered = false;
        List<MaterialBuffer.Entry> payout = buffer.entries();
        for (MaterialBuffer.Entry entry : payout) {
            ItemStack stack = MaterialIdentities.toStack(entry.getKey(), entry.getAmount());
            if (stack == null) {
                // 身份解不出（提供该物品的模组被移除 / 改名），或精确堆指纹损坏而**拒绝降级**：
                // **不扣账、不静默清空**。责任原样留在容器里（内存与磁盘上都在），面板读数看得到、
                // 重试还会再试——只是这次不完成。
                undelivered = true;
                QzArchitect.LOG.error("Removal of projection " + projection.getId() + " cannot restore "
                    + entry.getAmount() + "x " + entry.getKey() + " into an item stack; the material stays"
                    + " in the projection container and the removal is not completed");
                continue;
            }
            if (!spawnDrop(stack)) {
                // 世界没收下这一份（目标列不可用等）：同样不扣账，责任留在容器里等重试。
                undelivered = true;
                QzArchitect.LOG.error("Removal of projection " + projection.getId() + " could not drop "
                    + entry.getAmount() + "x " + entry.getKey() + "; the material stays in the projection"
                    + " container and the removal is not completed");
                continue;
            }
            // **发成功才扣账**：世界与真源在同一处保持一致。已发出的条目不会出现在下一次交付
            //（删档失败后的重试、或重启重载后的重试）里，因此不会重发。
            buffer.withdraw(entry.getKey(), entry.getAmount());
        }
        // 4) 落盘 ②：固化"已发的已扣、未发的仍在"，随后才允许删档（注册表在 SUCCESS 时删档，且删档在
        // 移出内存表之前）。失败重试一次；仍失败时磁盘停在落盘 ① 的整份责任上——如实记 ERROR。
        if (!persist.persist(projection) && !persist.persist(projection)) {
            QzArchitect.LOG.error("Removal of projection " + projection.getId()
                + " could not persist the delivery result; the world save still holds the pre-delivery"
                + " balance, so a restart followed by another removal may drop the delivered part again");
        }
        if (!undelivered) {
            complete(Status.SUCCESS);
            return;
        }
        // 有未交付 ⇒ 不能按 SUCCESS 收口（那会连同容器里的责任一起删档）。按存储/环境故障收口：
        // 注册表把投影退回待填充、把当前容器落盘，重试只补剩下的部分。
        QzArchitect.LOG.error("Removal of projection " + projection.getId()
            + " delivered only part of its materials; the projection is kept so a retry can pay out the rest");
        complete(Status.SERVER_STORAGE_UNAVAILABLE);
    }

    /**
     * 本次交付的<b>清扫回收输入</b>：直接返回实际清扫到的方块成本 {@code swept}。
     *
     * <p><b>为什么不再对账（2B H4 / Q22）</b>：旧口径 {@code extra = max(0, 清扫成本 − 容器余额)}
     * 的前提是"中止 / 再编辑 / 回滚路径上，已建方块的材料账还挂在容器里，而清扫又按格把它们的成本
     * 算了一遍"，因此要从容器里冲抵。2B 把消费前移到安装单元的首个世界副作用之前（§4.3）：容器里
     * 剩下的就是<b>尚未消费</b>的部分，而清扫统计的是<b>当前世界真实回收</b>的方块成本。两者是不同
     * 事实，取 max 会在余额仍非空时少返；正确口径是相加——
     * <b>退还 = 容器未消费余额（available）+ 实际清扫回收（swept）</b>，容器余额由交付阶段照常全额发放。</p>
     *
     * <p><b>本方法不改动容器</b>，也不做任何按数量/按身份的重建工作：清扫结果本身就是退还输入。
     * {@code lost}（已耗损、回收不回来的方块）不在这里，也不进退款；{@code dropped} 只统计真的清扫到的
     * 方块成本。它<b>不是"返还绝不超过玩家实付"的证明</b>：匹配式 REMOVE 不保证被清扫的每块都由本 run
     * 付费——Q22 只给显式上界：退还 ≤ 容器未消费余额 + 实际清扫回收，且退还 ≥ 0。</p>
     *
     * @param swept 本次实际清扫到的方块成本（按身份聚合），即本次退还的清扫回收输入
     * @return {@code swept} 本身；调用方随后把它并入容器、随容器一起发放
     */
    static MaterialRequirements reconcileRefund(MaterialRequirements swept) {
        return swept;
    }

    /**
     * 把一堆物品放到发起者脚下；返回世界是否真的收下了它。
     *
     * <p><b>为什么允许超过单堆上限</b>：用户 2026-09-18 裁定「每种物品合并成一个堆，允许超过组上限」
     *（与 QzMiner 的掉落处理同形）。按 maxStackSize 拆堆会让巨构的返还变成几百个实体，
     * 而玩家要的是"材料回来了"，不是"地上躺了一片"。</p>
     *
     * <p><b>返回值为什么必须看 {@code World.spawnEntityInWorld}（F3 修复要点）</b>：1.7.10 的
     * {@code World.spawnEntityInWorld} 在目标列不在内存时<b>返回 false</b> 且实体根本没进世界，
     * 而 {@code Entity.entityDropItem} 的返回值是"构造出来的实体对象"、不表达这一步的成败——
     * 旧实现据此把没落下的材料当成已交付：扣了账却没发物。这里自己构造 {@link EntityItem} 并读
     * 返回值；玩家位置落不下（离线 / 位置异常 / 该列不在内存）再退投影中心，两处都失败才如实
     * 返回 false，由 {@link #deliver} 把责任退回容器。</p>
     *
     * @return true ＝ 世界收下了这一堆（调用方据此扣账）
     */
    private boolean spawnDrop(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0) {
            // 没有东西要发：视为交付成功（否则空堆会让整个交付卡在"未交付"上）
            return true;
        }
        // 玩家位置优先；玩家已离线时实体仍落在其最后位置，与旧实现的 entityDropItem 同义
        EntityItem atPlayer = new EntityItem(world, player.posX, player.posY, player.posZ, stack);
        atPlayer.delayBeforeCanPickup = 40;
        try {
            if (world.spawnEntityInWorld(atPlayer)) {
                return true;
            }
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.warn("Could not drop the removed materials at the player;"
                + " falling back to the projection center", failure);
        }
        return dropAtProjectionCenter(stack);
    }

    /** 兜底落点：投影中心（玩家位置收不下时）。返回值同样是"世界是否真的收下"。 */
    private boolean dropAtProjectionCenter(ItemStack stack) {
        EntityItem entity = new EntityItem(
            world,
            (bounds.minX() + bounds.maxX() + 1) / 2.0D,
            bounds.minY(),
            (bounds.minZ() + bounds.maxZ() + 1) / 2.0D,
            stack);
        entity.delayBeforeCanPickup = 40;
        try {
            return world.spawnEntityInWorld(entity);
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Could not drop the removed materials at the projection center", failure);
            return false;
        }
    }

    /** 逆序还原已清扫的格子。掉落物不发（发了再回滚 = 凭空造物品）。 */
    private void rollback(long budget) throws IOException {
        if (rollbackDataPass) {
            restoreBlockData(budget);
            return;
        }
        int processed = 0;
        while (originalIndex >= 0L && processed < budget && workBudget.tryStartCell()) {
            long readIndex = originalIndex;
            RollbackLedger.Record original;
            try {
                original = originals.get(readIndex);
            } catch (IOException | RuntimeException | LinkageError failure) {
                rollbackFailed = true;
                QzArchitect.LOG.error("Removal rollback could not process ledger record " + readIndex, failure);
                // 读不回来的记录没法还原，游标只能前进——否则会永远卡在同一条上
                originalIndex--;
                processed++;
                continue;
            }
            if (!chunks.readyForRestore(original.getX(), original.getZ())) {
                // F1：列还不可用 → 让出本 tick，**游标不动**、这一条不还原。跳过它就等于把它永久留在
                // 被清掉的状态（那正是"报 ROLLBACK_FAILED 顺手丢账本"的更坏版本）。
                stalled = true;
                return;
            }
            originalIndex--;
            try {
                if (!original.restoreBlock(world)) {
                    rollbackFailed = true;
                }
                // 还原走的是 flags=0：不补通知的话，客户端会一直显示"被清掉"的样子
                world.markBlockForUpdate(original.getX(), original.getY(), original.getZ());
            } catch (RuntimeException | LinkageError failure) {
                rollbackFailed = true;
                QzArchitect.LOG.error("Removal rollback could not process ledger record " + readIndex, failure);
            }
            processed++;
        }
        if (originalIndex < 0L) {
            // 两遍之间立即让出；下一 tick 沿同一恢复链继续 metadata / TE。
            rollbackDataPass = true;
            originalIndex = originals.size() - 1L;
        }
    }

    /** 还原第二遍：metadata 与 TE，同样按格数和 deadline 分片；缺列时让出且游标不动。 */
    private void restoreBlockData(long budget) {
        int processed = 0;
        while (originalIndex >= 0L && processed < budget && workBudget.tryStartCell()) {
            long readIndex = originalIndex;
            RollbackLedger.Record original;
            try {
                original = originals.get(readIndex);
            } catch (IOException | RuntimeException | LinkageError failure) {
                rollbackFailed = true;
                QzArchitect.LOG.error("Removal rollback finalization failed at record " + readIndex, failure);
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
                QzArchitect.LOG.error("Removal rollback finalization failed at record " + readIndex, failure);
            }
            processed++;
        }
        if (originalIndex >= 0L) {
            return;
        }
        QzArchitect.LOG.info("Removal rollback restored {} block(s) for projection {}",
            Long.valueOf(originals.size()), Long.valueOf(projection.getId()));
        complete(rollbackFailed ? Status.ROLLBACK_FAILED : failureStatus);
    }

    /** 观测域进度：与建造同一条 realtime 通道、同一个投影读数。 */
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
            : ProgressStage.REMOVE;
        long total = restoring ? originals.size() : cursor.getVolume();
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
            : ProgressStage.REMOVE;
        long total = restoring ? originals.size() : cursor.getVolume();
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
            // 清扫回收的件数不是"本运行消费的材料"：报未知而不是拿回收量冒充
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
            // 蓝图这里是空的：空气不是"投影建出来的块"，没有东西可清——
            // 这条判据与 force 无关（force 管的是"能不能覆盖非 air"，不是"要不要清空气"）
            return false;
        }
        ResolvedState target = desired(slot);
        if (world.getBlock(x, y, z) != target.getBlock()
            || world.getBlockMetadata(x, y, z) != target.getMetadata()) {
            return false;
        }
        TileEntityData data = slot.getTileEntityData();
        // 宽松档：只比对"有没有 TE"，不比 NBT（箱子被装过东西仍然该被移除）
        return (world.getTileEntity(x, y, z) != null) == (data != null);
    }

    private ResolvedState desired(PlacementSlot slot) {
        try {
            return stateAdapter.resolve(slot.getState());
        } catch (IOException failure) {
            throw new IllegalStateException("Removal target state cannot be resolved", failure);
        }
    }

    private PlacementSlot slot(long index) {
        try {
            return cursor.get(index);
        } catch (IOException failure) {
            throw new IllegalStateException("Removal cursor cannot read slot " + index, failure);
        }
    }

    private int worldX(long index) {
        return (int) ((long) bounds.minX() + cursor.domainX(index));
    }

    private int worldY(long index) {
        return (int) ((long) bounds.minY() + cursor.domainY(index));
    }

    private int worldZ(long index) {
        return (int) ((long) bounds.minZ() + cursor.domainZ(index));
    }

    private void failAt(Status status, int x, int y, int z) {
        fail(status, ResultDetail.position(x, y, z));
    }

    private void fail(Status status, ResultDetail detail) {
        if (stage == Stage.DONE || stage == Stage.ROLLBACK) {
            return;
        }
        failureStatus = status;
        if (deliverStarted) {
            // 交付已经开始：已发出的物品收不回来，此时回滚世界等于"物品发了、世界却还原"（凭空造物）。
            // 如实留 ERROR 并按失败码收口，让运维能定位这次不完全的收尾。
            QzArchitect.LOG.error("Removal of projection " + projection.getId()
                + " failed after the delivery had started (" + status
                + "); the swept world stays swept and the already dropped items stay dropped");
            complete(status);
            return;
        }
        if (sweepStarted) {
            // 已经动过世界：必须回滚（先区块收尾，再逐条还原）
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
     * 相位不动、永不结算、投影永远停在"移除中"（独立审查第 61 路 I1 实证：注入非法迁移后全仓
     * 484 例全绿，只有"回滚相位必须在有限 tick 内收口"的探针变红）。这里补上收口。</p>
     */
    private void failAndEnsureSettled(Status status, ResultDetail detail) {
        if (stage == Stage.DONE) {
            return;
        }
        if (stage == Stage.ROLLBACK) {
            // **回滚自身抛出**（不是前向异常）：不能再让位——同一处每 tick 抛出会让作业永不结算，
            // 投影永远停在"移除中"。如实按不完整回滚收口（第 63 路 O2 的口径保留在这里）。
            QzArchitect.LOG.error("Removal job " + projection.getId()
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
            // **迁移异常**：这次失败连"进入回滚"都没完成（{@code enterStage} 先改相位、再迁生命周期，
            // 所以不能只看 stage）。生命周期的唯一控制面已经坏了，回滚链上的相位迁移同样会抛——继续
            // 让位只会每 tick 重抛、永不结算，因此如实按不完整回滚收口（第 62 路 O2 的口径保留在这里）。
            QzArchitect.LOG.error("Removal job " + projection.getId()
                + " failed to enter its failure path", failure);
            complete(Status.ROLLBACK_FAILED);
            return;
        }
        if (enteredRollback) {
            // **前向异常已成功进入回滚**：把推进权交还 tick 循环，让回滚真实执行。这里若像旧实现那样
            // 顺手 complete(ROLLBACK_FAILED)，就等于"一条都没还原就宣布回滚失败"，把可恢复的账本整份丢掉（F2）。
            return;
        }
        // 走到这里说明 fail() 判定无需回滚（尚未扫过世界 / 交付已开始），它已自行收口
    }

    /** 终态：投影表由注册表处理（成功 → 删档并移出表；失败 → 退回待填充）。 */
    private void complete(Status status) {
        stage = Stage.DONE;
        // 生命周期投影是内部记账、回报是作业结论：任何一方失败都不该吞掉另一方（建造侧同口径）
        try {
            settle(ServerProjectionRegistry.settlementOf(status));
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Removal job " + projection.getId()
                + " could not project " + status + " onto the unified lifecycle", failure);
            forceTerminalStage();
        }
        try {
            settled.settled(status, status == Status.SUCCESS ? RunPhase.DONE : RunPhase.FAILED,
                sweptBlocks, ResultDetail.none());
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Could not report the terminal state of the removal job for projection "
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
            QzArchitect.LOG.error("Removal job " + projection.getId()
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
     * 旧实现无论还原成败一律 {@link Settlement#ABANDONED}，于是"回滚没做完"被记成 CANCELLED。
     *</p>
     *
     * @param worldRestored 世界是否已被完整还原
     */
    private void settleAbandonedFor(boolean worldRestored) {
        try {
            settle(worldRestored ? Settlement.ABANDONED : Settlement.FAILURE);
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Removal job " + projection.getId()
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
        if (!sweepStarted) {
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
        // 这条路径有意不回滚世界（调用方裁定），因此世界停在"已清扫一半"的中间态——按 FAILURE 收口，
        // 不能记成"已还原、只是没回执"的 ABANDONED（与 BuildJob.abandonForServerStop 同一条判据）。
        settleAbandonedFor(false);
        // 中止不落终态：调用方（取消 / 再编辑）自己负责投影的状态与告知
    }

    @Override
    public void releaseResources() {
        try {
            originals.close();
        } catch (IOException failure) {
            QzArchitect.LOG.warn("Could not release the removal rollback ledger", failure);
        }
    }

    @Override
    public long requestId() {
        return projection.getId();
    }

    @Override
    public String scopeDescription() {
        return bounds.minX() + "," + bounds.minY() + "," + bounds.minZ()
            + ".." + bounds.maxX() + "," + bounds.maxY() + "," + bounds.maxZ();
    }

    @Override
    public File worldDirectory() {
        return world.getSaveHandler().getWorldDirectory();
    }

    /**
     * 停机时的同步回滚：清扫过的格子逐条还原。<b>没有清扫过就不需要回滚</b>（返回 null）。
     *
     * <p>掉落物在 {@code DELIVER} 之前不会产生，因此停机回滚不需要"收回物品"——这正是把交付放在
     * 最后一个相位的意义。</p>
     */
    @Override
    public RollbackNotice rollbackImmediatelyForServerStop() {
        if (!sweepStarted) {
            stage = Stage.DONE;
            settleAbandonedFor(true);
            return null;
        }
        boolean failed = TraversalRestore.restoreAll(world, originals, chunks);
        stage = Stage.DONE;
        settleAbandonedFor(!failed);
        if (failed) {
            QzArchitect.LOG.error("Server-stop removal rollback for projection {} was incomplete",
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
            bounds.minX(),
            bounds.minY(),
            bounds.minZ(),
            bounds.maxX(),
            bounds.maxY(),
            bounds.maxZ(),
            sweptBlocks,
            incomplete ? RollbackNotice.Kind.ROLLBACK_INCOMPLETE : RollbackNotice.Kind.ROLLBACK_COMPLETE,
            Operation.REMOVE,
            phase,
            null,
            System.currentTimeMillis());
    }
}
