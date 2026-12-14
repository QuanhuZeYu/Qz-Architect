package club.heiqi.qz_architect.core.construction;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.collection.PersistentMap;
import club.heiqi.qz_architect.core.job.JobScheduler;

/** 逐完整材料身份的有界观测；额度不足或统计溢出只降低统计完整性，不参与资金裁决。 */
public final class MaterialUsage {

    private static final int MAX_BYTES = 256 * 1024;
    private static final int ROW_BYTES = 512;
    public static final int MAX_ROWS = MAX_BYTES / ROW_BYTES;

    public static final class Row {
        /** 首次跟踪的真实材料；count 保留来源数量，累计量只读取下列三个字段。 */
        public final ConstructionData.Material keyMaterial;
        public final long used, returned, uncertain;
        /** 数值保留最后可表达状态；该行此后停止精确更新。 */
        public final boolean overflow;
        private final Key key;

        private Row(Key key, long used, long returned, long uncertain, boolean overflow) {
            this.key = key;
            keyMaterial = key.material;
            this.used = used;
            this.returned = returned;
            this.uncertain = uncertain;
            this.overflow = overflow;
        }

        @Override
        public boolean equals(Object value) {
            if (!(value instanceof Row)) return false;
            Row other = (Row) value;
            return key.equals(other.key) && used == other.used && returned == other.returned
                && uncertain == other.uncertain && overflow == other.overflow;
        }

        @Override
        public int hashCode() { return Objects.hash(key, used, returned, uncertain, overflow); }
    }

    /** 按完整身份有序分页；键与大块资料在版本间共享，旧状态不随下一动作改变。 */
    public static final class Snapshot {
        public static final Snapshot EMPTY = new Snapshot(PersistentMap.empty(), 0, false, false);
        public final long revision;
        public final int rows;
        /** 仅包含已跟踪条目；共享预算退让后保留截至停止观测的结果。 */
        public final boolean limited, overflow;
        public final boolean materialTotalsAvailable;
        private final PersistentMap<Key, Row> values;

        private Snapshot(PersistentMap<Key, Row> values, long revision, boolean limited, boolean overflow) {
            this.values = values;
            this.revision = revision;
            rows = values.size();
            this.limited = limited;
            this.overflow = overflow;
            materialTotalsAvailable = !limited && !overflow && rows == 1;
        }

        public Row valueAt(int index) { return values.valueAt(index); }

        /** 按快照原序逐行还原。复用观测时的持有成本，不接纳重复身份或超预算资料。 */
        public static final class Builder {
            private PersistentMap<Key, Row> values = PersistentMap.empty();
            private Key previous;
            private long remaining = MAX_BYTES;
            private boolean overflow;

            public void add(ConstructionData.Material material, long used, long returned, long uncertain,
                boolean rowOverflow) {
                Key key = new Key(material);
                if (used < 0 || returned < 0 || uncertain < 0 || key.bytes() > remaining
                    || (previous != null && previous.compareTo(key) >= 0))
                    throw new IllegalArgumentException("非法材料用量快照行");
                values = values.with(key, new Row(key, used, returned, uncertain, rowOverflow));
                remaining -= key.bytes();
                previous = key;
                overflow |= rowOverflow;
            }

            public Snapshot build(long revision, boolean limited) {
                if (revision < values.size() + (limited ? 1 : 0) || (values.isEmpty() && !limited && revision != 0))
                    throw new IllegalArgumentException("非法材料用量版本");
                return revision == 0 ? EMPTY : new Snapshot(values, revision, limited, overflow);
            }
        }

        @Override
        public boolean equals(Object value) {
            if (value == this) return true;
            if (!(value instanceof Snapshot)) return false;
            Snapshot other = (Snapshot) value;
            return revision == other.revision && limited == other.limited && overflow == other.overflow
                && values.equals(other.values);
        }

        @Override
        public int hashCode() { return Objects.hash(revision, limited, overflow, values); }
    }

    /** 比较完整字节；缓存的 hash 只供集合散列，身份裁决不使用摘要。 */
    private static final class Key implements Comparable<Key> {
        final ConstructionData.Material material;
        final byte[] data;
        final int hash;

        Key(ConstructionData.Material material) {
            this.material = material;
            data = material.data();
            hash = Objects.hash(material.identity, material.damage, Arrays.hashCode(data));
        }

        long bytes() {
            // 包含真实 Material 与比较副本两份 data、行、索引节点和单动作临时归并。
            return ROW_BYTES + material.identity.length() * 2L + (data == null ? 0 : data.length * 2L);
        }

        @Override
        public int compareTo(Key other) {
            int order = material.identity.compareTo(other.material.identity);
            if (order != 0) return order;
            order = Integer.compare(material.damage, other.material.damage);
            if (order != 0) return order;
            if (data == null || other.data == null) return data == other.data ? 0 : data == null ? -1 : 1;
            for (int i = 0, size = Math.min(data.length, other.data.length); i < size; i++) {
                order = Integer.compare(data[i] & 255, other.data[i] & 255);
                if (order != 0) return order;
            }
            return Integer.compare(data.length, other.data.length);
        }

        @Override
        public boolean equals(Object value) { return value instanceof Key && compareTo((Key) value) == 0; }

        @Override
        public int hashCode() { return hash; }
    }

    /** 只归并已跟踪行，最多占用固定 firstN 行，不随动作中的未知身份数量扩张。 */
    private static final class Change {
        final Row row;
        long debit, used, returned;
        boolean overflow;

        Change(Row row) { this.row = row; }

        void add(long quantity, int field) {
            long previous = field == 0 ? debit : field == 1 ? used : returned;
            if (quantity > Long.MAX_VALUE - previous) { overflow = true; return; }
            if (field == 0) debit += quantity;
            else if (field == 1) used += quantity;
            else returned += quantity;
        }
    }

    private final SnapshotBudget budget;
    private final int maximumRows;
    private final long maximumBytes;
    private long reserved, bytes;
    private boolean admitting = true, closed;
    private volatile Snapshot current = Snapshot.EMPTY;

    MaterialUsage(SnapshotBudget budget, JobScheduler.Job owner, long readNanos) {
        this.budget = budget;
        synchronized (budget) {
            // 字节只来自共享内存配置；纳秒仅限制本次作业的统计行工作量，二者不互换量纲。
            long available = Math.max(0, budget.limit() - budget.used());
            long capacity = Math.min(MAX_BYTES, Math.min(budget.limit() / 64, available / 64));
            maximumRows = (int) Math.min(capacity / ROW_BYTES, Math.max(1, readNanos / 10000));
            maximumBytes = maximumRows == 0 ? 0 : capacity;
            // 同锁核对后仅申请可得额度，不登记等待，也不覆盖真实读取的等待者。
            if (maximumBytes != 0) reserved = budget.acquire(owner, maximumBytes, maximumBytes);
        }
    }

    public Snapshot snapshot() { return current; }

    long reservedBytes() { return reserved; }

    private void publish(PersistentMap<Key, Row> rows, boolean limited, boolean overflow) {
        // 观测 revision 饱和后仍由内容参与 equals；统计永不因计数溢出干预资金。
        long next = current.revision == Long.MAX_VALUE ? Long.MAX_VALUE : current.revision + 1;
        current = new Snapshot(rows, next, limited, overflow);
    }

    private void limit() {
        admitting = false;
        if (!current.limited) publish(current.values, true, current.overflow);
    }

    private Row row(ConstructionData.Material material) {
        Key key = new Key(material);
        Row row = current.values.get(key);
        if (row != null) return row;
        if (!admitting) return null;
        long needed = key.bytes();
        if (current.rows >= maximumRows || needed > maximumBytes - bytes) {
            limit();
            return null;
        }
        row = new Row(key, 0, 0, 0, false);
        bytes += needed;
        publish(current.values.with(key, row), current.limited, current.overflow);
        return row;
    }

    private void store(Row row, long used, long returned, long uncertain, boolean overflow) {
        Row next = new Row(row.key, used, returned, uncertain, overflow);
        if (!next.equals(row)) publish(current.values.with(row.key, next), current.limited, current.overflow || overflow);
    }

    void debited(List<ConstructionData.Material> materials) {
        if (closed) return;
        for (ConstructionData.Material material : materials) {
            Row row = row(material);
            if (row == null || row.overflow) continue;
            if (material.count > Long.MAX_VALUE - row.uncertain)
                store(row, row.used, row.returned, row.uncertain, true);
            else store(row, row.used, row.returned, row.uncertain + material.count, false);
        }
    }

    private void collect(Map<Key, Change> changes, List<ConstructionData.Material> materials, int field) {
        for (ConstructionData.Material material : materials) {
            Row row = row(material);
            if (row == null || row.overflow) continue;
            Change change = changes.get(row.key);
            if (change == null) { change = new Change(row); changes.put(row.key, change); }
            change.add(material.count, field);
        }
    }

    void settled(ConstructionCapability.Action action, ConstructionCapability.Outcome outcome) {
        if (closed) return;
        Map<Key, Change> changes = new TreeMap<>();
        collect(changes, action.materials, 0);
        collect(changes, outcome.used, 1);
        collect(changes, outcome.returned, 2);
        for (Change change : changes.values()) {
            Row row = change.row;
            boolean overflow = change.overflow || change.used > change.debit || change.debit > row.uncertain;
            long unused = overflow ? 0 : change.debit - change.used;
            if (!overflow) overflow = change.returned > Long.MAX_VALUE - unused;
            long returns = overflow ? 0 : unused + change.returned;
            if (!overflow) overflow = change.used > Long.MAX_VALUE - row.used
                || returns > Long.MAX_VALUE - row.returned;
            // 三个字段先整体预检；无法表达则保留该行最后数字并停止此行精确更新。
            if (overflow) store(row, row.used, row.returned, row.uncertain, true);
            else store(row, row.used + change.used, row.returned + returns, row.uncertain - change.debit, false);
        }
    }

    /** 真实读取优先；提前结束统计观测，结果显式不完整，保留有界不可变版本。 */
    void yieldBudget() {
        if (closed) return;
        limit();
        close();
    }

    void close() {
        closed = true;
        if (reserved != 0) {
            long held = reserved;
            reserved = 0;
            budget.release(held);
        }
    }
}
