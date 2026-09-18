package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.job.BlueprintJobStage;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Status;
import club.heiqi.qz_architect.server.ServerBlueprintPlacementManager.PlacementJob.Stage;
import club.heiqi.qz_architect.server.ServerBlueprintPlacementManager.Settlement;

/**
 * <b>放置相位 → 统一生命周期的映射必须与真实流水线自洽</b>（S9-2 的纯逻辑那一半）。
 *
 * <p>接线的正确性落在两张表上：① <b>推进相位</b>的投影（{@code unifiedProgress()}）；② <b>终止语义</b>到统一终态
 * 的映射（{@link Settlement} + {@code terminalStage}）。第一版只做了①，把相位 {@code DONE} 也映成统一 {@code DONE}，
 * 于是「每个相位都投影」的接线模型会在真实路径上抛 10 处非法迁移（{@code SCANNING -> DONE} /
 * {@code ENCODING -> DONE} / {@code ROLLING_BACK -> DONE}）——独立审查用 25 条真实边逐条走矩阵实测定性。
 * 根因是 {@code DONE} 只说「结束了」、不说「以什么方式结束」，而 {@code complete(Status)} 一个入口承担三种语义、
 * 停机路径根本不过它。因此本类现在同时钉住两张表，并显式断言终态相位<b>不可</b>被投影。</p>
 *
 * <p><b>边界（如实声明）</b>：本类验证「相位/终止语义 ↔ 矩阵」的一致性，<b>不</b>验证流水线真的在每个位置按此
 * 接线（那需要放置侧的世界夹具与接线本身，属后续批次）。</p>
 */
public class PlacementLifecycleMappingTest {

    /** 推进相位各归其位：预检/快照 → 读世界、写入 → 产出、终局化/校验/通知 → 收口、四个回滚相位 → 回滚。 */
    @Test
    public void everyProgressPhaseProjectsOntoItsUnifiedStage() {
        assertEquals(BlueprintJobStage.SCANNING, Stage.PREFLIGHT.unifiedProgress());
        assertEquals(BlueprintJobStage.SCANNING, Stage.SNAPSHOT.unifiedProgress());
        assertEquals(BlueprintJobStage.ENCODING, Stage.APPLY.unifiedProgress());
        assertEquals(BlueprintJobStage.FINALIZING, Stage.FINALIZE.unifiedProgress());
        assertEquals(BlueprintJobStage.FINALIZING, Stage.VERIFY.unifiedProgress());
        assertEquals(BlueprintJobStage.FINALIZING, Stage.NOTIFY.unifiedProgress());
        assertEquals(BlueprintJobStage.ROLLING_BACK, Stage.ROLLBACK.unifiedProgress());
        assertEquals(BlueprintJobStage.ROLLING_BACK, Stage.ROLLBACK_FINALIZE.unifiedProgress());
        assertEquals(BlueprintJobStage.ROLLING_BACK, Stage.ROLLBACK_VERIFY.unifiedProgress());
        assertEquals(BlueprintJobStage.ROLLING_BACK, Stage.ROLLBACK_NOTIFY.unifiedProgress());
    }

    /**
     * <b>终态相位不可投影</b>：{@code DONE} 必须逼调用方去选一种 {@link Settlement}。
     *
     * <p>这条是那 10 处非法迁移的定点防线——把 {@code DONE} 重新塞回投影表，本用例立刻红。</p>
     */
    @Test
    public void terminalPhaseRefusesToBeProjected() {
        assertTrue(Stage.DONE.isTerminalPhase());
        assertThrows("终态相位不得被当成推进相位投影", IllegalStateException.class, Stage.DONE::unifiedProgress);
        for (Stage phase : Stage.values()) {
            assertEquals(phase + " 的终态判定", phase == Stage.DONE, phase.isTerminalPhase());
        }
    }

    /** 结果码 → 终止语义：只有 SUCCESS 与 CANCELLED 是专门语义，其余一律失败。 */
    @Test
    public void statusMapsOntoSettlement() {
        assertEquals(Settlement.SUCCESS, ServerBlueprintPlacementManager.settlementOf(Status.SUCCESS));
        assertEquals(Settlement.CANCELLED, ServerBlueprintPlacementManager.settlementOf(Status.CANCELLED));
        assertEquals(Settlement.FAILURE,
            ServerBlueprintPlacementManager.settlementOf(Status.PLACEMENT_FAILED));
        assertEquals(Settlement.FAILURE,
            ServerBlueprintPlacementManager.settlementOf(Status.ROLLBACK_FAILED));
    }

    /** 四种终止语义各自的统一终态；未知语义必须抛而不是猜一个。 */
    @Test
    public void settlementMapsOntoTheRightTerminalStage() {
        assertEquals(BlueprintJobStage.DONE, ServerBlueprintPlacementManager.terminalStage(Settlement.SUCCESS));
        assertEquals(BlueprintJobStage.FAILED, ServerBlueprintPlacementManager.terminalStage(Settlement.FAILURE));
        assertEquals(BlueprintJobStage.CANCELLED, ServerBlueprintPlacementManager.terminalStage(Settlement.CANCELLED));
        assertEquals("停机放弃与取消同终态：世界已被同步回滚、玩家没拿到回执",
            BlueprintJobStage.CANCELLED, ServerBlueprintPlacementManager.terminalStage(Settlement.ABANDONED));
        assertThrows("空语义必须抛", IllegalArgumentException.class,
            () -> ServerBlueprintPlacementManager.terminalStage(null));
    }

    /**
     * <b>真实流水线的每一条终止边都必须能走通矩阵</b>——这是第一版缺的那一半。
     *
     * <p>覆盖的是真实可发生的组合：成功只在通知相位结算；失败在预检/快照/写入/收口/回滚链都能结算；
     * 取消只在未写入的相位（受理点保证不越过写入边界）；<b>停机放弃可发生在任何相位</b>（服务端停止时
     * 同步回滚，不经过 {@code complete()}），包括回滚链中途。</p>
     */
    @Test
    public void everyRealSettlementSettlesLegally() {
        settleAt(Stage.NOTIFY, Settlement.SUCCESS, BlueprintJobStage.DONE);

        Stage[] failurePhases = {
            Stage.PREFLIGHT, Stage.SNAPSHOT, Stage.APPLY, Stage.FINALIZE, Stage.VERIFY, Stage.NOTIFY,
            Stage.ROLLBACK, Stage.ROLLBACK_FINALIZE, Stage.ROLLBACK_VERIFY, Stage.ROLLBACK_NOTIFY };
        for (Stage phase : failurePhases) {
            settleAt(phase, Settlement.FAILURE, BlueprintJobStage.FAILED);
        }

        // 取消受理要求「尚未写入」（requestCancel 的判据），而写入从 APPLY 起步 ⇒ 真实相位集只有这三个
        // （独立审查指出第一版把它们写宽到 FINALIZE/VERIFY/NOTIFY，与注释口径不符）
        Stage[] cancelPhases = { Stage.PREFLIGHT, Stage.SNAPSHOT, Stage.APPLY };
        for (Stage phase : cancelPhases) {
            settleAt(phase, Settlement.CANCELLED, BlueprintJobStage.CANCELLED);
        }

        Stage[] abandonedPhases = {
            Stage.PREFLIGHT, Stage.SNAPSHOT, Stage.APPLY, Stage.FINALIZE, Stage.VERIFY, Stage.NOTIFY,
            Stage.ROLLBACK, Stage.ROLLBACK_FINALIZE, Stage.ROLLBACK_VERIFY, Stage.ROLLBACK_NOTIFY };
        for (Stage phase : abandonedPhases) {
            settleAt(phase, Settlement.ABANDONED, BlueprintJobStage.CANCELLED);
        }
    }

    /**
     * <b>停机放弃是回滚中途唯一的出口依据</b>。
     *
     * <p>第一版把这条边（{@code ROLLING_BACK -> CANCELLED}）的理由写成了「取消在回滚中途被受理」，独立审查
     * 证明该状态不可达：受理取消要求尚未写入，而进入回滚要求已经写入，取消标志在下一个 step 开头就被消费。
     * 真正的依据是服务端停止——它不经过 {@code complete()}，同步回滚后按放弃收口。</p>
     */
    @Test
    public void abandonedDuringRollbackIsTheReasonThatEdgeExists() {
        JobLifecycle lifecycle = projecting(Stage.PREFLIGHT, Stage.SNAPSHOT, Stage.APPLY, Stage.ROLLBACK);
        assertEquals(BlueprintJobStage.ROLLING_BACK, lifecycle.stage());

        lifecycle.advanceTo(ServerBlueprintPlacementManager.terminalStage(Settlement.ABANDONED));

        assertEquals(BlueprintJobStage.CANCELLED, lifecycle.stage());
    }

    /** 回滚阶段：不可暂停、不可回到成功（回滚要么一次做完，要么如实报告不完整）。 */
    @Test
    public void rollingBackCannotPauseOrSucceed() {
        JobLifecycle lifecycle = projecting(Stage.PREFLIGHT, Stage.SNAPSHOT, Stage.APPLY, Stage.ROLLBACK);

        assertThrows("回滚不可暂停", IllegalStateException.class, lifecycle::pause);
        assertThrows("回滚不得回到成功终态", IllegalStateException.class,
            () -> lifecycle.advanceTo(BlueprintJobStage.DONE));
    }

    /** 正向链：预检 → 快照 → 写入 → 终局化 → 校验 → 通知 → 成功。 */
    @Test
    public void forwardChainWalksTheUnifiedMatrix() {
        JobLifecycle lifecycle = projecting(
            Stage.PREFLIGHT, Stage.SNAPSHOT, Stage.APPLY, Stage.FINALIZE, Stage.VERIFY, Stage.NOTIFY);

        assertEquals("收口阶段的统一阶段", BlueprintJobStage.FINALIZING, lifecycle.stage());
        lifecycle.finish(true);
        assertEquals(BlueprintJobStage.DONE, lifecycle.stage());
    }

    /** 回滚链：写入期失败 → 四个回滚相位 → 如实失败（回滚链永远不以成功收口）。 */
    @Test
    public void rollbackChainWalksTheUnifiedMatrix() {
        JobLifecycle lifecycle = projecting(
            Stage.PREFLIGHT, Stage.SNAPSHOT, Stage.APPLY,
            Stage.ROLLBACK, Stage.ROLLBACK_FINALIZE, Stage.ROLLBACK_VERIFY, Stage.ROLLBACK_NOTIFY);

        assertEquals(BlueprintJobStage.ROLLING_BACK, lifecycle.stage());
        lifecycle.finish(false);
        assertEquals(BlueprintJobStage.FAILED, lifecycle.stage());
    }

    /** 还没写过世界就失败（预检 / 快照相位）：直接落终态，不需要回滚。 */
    @Test
    public void failureBeforeWritingSettlesDirectly() {
        JobLifecycle lifecycle = projecting(Stage.PREFLIGHT, Stage.SNAPSHOT);

        assertEquals(BlueprintJobStage.SCANNING, lifecycle.stage());
        assertFalse(lifecycle.isTerminal());
        lifecycle.finish(false);
        assertEquals(BlueprintJobStage.FAILED, lifecycle.stage());
    }

    /** 按流水线的投影语义推进到某个相位，再按该终止语义收口并断言终态。 */
    private static void settleAt(Stage phase, Settlement settlement, BlueprintJobStage expected) {
        JobLifecycle lifecycle = projecting(pathTo(phase));
        BlueprintJobStage terminal = ServerBlueprintPlacementManager.terminalStage(settlement);
        assertEquals(settlement + " 的统一终态", expected, terminal);
        if (terminal == BlueprintJobStage.DONE) {
            lifecycle.finish(true);
        } else if (terminal == BlueprintJobStage.FAILED) {
            lifecycle.finish(false);
        } else {
            lifecycle.advanceTo(terminal);
        }
        assertEquals(phase + " 以 " + settlement + " 收口", terminal, lifecycle.stage());
        assertTrue(lifecycle.isTerminal());
    }

    /**
     * 到达某相位的真实路径。
     *
     * <p>回滚相位不可能凭空到达：它们只能从「已经写过世界」的 {@code APPLY} 之后进入——这正是
     * 「{@code SCANNING} 不设回滚入口」那条取舍的现实依据，由
     * {@link #scanningHasNoRollbackEntrance()} 单独钉住。</p>
     */
    private static Stage[] pathTo(Stage phase) {
        switch (phase) {
            case ROLLBACK:
                return new Stage[] { Stage.APPLY, Stage.ROLLBACK };
            case ROLLBACK_FINALIZE:
                return new Stage[] { Stage.APPLY, Stage.ROLLBACK, Stage.ROLLBACK_FINALIZE };
            case ROLLBACK_VERIFY:
                return new Stage[] { Stage.APPLY, Stage.ROLLBACK, Stage.ROLLBACK_VERIFY };
            case ROLLBACK_NOTIFY:
                return new Stage[] { Stage.APPLY, Stage.ROLLBACK, Stage.ROLLBACK_NOTIFY };
            default:
                return new Stage[] { phase };
        }
    }

    /**
     * <b>还没写过世界时不允许进入回滚</b>（{@code SCANNING} 不设这条边）。
     *
     * <p>独立审查指出这条取舍此前没被任何用例把守（把边加回去全仓全绿）。判据在流水线里是
     * {@code writesStarted}，矩阵则在类型层面拒绝它：没有写入就没有东西可还原，硬要回滚只会把「无事可做」
     * 伪装成一次真实还原。</p>
     */
    @Test
    public void scanningHasNoRollbackEntrance() {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        lifecycle.advanceTo(BlueprintJobStage.SCANNING);

        assertThrows("读世界阶段失败时不该进回滚链", IllegalStateException.class,
            () -> lifecycle.advanceTo(BlueprintJobStage.ROLLING_BACK));
    }

    /** 按流水线顺序推进到最后一个给定相位（相位相同则不迁移：相位是细粒度读数）。 */
    private static JobLifecycle projecting(Stage... phases) {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        lifecycle.advanceTo(BlueprintJobStage.SCANNING);
        for (Stage phase : phases) {
            BlueprintJobStage unified = phase.unifiedProgress();
            if (lifecycle.stage() != unified) {
                lifecycle.advanceTo(unified);
            }
        }
        return lifecycle;
    }
}