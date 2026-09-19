package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException;

/**
 * 本地打开蓝图失败的两类语义：<b>超出放置预算</b>（文件还在、只是本机限额不够）与<b>无效</b>。
 *
 * <p>「可下载但当前不可放置」必须与真·损坏<b>分开报</b>，否则玩家会去怀疑文件坏了，而不是去调限额。
 * 判据是解码层的专用异常类型：{@link BlueprintTooLargeException} 是 decode policy 十项限额的专用
 * 抛出类型（见 {@code QzbpBinaryCodec} 内 {@code DecodeContext}），其余格式问题都是普通
 * {@code BlueprintFormatException}。</p>
 *
 * <p>抽成枚举而不是在 {@code selectBlueprint} 的 catch 里就地三元：这样「每个取值都有文案键」「键与
 * lang 文件一一对应」「哪一类才该记 WARN」三件事都能被单测遍历验证（形参是枚举，遍历即覆盖），
 * 失败分类也就不再依赖那条只有实机能走到的 catch 分支。</p>
 */
public enum PlacementOpenFailure {

    /**
     * 文件是合法 QZBP，但超出本机运行态的放置限额（十项之一；调大对应上限即可打开）。
     *
     * <p>多人联机时本地不设卡（{@link ClientDecodePolicies#localRead(boolean)} 取宽松策略），所以这条
     * 实际出现在单人集成服务器；联机的同类失败由服务端受理时以 {@code BLUEPRINT_TOO_LARGE} 回执。</p>
     */
    BUDGET_EXCEEDED("qz_architect.placement.file_over_budget", true),

    /** 文件损坏、被截断、含不支持的状态，或已不再是蓝图目录内的普通文件。 */
    INVALID("qz_architect.placement.file_invalid", false);

    private final String translationKey;
    private final boolean budgetExceeded;

    PlacementOpenFailure(String translationKey, boolean budgetExceeded) {
        this.translationKey = translationKey;
        this.budgetExceeded = budgetExceeded;
    }

    /**
     * 按失败原因分类。
     *
     * <p>只看直接异常、不剥 cause：{@code BlueprintFileLoader#load} 把解码层的异常原样上抛，自己只在
     * 文件层面（空文件 / 超 int / 读中变化 / 路径越界）另造普通 {@code IOException}。</p>
     *
     * @param failure 打开阶段抛出的异常
     * @return 分类结果；{@code null} 按 {@link #INVALID} 处理（调用方不应传 null）
     */
    public static PlacementOpenFailure of(Throwable failure) {
        return failure instanceof BlueprintTooLargeException ? BUDGET_EXCEEDED : INVALID;
    }

    /** @return 语言键（必须与 {@code assets/qz_architect/lang/*.lang} 一一对应） */
    public String translationKey() {
        return translationKey;
    }

    /**
     * @return 是否「文件还在、只是超预算」。日志级别按它分：超预算是可运维处置的 WARN，
     *         其余（损坏 / 截断 / 越界）按 ERROR 记录。
     */
    public boolean isBudgetExceeded() {
        return budgetExceeded;
    }
}
