package club.heiqi.qz_architect.core.construction;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** 按 long 行号分页保存业务完成状态，目标、材料与扫描行由各自产物维护；完成页更新时复制以保持存档快照稳定。 */
public final class RoundProgress {

    public static final int WORDS = 64, BITS = WORDS * Long.SIZE;

    public static final class Snapshot {

        public final UUID round;
        public final long rows, revision, completed;
        private final Map<Long, long[]> pages;

        private Snapshot(UUID round, long rows, long revision, long completed, Map<Long, long[]> pages) {
            this.round = round;
            this.rows = rows;
            this.revision = revision;
            this.completed = completed;
            this.pages = Collections.unmodifiableMap(new LinkedHashMap<>(pages));
        }

        public boolean done(long ordinal) {
            if (ordinal < 0 || ordinal >= rows) return false;
            long[] page = pages.get(ordinal / BITS);
            return page != null && (page[(int) ((ordinal % BITS) / Long.SIZE)] & (1L << (ordinal % Long.SIZE))) != 0;
        }

        public Map<Long, long[]> pages() {
            Map<Long, long[]> copy = new LinkedHashMap<>();
            for (Map.Entry<Long, long[]> page : pages.entrySet()) copy.put(
                page.getKey(),
                page.getValue()
                    .clone());
            return Collections.unmodifiableMap(copy);
        }
    }

    private final UUID round;
    private final boolean indexed;
    private final Map<Long, long[]> pages = new LinkedHashMap<>();
    private long rows, revision, completed;

    public RoundProgress(UUID round) {
        this(round, true);
    }

    /** 完成事实已由持久页维护，单轮只计数，不再复制整图位图。 */
    public RoundProgress(UUID round, boolean indexed) {
        this.round = java.util.Objects.requireNonNull(round);
        this.indexed = indexed;
    }

    public static RoundProgress restore(UUID round, long rows, long revision, long completed, Map<Long, long[]> pages) {
        if (rows < 0 || revision < 0 || completed < 0 || completed > rows)
            throw new IllegalArgumentException("完成索引计数无效");
        RoundProgress value = new RoundProgress(round);
        value.rows = rows;
        value.revision = revision;
        long counted = 0;
        for (Map.Entry<Long, long[]> entry : pages.entrySet()) {
            long page = entry.getKey();
            long[] words = entry.getValue();
            if (page < 0 || rows == 0 || page > (rows - 1) / BITS || words.length != WORDS)
                throw new IllegalArgumentException("完成索引页无效");
            long base = Math.multiplyExact(page, (long) BITS);
            boolean nonempty = false;
            for (int n = 0; n < WORDS; n++) {
                long bits = words[n];
                counted = Math.addExact(counted, Long.bitCount(bits));
                if (bits != 0) {
                    nonempty = true;
                    long end = Math
                        .addExact(base, (long) n * Long.SIZE + Long.SIZE - Long.numberOfLeadingZeros(bits) - 1);
                    if (end >= rows) throw new IllegalArgumentException("完成索引越过发布行数");
                }
            }
            if (!nonempty) throw new IllegalArgumentException("空完成页不存储");
            value.pages.put(page, words.clone());
        }
        if (counted != completed) throw new IllegalArgumentException("完成索引总数不一致");
        value.completed = completed;
        return value;
    }

    public void published(long rows) {
        if (rows < this.rows) throw new IllegalArgumentException("发布行数不可倒退");
        if (rows != this.rows) {
            revision = Math.incrementExact(revision);
            this.rows = rows;
        }
    }

    public boolean done(long ordinal) {
        if (ordinal < 0 || ordinal >= rows) return false;
        long[] page = pages.get(ordinal / BITS);
        return page != null && (page[(int) ((ordinal % BITS) / Long.SIZE)] & (1L << (ordinal % Long.SIZE))) != 0;
    }

    public boolean complete(long ordinal) {
        if (ordinal < 0 || ordinal >= rows) throw new IllegalArgumentException("尚未发布的行不能完成");
        if (!indexed) {
            revision = Math.incrementExact(revision);
            completed = Math.incrementExact(completed);
            return true;
        }
        long pageId = ordinal / BITS;
        int word = (int) ((ordinal % BITS) / Long.SIZE);
        long bit = 1L << (ordinal % Long.SIZE);
        long[] old = pages.get(pageId);
        if (old != null && (old[word] & bit) != 0) return false;
        long next = Math.incrementExact(revision), total = Math.incrementExact(completed);
        long[] page = old == null ? new long[WORDS] : old.clone();
        page[word] |= bit;
        pages.put(pageId, page);
        revision = next;
        completed = total;
        return true;
    }

    // 计数读取与快照都由调用方保证线程归属和交接。
    UUID round() {
        return round;
    }

    long rows() {
        return rows;
    }

    long completed() {
        return completed;
    }

    public Snapshot snapshot() {
        return new Snapshot(round, rows, revision, completed, pages);
    }
}
