package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.placement.BlueprintStateCursor;
import club.heiqi.qz_architect.blueprint.projection.BudgetSnapshot;
import club.heiqi.qz_architect.blueprint.projection.BudgetStatus;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.TransformResult;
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
    private final Projection projection;
    private final OrthogonalTransform transform;
    private final BlueprintStateCursor cursor;
    private final LegacyBlockStateAdapter states;
    private final MinecraftTileEntityDataAdapter tileEntities;
    private final PlacementItemCostResolver costs;
    private final BudgetEnvironment environment;
    private final BudgetEnvironment.Snapshot snapshot;
    private final long generation;
    private boolean cancelled;
    private IndexedBlueprint definition;

    BudgetComputation(Projection projection, CellSource blueprint, LegacyBlockStateAdapter states,
        MinecraftTileEntityDataAdapter tileEntities, PlacementItemCostResolver costs,
        BudgetEnvironment environment, BudgetEnvironment.Snapshot snapshot) {
        this.projection = projection;
        this.transform = projection.getTransform();
        BlueprintStateCursor checked = new BlueprintStateCursor(blueprint);
        this.states = states;
        this.tileEntities = tileEntities;
        this.costs = costs;
        this.environment = environment;
        this.snapshot = snapshot;
        this.generation = projection.getBudget().getGeneration();
        if (checked.getVolume() != projection.getBudget().getExpectedVolume()) {
            throw new IllegalArgumentException("Budget volume does not match blueprint");
        }
        if (blueprint instanceof IndexedBlueprint) {
            definition = ((IndexedBlueprint) blueprint).retain();
            // 游标必须持有预算自己的租约，不能借用随后会关闭的 BUILD 句柄。
            this.cursor = new BlueprintStateCursor(definition);
        } else {
            this.cursor = new BlueprintStateCursor(blueprint);
        }
    }

    Projection projection() {
        return projection;
    }

    boolean environmentChanged() {
        return !projection.getTransform().equals(transform) || environment.current() != snapshot;
    }

    void cancel() {
        cancelled = true;
        releaseDefinition();
    }

    boolean isDone() {
        BudgetSnapshot budget = projection.getBudget();
        boolean done = cancelled || budget.getGeneration() != generation || budget.getStatus() != BudgetStatus.PARTIAL;
        if (done) releaseDefinition();
        return done;
    }

    /** @return 本片是否实际提交了预算进度或失败；保存与广播由注册表拥有。 */
    boolean step(CellWorkBudget work) {
        if (!work.hasTimeLeft() || isDone() || environmentChanged()) {
            return false;
        }
        long prefix = projection.getBudget().getScannedPrefix();
        long next = prefix;
        Map<MaterialKey, Long> contribution = new LinkedHashMap<MaterialKey, Long>();
        try {
            // 定义尚未完成时只推进校验，绝不发布半份输入的预算或把未就绪当空 cell。
            if (definition != null && !definition.isReady()) {
                while (!definition.isReady() && work.tryStartCell()) definition.advance();
                if (!definition.isReady()) return false;
            }
            int scanned = 0;
            while (next < cursor.getVolume() && scanned < CELLS_PER_SLICE && work.tryStartCell()) {
                BlueprintContent sourceContent = cursor.getContent(next);
                ComponentData sourceData = sourceContent.getComponent(ComponentData.BLOCK_ENTITY);
                // 变换头颅等实现也会解码 NBT，原始与变换后 payload 都经过运行态限额。
                PlacementTileEntityValidation.validatePayload(tileEntities, sourceData);
                TransformResult transformed = states.transform(sourceContent,
                    transform);
                if (!transformed.isSupported()) {
                    throw new IOException("Unsupported budget state at source index " + next);
                }
                ResolvedState state = states.resolve(transformed.getState());
                if (state == null) {
                    throw new IOException("Unresolved budget state at source index " + next);
                }
                PlacementTileEntityValidation.validate(tileEntities, state, transformed.getContent().getComponent(ComponentData.BLOCK_ENTITY));
                RequiredItemStack required = costs.resolve(state, transformed.getContent().getComponent(ComponentData.BLOCK_ENTITY));
                if (required != null) {
                    MaterialKey key = MaterialIdentities.keyOf(required);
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

    private void releaseDefinition() {
        if (definition == null) return;
        try {
            definition.close();
        } catch (IOException failure) {
            QzArchitect.LOG.warn("Could not release budget definition index", failure);
        } finally {
            definition = null;
        }
    }
}
