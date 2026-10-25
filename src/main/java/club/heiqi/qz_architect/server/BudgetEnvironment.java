package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.projection.BudgetIdentity;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;
import club.heiqi.qz_architect.integration.minecraft.host.LegacyBlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementItemCostResolver;
import club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import net.minecraft.block.Block;
import net.minecraft.item.Item;

/**
 * 预算解释环境的会话缓存；跳过逐帧/逐 FILL 的注册表、实现字节和 QZBP 重哈希。
 *
 * <p>进程内 revision 只触发失效，绝不作为跨重启证明。已知内置闭包由实现字节、语义版本、
 * 注册映射与有效策略共同标识。外部方块的 damageDropped、hasTileEntity 等回调没有配置签名契约，
 * 因此即使 mod 版本和类名不变，也不能证明成本不变；这种环境以及未签名贡献者加入会话随机身份，
 * 首次主动使用必重算，同一会话仍可复用。列表和装载不初始化此缓存。</p>
 */
final class BudgetEnvironment {

    private final String sessionIdentity = UUID.randomUUID().toString();
    private String platformFingerprint;
    private boolean platformTrusted;
    private Snapshot cached;

    Snapshot current() {
        MinecraftContentRules rules = MinecraftContributions.current();
        long stateRevision = rules.snapshot().revision();
        long costRevision = stateRevision;
        long gateRevision = ContainerGateAdapters.revision();
        String policy = policyFingerprint();
        if (cached != null && cached.stateRevision == stateRevision && cached.costRevision == costRevision
            && cached.gateRevision == gateRevision && cached.policy.equals(policy)
            && cached.rules.snapshot().semanticFingerprint().equals(rules.snapshot().semanticFingerprint())) {
            return cached;
        }
        // 门面 invalidate 同时使平台映射快照失效；昂贵读取只在首次主动使用或水位改变时发生。
        if (platformFingerprint == null || cached == null || cached.stateRevision != stateRevision
            || cached.costRevision != costRevision || cached.gateRevision != gateRevision) {
            initializePlatform();
        }
        String states = null;
        String costs = null;
        String gates = null;
        try {
            states = rules.snapshot().semanticFingerprint();
            costs = states;
            gates = ContainerGateAdapters.semanticFingerprint();
        } catch (RuntimeException | LinkageError | StackOverflowError failure) {
            // 签名也是外部回调。故障按当前水位缓存为不可证明，不让它中断 BUILD 或每 tick 重试。
            states = null;
            costs = null;
            gates = null;
            club.heiqi.qz_architect.QzArchitect.LOG.warn("Could not verify blueprint budget semantics", failure);
        }
        boolean reusable = platformTrusted && states != null && costs != null && gates != null;
        List<String> environmentFields = new ArrayList<String>();
        environmentFields.add(platformFingerprint);
        environmentFields.add(String.valueOf(states));
        environmentFields.add(String.valueOf(costs));
        environmentFields.add(String.valueOf(gates));
        if (!reusable) {
            environmentFields.add(sessionIdentity);
            environmentFields.add(stateRevision + ":" + costRevision + ":" + gateRevision);
        }
        String environment = BudgetIdentity.fingerprint(environmentFields);
        cached = new Snapshot(stateRevision, costRevision, gateRevision, policy, environment, rules);
        return cached;
    }

    private void initializePlatform() {
        List<String> facts = new ArrayList<String>();
        Map<String, String> implementationDigests = new LinkedHashMap<String, String>();
        platformTrusted = true;
        try {
            for (ModContainer mod : Loader.instance().getActiveModList()) {
                String id = mod.getModId();
                facts.add("mod=" + id + ":" + mod.getVersion());
                // 未知模组可能改写原版实现或使用外部配置；版本号自身不是语义证明。
                if (!"minecraft".equals(id) && !"mcp".equals(id) && !"FML".equals(id)
                    && !"Forge".equals(id) && !"qz_architect".equals(id) && !"qz_uilib".equals(id)) {
                    platformTrusted = false;
                }
            }
            for (Object name : Block.blockRegistry.getKeys()) {
                Object value = Block.blockRegistry.getObject(name);
                facts.add("block=" + name + ":" + value.getClass().getName());
                platformTrusted &= value.getClass().getName().startsWith("net.minecraft.");
                recordImplementationHierarchy(value.getClass(), implementationDigests);
            }
            for (Object name : Item.itemRegistry.getKeys()) {
                Object value = Item.itemRegistry.getObject(name);
                facts.add("item=" + name + ":" + value.getClass().getName());
                platformTrusted &= value.getClass().getName().startsWith("net.minecraft.");
                recordImplementationHierarchy(value.getClass(), implementationDigests);
            }
            for (String implementation : new String[] { LegacyBlockStateAdapter.class.getName(),
                PlacementItemCostResolver.class.getName(), MinecraftTileEntityDataAdapter.class.getName(),
                MaterialIdentities.class.getName(),
                "club.heiqi.qz_architect.integration.minecraft.host.HostContentContributor",
                "club.heiqi.qz_architect.integration.minecraft.MinecraftRegistryView",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaContentContributor",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaIdentities",
                "club.heiqi.qz_architect.integration.minecraft.host.LegacyBlockStateEncoding",
                "club.heiqi.qz_architect.integration.minecraft.gate.VanillaContainerGate",
                "club.heiqi.qz_architect.integration.minecraft.VanillaContainerBlocks",
                "club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules",
                "club.heiqi.qz_architect.integration.minecraft.PlacementTargetResolver",
                MaterialTargetPreparation.class.getName(),
                "club.heiqi.qz_architect.integration.minecraft.PlacementAssemblyRules",
                "club.heiqi.qz_architect.integration.minecraft.SurvivalModeAdapter",
                "club.heiqi.qz_architect.integration.minecraft.TrustedComponentServices",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaContentCatalog",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaContentDefinition",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaBlockStateEncoding",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaMaterialRules",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaTileEntityRules",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.MetadataStateFamily",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.BasicStateFamily",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.VariantStateFamily",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.GrowthStateFamily",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.DirectionalFamily",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.AxisShapeFamily",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.AttachmentFamily",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.RailFamily",
                "club.heiqi.qz_architect.integration.minecraft.vanilla.PairedStructureFamily" }) {
                facts.add("implementation=" + implementation + ":" + classDigest(implementation));
            }
        } catch (IOException | RuntimeException | LinkageError | StackOverflowError failure) {
            // 环境不可证明不等于蓝图不可解释，只撤销跨重启缓存命中资格。
            platformTrusted = false;
            facts.add("unverified=" + failure.getClass().getName());
        }
        for (Map.Entry<String, String> implementation : implementationDigests.entrySet()) {
            facts.add("registered-implementation=" + implementation.getKey() + ":" + implementation.getValue());
        }
        Collections.sort(facts);
        facts.add("minecraft-budget-environment-v1");
        platformFingerprint = BudgetIdentity.fingerprint(facts);
    }

    private static String policyFingerprint() {
        BlueprintDecodePolicy policy = ServerPlacementConfig.decodePolicy();
        return "source-canonical-v2;survival-effective-target-v2;finite-assembly-v1;quantity-price-v1;explicit-material-capability-v1;"
            + ServerPlacementConfig.getMaxNbtDepth() + ";" + policy.getMaxDimension() + ";"
            + policy.getMaxCellCount() + ";" + policy.getMaxStringBytes() + ";"
            + policy.getMaxTotalStringBytes() + ";" + policy.getMaxTotalStates() + ";"
            + policy.getMaxPropertiesPerState() + ";" + policy.getMaxTotalProperties() + ";"
            + policy.getMaxDiscreteYawSteps() + ";" + policy.getMaxTileEntityPayloadBytes() + ";"
            + policy.getMaxDecompressedTileEntityPayloadBytes() + ";"
            + policy.getMaxComponentsPerPosition() + ";" + policy.getMaxCellComponentPayloadBytes();
    }

    /** 注册类名只做归属判断；实际实现字节及父类也必须参与证明，每类在此次失效中只哈希一次。 */
    private static void recordImplementationHierarchy(Class<?> type, Map<String, String> digests) throws IOException {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            String name = current.getName();
            if (!digests.containsKey(name)) {
                digests.put(name, classDigest(name));
            }
        }
    }

    private static String classDigest(String type) throws IOException {
        MessageDigest hash = sha256();
        try (InputStream input = BudgetEnvironment.class.getResourceAsStream("/" + type.replace('.', '/') + ".class")) {
            if (input == null) {
                throw new IOException("Implementation bytes unavailable: " + type);
            }
            byte[] bytes = new byte[8192];
            int count;
            while ((count = input.read(bytes)) != -1) {
                hash.update(bytes, 0, count);
            }
        }
        return hex(hash.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(Character.forDigit((value >>> 4) & 15, 16));
            result.append(Character.forDigit(value & 15, 16));
        }
        return result.toString();
    }

    static final class Snapshot {
        final MinecraftContentRules rules;
        final long stateRevision;
        final long costRevision;
        final long gateRevision;
        final String policy;
        final String fingerprint;

        Snapshot(long stateRevision, long costRevision, long gateRevision, String policy, String fingerprint, MinecraftContentRules rules) {
            this.rules = rules;
            this.stateRevision = stateRevision;
            this.costRevision = costRevision;
            this.gateRevision = gateRevision;
            this.policy = policy;
            this.fingerprint = fingerprint;
        }
    }
}
