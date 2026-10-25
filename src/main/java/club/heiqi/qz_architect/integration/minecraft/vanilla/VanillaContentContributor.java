package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import club.heiqi.qz_architect.blueprint.adapter.BoundContribution;
import club.heiqi.qz_architect.blueprint.adapter.Capability;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ContentSelection;
import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.adapter.ContributionRegistry;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.adapter.SchemaRange;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities;
import club.heiqi.qz_architect.integration.minecraft.MinecraftRegistryView;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;
import club.heiqi.qz_architect.integration.minecraft.TrustedComponentServices;

/** 普通 indexed bundle；原版没有调度特权，单能力可以被更高优先级贡献者覆盖。 */
public final class VanillaContentContributor {
    private static final ContentId ID = ContentId.parse("qz_architect:vanilla");
    private VanillaContentContributor() {}
    public static void register(ContributionRegistry registry, Supplier<TrustedComponentServices> services) {
        register(registry, services, VanillaContentCatalog::bind);
    }
    static void register(ContributionRegistry registry, Supplier<TrustedComponentServices> services,
        BiFunction<MinecraftRegistryView, MinecraftTileEntityDataAdapter, VanillaContentCatalog> catalogs) {
        registry.register(ID, Arrays.<Capability<?>>asList(MinecraftContentCapabilities.CAPTURE,
            MinecraftContentCapabilities.RESOLVE, MinecraftContentCapabilities.TRANSFORM,
            MinecraftContentCapabilities.RELATIONS, MinecraftContentCapabilities.COST, MinecraftContentCapabilities.CLASSIFY,
            MinecraftContentCapabilities.FLUID_SOURCE), () -> {
                TrustedComponentServices trusted = services.get();
                MinecraftRegistryView view = new MinecraftRegistryView();
                VanillaContentCatalog catalog = catalogs.apply(view, trusted.adapter());
                // @1 命名状态是新的内容契约；签名随 schema 版本上调，避免旧绑定继续命中空配置缓存。
                String signature = "vanilla-1.7.10-v2:" + view.signature() + ":" + trusted.signature();
                VanillaFluidSourceAdapter fluidSources = new VanillaFluidSourceAdapter();
                List<BoundContribution<?>> result = new ArrayList<>();
                result.add(bound(catalog, signature, MinecraftContentCapabilities.CAPTURE, MinecraftContentCapabilities.OBSERVATION,
                    observation -> capture(catalog.definition(observation.id()), observation.state(),
                        // 组件所有权由声明决定：未声明 TileEntity 的身份只按方块状态捕获，
                        // 不把该位置上恰好存在的任意 NBT 猜测成自己的组件。
                        VanillaTileEntityRules.ownsComponents(observation.id())
                            ? observation.components() : new ComponentData[0])));
                result.add(bound(catalog, signature, MinecraftContentCapabilities.RESOLVE, VanillaBlockStateEncoding.SCHEMA,
                    source -> catalog.definition(source.getState().getType()).resolve(source.getState())));
                result.add(bound(catalog, signature, MinecraftContentCapabilities.TRANSFORM, VanillaBlockStateEncoding.SCHEMA,
                    (source, transform) -> transform(catalog.definition(source.getState().getType()), source, transform)));
                result.add(bound(catalog, signature, MinecraftContentCapabilities.RELATIONS, VanillaBlockStateEncoding.SCHEMA, new ContentRelations() {
                    private ContentRelations rules(BlueprintContent source) { return catalog.definition(source.getState().getType()).states().relations(); }
                    public RelativeOffset partner(BlueprintContent source) throws IOException { return rules(source).partner(source); }
                    public RelativeOffset groupPartner(BlueprintContent source) throws IOException { return rules(source).groupPartner(source); }
                    public boolean compatible(BlueprintContent first, BlueprintContent second) throws IOException { return rules(first).compatible(first, second); }
                    public boolean canonicalAnchor(BlueprintContent source) throws IOException { return rules(source).canonicalAnchor(source); }
                }));
                result.add(bound(catalog, signature, MinecraftContentCapabilities.COST, VanillaBlockStateEncoding.SCHEMA,
                    (source, resolved) -> catalog.definition(source.getState().getType()).cost().cost(source, resolved)));
                result.add(bound(catalog, signature, MinecraftContentCapabilities.CLASSIFY, VanillaBlockStateEncoding.SCHEMA,
                    (source, resolved) -> catalog.definition(source.getState().getType()).classify().isContainer(source, resolved)));
                result.add(bound(catalog, signature, MinecraftContentCapabilities.FLUID_SOURCE, MinecraftContentCapabilities.OBSERVATION,
                    observation -> fluidSources.observe(observation.state().getBlock(),
                        observation.state().getMetadata())));
                return result;
            });
    }
    private static <T> BoundContribution<T> bound(VanillaContentCatalog catalog, String signature, Capability<T> capability,
        SchemaRef schema, T implementation) {
        return new BoundContribution<>(new ContributionDescriptor<>(ID, capability, ContentSelection.indexed(catalog.ids()),
            SchemaRange.exactly(schema), 0, signature, ContributionDescriptor.ExecutionDomain.OWNER_THREAD), implementation);
    }
    private static ConversionResult<BlueprintContent> capture(VanillaContentDefinition definition, ResolvedBlockState observed,
        ComponentData[] components) {
        club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintContent> result = definition.capture(observed, components);
        switch (result.kind()) {
            case SUPPORTED: return ConversionResult.supported(result.value());
            case UNCLAIMED: return ConversionResult.unclaimed();
            case UNSUPPORTED: return ConversionResult.unsupported(result.diagnostic());
            case FAILED: return ConversionResult.failed(result.cause());
            case LOSSY: return ConversionResult.lossy(result.value(), result.losses(), result.diagnostic());
            default: throw new IllegalArgumentException("Unknown conversion result: " + result.kind());
        }
    }
    private static ConversionResult<BlueprintContent> transform(VanillaContentDefinition definition, BlueprintContent source,
        OrthogonalTransform transform) throws IOException {
        ConversionResult<BlueprintState> state = definition.states().transform(source.getState(), transform);
        if (!hasValue(state)) return rejection(state);
        ConversionResult<ComponentData[]> components = definition.components().transform(source, state.value(), transform);
        if (!hasValue(components)) return rejection(components);
        BlueprintContent target = new BlueprintContent(state.value(), components.value());
        List<ContentId> losses = new ArrayList<>(state.losses());
        losses.addAll(components.losses());
        return losses.isEmpty() ? ConversionResult.supported(target)
            : ConversionResult.lossy(target, losses, state.diagnostic() + "; " + components.diagnostic());
    }
    private static boolean hasValue(ConversionResult<?> result) {
        return result.kind() == ConversionResult.Kind.SUPPORTED || result.kind() == ConversionResult.Kind.LOSSY;
    }
    private static <T> ConversionResult<T> rejection(ConversionResult<?> result) {
        switch (result.kind()) {
            case UNCLAIMED: return ConversionResult.unclaimed();
            case UNSUPPORTED: return ConversionResult.unsupported(result.diagnostic());
            case FAILED: return ConversionResult.failed(result.cause());
            default: throw new IllegalArgumentException("Expected a rejected conversion");
        }
    }
}
