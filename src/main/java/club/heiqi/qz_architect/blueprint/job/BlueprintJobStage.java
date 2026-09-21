package club.heiqi.qz_architect.blueprint.job;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * <b>蓝图作业的统一生命周期</b>（捕获与放置共用；用户 2026-09-17 裁定「事件系统、生命周期枚举控制流水线」）。
 *
 * <p><b>为什么要有统一枚举</b>：捕获与放置此前各自在私有内部类里维护阶段（捕获是内部枚举 CHUNKS/CELLS/DONE、
 * 放置是把阶段名散在作业推进里），于是「取消在哪里受理」「失败后还能不能推进」这类问题每处都要单独回答一次，
 * 答案还不一样。统一枚举把这些问题收成一个地方：<b>迁移矩阵是本枚举的唯一真源</b>，流水线只能沿矩阵走。</p>
 *
 * <p><b>阶段对应的现状</b>（对内允许更细，对外只有这一套）：捕获侧<b>已接入</b>——区块检查 ＝ {@link #SCANNING}、
 * 逐 cell 编码 ＝ {@link #ENCODING}。<b>{@link #FINALIZING} 在捕获侧只是收尾规则内部的一次瞬时过渡</b>（`JobLifecycle.finish(true)` 从当前阶段跳到 FINALIZING 再落 DONE）：真正的收口动作（`writer.complete()` ＋ 交出整份字节）发生在 {@link #ENCODING} 阶段的逐格推进里，捕获侧也<b>不落盘</b>（字节直接交给网络层）——独立审查实测：作业的逐 tick 阶段序列里从未出现过 FINALIZING，外部不可观测。放置侧的<b>目标映射</b>是预检 / 快照 ＝ {@link #SCANNING}、
 * 写入 ＝ {@link #ENCODING}、终局化与校验 ＝ {@link #FINALIZING}。放置侧另有一套 <b>11 个相位</b>（跨端读数，
 * 仍走自己的稳定码），与统一阶段的对应关系是显式的两张表：推进相位用 {@code Stage.unifiedProgress()} 投影，
 * 终态用 {@code Settlement}（成功 / 失败 / 取消 / 停机放弃）决定——{@link #DONE} 只说明「结束了」，不说明「以什么
 * 方式结束」，因此<b>不参与推进投影</b>；流水线接线本身待 S9-2 收尾。回滚在统一枚举里是 {@link #ROLLING_BACK}：
 * 它是真正的推进阶段（跨 tick、要读回滚账本、还可能再失败），出口只有失败与取消。{@link #TRANSFERRING} 预留给
 * 跨端分片传输（取向文档 §2.10，待 S7）。</p>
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

    /**
     * 收口阶段：放置的终局化与校验；<b>捕获侧只作一次瞬时过渡</b>（真正的收口动作在 {@link #ENCODING} 的逐格
     * 推进里，捕获也不落盘）——独立审查实测：作业逐 tick 的阶段序列里从不出现本阶段，外部不可观测。
     */
    FINALIZING,

    /**
     * <b>回滚阶段</b>：作业已经写过世界，失败后必须先把已写入的格还原（MOVE / REMOVE 的
     * ROLLBACK 与 ROLLBACK_FINALIZE 两个相位投影到本阶段）。
     *
     * <p><b>2B 起 BUILD 不再进入本阶段</b>：BUILD 失败 / 取消 / 接管 / 停机一律<b>保留已写入的现场</b>、
     * 不回滚（重试 = 对当前世界重新匹配补建），因此 BUILD 的段级子相位不产生任何本阶段读数。
     * 统一迁移矩阵本身<b>不变</b>（不加回边、不删边）。</p>
     *
     * <p><b>为什么它是一个阶段而不是「失败的子状态」</b>：回滚会跨多个 tick、要读回滚账本、还可能再失败——
     * 它是一个真正的推进阶段，必须能被取消/观测；把它塞进终态会让「作业还在动」这件事在状态上消失。</p>
     *
     * <p>本阶段<b>不可暂停</b>（回滚要么一次做完、要么如实报告不完整），也<b>不回到成功终态</b>——回滚链的出口
     * 只有失败或取消。</p>
     */
    ROLLING_BACK,

    /** 成功终态。 */
    DONE,

    /** 暂停：唯一可以从暂停恢复的非终态。 */
    PAUSED,

    /** 取消终态。 */
    CANCELLED,

    /** 失败终态。 */
    FAILED;

    private static final Set<BlueprintJobStage> TERMINAL = EnumSet.of(DONE, CANCELLED, FAILED);

    // 迁移矩阵的各个分支做成不可变常量：既避免每次迁移都分配一个可被调用方改动的集合，
    // 也让「矩阵是只读真源」在类型上成立
    private static final Set<BlueprintJobStage> FROM_CREATED =
        Collections.unmodifiableSet(EnumSet.of(SCANNING, CANCELLED, FAILED));
    private static final Set<BlueprintJobStage> FROM_SCANNING =
        Collections.unmodifiableSet(EnumSet.of(ENCODING, TRANSFERRING, FINALIZING, PAUSED, CANCELLED, FAILED));
    private static final Set<BlueprintJobStage> FROM_ENCODING =
        Collections.unmodifiableSet(EnumSet.of(TRANSFERRING, FINALIZING, ROLLING_BACK, PAUSED, CANCELLED, FAILED));
    private static final Set<BlueprintJobStage> FROM_TRANSFERRING =
        Collections.unmodifiableSet(EnumSet.of(FINALIZING, ROLLING_BACK, PAUSED, CANCELLED, FAILED));
    private static final Set<BlueprintJobStage> FROM_FINALIZING =
        Collections.unmodifiableSet(EnumSet.of(DONE, ROLLING_BACK, PAUSED, CANCELLED, FAILED));
    private static final Set<BlueprintJobStage> FROM_PAUSED =
        Collections.unmodifiableSet(EnumSet.of(
            SCANNING, ENCODING, TRANSFERRING, FINALIZING, ROLLING_BACK, CANCELLED, FAILED));
    // 回滚只能来自「已经写过世界」的阶段：SCANNING 阶段失败时还没有任何东西需要还原，直接落终态
    // （放置侧的判据是 writesStarted，不是阶段名）。出口只有两个：回滚链结束一律是失败码；
    // 服务端停机时（放置侧 Settlement.ABANDONED，不经过 complete()）必须能从回滚中途收口，
    // 否则「停机」这条真实路径会在统一矩阵上抛非法迁移（独立审查实测）。
    private static final Set<BlueprintJobStage> FROM_ROLLING_BACK =
        Collections.unmodifiableSet(EnumSet.of(CANCELLED, FAILED));
    private static final Set<BlueprintJobStage> NO_TRANSITIONS =
        Collections.unmodifiableSet(EnumSet.noneOf(BlueprintJobStage.class));

    /** @return 是否终态（终态之后不得再迁移） */
    public boolean isTerminal() {
        return TERMINAL.contains(this);
    }

    /**
     * 该阶段允许迁移到的目标集合（<b>迁移矩阵的唯一真源</b>）。
     *
     * <p>推进态都可以取消 / 失败；终态集合为空。<b>暂停不是每个阶段都允许</b>：{@link #CREATED} 明确不允许
     * （还没开始，暂停没有意义，调用 {@code JobLifecycle.pause()} 会抛错）；{@link #SCANNING} / {@link #ENCODING} /
     * {@link #TRANSFERRING} / {@link #FINALIZING} 都可暂停，暂停后由 {@code JobLifecycle.resume()} 还原到暂停前
     * 的那个阶段。<b>回滚阶段不可暂停</b>（回滚要么一次做完，要么如实报告不完整）。</p>
     *
     * @return 允许的目标集合（终态返回空集）
     */
    public Set<BlueprintJobStage> allowedNext() {
        switch (this) {
            case CREATED:
                return FROM_CREATED;
            case SCANNING:
                return FROM_SCANNING;
            case ENCODING:
                return FROM_ENCODING;
            case TRANSFERRING:
                return FROM_TRANSFERRING;
            case FINALIZING:
                return FROM_FINALIZING;
            case ROLLING_BACK:
                return FROM_ROLLING_BACK;
            case PAUSED:
                return FROM_PAUSED;
            default:
                return NO_TRANSITIONS;
        }
    }
}
