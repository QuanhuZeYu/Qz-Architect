package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry;
import club.heiqi.qz_architect.blueprint.adapter.BoundContribution;
import club.heiqi.qz_architect.blueprint.adapter.Capability;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ContentSelection;
import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.adapter.ContributionRegistry;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.adapter.RuleSnapshot;
import club.heiqi.qz_architect.blueprint.adapter.SchemaRange;
import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodecs;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodec;

/** 唯一逐内容能力注册面；原版使用与插件完全相同的 descriptor/Provider 路径。 */
public final class MinecraftContributions {
    private static final ContributionRegistry REGISTRY = new ContributionRegistry();
    private static final ContentId VANILLA = ContentId.parse("qz_architect:vanilla");
    static final ContentId TRUST_ID = ContentId.parse("qz_architect:trusted_components");
    static final Capability<TrustedComponents> TRUST = new Capability<TrustedComponents>(TRUST_ID, TrustedComponents.class);
    private static boolean installed;
    private static long gateRevision;
    private static long nbtRevision;
    private static BlueprintDecodePolicy policy;
    private static int depth;

    private MinecraftContributions() {}

    public static <T> void register(ContentId id, Capability<T> capability, ContributionRegistry.Provider<T> provider) {
        REGISTRY.register(id, capability, provider);
    }

    public static void register(ContentId id, java.util.List<Capability<?>> capabilities,
        ContributionRegistry.BundleProvider provider) { REGISTRY.register(id, capabilities, provider); }

    /** 只注册工厂；一个 bundle 在一次绑定中提供全部原版能力。 */
    public static synchronized void registerVanilla() {
        if (!installed) { registerVanilla(REGISTRY); installed = true; }
    }

    /** 宿主可为独立解释环境装配自己的注册表；仍复用同一可信原版能力。 */
    public static void registerVanilla(ContributionRegistry registry) {
        registry.register(VANILLA, java.util.Arrays.<Capability<?>>asList(
            MinecraftContentCapabilities.CAPTURE, MinecraftContentCapabilities.RESOLVE,
            MinecraftContentCapabilities.TRANSFORM, MinecraftContentCapabilities.RELATIONS,
            MinecraftContentCapabilities.COST, MinecraftContentCapabilities.CLASSIFY, TRUST), () -> {
                VanillaBinding value = new VanillaBinding(ServerPlacementConfig.decodePolicy(), ServerPlacementConfig.getMaxNbtDepth());
                java.util.List<BoundContribution<?>> result = new java.util.ArrayList<BoundContribution<?>>();
                result.add(builtin(value, MinecraftContentCapabilities.CAPTURE, MinecraftContentCapabilities.OBSERVATION, value.capture()));
                result.add(builtin(value, MinecraftContentCapabilities.RESOLVE, LegacyBlockStateEncoding.SCHEMA, content -> {
                    LegacyBlockStateAdapter.ResolvedState resolved = value.states.resolve(content.getState());
                    return resolved == null ? ConversionResult.unsupported("Vanilla schema is unsupported") : ConversionResult.supported(resolved);
                }));
                result.add(builtin(value, MinecraftContentCapabilities.TRANSFORM, LegacyBlockStateEncoding.SCHEMA, value.states::transform));
                result.add(builtin(value, MinecraftContentCapabilities.RELATIONS, LegacyBlockStateEncoding.SCHEMA, value.relations()));
                result.add(builtin(value, MinecraftContentCapabilities.COST, LegacyBlockStateEncoding.SCHEMA,
                    (content, state) -> ConversionResult.supported(value.price(state))));
                result.add(builtin(value, MinecraftContentCapabilities.CLASSIFY, LegacyBlockStateEncoding.SCHEMA,
                    (content, state) -> value.isContainer(state)));
                result.add(new BoundContribution<TrustedComponents>(new ContributionDescriptor<TrustedComponents>(VANILLA, TRUST,
                    ContentSelection.indexed(Collections.singletonList(TRUST_ID)), SchemaRange.exactly(MinecraftContentCapabilities.OBSERVATION),
                    0, value.signature, ContributionDescriptor.ExecutionDomain.OWNER_THREAD), value.trusted));
                return result;
            });
    }

    private static <T> BoundContribution<T> builtin(VanillaBinding frozen, Capability<T> capability, SchemaRef schema, T implementation) {
        return new BoundContribution<T>(new ContributionDescriptor<T>(VANILLA, capability,
            ContentSelection.fallback("registered-host-content:" + frozen.registry.signature(), frozen.registry.ids()::contains),
            SchemaRange.exactly(schema), Integer.MIN_VALUE, frozen.signature, ContributionDescriptor.ExecutionDomain.OWNER_THREAD), implementation);
    }

    public static synchronized void freeze() {
        registerVanilla();
        if (REGISTRY.isFrozen()) return;
        REGISTRY.freeze();
        recordInputs();
    }

    /** 配置/解释数据变更在 owner 发布；旧会话仍持有旧闭包，不能借 invalidate 热注册。 */
    public static synchronized void invalidate() {
        if (!REGISTRY.isFrozen()) return;
        REGISTRY.invalidate();
        recordInputs();
    }

    public static synchronized MinecraftContentRules current() {
        if (!REGISTRY.isFrozen()) throw new IllegalStateException("Content contributions have not been frozen");
        BlueprintDecodePolicy active = ServerPlacementConfig.decodePolicy();
        if (!active.equals(policy) || depth != ServerPlacementConfig.getMaxNbtDepth()
            || gateRevision != ContainerGateAdapters.revision() || nbtRevision != TileEntityCodecs.revision()) invalidate();
        return new MinecraftContentRules(REGISTRY.snapshot());
    }

    public static RuleSnapshot snapshot() { return current().snapshot(); }
    public static boolean isFrozen() { return REGISTRY.isFrozen(); }

    private static void recordInputs() {
        policy = ServerPlacementConfig.decodePolicy();
        depth = ServerPlacementConfig.getMaxNbtDepth();
        gateRevision = ContainerGateAdapters.revision();
        nbtRevision = TileEntityCodecs.revision();
    }

    static final class TrustedComponents {
        final BlueprintDecodePolicy policy;
        final MinecraftTileEntityDataAdapter adapter;
        TrustedComponents(BlueprintDecodePolicy policy, int depth, AdapterRegistry<TileEntityCodec> codecs) {
            this.policy = policy;
            adapter = new MinecraftTileEntityDataAdapter(depth,
                Math.toIntExact(policy.getMaxDecompressedTileEntityPayloadBytes()),
                Math.toIntExact(policy.getMaxTileEntityPayloadBytes()), codecs);
        }
    }

    private static final class VanillaBinding {
        final MinecraftRegistryView registry = new MinecraftRegistryView();
        final TrustedComponents trusted;
        final LegacyBlockStateAdapter states;
        final Map<Block, MaterialPrice[]> prices = new IdentityHashMap<Block, MaterialPrice[]>();
        final Map<Block, boolean[]> containers = new IdentityHashMap<Block, boolean[]>();
        final String signature;
        VanillaBinding(BlueprintDecodePolicy policy, int depth) {
            AdapterRegistry<TileEntityCodec> codecs = TileEntityCodecs.bind();
            trusted = new TrustedComponents(policy, depth, codecs);
            states = new LegacyBlockStateAdapter(registry, trusted.adapter);
            java.util.List<String> facts = new java.util.ArrayList<String>();
            facts.add("vanilla-content-v2:" + registry.signature());
            facts.add("depth=" + depth + ";policy=" + policy.semanticSignature());
            String nbt = codecs.semanticFingerprint();
            facts.add(nbt == null ? "unsigned-nbt:" + java.util.UUID.randomUUID() : nbt);
            for (ContentId id : registry.ids()) {
                Block block = registry.block(id);
                Item item = registry.placementItem(block);
                MaterialPrice[] cost = new MaterialPrice[16];
                boolean[] gate = new boolean[16];
                for (int metadata = 0; metadata < cost.length; metadata++) {
                    cost[metadata] = block == Blocks.air || item == null || PlacementItemCostResolver.isPartnerUpperHalf(block, metadata)
                        ? MaterialPrice.free()
                        : MaterialPrice.of(item, PlacementItemCostResolver.itemDamageForPlacement(block, metadata));
                    gate[metadata] = ContainerGateAdapters.isContainer(block, metadata);
                    facts.add(id + ":" + metadata + ":" + (cost[metadata].isFree() ? "free" : cost[metadata].getDamage())
                        + ":container=" + gate[metadata]);
                }
                prices.put(block, cost);
                containers.put(block, gate);
            }
            signature = club.heiqi.qz_architect.blueprint.projection.BudgetIdentity.fingerprint(facts);
        }
        MinecraftContentCapabilities.Capture capture() {
            return (world, x, y, z) -> {
                BlueprintState state = states.read(world, x, y, z);
                ComponentData data = state.isEmpty() ? null : trusted.adapter.capture(world, x, y, z);
                return ConversionResult.supported(new BlueprintContent(state,
                    data == null ? new ComponentData[0] : new ComponentData[] { data }));
            };
        }
        MaterialPrice price(LegacyBlockStateAdapter.ResolvedState state) throws IOException {
            MaterialPrice[] values = prices.get(state.getBlock());
            if (values == null) throw new IOException("Block is absent from bound cost rules");
            return values[state.getMetadata()];
        }
        boolean isContainer(LegacyBlockStateAdapter.ResolvedState state) throws IOException {
            boolean[] values = containers.get(state.getBlock());
            if (values == null) throw new IOException("Block is absent from bound classification rules");
            return values[state.getMetadata()];
        }
        ContentRelations relations() {
            return new ContentRelations() {
                public RelativeOffset partner(BlueprintContent content) throws IOException {
                    return offset(states.compositePartnerOffset(content.getState()));
                }
                public RelativeOffset groupPartner(BlueprintContent content) throws IOException {
                    return offset(states.finiteGroupPartnerOffset(content.getState()));
                }
                public boolean compatible(BlueprintContent first, BlueprintContent second) throws IOException {
                    return first.getComponents().length == 0 && second.getComponents().length == 0
                        && states.isCompatibleCompositePair(first.getState(), second.getState());
                }
                public boolean canonicalAnchor(BlueprintContent content) throws IOException {
                    return states.isCanonicalGroupAnchor(content.getState());
                }
            };
        }
        private static RelativeOffset offset(int[] value) {
            return value == null ? null : new RelativeOffset(value[0], value[1], value[2]);
        }
    }
}
