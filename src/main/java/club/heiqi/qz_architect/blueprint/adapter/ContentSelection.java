package club.heiqi.qz_architect.blueprint.adapter;

import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.model.ContentId;

/** 已绑定快照的内容选择范围。兜底匹配必须纯读且不再访问可变全局规则。 */
public final class ContentSelection {
    @FunctionalInterface public interface Matcher { boolean matches(ContentId content); }
    private final Set<ContentId> ids;
    private final Matcher matcher;
    private final String signature;

    private ContentSelection(Set<ContentId> ids, Matcher matcher, String signature) {
        this.ids = ids;
        this.matcher = matcher;
        this.signature = signature;
    }

    public static ContentSelection indexed(Iterable<ContentId> values) {
        TreeSet<ContentId> copy = new TreeSet<ContentId>();
        for (ContentId value : values) {
            if (!copy.add(Objects.requireNonNull(value, "content"))) {
                throw new IllegalArgumentException("Repeated content id: " + value);
            }
        }
        if (copy.isEmpty()) throw new IllegalArgumentException("Indexed selection is empty");
        Set<ContentId> frozen = Collections.unmodifiableSet(copy);
        return new ContentSelection(frozen, frozen::contains, frozen.toString());
    }

    public static ContentSelection fallback(String semanticSignature, Matcher frozenMatcher) {
        if (semanticSignature == null || semanticSignature.isEmpty()) {
            throw new IllegalArgumentException("Fallback matcher needs a semantic signature");
        }
        return new ContentSelection(Collections.<ContentId>emptySet(),
            Objects.requireNonNull(frozenMatcher, "matcher"), semanticSignature);
    }

    public Set<ContentId> ids() { return ids; }
    public boolean isFallback() { return ids.isEmpty(); }
    public boolean matches(ContentId content) { return matcher.matches(content); }
    public String signature() { return signature; }
}
