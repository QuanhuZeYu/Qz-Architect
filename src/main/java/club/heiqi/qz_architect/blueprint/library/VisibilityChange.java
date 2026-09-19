package club.heiqi.qz_architect.blueprint.library;

/**
 * 可见性切换的三值结果（用户 2026-09-19 裁定 ②）：拒绝语义必须显式，但不能把「无权」与「不存在」混为一谈。
 *
 * <p><b>为什么「不存在」与「不可见」合并</b>：权限模型的硬语义是「不可见」——把二者区分开，等于给任何
 * 连接者一个探测他人蓝图存在性的接口。请求方看不到的蓝图，对它一律按「不存在」回答；服主 / OP 只可能因
 * 「确实不存在」拿到 {@link #NOT_FOUND}。</p>
 */
public enum VisibilityChange {

    /** 已切换并落盘。 */
    CHANGED,

    /** 蓝图不存在，或对请求方不可见。 */
    NOT_FOUND,

    /** 蓝图可见，但请求方既不是创建者也不是服主 / OP。 */
    FORBIDDEN
}
