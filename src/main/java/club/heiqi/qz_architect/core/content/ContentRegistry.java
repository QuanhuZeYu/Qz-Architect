package club.heiqi.qz_architect.core.content;

import java.util.HashMap;
import java.util.Map;

/** 每个职责和精确处理身份只有一个入口，替换须点明被替换能力。 */
public final class ContentRegistry<T> {
    public final String responsibility;
    private final Map<String, Registration<T>> registrations = new HashMap<>();
    private volatile long revision;
    public ContentRegistry() { this("content"); }
    /** 一个入口只维护一种明确职责；解释、外观、放置各自注册，替换不会覆盖其他职责。 */
    public ContentRegistry(String responsibility) {
        this.responsibility=java.util.Objects.requireNonNull(responsibility);
        if (responsibility.isEmpty()) throw new IllegalArgumentException("注册责任不能为空");
    }
    public synchronized void register(String identity, String provider, String replaces, T capability) {
        java.util.Objects.requireNonNull(identity); java.util.Objects.requireNonNull(provider); java.util.Objects.requireNonNull(capability);
        Registration<T> previous = registrations.get(identity);
        if (previous != null && !previous.provider.equals(replaces)) throw new IllegalArgumentException("能力冲突：" + responsibility + "/" + identity);
        if (previous == null && replaces != null) throw new IllegalArgumentException("替换目标不存在：" + replaces);
        long next = Math.incrementExact(revision);
        registrations.put(identity, new Registration<>(provider, capability));
        revision = next;
    }
    /** 后台职责使用同一注册版本的独立快照；替换使依赖该职责的缓存失效。 */
    public synchronized ContentRegistry<T> snapshot() {
        ContentRegistry<T> copy = new ContentRegistry<>(responsibility);
        copy.registrations.putAll(registrations); copy.revision = revision;
        return copy;
    }
    public long revision() { return revision; }
    public T find(String identity) {
        Registration<T> registration = registrations.get(identity);
        return registration == null ? null : registration.capability;
    }
    private static final class Registration<T> {
        final String provider; final T capability;
        Registration(String provider, T capability) { this.provider=provider; this.capability=capability; }
    }
}
