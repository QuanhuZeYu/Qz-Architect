package club.heiqi.qz_architect.integration.minecraft.host;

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
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities;
import club.heiqi.qz_architect.integration.minecraft.MinecraftRegistryView;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;
import club.heiqi.qz_architect.integration.minecraft.TrustedComponentServices;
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
            states = new LegacyBlockStateAdapter(registry, trusted.adapter());
            java.util.List<String> facts = new java.util.ArrayList<String>();
            facts.add("host-content-v2:" + registry.signature());
            facts.add(trusted.signature());
            for (ContentId id : admitted) {
                Block block = registry.block(id);
                Item item = registry.placementItem(block);
                MaterialPrice[] cost = new MaterialPrice[16];
                for (int metadata = 0; metadata < cost.length; metadata++) {
                    cost[metadata] = item == null ? null
                        : MaterialPrice.of(item, block.damageDropped(metadata));
                    facts.add(id + ":" + metadata + ":" + (cost[metadata] == null ? "unsupported" : cost[metadata].items().get(0).getDamage()));
                }
                prices.put(block, cost);
            }
            signature = club.heiqi.qz_architect.blueprint.projection.BudgetIdentity.fingerprint(facts);
        }
        MinecraftContentCapabilities.Capture capture() {
            // 实机依据：GTNH 2.9.0-RC-2 的 EndlessIDs 1.7.4 用 M1Low(4 位)+M1High(4 位)+M2(8 位)
            // 组合 ExtendedBlockStorage metadata，world.getBlockMetadata 可返回 0..65535；
            // HostContentContributor 曾在 mod 方块路径因 0..15 硬校验让整份蓝图失败。非原版 opaque
            // 必须保留原始状态，构造/写入资格留给平台侧判断，不能在捕获阶段中断。
            return observation -> ConversionResult.supported(new BlueprintContent(
                LegacyBlockStateEncoding.opaque(observation.id(), observation.state().getMetadata()),
                observation.components()));
        }
        ConversionResult<MaterialPrice> price(BlueprintContent content, ResolvedBlockState state) throws IOException {
            MaterialPrice[] values = prices.get(state.getBlock());
            if (values == null) throw new IOException("Block is absent from bound cost rules");
            if (state.getMetadata() < 0 || state.getMetadata() >= values.length) {
                return ConversionResult.unsupported("宿主 metadata 超出冻结计价域: " + state.getMetadata());
            }
            MaterialPrice base = values[state.getMetadata()];
            return PlacementItemCostResolver.hostPrice(base == null ? null : base.items().get(0).getItem(),
                base == null ? 0 : base.items().get(0).getDamage(), state, content.getComponent(ComponentData.BLOCK_ENTITY),
                trusted.adapter(), isContainer(state));
        }
        boolean isContainer(ResolvedBlockState state) {
            return trusted.isContainer(state);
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
