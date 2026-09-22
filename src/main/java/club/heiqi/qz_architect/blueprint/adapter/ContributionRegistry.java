package club.heiqi.qz_architect.blueprint.adapter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ContentId;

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

    private final AdapterRegistry<Registration<?>> registrations = AdapterRegistry.create("content-contributions");
    private final List<String> registrationKeys = new ArrayList<String>();
    private final Map<ContentId, Capability<?>> capabilities = new HashMap<ContentId, Capability<?>>();
    private volatile RuleSnapshot published;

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
        if (registrations.isFrozen()) return;
        RuleSnapshot next = assemble();
        registrations.freeze();
        published = next;
    }

    /** 宿主规则变更事件在 owner 调用；绑定失败不覆盖当前运行态快照。 */
    public synchronized void invalidate() {
        if (!registrations.isFrozen()) throw new IllegalStateException("Freeze registrations before publishing updates");
        registrations.invalidate();
        RuleSnapshot next = assemble();
        published = next;
    }

    public RuleSnapshot snapshot() {
        RuleSnapshot result = published;
        if (result == null) throw new IllegalStateException("Content rules have not been assembled");
        return result;
    }

    public boolean isFrozen() { return registrations.isFrozen(); }

    private RuleSnapshot assemble() {
        List<BoundContribution<?>> bound = new ArrayList<BoundContribution<?>>();
        for (String key : registrationKeys) bound.add(registrations.lookup(key).bind());
        return new RuleSnapshot(registrations.revision(), bound);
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
