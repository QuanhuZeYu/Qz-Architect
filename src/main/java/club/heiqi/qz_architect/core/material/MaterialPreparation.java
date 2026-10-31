package club.heiqi.qz_architect.core.material;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 备料按所选系统需求对照精确库存；静态执行页与动态宿主观察分别提供需求，物品键由平台提供。 */
public final class MaterialPreparation {

    private MaterialPreparation() {}

    public enum Filter {

        ALL,
        MISSING,
        AVAILABLE,
        READY;

        public boolean accepts(Item item) {
            switch (this) {
                case MISSING:
                    return item.missing > 0;
                case AVAILABLE:
                    return item.missing > 0 && item.available > 0;
                case READY:
                    return item.complete && item.missing == 0;
                default:
                    return true;
            }
        }
    }

    public static final class Item {

        public final MaterialDemand.Row material;
        public final String key;
        public final long stored, available, missing;
        public final boolean complete;

        public Item(MaterialDemand.Row material, String key, long stored, long available) {
            this(material, key, stored, available, true);
        }

        public Item(MaterialDemand.Row material, String key, long stored, long available, boolean complete) {
            if (stored < 0 || available < 0) throw new IllegalArgumentException("备料数量无效");
            this.material = Objects.requireNonNull(material);
            this.key = Objects.requireNonNull(key);
            this.stored = stored;
            this.available = available;
            this.complete = complete;
            missing = material.count > stored ? material.count - stored : 0;
        }

        public long loadable() {
            return Math.min(missing, available);
        }
    }

    /**
     * 同一显示页的数量在宿主线程取得，complete 表示该快照统计完整；后继重扫保留显示并置 refreshing。
     * 当前操作资格由 locked 与校验未知量独立裁决，转移仍携带库存版本；resetPage 明确替换后的分页归属。
     */
    public static final class Page {

        public final club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking tracking;
        public final boolean remaining;
        public final long unverified, unloaded, conflicts, unsupported;
        public final List<Item> rows;
        public final long containerRevision, unresolved;
        public final boolean locked, complete;
        public final long revision, processedCells, totalCells, processedExtras, totalExtras, processedMergeRows;
        public final String nextCursor;
        /** 正在生成后继需求；已完成显示快照保留，材料操作资格独立关闭。 */
        public final boolean refreshing;
        /** 显示页来自订阅自动重算后的首页，客户端同步归还旧游标与页号。 */
        public final boolean resetPage;

        public Page(List<Item> rows, long containerRevision, long unresolved, boolean locked, String nextCursor) {
            this(rows, containerRevision, unresolved, locked, nextCursor, true, 0, 0, 0, 0, 0, 0);
        }

        public Page(List<Item> rows, long containerRevision, long unresolved, boolean locked, String nextCursor,
            boolean complete, long revision, long processedCells, long totalCells, long processedExtras,
            long totalExtras, long processedMergeRows) {
            this(rows, containerRevision, unresolved, locked, nextCursor, complete, revision, processedCells, totalCells,
                processedExtras, totalExtras, processedMergeRows,
                club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking.STATIC, false, 0, 0, 0, 0);
        }

        public Page(List<Item> rows, long containerRevision, long unresolved, boolean locked, String nextCursor,
            boolean complete, long revision, long processedCells, long totalCells, long processedExtras,
            long totalExtras, long processedMergeRows,
            club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking tracking, boolean remaining,
            long unverified, long unloaded, long conflicts, long unsupported) {
            this(rows, containerRevision, unresolved, locked, nextCursor, complete, revision, processedCells, totalCells,
                processedExtras, totalExtras, processedMergeRows, tracking, remaining, unverified, unloaded, conflicts,
                unsupported, false);
        }

        public Page(List<Item> rows, long containerRevision, long unresolved, boolean locked, String nextCursor,
            boolean complete, long revision, long processedCells, long totalCells, long processedExtras,
            long totalExtras, long processedMergeRows,
            club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking tracking, boolean remaining,
            long unverified, long unloaded, long conflicts, long unsupported, boolean refreshing) {
            this(rows, containerRevision, unresolved, locked, nextCursor, complete, revision, processedCells, totalCells,
                processedExtras, totalExtras, processedMergeRows, tracking, remaining, unverified, unloaded, conflicts,
                unsupported, refreshing, false);
        }

        public Page(List<Item> rows, long containerRevision, long unresolved, boolean locked, String nextCursor,
            boolean complete, long revision, long processedCells, long totalCells, long processedExtras,
            long totalExtras, long processedMergeRows,
            club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking tracking, boolean remaining,
            long unverified, long unloaded, long conflicts, long unsupported, boolean refreshing, boolean resetPage) {
            this.resetPage = resetPage;
            this.refreshing = refreshing;
            this.tracking = java.util.Objects.requireNonNull(tracking);
            this.remaining = remaining;
            this.unverified = unverified;
            this.unloaded = unloaded;
            this.conflicts = conflicts;
            this.unsupported = unsupported;
            if (rows.size() > MaterialDemand.MAX_ROWS || containerRevision < 0
                || unresolved < 0
                || revision < 0
                || processedCells < 0
                || processedCells > totalCells
                || processedExtras < 0
                || processedExtras > totalExtras
                || processedMergeRows < 0
                || !complete && nextCursor != null) throw new IllegalArgumentException("备料页无效");
            this.rows = Collections.unmodifiableList(new ArrayList<>(rows));
            this.containerRevision = containerRevision;
            this.unresolved = unresolved;
            this.locked = locked || !complete || refreshing;
            this.nextCursor = nextCursor;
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
