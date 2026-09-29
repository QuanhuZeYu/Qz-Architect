package club.heiqi.qz_architect.network;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.adapter.RuleSnapshot;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;

/**
 * 协议面能力声明：只公开"能处理哪些内容、每种内容支持哪些能力种类、契约版本、协议版本与规则代"。
 *
 * <p>这里不复制 {@link EnvironmentManifest} 与 {@link RuleSnapshot} 的内部结构：环境事实仍以环境清单表达，
 * 规则细节仍留在服务端规则快照里，本类型只承载协商需要的最小事实。</p>
 *
 * <p>未知环境不是任意版本的通配符；契约版本缺失（null）表示该端没有可比较的契约，协商必须拒绝而不是放行。</p>
 */
public final class CapabilityManifest {
    private final int formatVersion;
    private final String contractVersion;
    private final long rulesGeneration;
    private final EnvironmentManifest environment;
    private final Map<ContentId, Set<ContentId>> contents;

    private CapabilityManifest(int formatVersion, String contractVersion, long rulesGeneration,
        EnvironmentManifest environment, Map<ContentId, Set<ContentId>> contents) {
        this.formatVersion = formatVersion;
        this.contractVersion = contractVersion;
        this.rulesGeneration = rulesGeneration;
        this.environment = Objects.requireNonNull(environment, "environment");
        this.contents = freeze(contents);
    }

    /**
     * 服务端以当前规则水位声明能力；规则代用于让对端丢弃过期增量，不进协议常量。
     *
     * <p>协议版本由调用方（协议实现处，才能读到自己私有的版本常量）传入：本类型不硬编码任何协议版本，
     * 也不为取值方便把协议类的私有常量开放成公共契约。</p>
     */
    public static CapabilityManifest serverCapabilities(EnvironmentManifest environment, RuleSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        Map<ContentId, Set<ContentId>> declared = new LinkedHashMap<ContentId, Set<ContentId>>();
        for (ContributionDescriptor<?> descriptor : snapshot.descriptors()) {
            Set<ContentId> capabilities = declared.get(descriptor.id());
            if (capabilities == null) {
                capabilities = new LinkedHashSet<ContentId>();
                declared.put(descriptor.id(), capabilities);
            }
            capabilities.add(descriptor.capability().id());
        }
        return new CapabilityManifest(BlueprintPlacementProtocol.protocolVersion(), snapshot.contractVersion(),
            snapshot.revision(), environment, declared);
    }

    /** 显式构造：测试与对端声明使用；能力集合必须自带归属，不从外部可变集合借引用。 */
    public static CapabilityManifest of(int formatVersion, String contractVersion, long rulesGeneration,
        EnvironmentManifest environment, Map<ContentId, Set<ContentId>> contents) {
        return new CapabilityManifest(formatVersion, contractVersion, rulesGeneration, environment, contents);
    }

    private static Map<ContentId, Set<ContentId>> freeze(Map<ContentId, Set<ContentId>> contents) {
        Objects.requireNonNull(contents, "contents");
        Map<ContentId, Set<ContentId>> copy = new LinkedHashMap<ContentId, Set<ContentId>>();
        for (Map.Entry<ContentId, Set<ContentId>> entry : contents.entrySet()) {
            ContentId content = Objects.requireNonNull(entry.getKey(), "content id");
            Set<ContentId> kinds = Objects.requireNonNull(entry.getValue(), "capability kinds of " + content);
            copy.put(content, Collections.unmodifiableSet(new LinkedHashSet<ContentId>(kinds)));
        }
        return Collections.unmodifiableMap(copy);
    }

    public int formatVersion() { return formatVersion; }
    public String contractVersion() { return contractVersion; }
    public long rulesGeneration() { return rulesGeneration; }
    public EnvironmentManifest environment() { return environment; }
    public Map<ContentId, Set<ContentId>> contents() { return contents; }

    public boolean supportsContent(ContentId content) {
        return content != null && contents.containsKey(content);
    }

    public boolean supportsCapability(ContentId content, ContentId capability) {
        Set<ContentId> kinds = content == null ? null : contents.get(content);
        return kinds != null && capability != null && kinds.contains(capability);
    }

    /** 协议版本必须相等：业务代负责丢弃过期增量，不承担版本兼容。 */
    public boolean supportsProtocol(int formatVersion) {
        return this.formatVersion == formatVersion;
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof CapabilityManifest)) return false;
        CapabilityManifest that = (CapabilityManifest) other;
        return formatVersion == that.formatVersion
            && rulesGeneration == that.rulesGeneration
            && Objects.equals(contractVersion, that.contractVersion)
            && environment.equals(that.environment)
            && contents.equals(that.contents);
    }

    @Override public int hashCode() {
        return Objects.hash(Integer.valueOf(formatVersion), contractVersion, Long.valueOf(rulesGeneration),
            environment, contents);
    }

    @Override public String toString() {
        return "CapabilityManifest(protocol=" + formatVersion + ", contract=" + contractVersion
            + ", generation=" + rulesGeneration + ", environment=" + (environment.isKnown() ? environment.getMinecraftVersion() : "unknown")
            + ", contents=" + contents.size() + ")";
    }
}
