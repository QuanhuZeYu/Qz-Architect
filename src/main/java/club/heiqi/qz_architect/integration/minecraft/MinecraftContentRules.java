package club.heiqi.qz_architect.integration.minecraft;

import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerTransaction;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.projection.MaterialAllocation;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import club.heiqi.qz_architect.blueprint.projection.SettlementRecord;
import club.heiqi.qz_architect.blueprint.projection.TransferKey;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import club.heiqi.qz_architect.blueprint.adapter.Capability;
import club.heiqi.qz_architect.blueprint.adapter.ContentMigration;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ContentTransform;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.fluid.FluidCapturePolicy;
import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.adapter.RuleSnapshot;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 一次创建/准备/预算/安装共用的内容规则会话；未声明能力及明确拒绝都不回落其它贡献者。 */
public final class MinecraftContentRules implements PlacementStateResolver {
    private final RuleSnapshot snapshot;
    private final TrustedComponentServices trusted;

    public MinecraftContentRules(RuleSnapshot snapshot) {
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
        RuleSnapshot.Selection<TrustedComponentServices> binding = snapshot.select(
            TrustedComponentServices.CAPABILITY, TrustedComponentServices.ID, MinecraftContentCapabilities.OBSERVATION);
        if (binding.kind() != RuleSnapshot.SelectionKind.SELECTED) throw new IllegalArgumentException("Missing trusted component binding");
        trusted = binding.implementation();
    }
    /** 将有界流体义务规划为来源可搬运的精确物品；不扣料、不写账或世界。 */
    public Map<MaterialRequirement, Long> planFluidSupply(
        Map<MaterialRequirement, Long> ordinary,
        Map<FluidRequirement, Long> fluids,
        MaterialBuffer buffer) {
        Map<MaterialRequirement, Long> wanted =
            new LinkedHashMap<>(ordinary);
        Map<MaterialIdentity, Long> stock = new LinkedHashMap<>();
        for (MaterialBuffer.Entry entry : buffer.entries()) {
            stock.put(entry.getKey(), buffer.availableOf(entry.getKey()));
        }
        MaterialAllocation allocation =
            MaterialAllocation.plan(ordinary, stock);
        for (MaterialRequirement item : ordinary.keySet()) {
            for (Map.Entry<MaterialIdentity, Long> paid
                : allocation.forRequirement(item).entrySet()) stock.put(paid.getKey(), stock.get(paid.getKey()) - paid.getValue());
        }
        for (Map.Entry<FluidRequirement, Long> entry : fluids.entrySet()) {
            FluidRequirement fluid = entry.getKey();
            if (entry.getValue() % fluid.units() != 0L) throw new IllegalArgumentException("Partial fluid obligation");
            long left = entry.getValue() / fluid.units();
            Set<MaterialIdentity> candidates =
                new LinkedHashSet<>(stock.keySet());
            Set<MaterialIdentity> sourceCandidates = new LinkedHashSet<>();
            for (ContributionDescriptor<?> descriptor : snapshot.descriptors()) {
                if (!descriptor.capability().equals(MinecraftContentCapabilities.FLUID_CONTAINER)) continue;
                for (ContentId id : descriptor.selection().ids()) {
                    RuleSnapshot.Selection<MinecraftFluidContainerAdapter> selected = snapshot.select(
                        MinecraftContentCapabilities.FLUID_CONTAINER, id, MinecraftContentCapabilities.OBSERVATION);
                    if (selected.kind() == RuleSnapshot.SelectionKind.SELECTED) {
                        sourceCandidates.addAll(selected.implementation().supplyCandidates(fluid));
                    }
                }
            }
            candidates.addAll(sourceCandidates);
            MaterialIdentity fallback = null;
            for (MaterialIdentity candidate : candidates) {
                if (freezeFluidContainer(candidate, fluid,
                    TransferKey.of("supply-plan")).kind()
                    != ConversionResult.Kind.SUPPORTED) continue;
                if (fallback == null || !sourceCandidates.contains(fallback) && sourceCandidates.contains(candidate)) {
                    fallback = candidate;
                }
                long use = Math.min(left, stock.getOrDefault(candidate, 0L));
                if (use == 0L) continue;
                MaterialRequirement item =
                    MaterialRequirement.exact(candidate);
                wanted.put(item, Math.addExact(wanted.getOrDefault(item, 0L), use));
                stock.put(candidate, stock.get(candidate) - use);
                left -= use;
                if (left == 0L) break;
            }
            if (left > 0L) {
                if (fallback == null) throw new IllegalArgumentException("No supported fluid supply container: " + fluid.fluid());
                MaterialRequirement item =
                    MaterialRequirement.exact(fallback);
                wanted.put(item, Math.addExact(wanted.getOrDefault(item, 0L), left));
            }
        }
        return wanted;
    }

    /** 由本 run 的冻结快照解释容器，不在 BUILD 编排层识别具体物品。 */
    public ConversionResult<FluidContainerTransaction> freezeFluidContainer(
        MaterialIdentity supply,
        FluidRequirement requirement,
        TransferKey key) {
        RuleSnapshot.Selection<MinecraftFluidContainerAdapter> selected = snapshot.select(
            MinecraftContentCapabilities.FLUID_CONTAINER, supply.getType(), MinecraftContentCapabilities.OBSERVATION);
        if (selected.kind() != RuleSnapshot.SelectionKind.SELECTED) return ConversionResult.unclaimed();
        return PlacementContainerTransaction.freeze(selected.implementation(), supply, requirement, key,
            new SettlementRecord.Origin(
                selected.descriptor().id().toString(), selected.descriptor().fingerprint(), snapshot.revision()));
    }

    @Override public boolean isLiquid(ResolvedBlockState state) {
        if (state == null || state.getBlock() == null) return false;
        return state.getBlock().getMaterial() != null && state.getBlock().getMaterial().isLiquid();
    }
    public RuleSnapshot snapshot() { return snapshot; }

    /**
     * 放置侧的源判定与捕获侧同一入口：只有该身份在快照中选中了 FLUID_SOURCE 能力才可能证明为源。
     * 目标解释不读世界，观察坐标恒为原点，能力实现不得依赖坐标。
     */
    @Override public FluidSourceObservation observeFluid(ContentId id, ResolvedBlockState state) throws IOException {
        Objects.requireNonNull(id, "id");
        if (!isLiquid(state)) return null;
        RuleSnapshot.Selection<MinecraftContentCapabilities.FluidSource> selection = snapshot.select(
            MinecraftContentCapabilities.FLUID_SOURCE, id, MinecraftContentCapabilities.OBSERVATION);
        if (selection.kind() != RuleSnapshot.SelectionKind.SELECTED) return null;
        return Objects.requireNonNull(selection.implementation().observe(
            new MinecraftContentObservation(id, state, new ComponentData[0], 0, 0, 0)), "fluid source observation");
    }

    /** Minecraft 规则层只编排显式迁移；候选结果的 LOSSY/FAILED 语义交给上层策略保留。 */
    public club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintContent> migrate(
        BlueprintContent content, SourceManifest origin, EnvironmentManifest target,
        List<? extends ContentMigration> migrations) throws IOException {
        return ContentMigration.firstClaimed(content, origin, target, migrations);
    }

    public MinecraftTileEntityDataAdapter components() { return trusted.adapter; }
    public club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy policy() { return trusted.policy; }

    public BlueprintContent capture(World world, int x, int y, int z) throws IOException {
        Block block = world.getBlock(x, y, z);
        if (block == Blocks.air) return new BlueprintContent(BlueprintState.empty(), new ComponentData[0]);
        Object name = block == null ? null : Block.blockRegistry.getNameForObject(block);
        if (name == null) throw new IOException("Unregistered host content at capture position");
        ContentId id = ContentId.parse(name.toString());
        RuleSnapshot.Selection<MinecraftContentCapabilities.Capture> selected = snapshot.select(
            MinecraftContentCapabilities.CAPTURE, id, MinecraftContentCapabilities.OBSERVATION);
        MinecraftContentCapabilities.Capture encoder = selected(selected, "capture", id);
        int metadata = world.getBlockMetadata(x, y, z);
        ComponentData componentData = trusted.adapter.capture(world.getTileEntity(x, y, z));
        MinecraftContentObservation observation = new MinecraftContentObservation(id,
            new ResolvedBlockState(block, metadata), componentData == null ? new ComponentData[0]
                : new ComponentData[] { componentData }, x, y, z);
        BlueprintContent result = supported(encoder.capture(observation), "capture", id);
        // 创建可以保存未知组件，但只对已支持格式执行可信NBT验证；存储预算不因未知而取消。
        trusted.policy.requireComponentCount(result.getComponents().length);
        long bytes = 0L;
        for (ComponentData component : result.getComponents()) {
            bytes = trusted.policy.consumeCellComponentPayloadBytes(bytes, component.size());
            if (MinecraftTileEntityDataAdapter.supports(component)) trusted.adapter.validate(component);
        }
        if (block.getMaterial() != null && block.getMaterial().isLiquid()) {
            result = fluidDisposition(id, observation, result);
        }
        return result;
    }

    /** 液体在捕获侧只接受可证明的源；流动、下落与无法判定的液体转为显式忽略并保留原始内容。 */
    private BlueprintContent fluidDisposition(ContentId id, MinecraftContentObservation observation,
        BlueprintContent captured) throws IOException {
        RuleSnapshot.Selection<MinecraftContentCapabilities.FluidSource> selection = snapshot.select(
            MinecraftContentCapabilities.FLUID_SOURCE, id, MinecraftContentCapabilities.OBSERVATION);
        if (selection.kind() != RuleSnapshot.SelectionKind.SELECTED) {
            // Mod 液体不是"猜测删除"，而是明确忽略并保留原始内容（设计 §5.1）：诊断直接指出声明入口，
            // 让 Mod 作者知道该绑定 MinecraftContentCapabilities.FLUID_SOURCE 才能判定源性质。
            return FluidCapturePolicy.preserveUnprovable(captured,
                "没有宿主声明该液体的源流体判定能力（Mod 液体需绑定 FLUID_SOURCE 能力）");
        }
        MinecraftContentCapabilities.FluidSource sources = Objects.requireNonNull(
            selection.implementation(), "fluid source implementation");
        return FluidCapturePolicy.preserveIfProven(
            Objects.requireNonNull(sources.observe(observation), "fluid source observation"), captured);
    }

    public ResolvedBlockState resolve(BlueprintContent content) throws IOException {
        ConversionResult<ResolvedBlockState> result = restoration(content);
        return result.kind() == ConversionResult.Kind.SUPPORTED ? result.value() : null;
    }

    /** 保留能力结果供变换与恢复检查消费；安装端的 nullable 解析接口不承担诊断传递。 */
    public ConversionResult<ResolvedBlockState> restoration(BlueprintContent content) throws IOException {
        if (content.getState().isEmpty()) return ConversionResult.supported(new ResolvedBlockState(Blocks.air, 0));
        validate(content);
        RuleSnapshot.Selection<MinecraftContentCapabilities.Resolve> selection = select(MinecraftContentCapabilities.RESOLVE, content);
        if (selection.kind() != RuleSnapshot.SelectionKind.SELECTED) return ConversionResult.unsupported("No content restoration capability for " + content.getSchema() + "; 请重新捕获蓝图");
        ConversionResult<ResolvedBlockState> result = Objects.requireNonNull(selection.implementation().resolve(content), "restoration result");
        if (result.kind() == ConversionResult.Kind.FAILED) throw failure(result, "resolve");
        if (result.kind() != ConversionResult.Kind.SUPPORTED) return result;
        ResolvedBlockState state = result.value();
        // 解释来自快照，注册对象可用性来自提交时的宿主；失效对象不能继续用于世界写。
        Object name = state.getBlock() == null ? null : Block.blockRegistry.getNameForObject(state.getBlock());
        if (state.getBlock() != Blocks.air && (name == null || Block.blockRegistry.getObject(name) != state.getBlock())) {
            throw new IOException("Resolved block is no longer registered");
        }
        return result;
    }

    public ConversionResult<BlueprintContent> transform(BlueprintContent content, OrthogonalTransform transform) throws IOException {
        validateComponents(content, true);
        if (content.getState().isEmpty()) return ConversionResult.supported(content);
        for (ComponentData component : content.getComponents()) {
            if (!MinecraftTileEntityDataAdapter.supports(component)) return ConversionResult.unsupported("Unsupported component schema: " + component.getId());
        }
        RuleSnapshot.Selection<ContentTransform> selection = select(MinecraftContentCapabilities.TRANSFORM, content);
        if (selection.kind() != RuleSnapshot.SelectionKind.SELECTED) return ConversionResult.unsupported("No content transform capability for " + content.getSchema() + "; 请重新捕获蓝图");
        ConversionResult<BlueprintContent> result = Objects.requireNonNull(selection.implementation().transform(content, transform), "transform result");
        if (result.kind() == ConversionResult.Kind.FAILED) throw failure(result, "transform");
        if (result.kind() == ConversionResult.Kind.SUPPORTED) {
            validate(result.value());
            // SUPPORTED 不能悄悄丢掉输入的组件身份；有损结果由外层策略处理。
            for (ComponentData component : content.getComponents()) {
                if (result.value().getComponent(component.getId()) == null) {
                    throw new IOException("Supported transform dropped component " + component.getId());
                }
            }
            // 恒等变换也必须证明能恢复；能解释几何不代表拥有重建运行上下文的能力。
            ConversionResult<ResolvedBlockState> restored = restoration(result.value());
            switch (restored.kind()) {
                case UNCLAIMED: return ConversionResult.unclaimed();
                case UNSUPPORTED: return ConversionResult.unsupported(restored.diagnostic());
                case LOSSY: return ConversionResult.lossy(result.value(), restored.losses(), restored.diagnostic());
                case SUPPORTED: break;
                default: throw new IOException("Unexpected restoration result: " + restored.kind());
            }
        }
        return result;
    }

    /** 能力缺失只用于拒绝后的组定位；成功恢复仍要求关系能力明确存在。 */
    public boolean hasRelations(BlueprintContent content) {
        return content.getState().isEmpty() || select(MinecraftContentCapabilities.RELATIONS, content).kind()
            == RuleSnapshot.SelectionKind.SELECTED;
    }

    public ContentRelations relations(BlueprintContent content) throws IOException {
        if (content.getState().isEmpty()) return EMPTY_RELATIONS;
        return selected(select(MinecraftContentCapabilities.RELATIONS, content), "relations", content.getState().getType());
    }

    @Override public boolean isCompatibleAssembly(BlueprintContent first, BlueprintContent second) throws IOException {
        return new PlacementAssemblyRules(this).completePair(first, second);
    }

    @Override public boolean isContainer(BlueprintContent content, ResolvedBlockState state) throws IOException {
        if (content.getState().isEmpty()) return false;
        boolean classified = selected(select(MinecraftContentCapabilities.CLASSIFY, content),
            "classification", content.getState().getType()).isContainer(content, state);
        // CLASSIFY 只能增加容器身份，不能覆盖该会话已经冻结的安全门。
        return trusted.isContainer(state) || classified;
    }

    public ConversionResult<MaterialPrice> cost(BlueprintContent content, ResolvedBlockState state) throws IOException {
        if (content.getState().isEmpty() || state.getBlock() == Blocks.air) return ConversionResult.supported(MaterialPrice.free());
        validate(content);
        RuleSnapshot.Selection<MinecraftContentCapabilities.Cost> selection = select(MinecraftContentCapabilities.COST, content);
        switch (selection.kind()) {
            case UNCLAIMED:
            case UNSUPPORTED_SCHEMA:
            case UNSUPPORTED_ENVIRONMENT:
                return ConversionResult.unsupported("Material cost capability " + selection.kind() + " for " + content.getState().getType());
            case SELECTED:
                break;
            default:
                throw new IllegalStateException("Unexpected material cost selection: " + selection.kind());
        }
        ConversionResult<MaterialPrice> result = Objects.requireNonNull(selection.implementation().cost(content, state), "cost result");
        if (result.kind() != ConversionResult.Kind.SUPPORTED) return result;
        MaterialPrice price = result.value();
        for (RequiredItemStack item : price.items()) {
            Object name = net.minecraft.item.Item.itemRegistry.getNameForObject(item.getItem());
            if (name == null || net.minecraft.item.Item.itemRegistry.getObject(name) != item.getItem()) {
                throw new IOException("Priced item is no longer registered");
            }
        }
        return result;
    }

    @Override public void validate(BlueprintContent content) throws IOException {
        validateComponents(content, false);
    }

    private void validateComponents(BlueprintContent content, boolean allowUnknown) throws IOException {
        ComponentData[] components = content.getComponents();
        trusted.policy.requireComponentCount(components.length);
        long bytes = 0L;
        for (ComponentData component : components) {
            bytes = trusted.policy.consumeCellComponentPayloadBytes(bytes, component.size());
            if (!allowUnknown || MinecraftTileEntityDataAdapter.supports(component)) trusted.adapter.validate(component);
        }
    }
    private <T> RuleSnapshot.Selection<T> select(Capability<T> capability, BlueprintContent content) {
        return snapshot.select(capability, content.getState().getType(), content.getSchema());
    }
    private static <T> T selected(RuleSnapshot.Selection<T> selection, String operation, ContentId id) throws IOException {
        if (selection.kind() != RuleSnapshot.SelectionKind.SELECTED) throw new IOException("Unsupported " + operation + ": " + id);
        return selection.implementation();
    }
    private static <T> T supported(ConversionResult<T> result, String operation, ContentId id) throws IOException {
        Objects.requireNonNull(result, "conversion result");
        if (result.kind() == ConversionResult.Kind.FAILED) throw failure(result, operation);
        if (result.kind() != ConversionResult.Kind.SUPPORTED) throw new IOException(operation + " rejected " + id + ": " + result.diagnostic());
        return result.value();
    }
    private static IOException failure(ConversionResult<?> result, String operation) {
        return new IOException("Content " + operation + " failed", result.cause());
    }
    private static final ContentRelations EMPTY_RELATIONS = new ContentRelations() {
        public RelativeOffset partner(BlueprintContent content) { return null; }
        public RelativeOffset groupPartner(BlueprintContent content) { return null; }
        public boolean compatible(BlueprintContent first, BlueprintContent second) { return false; }
        public boolean canonicalAnchor(BlueprintContent content) { return true; }
    };
}
