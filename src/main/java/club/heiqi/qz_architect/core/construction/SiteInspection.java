package club.heiqi.qz_architect.core.construction;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 一个世界格的主体对照。与库存、安装准入和静态进度独立，不代表组成或整图完成。 */
public final class SiteInspection {

    public static final int MAX_CELLS = 64;
    public static final int MAX_FIELDS = 16;
    public static final int MAX_FIELD_KEY = 64;
    public static final int MAX_BRIEF = 192;

    private SiteInspection() {}

    /** 只读失效通知，提取后交给下一批继续合并。无变化时返回空引用。 */
    public interface Changes {

        Predicate<Cell> drain();
    }

    public enum Status {
        MATCH,
        MISSING,
        OCCUPIED,
        DIFFERENT,
        UNCHECKED,
        UNSUPPORTED
    }

    public static final class Cell {

        public final long x, y, z;

        public Cell(long x, long y, long z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Cell)) return false;
            Cell cell = (Cell) other;
            return x == cell.x && y == cell.y && z == cell.z;
        }

        @Override
        public int hashCode() {
            return (Long.hashCode(x) * 31 + Long.hashCode(y)) * 31 + Long.hashCode(z);
        }
    }

    /** 扩展以正式内容身份细分共享宿主。字段仅用于显示，不能用截断的文本判等。 */
    public static final class Description {

        private final Map<String, String> fields = new LinkedHashMap<>();
        private String identity, problem;

        private Description(Interpretation subject, BiConsumer<Interpretation, Description> describe) {
            identity = subject.identity;
            problem = "";
            // 无法把局部姿态编码为世界姿态时，状态中仍是原方向，不能拿来对照或显示。
            if (SemanticFields.get(subject.state, "local_basis") != null) {
                unknown("目标姿态尚不能转换为世界方向");
                return;
            }
            // 安装或材料受限不等于缺失语义。只有解释不完整时才沿用其诊断。
            String gap = SemanticFields.text(subject.state, "semantic_gap");
            if (gap != null || subject.state == null || !subject.semanticComplete) {
                unknown(gap);
                unknown(subject.problem);
                unknown("内容语义不完整");
                return;
            }
            if (subject.partialOrientation) field("orientation_fit", "partial");
            field("facing", SemanticFields.text(subject.state, "facing"));
            field("up", SemanticFields.text(subject.state, "up"));
            describe.accept(subject, this);
        }

        private void variant(SemanticValue state) {
            SemanticValue value = SemanticFields.get(state, "variant");
            if (value != null && value.type == SemanticValue.Type.INT) field("variant", Long.toString(value.bits()));
        }

        public void identity(String name) {
            if (name != null && !name.isEmpty()) identity = name;
        }

        /** 扩展可覆盖通用字段；契约没有声明该维度时传空值，移除默认说明。 */
        public void field(String key, String value) {
            if (key.isEmpty() || key.length() > MAX_FIELD_KEY) return;
            if (value == null || value.isEmpty()) {
                fields.remove(key);
                return;
            }
            if (fields.size() < MAX_FIELDS || fields.containsKey(key)) fields.put(key, brief(value));
        }

        public void unknown(String reason) {
            if (problem.isEmpty() && reason != null && !reason.isEmpty()) problem = reason;
        }
    }

    /** 只跨线程交付有界摘要，不持有源记录和宿主对象。 */
    public static final class Side {

        public final String identity;
        public final Map<String, String> fields;

        private Side(String identity, Map<String, String> fields) {
            this.identity = brief(identity);
            this.fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        }

        public static Side restore(String identity, Map<String, String> fields) {
            if (fields.size() > MAX_FIELDS) throw new IllegalArgumentException("现场字段过多");
            for (Map.Entry<String, String> entry : fields.entrySet()) {
                String key = entry.getKey();
                String value = entry.getValue();
                if (key.isEmpty() || key.length() > MAX_FIELD_KEY || value.isEmpty() || value.length() > MAX_BRIEF) {
                    throw new IllegalArgumentException("现场字段无效");
                }
            }
            return new Side(identity, fields);
        }
    }

    public static final class Result {

        public final Cell cell;
        public final Status status;
        public final Side target, actual;
        public final String problem;

        public Result(Cell cell, Status status, Side target, Side actual, String problem) {
            this.cell = Objects.requireNonNull(cell);
            this.status = Objects.requireNonNull(status);
            if ((target == null) != (actual == null)
                || target == null && status != Status.UNCHECKED && status != Status.UNSUPPORTED) {
                throw new IllegalArgumentException("现场对照缺少摘要");
            }
            this.target = target;
            this.actual = actual;
            this.problem = brief(problem);
        }
    }

    public static Result unsupported(Cell cell, String reason) {
        return new Result(cell, Status.UNSUPPORTED, null, null, reason);
    }

    public static Result unchecked(Cell cell) {
        return new Result(cell, Status.UNCHECKED, null, null, "");
    }

    /** 使用已变换的目标与按该目标观察的现场，两侧均不得再变换。 */
    public static Result compare(Cell cell, Interpretation target, Interpretation actual, boolean empty,
        BiConsumer<Interpretation, Description> describe) {
        if (target == null || actual == null) return unsupported(cell, "缺少可比较的内容解释");
        Description wanted = new Description(target, describe);
        Description observed = new Description(actual, describe);
        String problem = wanted.problem.isEmpty() ? observed.problem : wanted.problem;
        Status status;
        if (!problem.isEmpty()) {
            status = Status.UNSUPPORTED;
        } else if (!target.identity.equals(actual.identity) || !wanted.identity.equals(observed.identity)) {
            status = empty ? Status.MISSING : Status.OCCUPIED;
        } else {
            SemanticValue expected = target.comparisonState();
            SemanticValue found = actual.comparisonState();
            status = target.tileEntity == actual.tileEntity && expected.equals(found) ? Status.MATCH : Status.DIFFERENT;
            if (status == Status.DIFFERENT) {
                wanted.variant(expected);
                observed.variant(found);
            }
        }
        return new Result(cell, status, new Side(wanted.identity, wanted.fields),
            new Side(observed.identity, observed.fields), problem);
    }

    private static String brief(String text) {
        if (text == null) return "";
        return text.length() <= MAX_BRIEF ? text : text.substring(0, MAX_BRIEF - 1) + "…";
    }
}
