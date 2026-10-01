package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Objects;

import net.minecraft.block.Block;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;

import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.placement.ComponentApplyPort;
import club.heiqi.qz_architect.blueprint.placement.EffectOutcome;
import club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget;
import club.heiqi.qz_architect.blueprint.placement.ObservedWorldCell;
import club.heiqi.qz_architect.blueprint.placement.PlacementObservationPort;
import club.heiqi.qz_architect.blueprint.placement.PlacementPreparationPort;
import club.heiqi.qz_architect.blueprint.placement.PreparationResult;
import club.heiqi.qz_architect.blueprint.placement.PropertyRestorePort;
import club.heiqi.qz_architect.blueprint.placement.StateInstallPort;
import club.heiqi.qz_architect.blueprint.placement.TargetProbePort;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ComponentChange;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/**
 * 放置作业的 Minecraft 宿主动作桥；复用状态与 NBT 适配器，集中观察、效果提交及诊断。
 *
 * <p>仅供所属世界的逻辑主线程调用，一个作业持有一个实例。调用者先保证区块可用，
 * 再完成权限、容器门控与首写前收费；本桥不加载区块、不持有账本、不决定业务终态。
 * 效果回执区分准备拒绝与已进入宿主调用；保留原始异常，不回读世界将已接受的写调用改判为失败。</p>
 *
 * <p>这是宿主内部装配面，带平台类型的签名不作为无平台公共 API。
 * observation 只记录当前判断本来就读到的事实，供退款诊断使用；不是跨 tick 的世界缓存，
 * 更不是提交凭据。调用者在新判断、进入写调用和异常收敛时清空它。</p>
 */
public final class MinecraftPlacementWorldBridge implements PlacementObservationPort, PlacementPreparationPort,
    StateInstallPort, PropertyRestorePort, ComponentApplyPort, TargetProbePort {

    private final World world;
    private final PlacementStateResolver states;
    private final MinecraftTileEntityDataAdapter tileEntities;
    private final BlockIdentityResolver identities;
    private Block observedBlock;
    private int observedMetadata;
    private boolean observedMetadataKnown;

    public MinecraftPlacementWorldBridge(World world, PlacementStateResolver states,
        MinecraftTileEntityDataAdapter tileEntities, BlockIdentityResolver identities) {
        this.world = Objects.requireNonNull(world, "world");
        this.states = Objects.requireNonNull(states, "states");
        this.tileEntities = Objects.requireNonNull(tileEntities, "tileEntities");
        this.identities = Objects.requireNonNull(identities, "identities");
    }

    public void clearObservation() {
        observedBlock = null;
        observedMetadataKnown = false;
    }

    public Block observedBlock() {
        return observedBlock;
    }

    public int observedMetadata() {
        return observedMetadata;
    }

    public boolean observedMetadataKnown() {
        return observedMetadataKnown;
    }

    public boolean isAir(int x, int y, int z) {
        return world.isAirBlock(x, y, z);
    }

    public boolean isEmpty(int x, int y, int z) {
        return world.isAirBlock(x, y, z) && world.getTileEntity(x, y, z) == null;
    }

    /**
     * 破坏一个当前方块并捕获其掉落；掉落只返回给服务端编排层，桥不直接投递玩家背包。
     * 调用者必须在同一逻辑主线程完成容器入账，失败时按 MAY_HAVE_CHANGED 保留现场责任。
     */
    public RemovalResult removeAndCollect(int x, int y, int z) {
        clearObservation();
        try {
            Block block = world.getBlock(x, y, z);
            if (block == null || world.isAirBlock(x, y, z)) {
                return RemovalResult.noChange();
            }
            int metadata = world.getBlockMetadata(x, y, z);
            List<ItemStack> drops = block.getDrops(world, x, y, z, metadata, 0);
            if (!world.setBlockToAir(x, y, z)) {
                return RemovalResult.rejected(drops);
            }
            world.markBlockForUpdate(x, y, z);
            return RemovalResult.removed(drops);
        } catch (RuntimeException | LinkageError | StackOverflowError failure) {
            return RemovalResult.failed(failure);
        }
    }

    /** 平台掉落结果；不可变快照避免调用方修改宿主返回列表。 */
    public static final class RemovalResult {
        public enum Acceptance { NO_CHANGE, REMOVED, REJECTED, FAILED }
        private final Acceptance acceptance;
        private final List<ItemStack> drops;
        private final Throwable cause;
        private RemovalResult(Acceptance acceptance, List<ItemStack> drops, Throwable cause) {
            this.acceptance = acceptance;
            this.drops = Collections.unmodifiableList(new ArrayList<ItemStack>(drops));
            this.cause = cause;
        }
        public static RemovalResult noChange() { return new RemovalResult(Acceptance.NO_CHANGE, Collections.<ItemStack>emptyList(), null); }
        private static RemovalResult removed(List<ItemStack> drops) { return new RemovalResult(Acceptance.REMOVED, drops == null ? Collections.<ItemStack>emptyList() : drops, null); }
        private static RemovalResult rejected(List<ItemStack> drops) { return new RemovalResult(Acceptance.REJECTED, drops == null ? Collections.<ItemStack>emptyList() : drops, null); }
        private static RemovalResult failed(Throwable cause) { return new RemovalResult(Acceptance.FAILED, Collections.<ItemStack>emptyList(), cause); }
        public Acceptance acceptance() { return acceptance; }
        public List<ItemStack> drops() { return drops; }
        public Throwable cause() { return cause; }

        /** 将宿主掉落聚合为材料身份；不修改容器，也不吞掉无法识别的物品。 */
        public Map<club.heiqi.qz_architect.blueprint.projection.MaterialIdentity, Long> materialIdentities() {
            Map<club.heiqi.qz_architect.blueprint.projection.MaterialIdentity, Long> result =
                new LinkedHashMap<club.heiqi.qz_architect.blueprint.projection.MaterialIdentity, Long>();
            for (ItemStack drop : drops) {
                if (drop == null || drop.stackSize <= 0) continue;
                club.heiqi.qz_architect.blueprint.projection.MaterialIdentity key = MaterialIdentities.keyOf(drop);
                long before = result.containsKey(key) ? result.get(key).longValue() : 0L;
                result.put(key, Long.valueOf(Math.addExact(before, (long) drop.stackSize)));
            }
            return Collections.unmodifiableMap(result);
        }
    }

    @Override
    public PreparationResult prepare(BlueprintContent content) {
        try {
            ResolvedBlockState target = states.resolve(content);
            return target == null ? PreparationResult.unsupported()
                : PreparationResult.supported(states.isLiquid(target), states.isContainer(content, target));
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private ResolvedBlockState resolve(BlueprintContent content) {
        try {
            return states.resolve(content);
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    /**
     * 未经有效目标准备的探测（REMOVE 等）：流动/下落等非源液体目标没有可比较的源语义，答"不匹配"，
     * 调用方据此跳过该格而不清理现场；{@link #matches} 与写前比较对这类目标仍严格拒绝。
     */
    @Override
    public boolean probeTarget(int x, int y, int z, BlueprintContent content, Comparison comparison) {
        Objects.requireNonNull(comparison, "comparison");
        ResolvedBlockState target = resolve(content);
        if (target == null) throw new IllegalArgumentException("Unsupported placement target");
        if (states.isLiquid(target)) {
            FluidSourceObservation wanted = fluidOf(content.getState().getType(), target);
            if (wanted == null || !wanted.isReliableSource()) return false;
        }
        return matchTarget(x, y, z, content, comparison);
    }

    /** APPLY 写前比较：只看状态（液体按源语义），不读组件。 */
    public boolean matchesStateBeforeWrite(ObservedWorldCell cell, EffectivePlacementTarget target) {
        Objects.requireNonNull(cell, "cell");
        Objects.requireNonNull(target, "target");
        return matchTarget(cell.x(), cell.y(), cell.z(), target.getContent(), Comparison.STATE_BEFORE_WRITE);
    }

    /** VERIFY 与跳过判定的单一入口：按有效目标冻结的比较方式观察该格此刻是否满足。 */
    @Override
    public boolean matches(ObservedWorldCell cell, EffectivePlacementTarget target) {
        Objects.requireNonNull(cell, "cell");
        Objects.requireNonNull(target, "target");
        return matchTarget(cell.x(), cell.y(), cell.z(), target.getContent(), target.getComparison());
    }

    /**
     * 目标的流体解释：非液体为 null；液体按同一解释快照观察源性质（无判定能力时也为 null）。
     *
     * @throws IllegalArgumentException 目标无法解析
     */
    public FluidSourceObservation targetFluid(EffectivePlacementTarget target) {
        BlueprintContent content = Objects.requireNonNull(target, "target").getContent();
        ResolvedBlockState resolved = resolve(content);
        if (resolved == null) throw new IllegalArgumentException("Unsupported placement target");
        return fluidOf(content.getState().getType(), resolved);
    }

    private boolean matchTarget(int x, int y, int z, BlueprintContent content, Comparison comparison) {
        Objects.requireNonNull(comparison, "comparison");
        ResolvedBlockState target = resolve(content);
        if (target == null) throw new IllegalArgumentException("Unsupported placement target");
        if (states.isLiquid(target)) {
            // 液体只有源目标可比较；流动/下落目标本应在准备阶段排除，送到这里即拒绝，不答成"已满足"。
            FluidSourceObservation wanted = fluidOf(content.getState().getType(), target);
            if (wanted == null || !wanted.isReliableSource()) {
                throw new IllegalArgumentException("Non-source fluid target cannot be matched");
            }
            return matchesFluidSource(x, y, z, wanted.fluid());
        }
        return comparison == Comparison.STATE_BEFORE_WRITE ? matchesStateBeforeWrite(x, y, z, target)
            : matches(x, y, z, target, content.getComponent(ComponentData.BLOCK_ENTITY),
                comparison);
    }

    /** 世界格按源语义满足目标流体：任何可证明为同一流体源的状态都算（原版流动水的 0 级也是水源）。 */
    private boolean matchesFluidSource(int x, int y, int z, ContentId fluid) {
        Block block = world.getBlock(x, y, z);
        int metadata = world.getBlockMetadata(x, y, z);
        observedBlock = block;
        observedMetadata = metadata;
        observedMetadataKnown = true;
        if (block == null) return false;
        ResolvedBlockState actual = new ResolvedBlockState(block, metadata);
        if (!states.isLiquid(actual)) return false;
        String name = identities.nameOf(block);
        if (name == null) return false;
        FluidSourceObservation seen = fluidOf(ContentId.parse(name), actual);
        return seen != null && seen.isReliableSource() && seen.fluid().equals(fluid);
    }

    private FluidSourceObservation fluidOf(ContentId id, ResolvedBlockState state) {
        if (!states.isLiquid(state)) return null;
        try {
            return states.observeFluid(id, state);
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    /** APPLY 的事前比较保留两次读取；不与有效目标比较的短路规则混用。 */
    private boolean matchesStateBeforeWrite(int x, int y, int z, ResolvedBlockState target) {
        Block block = world.getBlock(x, y, z);
        int metadata = world.getBlockMetadata(x, y, z);
        observedBlock = block;
        observedMetadata = metadata;
        observedMetadataKnown = true;
        return block == target.getBlock() && metadata == target.getMetadata();
    }

    /** 门控后的比较方式由作业传入；方块不同时不补读 metadata，metadata 不同时不读 TE。 */
    private boolean matches(int x, int y, int z, ResolvedBlockState target, ComponentData data, Comparison comparison) {
        Block block = world.getBlock(x, y, z);
        observedBlock = block;
        if (block != target.getBlock()) return false;
        int metadata = world.getBlockMetadata(x, y, z);
        observedMetadata = metadata;
        observedMetadataKnown = true;
        return metadata == target.getMetadata()
            && (comparison == Comparison.EXACT_COMPONENT ? matchesTileEntity(x, y, z, data)
                : (world.getTileEntity(x, y, z) != null) == (comparison == Comparison.HOST_COMPONENT_PRESENCE
                    ? target.getBlock().hasTileEntity(target.getMetadata()) : data != null));
    }

    @Override
    public EffectOutcome installState(int x, int y, int z, BlueprintContent content) {
        return stateEffect(x, y, z, content, false);
    }

    @Override
    public EffectOutcome restoreProperties(int x, int y, int z, BlueprintContent content) {
        return stateEffect(x, y, z, content, true);
    }

    private EffectOutcome stateEffect(int x, int y, int z, BlueprintContent content, boolean restore) {
        ResolvedBlockState target;
        try {
            target = states.resolve(content);
            if (target == null) return EffectOutcome.rejected(EffectOutcome.SideEffect.NOT_ENTERED);
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            return EffectOutcome.failed(EffectOutcome.SideEffect.NOT_ENTERED, failure);
        }
        clearObservation();
        try {
            return restore ? states.restoreMetadata(world, x, y, z, target) : states.place(world, x, y, z, target);
        } catch (RuntimeException | LinkageError | StackOverflowError failure) {
            return EffectOutcome.failed(EffectOutcome.SideEffect.MAY_HAVE_CHANGED, failure);
        }
    }

    /** 仅执行核心明确允许的效果；旧适配器的 null 移除仅在桥内部生成。 */
    @Override
    public EffectOutcome applyComponent(int x, int y, int z, ComponentChange change) {
        if (change == null || !ComponentData.BLOCK_ENTITY.equals(change.getId())) {
            return EffectOutcome.failed(EffectOutcome.SideEffect.NOT_ENTERED,
                new IllegalArgumentException("Unsupported component change"));
        }
        ComponentData data = change.getKind() == ComponentChange.Kind.REMOVE ? null : change.getReplacement();
        clearObservation();
        try {
            return tileEntities.apply(world, x, y, z, data) ? EffectOutcome.accepted()
                : EffectOutcome.rejected(EffectOutcome.SideEffect.MAY_HAVE_CHANGED);
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            return EffectOutcome.failed(EffectOutcome.SideEffect.MAY_HAVE_CHANGED, failure);
        }
    }

    private boolean matchesTileEntity(int x, int y, int z, ComponentData data) {
        try {
            return tileEntities.matches(world, x, y, z, data);
        } catch (IOException failure) {
            throw new IllegalStateException("Could not verify blueprint TileEntity NBT", failure);
        }
    }

    public void notifyClient(int x, int y, int z) {
        world.markBlockForUpdate(x, y, z);
    }

    public String describeExpected(ResolvedBlockState target, ComponentData data, boolean restoreTileEntity)
        throws IOException {
        String te = data == null ? "none" : !restoreTileEntity ? "ignored" : tileEntities.describe(data);
        return blockName(target.getBlock()) + "/" + target.getMetadata() + " te=" + te;
    }

    public String describeActual(int x, int y, int z) {
        Block block = world.getBlock(x, y, z);
        if (block == null) {
            return world.isAirBlock(x, y, z) ? "minecraft:air/0 te=none" : "unknown";
        }
        String te = tileEntities.describe(world, x, y, z);
        return blockName(block) + "/" + world.getBlockMetadata(x, y, z)
            + " te=" + (te == null ? "none" : te);
    }

    private String blockName(Block block) {
        if (block == null) return "minecraft:air";
        String name = identities.nameOf(block);
        return name == null ? "unknown" : name;
    }
}
