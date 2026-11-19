package club.heiqi.qz_architect.core.instance;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

/** 宿主线程持有的数据库式物品库存，容量按需求扩展，精确标签由平台规范化。 */
public final class MaterialContainer {

    /** 数量变更已确定后通知宿主的派生视图；entry 为空表示精确键已删除。 */
    public interface Changes {

        void changed(String key, Entry entry, long revision);
    }

    public static final class Key {

        public final String key, identity;
        public final int damage;
        private final byte[] tag;

        public Key(String key, String identity, int damage, byte[] tag) {
            this.key = Objects.requireNonNull(key);
            this.identity = Objects.requireNonNull(identity);
            this.damage = damage;
            this.tag = tag == null ? null : tag.clone();
        }

        /** 按精确键查找后，核对物品身份、损伤值和标签。 */
        public boolean sameIdentity(Key other) {
            return identity.equals(other.identity) && damage == other.damage && Arrays.equals(tag, other.tag);
        }

        public byte[] tag() {
            return tag == null ? null : tag.clone();
        }

        public boolean hasData() {
            return tag != null;
        }
    }

    public static final class Entry {

        public final Key item;
        public final long count;

        public Entry(Key item, long count) {
            if (count <= 0) throw new IllegalArgumentException("库存数量须为正");
            this.item = Objects.requireNonNull(item);
            this.count = count;
        }
    }

    private final NavigableMap<String, Entry> entries = new TreeMap<>();
    private long revision;
    private final Changes changes;

    public MaterialContainer() {
        this(0, Collections.emptyMap());
    }

    public MaterialContainer(long revision, Map<String, Entry> restored) {
        this(revision, restored, (key, entry, next) -> {});
    }

    public MaterialContainer(long revision, Map<String, Entry> restored, Changes changes) {
        if (revision < 0) throw new IllegalArgumentException("库存版本无效");
        this.revision = revision;
        this.changes = Objects.requireNonNull(changes);
        for (Entry entry : restored.values()) entries.put(entry.item.key, entry);
    }

    public long revision() {
        return revision;
    }

    public boolean empty() {
        return entries.isEmpty();
    }

    public Entry entry(String key) {
        return entries.get(key);
    }

    public Map<String, Entry> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(entries));
    }

    /** 只读有序视图由宿主线程短时持有，修改库存后重新取得视图。 */
    public Iterable<Entry> entries() {
        return entriesAfter(null);
    }

    /** 由稳定精确键直接定位下一页；库存版本变化不再要求从头跳过偏移量。 */
    public Iterable<Entry> entriesAfter(String exclusiveKey) {
        return Collections
            .unmodifiableCollection((exclusiveKey == null ? entries : entries.tailMap(exclusiveKey, false)).values());
    }

    public Entry first() {
        Map.Entry<String, Entry> first = entries.firstEntry();
        return first == null ? null : first.getValue();
    }

    public void checkAdd(Key item, long count) {
        Entry old = entries.get(item.key);
        if (old != null && !old.item.sameIdentity(item)) throw new IllegalArgumentException("精确物品身份冲突");
        if (count <= 0) throw new IllegalArgumentException("数量无效");
        Math.addExact(old == null ? 0 : old.count, count);
        Math.incrementExact(revision);
    }

    public void add(Key item, long count) {
        checkAdd(item, count);
        Entry old = entries.get(item.key);
        long total = Math.addExact(old == null ? 0 : old.count, count), next = Math.incrementExact(revision);
        Entry added = new Entry(old == null ? item : old.item, total);
        entries.put(item.key, added);
        revision = next;
        changes.changed(item.key, added, next);
    }

    public void remove(String key, long count) {
        Entry old = entries.get(key);
        if (old == null || count <= 0 || count > old.count) throw new IllegalArgumentException("取出数量超出库存");
        long next = Math.incrementExact(revision);
        Entry remaining = count == old.count ? null : new Entry(old.item, old.count - count);
        if (remaining == null) entries.remove(key);
        else entries.put(key, remaining);
        revision = next;
        changes.changed(key, remaining, next);
    }
}
