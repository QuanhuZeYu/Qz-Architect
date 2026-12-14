package club.heiqi.qz_architect.core.construction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** 作业拥有施工事实；会话按实例发布当前轮快照，所有消费者共用占用与停止资格。 */
public final class ConstructionStatus {

    public enum Mode {
        CREATIVE,
        SURVIVAL
    }

    public enum State {

        RUNNING(true, true),
        STOPPING(true, false),
        COMPLETE(false, false),
        COMPLETE_WITH_ERRORS(false, false),
        CANCELLED(false, false),
        FAILED(false, false);

        private final boolean busy, canStop;

        State(boolean busy, boolean canStop) {
            this.busy = busy;
            this.canStop = canStop;
        }

        public boolean busy() {
            return busy;
        }

        public boolean canStop() {
            return canStop;
        }
    }

    public enum Stage {
        PREPARING,
        INDEXING_ATTACHMENTS,
        BUILDING,
        BLOCKS,
        TILE_ENTITIES,
        ENTITIES,
        LIGHTING,
        NOTIFICATIONS,
        VERIFYING,
        CLOSING,
        FINISHED
    }

    /** 计数保留业务口径，展示端按当前语言组合文案。errors 包含单项异常，作业失败另见诊断。 */
    public static final class Statistics {

        public static final Statistics EMPTY = new Statistics(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        public final long completedRows, placedActions, satisfiedOnCheck, missing, conflicts, unsupported, errors,
            references;
        /** 兼容字段：仅 materialTotalsAvailable 为 true 时可读取；其余情况为 0，不表示混合总数。 */
        public final long usedMaterials, returnedMaterials, uncertainMaterials;
        public final boolean materialTotalsAvailable;
        public final MaterialUsage.Snapshot materialUsage;

        /** 旧调用者明确提供已有同口径件数，保留其数字及可用性，不反推材料身份。 */
        public Statistics(long completedRows, long placedActions, long satisfiedOnCheck, long missing, long conflicts,
            long unsupported, long errors, long references, long usedMaterials, long returnedMaterials,
            long uncertainMaterials) {
            this.completedRows = completedRows;
            this.placedActions = placedActions;
            this.satisfiedOnCheck = satisfiedOnCheck;
            this.missing = missing;
            this.conflicts = conflicts;
            this.unsupported = unsupported;
            this.errors = errors;
            this.references = references;
            this.usedMaterials = usedMaterials;
            this.returnedMaterials = returnedMaterials;
            this.uncertainMaterials = uncertainMaterials;
            materialTotalsAvailable = true;
            materialUsage = MaterialUsage.Snapshot.EMPTY;
        }

        public Statistics(long completedRows, long placedActions, long satisfiedOnCheck, long missing, long conflicts,
            long unsupported, long errors, long references, MaterialUsage.Snapshot materialUsage) {
            this.completedRows = completedRows;
            this.placedActions = placedActions;
            this.satisfiedOnCheck = satisfiedOnCheck;
            this.missing = missing;
            this.conflicts = conflicts;
            this.unsupported = unsupported;
            this.errors = errors;
            this.references = references;
            this.materialUsage = Objects.requireNonNull(materialUsage);
            materialTotalsAvailable = materialUsage.materialTotalsAvailable;
            MaterialUsage.Row only = materialTotalsAvailable ? materialUsage.valueAt(0) : null;
            usedMaterials = only == null ? 0 : only.used;
            returnedMaterials = only == null ? 0 : only.returned;
            uncertainMaterials = only == null ? 0 : only.uncertain;
        }

        public static Statistics creative(long errors) {
            return new Statistics(0, 0, 0, 0, 0, 0, errors, 0, 0, 0, 0);
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Statistics)) return false;
            Statistics s = (Statistics) other;
            return completedRows == s.completedRows && placedActions == s.placedActions
                && satisfiedOnCheck == s.satisfiedOnCheck
                && missing == s.missing
                && conflicts == s.conflicts
                && unsupported == s.unsupported
                && errors == s.errors
                && references == s.references
                && usedMaterials == s.usedMaterials
                && returnedMaterials == s.returnedMaterials
                && uncertainMaterials == s.uncertainMaterials
                && materialTotalsAvailable == s.materialTotalsAvailable
                && materialUsage.equals(s.materialUsage);
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                completedRows,
                placedActions,
                satisfiedOnCheck,
                missing,
                conflicts,
                unsupported,
                errors,
                references,
                usedMaterials,
                returnedMaterials,
                uncertainMaterials,
                materialTotalsAvailable,
                materialUsage);
        }
    }

    /** 只携带异常原文与定位上下文；预期的缺料、冲突和能力缺口由统计表达。 */
    public static final class Diagnostic {

        public enum Kind {
            ITEM,
            FAILURE
        }

        public final Kind kind;
        public final String context, message;

        public Diagnostic(Kind kind, String context, String message) {
            this.kind = Objects.requireNonNull(kind);
            this.context = Objects.requireNonNull(context);
            this.message = Objects.requireNonNull(message);
        }

        public static Diagnostic exception(Kind kind, String context, Throwable error) {
            return new Diagnostic(kind, context, error.toString());
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Diagnostic && kind == ((Diagnostic) other).kind
                && context.equals(((Diagnostic) other).context)
                && message.equals(((Diagnostic) other).message);
        }

        @Override
        public int hashCode() {
            return Objects.hash(kind, context, message);
        }
    }

    public final UUID instance;
    public final Mode mode;
    public final State state;
    public final Stage stage;
    /** completed 是已尝试动作数；total 可随来源发现增长，生存完成数由 statistics.completedRows 表达。 */
    public final long completed, total;
    public final Statistics statistics;
    public final List<Diagnostic> diagnostics;
    /** 仅在生存建造收尾后提供；新作业不会沿用上一轮报告。 */
    public final ConstructionReport report;

    public ConstructionStatus(UUID instance, Mode mode, State state, Stage stage, long completed, long total,
        Statistics statistics, List<Diagnostic> diagnostics) {
        this(instance, mode, state, stage, completed, total, statistics, diagnostics, null);
    }

    public ConstructionStatus(UUID instance, Mode mode, State state, Stage stage, long completed, long total,
        Statistics statistics, List<Diagnostic> diagnostics, ConstructionReport report) {
        if (report != null && (mode != Mode.SURVIVAL || state.busy() || !report.origin.id.equals(instance)))
            throw new IllegalArgumentException("施工报告与作业不匹配");
        this.report = report;
        this.instance = Objects.requireNonNull(instance);
        this.mode = Objects.requireNonNull(mode);
        this.state = Objects.requireNonNull(state);
        this.stage = Objects.requireNonNull(stage);
        this.completed = completed;
        this.total = total;
        this.statistics = Objects.requireNonNull(statistics);
        this.diagnostics = Collections.unmodifiableList(new ArrayList<>(diagnostics));
    }

    public boolean busy() {
        return state.busy();
    }

    public boolean canStop() {
        return state.canStop();
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof ConstructionStatus)) return false;
        ConstructionStatus s = (ConstructionStatus) other;
        return instance.equals(s.instance) && mode == s.mode
            && state == s.state
            && stage == s.stage
            && completed == s.completed
            && total == s.total
            && statistics.equals(s.statistics)
            && diagnostics.equals(s.diagnostics)
            && Objects.equals(report, s.report);
    }

    @Override
    public int hashCode() {
        return Objects.hash(instance, mode, state, stage, completed, total, statistics, diagnostics, report);
    }
}
