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
    public static void register(ContributionRegistry registry) { register(registry, TrustedComponentServices.register(registry)); }
    public static void register(ContributionRegistry registry, java.util.function.Supplier<TrustedComponentServices> services) {
        ContentId owner = ContentId.parse("qz_architect:host");
        registry.register(owner, java.util.Arrays.<Capability<?>>asList(
            MinecraftContentCapabilities.CAPTURE, MinecraftContentCapabilities.RESOLVE,
            MinecraftContentCapabilities.TRANSFORM, MinecraftContentCapabilities.RELATIONS,
            MinecraftContentCapabilities.COST, MinecraftContentCapabilities.CLASSIFY), () -> {
                HostBinding value = new HostBinding(services.get());
                java.util.List<BoundContribution<?>> result = new java.util.ArrayList<BoundContribution<?>>();
                result.add(builtin(owner, value, MinecraftContentCapabilities.CAPTURE, MinecraftContentCapabilities.OBSERVATION, value.capture()));
                result.add(builtin(owner, value, MinecraftContentCapabilities.RESOLVE, LegacyBlockStateEncoding.SCHEMA, content -> {
                    ResolvedBlockState resolved = value.states.resolve(content.getState());
                    return resolved == null ? ConversionResult.unsupported("Vanilla schema is unsupported") : ConversionResult.supported(resolved);
                }));
                result.add(builtin(owner, value, MinecraftContentCapabilities.TRANSFORM, LegacyBlockStateEncoding.SCHEMA, value.states::transform));
                result.add(builtin(owner, value, MinecraftContentCapabilities.RELATIONS, LegacyBlockStateEncoding.SCHEMA, value.relations()));
                result.add(builtin(owner, value, MinecraftContentCapabilities.COST, LegacyBlockStateEncoding.SCHEMA,
                    value::price));
                result.add(builtin(owner, value, MinecraftContentCapabilities.CLASSIFY, LegacyBlockStateEncoding.SCHEMA,
                    (content, state) -> value.isContainer(state)));
                return result;
            });
    }

    private static <T> BoundContribution<T> builtin(ContentId owner, HostBinding frozen, Capability<T> capability, SchemaRef schema, T implementation) {
        return new BoundContribution<T>(new ContributionDescriptor<T>(owner, capability,
            ContentSelection.fallback("registered-host-content:" + frozen.registry.signature(), frozen.admitted::contains),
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
        HostBinding(TrustedComponentServices services) {
            java.util.Set<ContentId> ids = new java.util.HashSet<ContentId>(registry.ids());
            {
                Map<ContentId, Block> vanilla = club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaIdentities.observe();
                java.util.Set<Block> objects = Collections.newSetFromMap(new IdentityHashMap<Block, Boolean>());
                objects.addAll(vanilla.values());
                objects.remove(null);
                ids.removeIf(id -> vanilla.containsKey(id) || objects.contains(registry.block(id)));
            }
            admitted = Collections.unmodifiableSet(ids);
            trusted = services;
            states = new LegacyBlockStateAdapter(registry, trusted.adapter);
            java.util.List<String> facts = new java.util.ArrayList<String>();
            facts.add("host-content-v2:" + registry.signature());
            facts.add(trusted.signature());
            for (ContentId id : admitted) {
                Block block = registry.block(id);
                Item item = registry.placementItem(block);
                MaterialPrice[] cost = new MaterialPrice[16];
                boolean[] gate = new boolean[16];
                for (int metadata = 0; metadata < cost.length; metadata++) {
                    cost[metadata] = item == null ? null
                        : MaterialPrice.of(item, block.damageDropped(metadata));
                    gate[metadata] = ContainerGateAdapters.isContainer(block, metadata);
                    facts.add(id + ":" + metadata + ":" + (cost[metadata] == null ? "unsupported" : cost[metadata].items().get(0).getDamage())
                        + ":container=" + gate[metadata]);
                }
                prices.put(block, cost);
                containers.put(block, gate);
            }
            signature = club.heiqi.qz_architect.blueprint.projection.BudgetIdentity.fingerprint(facts);
        }
        MinecraftContentCapabilities.Capture capture() {
            return observation -> ConversionResult.supported(new BlueprintContent(
                LegacyBlockStateEncoding.opaque(observation.id(), observation.state().getMetadata()),
                observation.components()));
        }
        ConversionResult<MaterialPrice> price(BlueprintContent content, ResolvedBlockState state) throws IOException {
            MaterialPrice[] values = prices.get(state.getBlock());
            if (values == null) throw new IOException("Block is absent from bound cost rules");
            MaterialPrice base = values[state.getMetadata()];
            return PlacementItemCostResolver.hostPrice(base == null ? null : base.items().get(0).getItem(),
                base == null ? 0 : base.items().get(0).getDamage(), state, content.getComponent(ComponentData.BLOCK_ENTITY),
                trusted.adapter, isContainer(state));
        }
        boolean isContainer(ResolvedBlockState state) throws IOException {
            boolean[] values = containers.get(state.getBlock());
            if (values == null) throw new IOException("Block is absent from bound classification rules");
            return values[state.getMetadata()];
        }
        ContentRelations relations() {
            return new ContentRelations() {
                public RelativeOffset partner(BlueprintContent content) { return null; }
                public RelativeOffset groupPartner(BlueprintContent content) { return null; }
                public boolean compatible(BlueprintContent first, BlueprintContent second) { return false; }
                public boolean canonicalAnchor(BlueprintContent content) { return true; }
            };
        }
    }
}
