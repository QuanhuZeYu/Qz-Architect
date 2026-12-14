package club.heiqi.qz_architect.core.construction;

import club.heiqi.qz_architect.core.construction.SiteInspection.Result;
import club.heiqi.qz_architect.core.construction.SiteInspection.Status;

/** 逐格复核的进度快照。含蓝图空气格，不含实体；各格观测时间不同，不能据此推进施工作业。 */
public final class SiteReview {

    public final long total, processed, matching, missing, occupied, different, unchecked, unsupported;
    public final Result example;

    private SiteReview(Scan scan) {
        total = scan.total;
        processed = scan.processed;
        matching = scan.counts[Status.MATCH.ordinal()];
        missing = scan.counts[Status.MISSING.ordinal()];
        occupied = scan.counts[Status.OCCUPIED.ordinal()];
        different = scan.counts[Status.DIFFERENT.ordinal()];
        unchecked = scan.counts[Status.UNCHECKED.ordinal()];
        unsupported = scan.counts[Status.UNSUPPORTED.ordinal()];
        example = scan.example;
    }

    public static SiteReview restore(long total, long matching, long missing, long occupied, long different,
        long unchecked, long unsupported, Result example) {
        Scan scan = new Scan(total);
        scan.counts[Status.MATCH.ordinal()] = matching;
        scan.counts[Status.MISSING.ordinal()] = missing;
        scan.counts[Status.OCCUPIED.ordinal()] = occupied;
        scan.counts[Status.DIFFERENT.ordinal()] = different;
        scan.counts[Status.UNCHECKED.ordinal()] = unchecked;
        scan.counts[Status.UNSUPPORTED.ordinal()] = unsupported;
        for (long count : scan.counts) {
            if (count < 0 || count > total - scan.processed) throw new IllegalArgumentException("复核统计无效");
            scan.processed += count;
        }
        if (example == null ? scan.processed != matching
            : example.status == Status.MATCH || scan.counts[example.status.ordinal()] == 0) {
            throw new IllegalArgumentException("复核示例与统计不符");
        }
        scan.example = example;
        return scan.snapshot();
    }

    /** 一轮只保留分项计数与一个示例，优先给出能对照字段的状态差异。 */
    public static final class Scan {

        private final long total;
        private final long[] counts = new long[Status.values().length];
        private long processed;
        private Result example;

        public Scan(long total) {
            if (total <= 0) throw new IllegalArgumentException("复核范围为空");
            this.total = total;
        }

        public void accept(Result result) {
            if (processed >= total) throw new IllegalStateException("复核结果超过实例范围");
            counts[result.status.ordinal()]++;
            processed++;
            if (result.status == Status.MATCH) return;
            if (example == null || result.status == Status.DIFFERENT && example.status != Status.DIFFERENT) {
                example = result;
            }
        }

        public SiteReview snapshot() {
            return new SiteReview(this);
        }
    }
}
