package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.job.BlueprintJobStage;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.BuildJob.Stage;
import club.heiqi.qz_architect.server.ServerProjectionRegistry.Settlement;

/**
 * <b>段级相位与统一生命周期的映射必须与真实流水线自洽</b>（S9-2 的纯逻辑那一半，2B 段驱动版）。
 *
 * <p>2B 把 BUILD 改成<b>段驱动</b>：一个 16³ 段内六相位循环（PREFLIGHT → APPLY → FINALIZE → VERIFY →
 * NOTIFY → RELEASE），段与段之间没有统一阶段回边，因此统一生命周期只在两个时机迁移——
 * <b>受理时</b> {@code CREATED → SCANNING → ENCODING}，<b>整轮结束时</b>按
 * {@link Settlement} 落 {@code DONE} / {@code FAILED} / {@code CANCELLED}。旧实现"每个相位都投影一次统一
 * 阶段"的模型（含 {@code SNAPSHOT} 与四个 {@code ROLLBACK_*}）已随段驱动删除。</p>
 *
 * <p><b>边界（如实声明）</b>：本类验证「相位码表 / 终止语义 ↔ 矩阵」的一致性，<b>不</b>验证流水线真的在每个
 * 位置按此接线（那需要放置侧的世界夹具与接线本身）。</p>
 */
public class PlacementLifecycleMappingTest {

    /**
     * 段级相位码表：只剩六相位 + 终态哨兵，旧 {@code SNAPSHOT} 与四个 {@code ROLLBACK_*} 无产生点、已删除。
     *
     * <p>这是"没有产生点的取值不保留"在 BUILD 相位表上的定点防线：把任何旧相位加回来，本用例立刻红。</p>
     */
    @Test
    public void everyProgressPhaseProjectsOntoItsUnifiedStage() {
        assertEquals(7, Stage.values().length);
        assertEquals(Stage.PREFLIGHT, Stage.values()[0]);
        assertEquals(Stage.APPLY, Stage.values()[1]);
        assertEquals(Stage.FINALIZE, Stage.values()[2]);
        assertEquals(Stage.VERIFY, Stage.values()[3]);
        assertEquals(Stage.NOTIFY, Stage.values()[4]);
        assertEquals(Stage.RELEASE, Stage.values()[5]);
        assertEquals(Stage.DONE, Stage.values()[6]);

        // 整轮恒停在 ENCODING：段与段之间不得回退到 SCANNING（旧 unifiedProgress 的回边来源已删除）。
        JobLifecycle lifecycle = admission();
        assertEquals("受理后整轮停在写入阶段", BlueprintJobStage.ENCODING, lifecycle.stage());
        assertFalse("ENCODING 不得回退到读世界", BlueprintJobStage.ENCODING.allowedNext()
            .contains(BlueprintJobStage.SCANNING));
    }

    /**
     * <b>终态相位不可被当作推进相位</b>：{@code DONE} 必须逼调用方去选一种 {@link Settlement}。
     */
    @Test
    public void terminalPhaseRefusesToBeProjected() {
        assertTrue(Stage.DONE.isTerminalPhase());
        for (Stage phase : Stage.values()) {
            assertEquals(phase + " 的终态判定", phase == Stage.DONE, phase.isTerminalPhase());
        }
    }

    /**
     * 结果码 → 终止语义：只有 SUCCESS / NOTHING_PLACEABLE 是成功语义，其余一律失败（Q1：
     * "没有可放置内容"是一次成功的空操作，不是失败）。
     */
    @Test
    public void statusMapsOntoSettlement() {
        assertEquals(Settlement.SUCCESS, ServerProjectionRegistry.settlementOf(Status.SUCCESS));
        assertEquals("Q1：没有可放置内容归成功，不再降级为失败",
            Settlement.SUCCESS, ServerProjectionRegistry.settlementOf(Status.NOTHING_PLACEABLE));
        assertEquals(Settlement.FAILURE,
            ServerProjectionRegistry.settlementOf(Status.PLACEMENT_FAILED));
        assertEquals(Settlement.FAILURE,
            ServerProjectionRegistry.settlementOf(Status.ROLLBACK_FAILED));
    }

    /** 三种终止语义各自的统一终态；未知语义必须抛而不是猜一个。 */
    @Test
    public void settlementMapsOntoTheRightTerminalStage() {
        assertEquals(BlueprintJobStage.DONE, ServerProjectionRegistry.terminalStage(Settlement.SUCCESS));
        assertEquals(BlueprintJobStage.FAILED, ServerProjectionRegistry.terminalStage(Settlement.FAILURE));
        assertEquals("停机放弃与投影取消同终态：世界没有被还原成「没发生过」，玩家也没拿到回执",
            BlueprintJobStage.CANCELLED, ServerProjectionRegistry.terminalStage(Settlement.ABANDONED));
        assertThrows("空语义必须抛", IllegalArgumentException.class,
            () -> ServerProjectionRegistry.terminalStage(null));
    }

    /**
     * <b>真实流水线的每一条终止边都必须能走通矩阵</b>：BUILD 在受理后一律从 {@code ENCODING} 收口——
     * 成功要经 {@code FINALIZING} 再落 {@code DONE}，失败直接 {@code FAILED}，停机/接管放弃落
     * {@code CANCELLED}；而<b>还没写过世界</b>（{@code SCANNING}）失败时直接落终态，不进回滚。
     */
    @Test
    public void everyRealSettlementSettlesLegally() {
        settleFrom(admission(), Settlement.SUCCESS, BlueprintJobStage.DONE);
        settleFrom(admission(), Settlement.FAILURE, BlueprintJobStage.FAILED);
        settleFrom(admission(), Settlement.ABANDONED, BlueprintJobStage.CANCELLED);
        // 读世界阶段（尚未开工）失败 / 取消：不需要回滚，直接落终态
        settleFrom(scanning(), Settlement.FAILURE, BlueprintJobStage.FAILED);
        settleFrom(scanning(), Settlement.ABANDONED, BlueprintJobStage.CANCELLED);
    }

    /**
     * <b>共享回滚阶段只有失败与放弃两个出口</b>：{@code ROLLING_BACK} 仍被 MOVE / REMOVE 使用（BUILD
     * 2B 不再进入），它不可暂停、不能回到成功终态，但可以在停机放弃时收口为 {@code CANCELLED}。
     *
     * <p>这条守卫钉在共享矩阵上，<b>不</b>改成 BUILD 专属——BUILD 的回滚入口已不存在，而 MOVE / REMOVE
     * 的中止语义必须原样保留。</p>
     */
    @Test
    public void abandonedDuringRollbackIsTheReasonThatEdgeExists() {
        JobLifecycle lifecycle = rollingBack();
        assertEquals(BlueprintJobStage.ROLLING_BACK, lifecycle.stage());

        lifecycle.advanceTo(ServerProjectionRegistry.terminalStage(Settlement.ABANDONED));

        assertEquals(BlueprintJobStage.CANCELLED, lifecycle.stage());
    }

    /** 回滚阶段：不可暂停、不可回到成功（回滚要么一次做完，要么如实报告不完整）。 */
    @Test
    public void rollingBackCannotPauseOrSucceed() {
        JobLifecycle lifecycle = rollingBack();

        assertThrows("回滚不可暂停", IllegalStateException.class, lifecycle::pause);
        assertThrows("回滚不得回到成功终态", IllegalStateException.class,
            () -> lifecycle.advanceTo(BlueprintJobStage.DONE));
        assertThrows("回滚不得再回退到读世界", IllegalStateException.class,
            () -> lifecycle.advanceTo(BlueprintJobStage.SCANNING));
    }

    /** 正向链：受理（读世界 → 写入）→ 整轮结束 → 收口 → 成功。 */
    @Test
    public void forwardChainWalksTheUnifiedMatrix() {
        JobLifecycle lifecycle = admission();

        assertEquals("整轮停在写入阶段", BlueprintJobStage.ENCODING, lifecycle.stage());
        assertFalse(lifecycle.isTerminal());
        lifecycle.finish(true);
        assertEquals(BlueprintJobStage.DONE, lifecycle.stage());
    }

    /** 还没写过世界就失败（受理前的读世界阶段）：直接落终态，不需要回滚。 */
    @Test
    public void failureBeforeWritingSettlesDirectly() {
        JobLifecycle lifecycle = scanning();

        assertEquals(BlueprintJobStage.SCANNING, lifecycle.stage());
        assertFalse(lifecycle.isTerminal());
        assertFalse("读世界阶段没有回滚入口", BlueprintJobStage.SCANNING.allowedNext()
            .contains(BlueprintJobStage.ROLLING_BACK));
        lifecycle.finish(false);
        assertEquals(BlueprintJobStage.FAILED, lifecycle.stage());
    }

    /**
     * <b>还没写过世界时不允许进入回滚</b>（{@code SCANNING} 不设这条边）：没有写入就没有东西可还原。
     */
    @Test
    public void scanningHasNoRollbackEntrance() {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        lifecycle.advanceTo(BlueprintJobStage.SCANNING);

        assertThrows("读世界阶段失败时不该进回滚链", IllegalStateException.class,
            () -> lifecycle.advanceTo(BlueprintJobStage.ROLLING_BACK));
    }

    /** 受理后的状态机：{@code CREATED → SCANNING → ENCODING}，此后只等终态。 */
    private static JobLifecycle admission() {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        lifecycle.advanceTo(BlueprintJobStage.SCANNING);
        lifecycle.advanceTo(BlueprintJobStage.ENCODING);
        return lifecycle;
    }

    /** 只到读世界阶段（尚未开工）。 */
    private static JobLifecycle scanning() {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        lifecycle.advanceTo(BlueprintJobStage.SCANNING);
        return lifecycle;
    }

    /** 共享回滚阶段（MOVE / REMOVE 的真实入口；BUILD 不再进入）。 */
    private static JobLifecycle rollingBack() {
        JobLifecycle lifecycle = admission();
        lifecycle.advanceTo(BlueprintJobStage.ROLLING_BACK);
        return lifecycle;
    }

    /** 从给定状态按该终止语义收口并断言终态。 */
    private static void settleFrom(JobLifecycle lifecycle, Settlement settlement, BlueprintJobStage expected) {
        BlueprintJobStage terminal = ServerProjectionRegistry.terminalStage(settlement);
        assertEquals(settlement + " 的统一终态", expected, terminal);
        if (terminal == BlueprintJobStage.DONE) {
            lifecycle.finish(true);
        } else if (terminal == BlueprintJobStage.FAILED) {
            lifecycle.finish(false);
        } else {
            lifecycle.advanceTo(terminal);
        }
        assertEquals(settlement + " 收口后的阶段", terminal, lifecycle.stage());
        assertTrue(lifecycle.isTerminal());
    }
}
