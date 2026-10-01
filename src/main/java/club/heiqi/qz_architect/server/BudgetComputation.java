package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.capture.CaptureWorkPlan;
import club.heiqi.qz_architect.blueprint.execution.CellPrefetchFeed;
import club.heiqi.qz_architect.blueprint.execution.OwnerMailbox;
import club.heiqi.qz_architect.blueprint.execution.ReadPump;
import club.heiqi.qz_architect.blueprint.execution.WorkPlan;
import club.heiqi.qz_architect.blueprint.execution.WorkSlice;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.placement.BlueprintStateCursor;
import club.heiqi.qz_architect.blueprint.projection.BudgetSnapshot;
import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;

/**
 * 与 BUILD 生命周期独立的全域预算任务；片提交同时推进贡献表和规范源序前缀。
 *
 * <p>与 BUILD 共用组闭合判据，固定生存有效目标；组内所有成员预检后只在锚点计完整需求。
 * 不读取世界、权限或玩家供料；不可解释格使本世代 FAILED，绝不 skip 后发布完整预算。
 * 取消位与 Projection 的世代/前缀共同拒绝删除、接管或规则失效后的迟到提交。</p>
 */
final class BudgetComputation {

    private static final int CELLS_PER_SLICE = 4096;
    /**
     * 受限预取窗口（§6.6）：已发出未提交读取的上限。消费节拍是每片一个 cell（16³ 格），
     * 窗口 4 提供约四片的读取提前量；与蓝图大小无关，不随巨构扩张。
     */
    private static final int PREFETCH_WINDOW = 4;
    private final Projection projection;
    private final OrthogonalTransform transform;
    private final BlueprintStateCursor cursor;
    private final MinecraftContentRules states;
    private final club.heiqi.qz_architect.blueprint.model.BlueprintHeader sourceHeader;
    private final club.heiqi.qz_architect.integration.minecraft.PlacementAssemblyRules assemblies;
    private final club.heiqi.qz_architect.integration.minecraft.PlacementTargetResolver targets;
    private final BudgetEnvironment environment;
    private final BudgetEnvironment.Snapshot snapshot;
    private final long generation;
    private boolean cancelled;
    /**
     * 扫描遍历计划：与预取供给用同一套 cell 序与边缘裁剪（{@link CaptureWorkPlan}），
     * 因此「消费到哪个 cell」恒等于「预取到哪个 cell」。
     */
    private final WorkPlan plan;
    private IndexedBlueprint definition;
    /** 定义来源的受限异步预取供给（IO 域持有来源租约）；内存来源为 null（§6.7 直接读取）。 */
    private CellPrefetchFeed feed;
    /**
     * 索引读取的串行 IO 执行域（§6.5「文件读写／索引」）；null = 同步路径（内存来源、纯 JVM 夹具）。
     *
     * <p>非 null 时 owner <b>不</b>自己读盘：推进挂到 IO 域，owner 只排空回执。</p>
     */
    private final ReadPump pump;
    /** 最近一次定义租约释放失败的可读原因；成功释放或本无租约时为 null（供清理路径留痕与追踪）。 */
    private String releaseFailure;

    /** 同步路径（内存来源与纯 JVM 夹具）：不建预取，或由 owner 自己按协作预算推进。 */
    BudgetComputation(Projection projection, CellSource blueprint, MinecraftContentRules states,
        BudgetEnvironment environment, BudgetEnvironment.Snapshot snapshot) {
        this(projection, blueprint, states, environment, snapshot, null);
    }

    /**
     * @param pump 索引读取的串行 IO 执行域（§6.5）；null = 在 owner 线程内同步推进（仅内存来源或夹具）
     */
    BudgetComputation(Projection projection, CellSource blueprint, MinecraftContentRules states,
        BudgetEnvironment environment, BudgetEnvironment.Snapshot snapshot, ReadPump pump) {
        this.pump = pump;
        this.projection = projection;
        this.transform = projection.getTransform();
        this.plan = new CaptureWorkPlan(blueprint.getHeader());
        BlueprintStateCursor checked = new BlueprintStateCursor(blueprint);
        this.states = states;
        this.sourceHeader = blueprint.getHeader();
        this.assemblies = new club.heiqi.qz_architect.integration.minecraft.PlacementAssemblyRules(states);
        this.targets = new club.heiqi.qz_architect.integration.minecraft.PlacementTargetResolver(states);
        this.environment = environment;
        this.snapshot = snapshot;
        this.generation = projection.getBudget().getGeneration();
        if (checked.getVolume() != projection.getBudget().getExpectedVolume()) {
            throw new IllegalArgumentException("Budget volume does not match blueprint");
        }
        if (blueprint instanceof IndexedBlueprint) {
            definition = ((IndexedBlueprint) blueprint).retain();
            // 游标必须持有预算自己的租约，不能借用随后会关闭的 BUILD 句柄。预取供给接管
            // 该租约的归还责任（§6.7 IO 域持有来源租约），游标经它只消费按序就绪的 cell。
            this.feed = new CellPrefetchFeed(definition, definition, PREFETCH_WINDOW, new OwnerMailbox());
            this.cursor = new BlueprintStateCursor(feed);
        } else {
            // 内存来源直接读取（§6.7）：没有定位 IO 与解码抢跑的余地，不建预取。
            this.cursor = new BlueprintStateCursor(blueprint);
        }
    }

    /** null 只表示伙伴尚未就绪；不可恢复组不计需求，安全与实现错误保留 cause 向任务失败通道传播。 */
    private MaterialPrice priceAt(BlueprintContent source, long x, long y, long z) throws IOException {
        // §5.2：明确忽略与未观察的位置不进入材料需求。位置是否有权威内容由捕获记录决定，调色板里的
        // 原状态只用于保留身份，不能拿来计价，否则忽略位置会凭空产生需求（流体尤其会在计价处失败）。
        // 这与「未知状态不得降格为免费」不冲突：那里是内容性质未知，这里是该位置本就不参与需求。
        club.heiqi.qz_architect.blueprint.capture.CaptureCell capture = cursor.getCaptureCell(x, y, z);
        if (capture != null && capture.kind() != club.heiqi.qz_architect.blueprint.capture.CaptureCell.Kind.OBSERVED) {
            return MaterialPrice.free();
        }
        if (source.getState().isEmpty()) return MaterialPrice.free();
        BlueprintContent transformed = recoverable(assemblies.transform(source, transform), "transform budget member");
        if (transformed == null) return MaterialPrice.free();
        club.heiqi.qz_architect.blueprint.model.RelativeOffset offset = states.relations(source).partner(source);
        BlueprintContent transformedPartner = null;
        if (offset != null) {
            long px = Math.addExact(x, offset.x()), py = Math.addExact(y, offset.y()), pz = Math.addExact(z, offset.z());
            if (px < 0 || py < 0 || pz < 0 || px >= sourceHeader.getSizeX()
                || py >= sourceHeader.getSizeY() || pz >= sourceHeader.getSizeZ()) {
                return MaterialPrice.free();
            }
            BlueprintContent partner = companionContent(px, py, pz);
            if (partner == null) return null;
            transformedPartner = recoverable(assemblies.transform(partner, transform), "transform budget partner");
            if (transformedPartner == null) return MaterialPrice.free();
            if (!assemblies.completePair(source, partner) || !assemblies.completePair(transformed, transformedPartner)) {
                return MaterialPrice.free();
            }
        }
        club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget target =
            recoverable(targets.prepareMaterialBudget(transformed), "prepare budget target");
        if (target == null) return MaterialPrice.free();
        BlueprintContent effective = target.getContent();
        if (transformedPartner != null) {
            club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget partner =
                recoverable(targets.prepareMaterialBudget(transformedPartner), "prepare budget partner");
            if (partner == null || !assemblies.completePair(effective, partner.getContent())) return MaterialPrice.free();
        }
        // 组需求由规范锚点提供；每个成员仍独立过完整的安全、恢复和模式准备校验。
        if (!assemblies.providesGroupPrice(effective)) return MaterialPrice.free();
        ResolvedBlockState resolved = states.resolve(effective);
        if (resolved == null) throw new IOException("Unresolved effective budget target");
        return supported(states.cost(effective, resolved), "price effective budget target");
    }

    private BlueprintContent companionContent(long x, long y, long z) throws IOException {
        if (feed == null) return cursor.getContent(x, y, z);
        long linearIndex = Math.addExact(x, Math.multiplyExact(sourceHeader.getSizeX(),
            Math.addExact(z, Math.multiplyExact(y, sourceHeader.getSizeZ()))));
        long cellIndex = cursor.cellIndexOf(linearIndex);
        if (!feed.requestCompanion(cellIndex)) return null;
        club.heiqi.qz_architect.blueprint.model.CubicCell cell = feed.getCompanion(cellIndex);
        int cx = (int) (x % 16), cy = (int) (y % 16), cz = (int) (z % 16);
        return new BlueprintContent(cell.getState(cx, cy, cz), cell.getComponents(
            club.heiqi.qz_architect.blueprint.model.CubicCell.localIndex(cx, cy, cz)));
    }

    private static <T> T recoverable(ConversionResult<T> result, String operation) throws IOException {
        if (result.kind() == ConversionResult.Kind.FAILED) return supported(result, operation);
        return result.kind() == ConversionResult.Kind.SUPPORTED ? result.value() : null;
    }

    private static <T> T supported(ConversionResult<T> result, String operation) throws IOException {
        if (result.kind() != ConversionResult.Kind.SUPPORTED) {
            throw new IOException("Could not " + operation + ": " + result.diagnostic(), result.cause());
        }
        return result.value();
    }

    Projection projection() {
        return projection;
    }

    boolean environmentChanged() {
        return !projection.getTransform().equals(transform) || environment.current() != snapshot;
    }

    /** 撤销推进并尝试收敛定义租约；close 失败时租约责任保留（见 {@link #releaseDefinition()}），可重试。 */
    void cancel() {
        cancelled = true;
        releaseDefinition();
    }

    boolean isDone() {
        BudgetSnapshot budget = projection.getBudget();
        boolean done = cancelled || budget.getGeneration() != generation || budget.getStatus() != BudgetStatus.PARTIAL;
        // done 只说明「不再推进」；此处顺带发起一次幂等的租约释放，失败时责任仍在本对象上等重试。
        if (done) releaseDefinition();
        return done;
    }

    /**
     * 收敛定义租约：<b>close 成功才撤销责任</b>。
     *
     * <p><b>失败语义</b>：close 抛出时<b>保留 {@code definition}</b> 并记下 {@link #releaseFailure()}，
     * 由注册表的撤销点（stopNow / clearBudgets / cancelBudget 等）保留登记、做有界重试——绝不
     * {@code finally} 置 null 把仍在重试责任中的租约丢掉（那会让溢出临时件与索引句柄无声泄漏）。
     * 与 {@code BuildJob.releaseDefinition} 同一口径：责任收敛成功才撤销登记。</p>
     *
     * <p><b>重试为什么安全</b>：{@code IndexedBlueprint.close} 幂等——租约计数只扣一次，最后一份释放
     * 失败时同一租约仍可重试清理（见其类注释）；{@code PagedRecordStore.close} 同样把「禁止读写」与
     * 「清理完成」分开，载体关闭失败保留重试责任。因此重复调用本方法就是重试。</p>
     *
     * @return true 表示租约责任已收敛（本无租约或 close 成功），登记方可撤销
     */
    boolean releaseDefinition() {
        if (feed == null && definition == null) return true;
        try {
            if (feed != null) {
                // feed 接管了来源租约的归还责任（§6.7）；它的 close 幂等、失败保留责任可重试，
                // 归还的就是同一份 definition 租约（成功后下面的 close 是幂等空操作）。
                feed.close();
                feed = null;
            }
            if (definition != null) {
                definition.close();
            }
            definition = null;
        } catch (IOException | RuntimeException | LinkageError failure) {
            // 失败原因可追踪：留在本对象上（releaseFailure）并进日志，重试成功即清除。
            releaseFailure = failure.toString();
            QzArchitect.LOG.warn("Could not release the budget definition index; the lease is retained for retry",
                failure);
            return false;
        }
        releaseFailure = null;
        return true;
    }

    /** @return 定义租约责任是否已收敛（本无租约或 close 已成功）；false ＝ 登记不得撤销 */
    boolean isConverged() {
        return feed == null && definition == null;
    }

    /** @return 最近一次租约释放失败的可读原因；无失败或收敛成功后为 null */
    String releaseFailure() {
        return releaseFailure;
    }

    /** 扫描游标：已扫描格数 → (cell 序, cell 内局部格序)。 */
    private static final class ScanCursor {
        private long cell;
        private long offset;
    }

    /**
     * 把「已扫描格数」定位回扫描游标（片间续扫与恢复续算共用同一映射）。
     *
     * <p>按 cell 序累加各 cell 的有效格数（边缘裁剪已含在计划里），每片只调用一次；cell 数由蓝图
     * 尺寸决定，不在逐格热路径上。</p>
     */
    private ScanCursor locateScanCursor(long scannedCells) {
        ScanCursor located = new ScanCursor();
        long remaining = scannedCells;
        while (located.cell < plan.sliceCount()) {
            long volume = sliceVolume(located.cell);
            if (remaining < volume) {
                break;
            }
            remaining -= volume;
            located.cell++;
        }
        located.offset = remaining;
        return located;
    }

    /** @return 该 cell 在蓝图内的有效格数（边缘 cell 的裁剪已由计划给出） */
    private long sliceVolume(long cellIndex) {
        WorkSlice slice = plan.slice(cellIndex);
        return Math.multiplyExact(
            Math.multiplyExact(slice.maxX() - slice.minX() + 1L, slice.maxY() - slice.minY() + 1L),
            slice.maxZ() - slice.minZ() + 1L);
    }

    /** @return 本片是否实际提交了预算进度或失败；保存与广播由注册表拥有。 */
    boolean step(CellWorkBudget work) {
        if (!work.hasTimeLeft() || isDone() || environmentChanged()) {
            return false;
        }
        long prefix = projection.getBudget().getScannedPrefix();
        long next = prefix;
        Map<MaterialRequirement, Long> contribution = new LinkedHashMap<MaterialRequirement, Long>();
        Map<FluidRequirement, Long> fluids = new LinkedHashMap<>();
        try {
            // 定义尚未完成时只推进校验，绝不发布半份输入的预算或把未就绪当空 cell。
            if (definition != null && !definition.isReady()) {
                while (!definition.isReady() && work.tryStartCell()) definition.advance();
                if (!definition.isReady()) return false;
            }
            if (feed != null) {
                // 校验完成后启动受限预取（幂等）。owner 只做两件事：把推进挂到 IO 域、排空已到的回执；
                // 读取本身不得在本线程发生——「文件读写／索引」属 SERIAL_IO（§6.5），主线程只消费
                // 就绪结果（§6.7）。pump 为空只在内存来源或纯 JVM 夹具上出现。
                feed.start();
                if (pump != null) {
                    feed.requestAdvance(pump, PREFETCH_WINDOW);
                } else {
                    feed.advance(work);
                }
                feed.drainReady();
            }
            int scanned = 0;
            // 扫描顺序与预取单元同源：按 cell 序推进、cell 内按局部格序（§6.6「仅提交当前期望的
            // 序号」）。线性格序在 16³ 边界回绕，cell 序号会反复回退——旧实现据此判 isCellReady
            // 会在换行处永远等不到该 cell（预取按单调契约已淘汰它且不再补发），预算因此无法收敛。
            ScanCursor scan = locateScanCursor(prefix);
            WorkSlice cellSlice = null;
            long cellDx = 0L;
            long cellDy = 0L;
            long cellDz = 0L;
            while (next < cursor.getVolume() && scanned < CELLS_PER_SLICE && work.tryStartCell()) {
                if (scan.cell >= plan.sliceCount()) {
                    break;
                }
                if (cellSlice == null || cellSlice.ordinal() != scan.cell) {
                    cellSlice = plan.slice(scan.cell);
                    cellDx = cellSlice.maxX() - cellSlice.minX() + 1L;
                    cellDy = cellSlice.maxY() - cellSlice.minY() + 1L;
                    cellDz = cellSlice.maxZ() - cellSlice.minZ() + 1L;
                }
                if (feed != null && !feed.isCellReady(scan.cell)) {
                    // 预取尚未按位交付到本格：读取仍在 IO 域路上。保存已扫进度等下一片——
                    // 「主线程只消费就绪结果」（§6.7）；未就绪是推进节拍，不是读取失败。
                    break;
                }
                // cell 内局部格序：x 最快、z 次、y 最慢（与全局线性格序同轴序，格内序确定）。
                long localX = cellSlice.minX() + scan.offset % cellDx;
                long localZ = cellSlice.minZ() + scan.offset / cellDx % cellDz;
                long localY = cellSlice.minY() + scan.offset / (cellDx * cellDz);
                BlueprintContent sourceContent = cursor.getContent(localX, localY, localZ);
                MaterialPrice price = priceAt(sourceContent, localX, localY, localZ);
                if (price == null) break; // 伙伴仍在同一串行 IO 端口读取；当前格不提交、不计价。
                for (FluidRequirement fluid : price.fluidRequirements()) {
                    fluids.put(fluid, Math.addExact(fluids.getOrDefault(fluid, 0L), fluid.units()));
                }
                for (Map.Entry<MaterialRequirement, Long> item : price.requirements().entrySet()) {
                    MaterialRequirement key = item.getKey();
                    contribution.put(key, Math.addExact(contribution.getOrDefault(key, 0L), item.getValue()));
                }
                next++;
                scanned++;
                scan.offset++;
                if (scan.offset == cellDx * cellDy * cellDz) {
                    scan.cell++;
                    scan.offset = 0L;
                }
            }
            if (next == prefix || cancelled || environmentChanged()) {
                return false;
            }
            return projection.advanceBudget(generation, prefix, next, contribution, fluids);
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            if (cancelled || environmentChanged()) {
                return false;
            }
            boolean failed = projection.failBudget(generation, prefix);
            if (failed) {
                QzArchitect.LOG.warn("Could not compute full-blueprint budget for projection "
                    + projection.getId() + " at source index " + next, failure);
            }
            return failed;
        } finally {
            isDone(); // 完成或世代失效时立即释放独立定义租约。
        }
    }
}
