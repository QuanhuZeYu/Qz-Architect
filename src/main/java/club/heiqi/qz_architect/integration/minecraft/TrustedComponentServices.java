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
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodec;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodecs;

/** 不依赖原版目录或宿主选择范围的可信安全服务；所有规则会话均可取得同一能力。 */
public final class TrustedComponentServices {
    static final ContentId ID = ContentId.parse("qz_architect:trusted_components");
    static final Capability<TrustedComponentServices> CAPABILITY = new Capability<>(ID, TrustedComponentServices.class);
    final BlueprintDecodePolicy policy;
    final MinecraftTileEntityDataAdapter adapter;
    private final String signature;
    TrustedComponentServices(BlueprintDecodePolicy policy, int depth, AdapterRegistry<TileEntityCodec> codecs) {
        this.policy = policy;
        adapter = new MinecraftTileEntityDataAdapter(depth, Math.toIntExact(policy.getMaxDecompressedTileEntityPayloadBytes()),
            Math.toIntExact(policy.getMaxTileEntityPayloadBytes()), codecs);
        String nbt = codecs.semanticFingerprint();
        signature = BudgetIdentity.fingerprint(Arrays.asList(policy.semanticSignature(), "depth=" + depth,
            nbt == null ? "unsigned-nbt:" + UUID.randomUUID() : nbt));
    }
    public static void register(ContributionRegistry registry) {
        registry.register(ID, CAPABILITY, () -> {
            TrustedComponentServices value = new TrustedComponentServices(ServerPlacementConfig.decodePolicy(),
                ServerPlacementConfig.getMaxNbtDepth(), TileEntityCodecs.bind());
            return new BoundContribution<>(new ContributionDescriptor<>(ID, CAPABILITY,
                ContentSelection.indexed(Collections.singletonList(ID)), SchemaRange.exactly(MinecraftContentCapabilities.OBSERVATION),
                0, value.signature, ContributionDescriptor.ExecutionDomain.OWNER_THREAD), value);
        });
    }
}
