package club.heiqi.qz_architect.blueprint.job;

import java.util.EnumSet;
import java.util.Set;

/**
 * <b>蓝图作业的统一生命周期</b>（捕获与放置共用；用户 2026-09-17 裁定「事件系统、生命周期枚举控制流水线」）。
 *
 * <p><b>为什么要有统一枚举</b>：捕获与放置此前各自在私有内部类里维护阶段（捕获是内部枚举 CHUNKS/CELLS/DONE、
 * 放置是把阶段名散在作业推进里），于是「取消在哪里受理」「失败后还能不能推进」这类问题每处都要单独回答一次，
 * 答案还不一样。统一枚举把这些问题收成一个地方：<b>迁移矩阵是本枚举的唯一真源</b>，流水线只能沿矩阵走。</p>
 *
 * <p><b>阶段与既有实现的对应</b>（对内允许更细，对外只有这一套）：捕获的区块检查 ＝ {@link #SCANNING}、
 * 逐 cell 编码 ＝ {@link #ENCODING}；放置的预检 / 快照 ＝ {@link #SCANNING}、写入 ＝ {@link #ENCODING}、
 * 终局化与校验 ＝ {@link #FINALIZING}；{@link #TRANSFERRING} 预留给跨端分片传输（取向文档 §2.10，待 S7）。</p>
 *
 * <p><b>终态不可再迁移</b>：{@link #DONE} / {@link #CANCELLED} / {@link #FAILED} 的 {@link #allowedNext()}
 * 为空集——「失败之后又推进」是流水线最危险的状态，必须在类型层面就不允许。</p>
 */
public enum BlueprintJobStage {

    /** 已创建、尚未开始推进。 */
    CREATED,

    /** 读取 / 准备阶段：捕获是区块可用性检查，放置是预检与快照。 */
    SCANNING,

    /** 产出数据阶段：捕获是逐 cell 编码，放置是逐格写入。 */
    ENCODING,

    /** 跨端传输阶段（分片发送 / 接收；待 S7 落地后接入）。 */
    TRANSFERRING,

    /** 收口阶段：放置的终局化与校验、捕获的完整性与落盘。 */
    FINALIZING,

    /** 成功终态。 */
    DONE,

    /** 暂停：唯一可以从暂停恢复的非终态。 */
    PAUSED,

    /** 取消终态。 */
    CANCELLED,

    /** 失败终态。 */
    FAILED;

    private static final Set<BlueprintJobStage> TERMINAL = EnumSet.of(DONE, CANCELLED, FAILED);

    /** @return 是否终态（终态之后不得再迁移） */
    public boolean isTerminal() {
        return TERMINAL.contains(this);
    }

    /**
     * 该阶段允许迁移到的目标集合（<b>迁移矩阵的唯一真源</b>）。
     *
     * <p>推进态都可以取消 / 失败；暂停只能从推进态进入；终态集合为空。暂停后允许恢复到任一推进态，
     * 由 {@code JobLifecycle.resume()} 还原到暂停前的那个阶段。</p>
     *
     * @return 允许的目标集合（终态返回空集）
     */
    public Set<BlueprintJobStage> allowedNext() {
        switch (this) {
            case CREATED:
                return EnumSet.of(SCANNING, CANCELLED, FAILED);
            case SCANNING:
                return EnumSet.of(ENCODING, TRANSFERRING, FINALIZING, PAUSED, CANCELLED, FAILED);
            case ENCODING:
                return EnumSet.of(TRANSFERRING, FINALIZING, PAUSED, CANCELLED, FAILED);
            case TRANSFERRING:
                return EnumSet.of(FINALIZING, PAUSED, CANCELLED, FAILED);
            case FINALIZING:
                return EnumSet.of(DONE, CANCELLED, FAILED);
            case PAUSED:
                return EnumSet.of(SCANNING, ENCODING, TRANSFERRING, FINALIZING, CANCELLED, FAILED);
            default:
                return EnumSet.noneOf(BlueprintJobStage.class);
        }
    }
}
