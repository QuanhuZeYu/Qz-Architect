package club.heiqi.qz_architect.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.placement.RegionBounds;

/**
 * 一次受预算限制的目标观察结果；未观察位置不会被冒充为满足。
 *
 * <p><b>五桶互斥且构成完整分母</b>：作用域内每个参与目标的位置恰好属于
 * {@link Status#SATISFIED} / {@link Status#MISSING} / {@link Status#CONTENT_PENDING} /
 * {@link Status#UNOBSERVED} / {@link Status#UNSUPPORTED} 之一；尚未扫到的位置计入
 * {@link Status#UNOBSERVED}，因此桶计数之和恒等于 {@link #candidateCount()}。
 * 明确忽略、模式外与非源流体由 {@link #excludedCount()} 单独承载，不进入分母。</p>
 *
 * <p><b>完整分母不等于完成</b>：{@link #isComplete()} 只说明目标面已全部规划过且没有待查位置；
 * 只有再加"每个参与位置都已满足"才是 {@link #isGloballyComplete()}。局部扫描永远不能宣称全局完成。</p>
 */
public final class ObservedTargetState {

    /** 单格观察结论；同一位置只允许一个状态。 */
    public enum Status {
        SATISFIED, MISSING, CONTENT_PENDING, UNOBSERVED, UNSUPPORTED
    }

    /**
     * 一格观察事实：绑定完整观察代（目标 / 规则 / 观察 / 连接 / 区块 / 批次）与来源原因。
     *
     * <p>只保存值，不持有世界或 TileEntity；旧代事实不得覆盖新代读数，因此这里保留整份
     * {@link ObservationGeneration} 而不是挑几个字段——缺一个水位就无法证明"这条事实属于哪次观察"。</p>
     */
    public static final class CellState {
        private final ObservationInvalidation.CellKey cell;
        private final Status status;
        private final ObservationGeneration generation;
        private final String source;
        private final String cause;

        public CellState(ObservationInvalidation.CellKey cell, Status status,
            ObservationGeneration generation, String source, String cause) {
            this.cell = java.util.Objects.requireNonNull(cell, "cell");
            this.status = java.util.Objects.requireNonNull(status, "status");
            this.generation = java.util.Objects.requireNonNull(generation, "generation");
            this.source = source;
            this.cause = cause;
        }

        public ObservationInvalidation.CellKey cell() { return cell; }
        public ObservationInvalidation.CellKey getCell() { return cell; }
        public Status status() { return status; }
        public Status getStatus() { return status; }
        public ObservationGeneration generation() { return generation; }
        public ObservationGeneration getGeneration() { return generation; }
        public long targetGeneration() { return generation.targetGeneration(); }
        public long getTargetGeneration() { return generation.targetGeneration(); }
        public long ruleGeneration() { return generation.ruleGeneration(); }
        public long getRuleGeneration() { return generation.ruleGeneration(); }
        public long observationGeneration() { return generation.observationGeneration(); }
        public long getObservationGeneration() { return generation.observationGeneration(); }
        public long connectionEpoch() { return generation.connectionEpoch().value(); }
        public long getConnectionEpoch() { return generation.connectionEpoch().value(); }
        public long chunkEpoch() { return generation.chunkEpoch(); }
        public long getChunkEpoch() { return generation.chunkEpoch(); }
        public long batch() { return generation.batch(); }
        public long getBatch() { return generation.batch(); }
        public String source() { return source; }
        public String getSource() { return source; }
        public String cause() { return cause; }
        public String getCause() { return cause; }
    }

    private final long projectionId;
    private final ObservationGeneration generation;
    private final long invalidationSequence;
    private final RegionBounds region;
    private final List<CellState> cells;
    private final EnumMap<Status, Integer> counts;
    private final int candidateCount;
    private final int excludedCount;
    private final boolean complete;
    private final String diagnostic;

    /**
     * @param cells          已确认的观察事实；未列入且参与分母的位置由本类补为 {@link Status#UNOBSERVED}
     * @param candidateCount 参与分母的目标位置总数（完整目标集，不是已扫描子集）
     * @param excludedCount  明确忽略 / 模式外 / 非源流体等不参与进度统计的位置数
     */
    public ObservedTargetState(long projectionId, ObservationGeneration generation, long invalidationSequence,
        RegionBounds region,
        List<CellState> cells, int candidateCount, int excludedCount, boolean complete, String diagnostic) {
        if (invalidationSequence < 0L) { throw new IllegalArgumentException("失效序列不得为负"); }
        this.invalidationSequence = invalidationSequence;
        if (candidateCount < 0 || excludedCount < 0) {
            throw new IllegalArgumentException("观察计数不得为负");
        }
        this.projectionId = projectionId;
        this.generation = java.util.Objects.requireNonNull(generation, "generation");
        this.region = region;
        this.cells = Collections.unmodifiableList(new ArrayList<CellState>(cells));
        this.candidateCount = candidateCount;
        this.excludedCount = excludedCount;
        this.complete = complete;
        this.diagnostic = diagnostic;
        counts = new EnumMap<Status, Integer>(Status.class);
        for (Status status : Status.values()) {
            counts.put(status, Integer.valueOf(0));
        }
        for (CellState cell : this.cells) {
            counts.put(cell.status(), Integer.valueOf(counts.get(cell.status()).intValue() + 1));
        }
        // 未列入事实的参与位置一律计入待确认：分母必须覆盖完整目标集，不能被已观察子集缩小。
        int missingFacts = candidateCount - this.cells.size();
        if (missingFacts < 0) {
            throw new IllegalArgumentException("观察事实多于参与目标数");
        }
        counts.put(Status.UNOBSERVED,
            Integer.valueOf(counts.get(Status.UNOBSERVED).intValue() + missingFacts));
    }

    public long projectionId() { return projectionId; }
    public long getProjectionId() { return projectionId; }
    /** 快照已覆盖的服务端失效流序列，不是观察 batch。 */
    public long getInvalidationSequence() { return invalidationSequence; }
    public ObservationGeneration generation() { return generation; }
    public ObservationGeneration getGeneration() { return generation; }
    public RegionBounds region() { return region; }
    public RegionBounds getRegion() { return region; }
    public List<CellState> cells() { return cells; }
    public List<CellState> getCells() { return cells; }
    public Map<Status, Integer> counts() { return Collections.unmodifiableMap(counts); }
    public int count(Status status) { return counts.get(status).intValue(); }
    public int getSatisfiedCount() { return count(Status.SATISFIED); }
    public int getMissingCount() { return count(Status.MISSING); }
    public int getContentPendingCount() { return count(Status.CONTENT_PENDING); }
    public int getUnobservedCount() { return count(Status.UNOBSERVED); }
    public int getUnsupportedCount() { return count(Status.UNSUPPORTED); }
    public int candidateCount() { return candidateCount; }
    public int getCandidateCount() { return candidateCount; }
    public int excludedCount() { return excludedCount; }
    public int getExcludedCount() { return excludedCount; }

    /** @return 五桶计数之和；恒等于参与分母。 */
    public int bucketedCount() {
        int total = 0;
        for (Status status : Status.values()) {
            total = Math.addExact(total, count(status));
        }
        return total;
    }

    public boolean isComplete() { return complete; }
    public boolean isGloballyComplete() {
        return complete && candidateCount > 0 && getSatisfiedCount() == candidateCount;
    }
    public String diagnostic() { return diagnostic; }
    public String getDiagnostic() { return diagnostic; }
}
