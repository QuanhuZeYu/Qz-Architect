package club.heiqi.qz_architect.integration.minecraft;

import club.heiqi.qz_architect.blueprint.adapter.Capability;
import club.heiqi.qz_architect.blueprint.adapter.ContributionRegistry;
import club.heiqi.qz_architect.blueprint.adapter.RuleSnapshot;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters;
import club.heiqi.qz_architect.integration.minecraft.host.HostContentContributor;
import club.heiqi.qz_architect.integration.minecraft.te.TileEntityCodecs;

/** 唯一逐内容能力注册面；原版使用与插件完全相同的 descriptor/Provider 路径。 */
public final class MinecraftContributions {
    private static final ContributionRegistry REGISTRY = new ContributionRegistry();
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

    /** 只注册工厂；宿主内容能力与通用安全服务各自绑定。 */
    public static synchronized void registerVanilla() {
        if (!installed) { registerVanilla(REGISTRY); installed = true; }
    }

    /** 宿主可为独立解释环境装配自己的注册表；仍复用相同的内容边界与可信安全能力。 */
    public static void registerVanilla(ContributionRegistry registry) {
        java.util.function.Supplier<TrustedComponentServices> trusted = TrustedComponentServices.register(registry);
        club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaContentContributor.register(registry, trusted);
        HostContentContributor.register(registry, trusted);
        club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaFluidContainerAdapter.register(registry);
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

}
