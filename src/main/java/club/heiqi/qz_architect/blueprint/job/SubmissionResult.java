package club.heiqi.qz_architect.blueprint.job;

import java.util.Objects;

/**
 * 提交接纳结果：接纳并返回作业句柄，或结构／配额／授权拒绝。
 * 接纳不保证未来成功；被拒不接管调用者的任何资源（含来源租约）。
 * 异步导入校验尚未完成的来源不在此受理——未校验来源不能构建 PlacementRequest，须走独立导入操作。
 */
public final class SubmissionResult {
    /** 拒绝原因只有三类：结构非法、配额已满、授权拒绝。 */
    public enum Reject {
        /** 请求结构非法（选区、锚点、变换、作用域与模式的组合不成立）。 */
        MALFORMED,
        /** 在途作业配额已满。 */
        CAPACITY,
        /** 绑定的宿主授权上下文拒绝本次提交。 */
        NOT_AUTHORIZED
    }

    private final JobHandle handle;
    private final Reject reject;
    private final String detail;

    private SubmissionResult(JobHandle handle, Reject reject, String detail) {
        this.handle = handle;
        this.reject = reject;
        this.detail = detail;
    }

    public static SubmissionResult accepted(JobHandle handle) {
        return new SubmissionResult(Objects.requireNonNull(handle, "handle"), null, null);
    }

    public static SubmissionResult rejected(Reject reject, String detail) {
        return new SubmissionResult(null, Objects.requireNonNull(reject, "reject"),
            Objects.requireNonNull(detail, "detail"));
    }

    public boolean accepted() { return handle != null; }

    public JobHandle handle() {
        if (handle == null) throw new IllegalStateException("Submission was rejected: " + reject);
        return handle;
    }

    public Reject reject() {
        if (reject == null) throw new IllegalStateException("Submission was accepted");
        return reject;
    }

    public String detail() { return detail; }
}
