package club.heiqi.qz_architect.core.instance;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import club.heiqi.qz_architect.core.material.MaterialDemand;

/** 实例材料库存和转移结果；蓝图需求由 MaterialPreparation 独立表达。 */
public final class Materials {

    public static final int MAX_ROWS = 16, MAX_SOURCES = 36;
    public static final int MAX_DATA_BYTES = MaterialDemand.MAX_DATA_BYTES;
    public static final long MAX_PAGE_BYTES = MaterialDemand.MAX_PAGE_BYTES;

    private Materials() {}

    /**
     * 库存与背包沿用需求的不透明精确资料；数量不参与展示身份。
     * 旧调用仅声明 hasTag 却缺少 data 时保留缺口，显示端据此报告原因。
     */
    public static final class Row {

        public final String key, identity;
        public final int damage;
        public final boolean hasTag;
        public final long need, stored, missing;
        private final MaterialDemand.Row material;

        public Row(String key, String identity, int damage, boolean hasTag, long need, long stored) {
            this(key, identity, damage, hasTag, need, stored, null);
        }

        public Row(String key, String identity, int damage, byte[] data, long need, long stored) {
            this(key, identity, damage, data != null, need, stored, data);
        }

        private Row(String key, String identity, int damage, boolean hasTag, long need, long stored, byte[] data) {
            if (need < 0 || stored < 0) throw new IllegalArgumentException("材料数量无效");
            material = new MaterialDemand.Row(identity, damage, 1, data);
            this.key = Objects.requireNonNull(key);
            this.identity = identity;
            this.damage = damage;
            this.hasTag = hasTag;
            this.need = need;
            this.stored = stored;
            this.missing = need > stored ? need - stored : 0;
        }

        public MaterialDemand.Row material() {
            return material;
        }

        public byte[] data() {
            return material.data();
        }

        public int dataBytes() {
            return material.dataBytes();
        }

        public String displayProblem() {
            return hasTag && dataBytes() == 0 ? "材料快照缺少完整物品资料" : "";
        }

        public long memoryBytes() {
            return 80L + key.length() * 2L + material.memoryBytes();
        }
    }

    public static final class Source {

        public final int slot, available, damage;
        public final String key, identity, name;
        public final boolean hasTag;
        private final MaterialDemand.Row material;

        public Source(int slot, String key, String identity, int damage, boolean hasTag, String name, int available) {
            this(slot, key, identity, damage, hasTag, name, available, null);
        }

        public Source(int slot, String key, String identity, int damage, byte[] data, String name, int available) {
            this(slot, key, identity, damage, data != null, name, available, data);
        }

        private Source(int slot, String key, String identity, int damage, boolean hasTag, String name, int available,
            byte[] data) {
            if (slot < 0 || slot >= MAX_SOURCES || available <= 0) throw new IllegalArgumentException("背包槽位或数量无效");
            material = new MaterialDemand.Row(identity, damage, 1, data);
            this.slot = slot;
            this.key = Objects.requireNonNull(key);
            this.identity = identity;
            this.damage = damage;
            this.hasTag = hasTag;
            this.name = Objects.requireNonNull(name);
            this.available = available;
        }

        public MaterialDemand.Row material() {
            return material;
        }

        public byte[] data() {
            return material.data();
        }

        public int dataBytes() {
            return material.dataBytes();
        }

        public String displayProblem() {
            return hasTag && dataBytes() == 0 ? "背包快照缺少完整物品资料" : "";
        }

        public long memoryBytes() {
            return 96L + (key.length() + (long) name.length()) * 2L + material.memoryBytes();
        }
    }

    public static long pageBytes(String cursor) {
        return 256L + cursor.length() * 2L;
    }

    public static final class Page {

        public final UUID instance;
        public final long containerRevision, factsRevision;
        public final boolean more, hasItems, locked;
        public final String nextCursor;
        public final List<Row> rows;
        public final List<Source> sources;

        public Page(UUID instance, long containerRevision, long factsRevision, boolean more, boolean hasItems,
            boolean locked, String nextCursor, List<Row> rows, List<Source> sources) {
            if (rows.size() > MAX_ROWS || sources.size() > MAX_SOURCES || containerRevision < 0 || factsRevision <= 0)
                throw new IllegalArgumentException("材料页超限或版本无效");
            long bytes = pageBytes(nextCursor);
            for (Row row : rows) bytes += Objects.requireNonNull(row)
                .memoryBytes();
            boolean[] occupied = new boolean[MAX_SOURCES];
            for (Source source : sources) {
                Objects.requireNonNull(source);
                if (occupied[source.slot]) throw new IllegalArgumentException("背包槽位重复");
                occupied[source.slot] = true;
                bytes += source.memoryBytes();
            }
            if (bytes > MAX_PAGE_BYTES) throw new IllegalArgumentException("材料页完整资料超过工作集额度");
            this.instance = instance;
            this.containerRevision = containerRevision;
            this.factsRevision = factsRevision;
            this.more = more;
            this.hasItems = hasItems;
            this.locked = locked;
            this.nextCursor = nextCursor;
            this.rows = Collections.unmodifiableList(new ArrayList<>(rows));
            this.sources = Collections.unmodifiableList(new ArrayList<>(sources));
        }
    }

    public enum Code {
        OK,
        PARTIAL,
        NOT_FOUND,
        FORBIDDEN,
        OCCUPIED,
        STALE,
        INVALID,
        UNKNOWN,
        NEEDS_FORCE,
        ACCEPTED
    }

    /** 只汇总同一单位的实际转移量和请求量。 */
    public static final class TransferTotal {

        public final long actualMoved, requested;

        public TransferTotal(long actualMoved, long requested) {
            this.actualMoved = actualMoved;
            this.requested = requested;
        }

        public TransferTotal plus(TransferTotal next) {
            return new TransferTotal(Math.addExact(actualMoved, next.actualMoved), Math.addExact(requested, next.requested));
        }
    }

    public static final class Result {

        public final UUID instance;
        public final Code code;
        /** 分材料计量或转移量未知时没有合计；不能用 0/0 代替。 */
        public final TransferTotal total;
        public final long containerRevision, unresolved;
        public final boolean reconstructionUnavailable;
        public final String diagnostic;

        public Result(UUID instance, Code code, TransferTotal total, long containerRevision, long unresolved,
            boolean reconstructionUnavailable, String diagnostic) {
            this.instance = instance;
            this.code = code;
            this.total = total;
            this.containerRevision = containerRevision;
            this.unresolved = unresolved;
            this.reconstructionUnavailable = reconstructionUnavailable;
            this.diagnostic = Objects.requireNonNull(diagnostic);
        }
    }
}
