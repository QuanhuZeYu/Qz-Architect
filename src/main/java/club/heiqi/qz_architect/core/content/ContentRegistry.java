package club.heiqi.qz_architect.core.content;

import java.util.AbstractSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/** 每个职责下的精确身份对应一个能力入口，替换时声明原提供者。 */
public final class ContentRegistry<T> {

    public final String responsibility;
    // volatile 仅发布映射引用；共享映射保持只读，写入前在所属注册表内分离。
    private volatile Map<String, Registration<T>> registrations = new LinkedHashMap<>();
    private boolean shared;
    // 视图始终跟随当前映射，分离后已持有该视图的调用方仍能观察新身份。
    private final Set<String> identities = Collections.unmodifiableSet(new AbstractSet<String>() {
        @Override
        public Iterator<String> iterator() {
            return registrations.keySet().iterator();
        }

        @Override
        public int size() {
            return registrations.size();
        }

        @Override
        public boolean contains(Object identity) {
            return registrations.containsKey(identity);
        }
    });
    private volatile long revision;

    public ContentRegistry() {
        this("content");
    }

    /** 每个注册表维护一种职责，解释、外观和放置分别注册与替换。 */
    public ContentRegistry(String responsibility) {
        this.responsibility = java.util.Objects.requireNonNull(responsibility);
        if (responsibility.isEmpty()) throw new IllegalArgumentException("注册责任不能为空");
    }

    /** 替换方保留原身份的合法状态与入口；多个提供者通过显式委托组合能力。 */
    public synchronized void register(String identity, String provider, String replaces, T capability) {
        java.util.Objects.requireNonNull(identity);
        java.util.Objects.requireNonNull(provider);
        java.util.Objects.requireNonNull(capability);
        Registration<T> previous = registrations.get(identity);
        if (previous != null && !previous.provider.equals(replaces))
            throw new IllegalArgumentException("能力冲突：" + responsibility + "/" + identity);
        if (previous == null && replaces != null) throw new IllegalArgumentException("替换目标不存在：" + replaces);
        long next = Math.incrementExact(revision);
        detach();
        registrations.put(identity, new Registration<>(provider, capability));
        revision = next;
    }

    /** 后台使用同一注册版本的独立快照，依赖方按版本变化使缓存失效。 */
    public synchronized ContentRegistry<T> snapshot() {
        ContentRegistry<T> copy = new ContentRegistry<>(responsibility);
        shared = true;
        copy.registrations = registrations;
        copy.shared = true;
        copy.revision = revision;
        return copy;
    }

    /** 用途绑定沿同一注册版本复制；同一能力的多个身份只绑定一次。 */
    public ContentRegistry<T> snapshot(UnaryOperator<T> bind) {
        java.util.Objects.requireNonNull(bind);
        ContentRegistry<T> copy = snapshot();
        copy.detach();
        Map<T, T> bound = new IdentityHashMap<>();
        for (Map.Entry<String, Registration<T>> entry : copy.registrations.entrySet()) {
            Registration<T> registration = entry.getValue();
            T capability = bound.get(registration.capability);
            if (capability == null) {
                capability = java.util.Objects.requireNonNull(bind.apply(registration.capability));
                bound.put(registration.capability, capability);
            }
            entry.setValue(new Registration<>(registration.provider, capability));
        }
        return copy;
    }

    // 调用方持有所属注册表锁，或持有尚未发布的独立副本；独占后连续注册原地写入。
    private void detach() {
        if (shared) {
            registrations = new LinkedHashMap<>(registrations);
            shared = false;
        }
    }

    /** 包内只读视图保留首次注册顺序；语义快照在构造时固定身份，版本观察直接遍历。 */
    Set<String> identities() {
        return identities;
    }

    public long revision() {
        return revision;
    }

    /** 刷新默认能力前查询职责所有者，保留扩展显式接管的提供者。 */
    public String provider(String identity) {
        Registration<T> registration = registrations.get(identity);
        return registration == null ? null : registration.provider;
    }

    public T find(String identity) {
        Registration<T> registration = registrations.get(identity);
        return registration == null ? null : registration.capability;
    }

    private static final class Registration<T> {

        final String provider;
        final T capability;

        Registration(String provider, T capability) {
            this.provider = provider;
            this.capability = capability;
        }
    }
}
