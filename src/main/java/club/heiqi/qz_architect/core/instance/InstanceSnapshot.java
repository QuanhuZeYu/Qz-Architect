package club.heiqi.qz_architect.core.instance;

import java.util.AbstractList;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import club.heiqi.qz_architect.core.collection.PersistentMap;

/** 实例事实的不可变有序版本；顺序和身份共用持久索引，消费者直接持有同一版本。 */
public final class InstanceSnapshot extends AbstractList<InstanceFacts> {

    private static final InstanceSnapshot EMPTY = new InstanceSnapshot(PersistentMap.empty(), PersistentMap.empty(), 0);
    private final PersistentMap<Long, InstanceFacts> rows;
    private final PersistentMap<UUID, Long> identities;
    private final long next;

    private InstanceSnapshot(PersistentMap<Long, InstanceFacts> rows, PersistentMap<UUID, Long> identities, long next) {
        this.rows = rows;
        this.identities = identities;
        this.next = next;
    }

    public static InstanceSnapshot empty() {
        return EMPTY;
    }

    @Override
    public int size() {
        return rows.size();
    }

    @Override
    public boolean equals(Object value) {
        if (value == this) return true;
        if (value instanceof InstanceSnapshot) {
            InstanceSnapshot other = (InstanceSnapshot) value;
            if (size() != other.size()) return false;
            // replace 保留身份与顺序索引，按共享子树比较改变路径；其他来源沿标准 List 顺序比较。
            if (identities == other.identities) return rows.equals(other.rows);
        }
        return super.equals(value);
    }

    public InstanceFacts find(UUID id) {
        Long order = identities.get(Objects.requireNonNull(id));
        return order == null ? null : rows.get(order);
    }

    public InstanceSnapshot append(InstanceFacts facts) {
        Objects.requireNonNull(facts);
        if (identities.containsKey(facts.id)) throw new IllegalArgumentException("实例身份重复：" + facts.id);
        long following = Math.incrementExact(next);
        return new InstanceSnapshot(rows.with(next, facts), identities.with(facts.id, next), following);
    }

    public InstanceSnapshot replace(InstanceFacts facts) {
        Objects.requireNonNull(facts);
        Long order = identities.get(facts.id);
        if (order == null) throw new IllegalArgumentException("实例不存在：" + facts.id);
        if (rows.get(order) == facts) return this;
        return new InstanceSnapshot(rows.with(order, facts), identities, next);
    }

    public InstanceSnapshot remove(UUID id) {
        Long order = identities.get(Objects.requireNonNull(id));
        if (order == null) throw new IllegalArgumentException("实例不存在：" + id);
        return new InstanceSnapshot(rows.without(order), identities.without(id), next);
    }

    @Override
    public InstanceFacts get(int index) {
        return rows.valueAt(index);
    }

    @Override
    public int indexOf(Object value) {
        if (!(value instanceof InstanceFacts)) return -1;
        InstanceFacts facts = (InstanceFacts) value;
        Long key = identities.get(facts.id);
        return key == null || rows.get(key) != facts ? -1 : rows.indexOfKey(key);
    }

    @Override
    public int lastIndexOf(Object value) {
        return indexOf(value);
    }

    @Override
    public boolean contains(Object value) {
        return indexOf(value) >= 0;
    }

    @Override
    public Iterator<InstanceFacts> iterator() {
        final Iterator<Map.Entry<Long, InstanceFacts>> iterator = rows.entrySet()
            .iterator();
        return new Iterator<InstanceFacts>() {

            @Override
            public boolean hasNext() {
                return iterator.hasNext();
            }

            @Override
            public InstanceFacts next() {
                return iterator.next()
                    .getValue();
            }
        };
    }
}
