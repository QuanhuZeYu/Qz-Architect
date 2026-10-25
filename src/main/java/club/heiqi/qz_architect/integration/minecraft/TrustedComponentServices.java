package club.heiqi.qz_architect.integration.minecraft;

import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry;
import club.heiqi.qz_architect.blueprint.adapter.BoundContribution;
import club.heiqi.qz_architect.blueprint.adapter.Capability;
import club.heiqi.qz_architect.blueprint.adapter.ContentSelection;
import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.adapter.ContributionRegistry;
import club.heiqi.qz_architect.blueprint.adapter.SchemaRange;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.projection.BudgetIdentity;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters;
import club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateSnapshot;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodec;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodecs;

/** 不依赖原版目录或宿主选择范围的可信安全服务；所有规则会话均可取得同一能力。 */
public final class TrustedComponentServices {
    static final ContentId ID = ContentId.parse("qz_architect:trusted_components");
    static final Capability<TrustedComponentServices> CAPABILITY = new Capability<>(ID, TrustedComponentServices.class);
    final BlueprintDecodePolicy policy;
    final MinecraftTileEntityDataAdapter adapter;
    private final ContainerGateSnapshot containers;
    private final String signature;
    TrustedComponentServices(BlueprintDecodePolicy policy, int depth, AdapterRegistry<TileEntityCodec> codecs) {
        this.policy = policy;
        adapter = new MinecraftTileEntityDataAdapter(depth, Math.toIntExact(policy.getMaxDecompressedTileEntityPayloadBytes()),
            Math.toIntExact(policy.getMaxTileEntityPayloadBytes()), codecs);
        containers = ContainerGateAdapters.bind(
            new MinecraftRegistryView().blocks());
        String nbt = codecs.semanticFingerprint();
        signature = BudgetIdentity.fingerprint(Arrays.asList(policy.semanticSignature(), "depth=" + depth,
            nbt == null ? "unsigned-nbt:" + UUID.randomUUID() : nbt, containers.signature()));
    }
    public MinecraftTileEntityDataAdapter adapter() { return adapter; }
    public String signature() { return signature; }
    public boolean isContainer(ResolvedBlockState state) {
        return containers.isContainer(state.getBlock(), state.getMetadata());
    }

    /** 先注册服务再注册消费者；每次装配先建立新实例，消费者只把当代实例捕获进闭包。 */
    public static java.util.function.Supplier<TrustedComponentServices> register(ContributionRegistry registry) {
        final TrustedComponentServices[] current = { null };
        registry.register(ID, CAPABILITY, () -> {
            TrustedComponentServices value = new TrustedComponentServices(ServerPlacementConfig.decodePolicy(),
                ServerPlacementConfig.getMaxNbtDepth(), TileEntityCodecs.bind());
            current[0] = value;
            return new BoundContribution<>(new ContributionDescriptor<>(ID, CAPABILITY,
                ContentSelection.indexed(Collections.singletonList(ID)), SchemaRange.exactly(MinecraftContentCapabilities.OBSERVATION),
                0, value.signature, ContributionDescriptor.ExecutionDomain.OWNER_THREAD), value);
        });
        return () -> java.util.Objects.requireNonNull(current[0], "Trusted services must bind before content contributors");
    }
}
