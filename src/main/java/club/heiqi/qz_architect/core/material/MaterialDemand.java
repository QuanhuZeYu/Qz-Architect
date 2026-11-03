package club.heiqi.qz_architect.core.material;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 汇总目标语义材料；静态执行记录和动态宿主检查分别选择需求，精确库存独立叠合。 */
public final class MaterialDemand {

    public static final int MAX_ROWS = 64;
    public static final int MAX_DATA_BYTES = 16 * 1024 * 1024;
    public static final long MAX_PAGE_BYTES = 32L * 1024 * 1024;
    public static final int MAX_IDENTITY_LENGTH = 4096;

    private MaterialDemand() {}

    /** 平台运行时提供规范化的不透明物品资料，核心负责保存和精确比较，完整来源归蓝图保存。 */
    public static final class Row {

        public final String identity;
        public final int damage;
        public final long count;
        private final byte[] data;
        private final String bindingKey;

        public Row(String identity, int damage, long count) {
            this(identity, damage, count, null);
        }

        public Row(String identity, int damage, long count, byte[] data) {
            this.identity = Objects.requireNonNull(identity);
            if (!identity.contains(":") || identity.length() > MAX_IDENTITY_LENGTH || damage < 0 || count <= 0)
                throw new IllegalArgumentException("材料身份、damage 或数量无效");
            this.damage = damage;
            this.count = count;
            if (data != null && data.length > MAX_DATA_BYTES) throw new IllegalArgumentException("物品资料超过额度");
            this.data = data == null ? null : data.clone();
            this.bindingKey = itemKey();
        }

        public byte[] data() {
            return data == null ? null : data.clone();
        }

        public int dataBytes() {
            return data == null ? 0 : data.length;
        }

        public long memoryBytes() {
            return 96L + identity.length() * 2L + dataBytes();
        }

        private Row(Row item, long quantity) {
            if (quantity <= 0) throw new IllegalArgumentException("材料数量无效");
            identity = item.identity;
            damage = item.damage;
            count = quantity;
            data = item.data;
            bindingKey = item.bindingKey;
        }

        public Row withCount(long quantity) {
            return new Row(this, quantity);
        }

        public int compareItem(Row other) {
            int order = identity.compareTo(other.identity);
            if (order != 0) return order;
            order = Integer.compare(damage, other.damage);
            if (order != 0) return order;
            if (data == null || other.data == null) return data == other.data ? 0 : data == null ? -1 : 1;
            int length = Math.min(data.length, other.data.length);
            for (int i = 0; i < length; i++) {
                order = Integer.compare(data[i] & 255, other.data[i] & 255);
                if (order != 0) return order;
            }
            return Integer.compare(data.length, other.data.length);
        }

        /** 摘要提供 UI 稳定绑定键，物品归并以完整资料比较为准。 */
        public String key() {
            return bindingKey;
        }

        private String itemKey() {
            try {
                java.security.MessageDigest hash = java.security.MessageDigest.getInstance("SHA-256");
                if (data != null) hash.update(data);
                return identity + ":"
                    + damage
                    + ":"
                    + (data == null ? "none"
                        : java.util.Base64.getEncoder()
                            .encodeToString(hash.digest()));
            } catch (java.security.NoSuchAlgorithmException failure) {
                throw new IllegalStateException(failure);
            }
        }
    }

    /**
     * 按 identity 字典序、damage 和平台规范资料升序排列。complete 表示本轮扫描与归并完成，未解算数量另由 unresolved 表达。
     * partial 的 count、unresolved 是已统计下界；材料窗口有界，不提供跨修订分页，不能据此承诺备齐。
     * 单格主体按实际格位计数，组合按实际语义组计一次，实体和附加记录各自独立。
     * 同一请求可持续回执，revision 递增；processedMergeRows 是实际归并输入行的累计工作量。
     * query 按注册 identity 忽略大小写筛选；最终游标绑定内容、注册版本及 query 的稳定缓存快照。
     */
    public static final class Page {

        public final club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking tracking;
        public final boolean remaining;
        public final long unverified, unloaded, conflicts, unsupported;
        public final List<Row> rows;
        public final boolean more;
        public final String nextCursor;
        public final long unresolved;
        public final boolean complete;
        public final long revision, processedCells, totalCells, processedExtras, totalExtras, processedMergeRows;

        /** 兼容已有精确最终页；进度未知时沿用零值。 */
        public Page(List<Row> rows, boolean more, String nextCursor, long unresolved) {
            this(rows, more, nextCursor, unresolved, true, 0, 0, 0, 0, 0, 0);
        }

        public Page(List<Row> rows, boolean more, String nextCursor, long unresolved, boolean complete, long revision,
            long processedCells, long totalCells, long processedExtras, long totalExtras, long processedMergeRows) {
            this(rows, more, nextCursor, unresolved, complete, revision, processedCells, totalCells, processedExtras,
                totalExtras, processedMergeRows, club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking.STATIC,
                false, 0, 0, 0, 0);
        }

        public Page(List<Row> rows, boolean more, String nextCursor, long unresolved, boolean complete, long revision,
            long processedCells, long totalCells, long processedExtras, long totalExtras, long processedMergeRows,
            club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking tracking, boolean remaining,
            long unverified, long unloaded, long conflicts, long unsupported) {
            this.tracking = java.util.Objects.requireNonNull(tracking);
            this.remaining = remaining;
            this.unverified = unverified;
            this.unloaded = unloaded;
            this.conflicts = conflicts;
            this.unsupported = unsupported;
            if (rows.size() > MAX_ROWS || unresolved < 0
                || revision < 0
                || processedCells < 0
                || processedCells > totalCells
                || processedExtras < 0
                || processedExtras > totalExtras
                || processedMergeRows < 0
                || !complete && more
                || more != (nextCursor != null && !nextCursor.isEmpty()))
                throw new IllegalArgumentException("材料分页状态无效");
            ArrayList<Row> copy = new ArrayList<>(rows);
            for (Row row : copy) Objects.requireNonNull(row);
            this.rows = Collections.unmodifiableList(copy);
            this.more = more;
            this.nextCursor = nextCursor;
            this.unresolved = unresolved;
            this.complete = complete;
            this.revision = revision;
            this.processedCells = processedCells;
            this.totalCells = totalCells;
            this.processedExtras = processedExtras;
            this.totalExtras = totalExtras;
            this.processedMergeRows = processedMergeRows;
        }
    }
}
