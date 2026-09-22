package club.heiqi.qz_architect.blueprint.execution;

import java.util.Objects;

/** 一次推进的事实，不是业务生命周期；计划结束也不代表结算或发布成功。 */
public final class WorkAdvance {
    public enum Kind { ADVANCED, YIELDED, WAITING, SLICE_COMPLETE, PLAN_COMPLETE, FAILED }
    public enum Wait { NONE, BUDGET, RESOURCE, BACKPRESSURE, IO, BUSINESS }
    private final Kind kind;
    private final Wait waiting;
    private final Throwable failure;
    private WorkAdvance(Kind kind, Wait waiting, Throwable failure) {
        this.kind = kind; this.waiting = waiting; this.failure = failure;
    }
    public static WorkAdvance advanced() { return new WorkAdvance(Kind.ADVANCED, Wait.NONE, null); }
    public static WorkAdvance yielded() { return new WorkAdvance(Kind.YIELDED, Wait.NONE, null); }
    public static WorkAdvance waiting(Wait reason) {
        if (Objects.requireNonNull(reason, "reason") == Wait.NONE) throw new IllegalArgumentException("Missing wait reason");
        return new WorkAdvance(Kind.WAITING, reason, null);
    }
    public static WorkAdvance sliceComplete() { return new WorkAdvance(Kind.SLICE_COMPLETE, Wait.NONE, null); }
    public static WorkAdvance planComplete() { return new WorkAdvance(Kind.PLAN_COMPLETE, Wait.NONE, null); }
    public static WorkAdvance failed(Throwable failure) {
        return new WorkAdvance(Kind.FAILED, Wait.NONE, Objects.requireNonNull(failure, "failure"));
    }
    public Kind kind() { return kind; }
    public Wait waiting() { return waiting; }
    public Throwable failure() { return failure; }
}
