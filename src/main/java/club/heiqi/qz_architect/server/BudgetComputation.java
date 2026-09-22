package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.execution.CellPrefetchFeed;
import club.heiqi.qz_architect.blueprint.execution.OwnerMailbox;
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
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;

/**
 * 与 BUILD 生命周期独立的全域预算任务；片提交同时推进贡献表和规范源序前缀。
 *
 * <p>不使用放置游标的组完整性筛选，不读取世界、权限或模式供料。每格只问“必须放时”的同源成本，
 * 包括原有免费上半/无物品形态规则；不可解释格使本世代 FAILED，绝不 skip 后发布完整预算。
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
    private final MinecraftTileEntityDataAdapter tileEntities;
    private final BudgetEnvironment environment;
    private final BudgetEnvironment.Snapshot snapshot;
    private final long generation;
    private boolean cancelled;
    private IndexedBlueprint definition;
    /** 定义来源的受限异步预取供给（IO 域持有来源租约）；内存来源为 null（§6.7 直接读取）。 */
    private CellPrefetchFeed feed;
    /** 最近一次定义租约释放失败的可读原因；成功释放或本无租约时为 null（供清理路径留痕与追踪）。 */
    private String releaseFailure;

    BudgetComputation(Projection projection, CellSource blueprint, MinecraftContentRules states,
        BudgetEnvironment environment, BudgetEnvironment.Snapshot snapshot) {
        this.projection = projection;
        this.transform = projection.getTransform();
        BlueprintStateCursor checked = new BlueprintStateCursor(blueprint);
        this.states = states;
        this.tileEntities = states.components();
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

    /** @return 本片是否实际提交了预算进度或失败；保存与广播由注册表拥有。 */
    boolean step(CellWorkBudget work) {
        if (!work.hasTimeLeft() || isDone() || environmentChanged()) {
            return false;
        }
        long prefix = projection.getBudget().getScannedPrefix();
        long next = prefix;
        Map<MaterialRequirement, Long> contribution = new LinkedHashMap<MaterialRequirement, Long>();
        try {
            // 定义尚未完成时只推进校验，绝不发布半份输入的预算或把未就绪当空 cell。
            if (definition != null && !definition.isReady()) {
                while (!definition.isReady() && work.tryStartCell()) definition.advance();
                if (!definition.isReady()) return false;
            }
            if (feed != null) {
                // 校验完成后启动受限预取（幂等）：IO 侧补满窗口，owner 排空回执进入就绪缓存。
                feed.start();
                feed.advance(work);
                feed.drainReady();
            }
            int scanned = 0;
            while (next < cursor.getVolume() && scanned < CELLS_PER_SLICE && work.tryStartCell()) {
                if (feed != null && !feed.isCellReady(cursor.cellIndexOf(next))) {
                    // 预取尚未按位交付到本格：读取仍在 IO 域路上。保存已扫进度等下一片——
                    // 「主线程只消费就绪结果」（§6.7）；未就绪是推进节拍，不是读取失败。
                    break;
                }
                BlueprintContent sourceContent = cursor.getContent(next);
                ComponentData sourceData = sourceContent.getComponent(ComponentData.BLOCK_ENTITY);
                // 变换头颅等实现也会解码 NBT，原始与变换后 payload 都经过运行态限额。
                PlacementTileEntityValidation.validatePayload(tileEntities, sourceData);
                ConversionResult<BlueprintContent> transformed = states.transform(sourceContent,
                    transform);
                if (transformed.kind() != ConversionResult.Kind.SUPPORTED) {
                    throw new IOException("Unsupported budget state at source index " + next);
                }
                ResolvedState state = states.resolve(transformed.value());
                if (state == null) {
                    throw new IOException("Unresolved budget state at source index " + next);
                }
                PlacementTileEntityValidation.validate(tileEntities, state, transformed.value().getComponent(ComponentData.BLOCK_ENTITY));
                RequiredItemStack required = states.cost(transformed.value(), state);
                if (required != null) {
                    MaterialRequirement key = MaterialIdentities.requirementOf(required);
                    Long current = contribution.get(key);
                    contribution.put(key, Long.valueOf(Math.addExact(current == null ? 0L : current.longValue(), 1L)));
                }
                next++;
                scanned++;
            }
            if (next == prefix || cancelled || environmentChanged()) {
                return false;
            }
            return projection.advanceBudget(generation, prefix, next, contribution);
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
