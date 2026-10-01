package club.heiqi.qz_architect.blueprint.adapter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;

/**
 * 加载期有类型注册、owner 上绑定与原子发布、运行期只读快照。
 * invalidate 只重绑已注册贡献者，不能借失效开启热插拔。失败时保留上次已发布快照。
 */
public final class ContributionRegistry {
    @FunctionalInterface
    public interface Provider<T> {
        /** 复制有效配置和规则数据，返回不再读取全局可变规则的能力；不拥有世界或文件资源。 */
        BoundContribution<T> bind();
    }

    private final AdapterRegistry<Registration<?>> registrations = AdapterRegistry.create("content-contributions", registration -> registration.id.toString());
    private final List<String> registrationKeys = new ArrayList<String>();
    private final Map<ContentId, Capability<?>> capabilities = new HashMap<ContentId, Capability<?>>();
    private volatile RuleSnapshot published;
    private long bindingGeneration;
    private EnvironmentManifest sourceEnvironment = EnvironmentManifest.unknown();
    private EnvironmentManifest targetEnvironment = EnvironmentManifest.unknown();

    @FunctionalInterface
    public interface BundleProvider {
        /** 一次绑定同一贡献者的全部能力，冻结同一配置与执行闭包后整体返回。 */
        List<BoundContribution<?>> bind();
    }

    public synchronized void register(ContentId id, List<Capability<?>> capabilities, BundleProvider provider) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(capabilities, "capabilities");
        Objects.requireNonNull(provider, "provider");
        if (registrations.isFrozen()) throw new IllegalStateException("Content registrations are frozen");
        // 在任何写入前检查整个bundle，防止后项冲突留下半个贡献者。
        Map<ContentId, Capability<?>> pendingTypes = new HashMap<ContentId, Capability<?>>(this.capabilities);
        for (Capability<?> capability : capabilities) {
            Objects.requireNonNull(capability, "capability");
            Capability<?> previous = pendingTypes.put(capability.id(), capability);
            if (previous != null && !previous.equals(capability)) {
                throw new IllegalArgumentException("Capability id has conflicting Java types: " + capability.id());
            }
            if (registrationKeys.contains(capability.id() + "/" + id)) {
                throw new IllegalStateException("Duplicate content capability: " + id + "/" + capability.id());
            }
        }
        final Map<Capability<?>, BoundContribution<?>> values = new HashMap<Capability<?>, BoundContribution<?>>();
        final long[] generation = { -1L };
        final java.util.Set<Capability<?>> declared = new java.util.HashSet<Capability<?>>(capabilities);
        if (declared.isEmpty() || declared.size() != capabilities.size()) throw new IllegalArgumentException("Invalid capability bundle");
        for (Capability<?> capability : capabilities) {
            registerBundleMember(id, capability, () -> {
                if (generation[0] != bindingGeneration) {
                    Map<Capability<?>, BoundContribution<?>> next = new HashMap<Capability<?>, BoundContribution<?>>();
                    for (BoundContribution<?> value : Objects.requireNonNull(provider.bind(), "bundle")) {
                        if (!id.equals(value.descriptor().id()) || !declared.contains(value.descriptor().capability())
                            || next.put(value.descriptor().capability(), value) != null) {
                            throw new IllegalArgumentException("Bundle changed declared ownership: " + id);
                        }
                    }
                    if (!next.keySet().equals(declared)) throw new IllegalArgumentException("Incomplete capability bundle: " + id);
                    values.clear();
                    values.putAll(next);
                    generation[0] = bindingGeneration;
                }
                return values.get(capability);
            });
        }
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private void registerBundleMember(ContentId id, Capability capability,
        java.util.function.Supplier<BoundContribution<?>> supplier) {
        register(id, capability, () -> supplier.get());
    }

    public synchronized <T> void register(ContentId id, Capability<T> capability, Provider<T> provider) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(provider, "provider");
        Capability<?> existing = capabilities.get(capability.id());
        if (existing != null && !existing.equals(capability)) {
            throw new IllegalArgumentException("Capability id has conflicting Java types: " + capability.id());
        }
        String key = capability.id() + "/" + id;
        registrations.register(Collections.singletonList(key), new Registration<T>(id, capability, provider));
        capabilities.put(capability.id(), capability);
        registrationKeys.add(key);
    }

    /** 宿主 owner 在加载窗口末调用；装配歧义拒绝冻结，不发布部分能力。 */
    public synchronized void freeze() {
        freeze(environmentOrUnknown(sourceEnvironment), environmentOrUnknown(targetEnvironment));
    }

    /** 在环境事实已冻结时发布第一份规则快照。 */
    public synchronized void freeze(EnvironmentManifest source, EnvironmentManifest target) {
        if (registrations.isFrozen()) return;
        RuleSnapshot next = assemble(source, target);
        registrations.freeze();
        published = next;
        sourceEnvironment = source;
        targetEnvironment = target;
    }

    /** 宿主规则变更事件在 owner 调用；绑定失败不覆盖当前运行态快照。 */
    public synchronized void invalidate() {
        invalidate(environmentOrUnknown(sourceEnvironment), environmentOrUnknown(targetEnvironment));
    }

    /** 以新的环境事实重绑，旧快照仍保持旧环境与旧规则。 */
    public synchronized void invalidate(EnvironmentManifest source, EnvironmentManifest target) {
        if (!registrations.isFrozen()) throw new IllegalStateException("Freeze registrations before publishing updates");
        registrations.invalidate();
        RuleSnapshot next = assemble(source, target);
        published = next;
        sourceEnvironment = source;
        targetEnvironment = target;
    }

    public RuleSnapshot snapshot() {
        RuleSnapshot result = published;
        if (result == null) throw new IllegalStateException("Content rules have not been assembled");
        return result;
    }

    public boolean isFrozen() { return registrations.isFrozen(); }

    private static EnvironmentManifest environmentOrUnknown(EnvironmentManifest environment) {
        return environment == null ? EnvironmentManifest.unknown() : environment;
    }

    private RuleSnapshot assemble(EnvironmentManifest source, EnvironmentManifest target) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        bindingGeneration++;
        List<BoundContribution<?>> bound = new ArrayList<BoundContribution<?>>();
        for (String key : registrationKeys) bound.add(registrations.lookup(key).bind());
        return new RuleSnapshot(registrations.revision(), bound, source, target);
    }

    private static final class Registration<T> {
        private final ContentId id;
        private final Capability<T> capability;
        private final Provider<T> provider;
        private Registration(ContentId id, Capability<T> capability, Provider<T> provider) {
            this.id = id;
            this.capability = capability;
            this.provider = provider;
        }
        private BoundContribution<T> bind() {
            BoundContribution<T> result = Objects.requireNonNull(provider.bind(), "bound contribution");
            if (!id.equals(result.descriptor().id()) || !capability.equals(result.descriptor().capability())) {
                throw new IllegalArgumentException("Bound contribution changed its registered identity: " + id);
            }
            return result;
        }
        @Override public String toString() { return id.toString(); }
    }
}
