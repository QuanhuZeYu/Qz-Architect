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

/** 非原版宿主兜底保留旧 metadata/TE 语义；选择器排除所有原版对象及保留身份。 */
public final class HostContentContributor {
    private HostContentContributor() {}
    public static void register(ContributionRegistry registry) { register(registry, false); }
    // 任务8切换生产入口后移除旧原版编码的过渡注册。
    static void registerLegacy(ContributionRegistry registry) { register(registry, true); }
    private static void register(ContributionRegistry registry, boolean includeVanilla) {
        ContentId owner = includeVanilla ? ContentId.parse("qz_architect:vanilla") : ContentId.parse("qz_architect:host");
        registry.register(owner, java.util.Arrays.<Capability<?>>asList(
            MinecraftContentCapabilities.CAPTURE, MinecraftContentCapabilities.RESOLVE,
            MinecraftContentCapabilities.TRANSFORM, MinecraftContentCapabilities.RELATIONS,
            MinecraftContentCapabilities.COST, MinecraftContentCapabilities.CLASSIFY), () -> {
                HostBinding value = new HostBinding(ServerPlacementConfig.decodePolicy(), ServerPlacementConfig.getMaxNbtDepth(), includeVanilla);
                java.util.List<BoundContribution<?>> result = new java.util.ArrayList<BoundContribution<?>>();
                result.add(builtin(owner, includeVanilla, value, MinecraftContentCapabilities.CAPTURE, MinecraftContentCapabilities.OBSERVATION, value.capture()));
                result.add(builtin(owner, includeVanilla, value, MinecraftContentCapabilities.RESOLVE, LegacyBlockStateEncoding.SCHEMA, content -> {
                    ResolvedBlockState resolved = value.states.resolve(content.getState());
                    return resolved == null ? ConversionResult.unsupported("Vanilla schema is unsupported") : ConversionResult.supported(resolved);
                }));
                result.add(builtin(owner, includeVanilla, value, MinecraftContentCapabilities.TRANSFORM, LegacyBlockStateEncoding.SCHEMA, value.states::transform));
                result.add(builtin(owner, includeVanilla, value, MinecraftContentCapabilities.RELATIONS, LegacyBlockStateEncoding.SCHEMA, value.relations()));
                result.add(builtin(owner, includeVanilla, value, MinecraftContentCapabilities.COST, LegacyBlockStateEncoding.SCHEMA,
                    (content, state) -> ConversionResult.supported(value.price(state))));
                result.add(builtin(owner, includeVanilla, value, MinecraftContentCapabilities.CLASSIFY, LegacyBlockStateEncoding.SCHEMA,
                    (content, state) -> value.isContainer(state)));
                return result;
            });
    }

    private static <T> BoundContribution<T> builtin(ContentId owner, boolean includeVanilla, HostBinding frozen, Capability<T> capability, SchemaRef schema, T implementation) {
        return new BoundContribution<T>(new ContributionDescriptor<T>(owner, capability,
            ContentSelection.fallback("registered-host-content:" + includeVanilla + ":" + frozen.registry.signature(), frozen.admitted::contains),
            SchemaRange.exactly(schema), Integer.MIN_VALUE, frozen.signature, ContributionDescriptor.ExecutionDomain.OWNER_THREAD), implementation);
    }

    private static final class HostBinding {
        final MinecraftRegistryView registry = new MinecraftRegistryView();
        final TrustedComponentServices trusted;
        final LegacyBlockStateAdapter states;
        final Map<Block, MaterialPrice[]> prices = new IdentityHashMap<Block, MaterialPrice[]>();
        final Map<Block, boolean[]> containers = new IdentityHashMap<Block, boolean[]>();
        final String signature;
        final java.util.Set<ContentId> admitted;
        HostBinding(BlueprintDecodePolicy policy, int depth, boolean includeVanilla) {
            java.util.Set<ContentId> ids = new java.util.HashSet<ContentId>(registry.ids());
            if (!includeVanilla) {
                Map<ContentId, Block> vanilla = VanillaBlockCatalog.identities();
                java.util.Set<Block> objects = Collections.newSetFromMap(new IdentityHashMap<Block, Boolean>());
                objects.addAll(vanilla.values());
                objects.remove(null);
                ids.removeIf(id -> vanilla.containsKey(id) || objects.contains(registry.block(id)));
            }
            admitted = Collections.unmodifiableSet(ids);
            AdapterRegistry<TileEntityCodec> codecs = TileEntityCodecs.bind();
            trusted = new TrustedComponentServices(policy, depth, codecs);
            states = new LegacyBlockStateAdapter(registry, trusted.adapter);
            java.util.List<String> facts = new java.util.ArrayList<String>();
            facts.add("host-content-v1:" + includeVanilla + ":" + registry.signature());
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
                    facts.add(id + ":" + metadata + ":" + (cost[metadata].isFree() ? "free" : cost[metadata].items().get(0).getDamage())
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
        MaterialPrice price(ResolvedBlockState state) throws IOException {
            MaterialPrice[] values = prices.get(state.getBlock());
            if (values == null) throw new IOException("Block is absent from bound cost rules");
            return values[state.getMetadata()];
        }
        boolean isContainer(ResolvedBlockState state) throws IOException {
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
