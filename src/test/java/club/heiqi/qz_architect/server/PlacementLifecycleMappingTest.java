package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.job.BlueprintJobStage;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;
import club.heiqi.qz_architect.server.ServerBlueprintPlacementManager.PlacementJob.Stage;

/**
 * <b>放置相位 → 统一生命周期的映射必须能走通迁移矩阵</b>（S9-2 的纯逻辑那一半）。
 *
 * <p>放置侧自己有 11 个相位（跨端读数，见 {@code PlacementStageWireCodeTest}），而流水线的迁移控制面是
 * 统一生命周期。接线的正确性完全落在一张映射表上：映射写错，唯一的症状是真实放置作业在某个相位抛
 * {@code IllegalStateException}——而放置侧要真世界夹具才能跑（写方块、回滚账本、玩家背包），仓内目前没有。
 * 因此本类先把这张表与矩阵的一致性<b>穷举验证</b>：相位序列按流水线真实顺序投影，逐步走 {@link JobLifecycle}，
 * 任何一步不合法都会在这里失败，而不是等到实机放置。</p>
 *
 * <p><b>边界（如实声明）</b>：本类只验证「相位序列 ↔ 矩阵」的一致性，<b>不</b>验证流水线真的在每个相位调用
 * 了投影（那需要放置侧的世界夹具，属下一步）；也不覆盖相位内部的业务语义。</p>
 */
public class PlacementLifecycleMappingTest {

    /** 映射表本身：11 个相位各归其位，不允许出现第二个「成功终态」或漏掉回滚。 */
    @Test
    public void everyPhaseProjectsOntoItsUnifiedStage() {
        for (Stage phase : Stage.values()) {
            assertNotNull(phase + " 必须有统一阶段投影", phase.unified());
        }
        assertEquals(BlueprintJobStage.SCANNING, Stage.PREFLIGHT.unified());
        assertEquals(BlueprintJobStage.SCANNING, Stage.SNAPSHOT.unified());
        assertEquals(BlueprintJobStage.ENCODING, Stage.APPLY.unified());
        assertEquals(BlueprintJobStage.FINALIZING, Stage.FINALIZE.unified());
        assertEquals(BlueprintJobStage.FINALIZING, Stage.VERIFY.unified());
        assertEquals(BlueprintJobStage.FINALIZING, Stage.NOTIFY.unified());
        assertEquals(BlueprintJobStage.ROLLING_BACK, Stage.ROLLBACK.unified());
        assertEquals(BlueprintJobStage.ROLLING_BACK, Stage.ROLLBACK_FINALIZE.unified());
        assertEquals(BlueprintJobStage.ROLLING_BACK, Stage.ROLLBACK_VERIFY.unified());
        assertEquals(BlueprintJobStage.ROLLING_BACK, Stage.ROLLBACK_NOTIFY.unified());
        assertEquals(BlueprintJobStage.DONE, Stage.DONE.unified());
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

    /**
     * <b>取消在回滚开始前就被受理时的既有语义</b>：回滚中途仍要以取消收口。
     *
     * <p>为什么单列：受理点只保证「不在回滚中受理新的取消」，但取消可能在进入回滚之前就被受理，并被
     * 下一个 tick 的 step 开头处理——此时阶段已经是 ROLLING_BACK。矩阵若不放行这条边，回执会从
     * 「取消」变成异常，属行为回归。</p>
     */
    @Test
    public void cancelAcceptedBeforeRollbackStillSettlesAsCancelled() {
        JobLifecycle lifecycle = projecting(Stage.PREFLIGHT, Stage.SNAPSHOT, Stage.APPLY, Stage.ROLLBACK);

        lifecycle.advanceTo(BlueprintJobStage.CANCELLED);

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

    /** 还没写过世界就失败（预检 / 快照相位）：直接落终态，不需要回滚。 */
    @Test
    public void failureBeforeWritingSettlesDirectly() {
        JobLifecycle lifecycle = projecting(Stage.PREFLIGHT, Stage.SNAPSHOT);

        assertEquals(BlueprintJobStage.SCANNING, lifecycle.stage());
        lifecycle.finish(false);
        assertEquals(BlueprintJobStage.FAILED, lifecycle.stage());
    }

    /**
     * 按流水线的投影语义推进：相位相同则不再迁移（相位是细粒度读数，多个相位共用一个统一阶段）。
     *
     * <p>本方法刻意与流水线将要使用的 {@code enterPhase} 同形——映射接线落地时用的就是这套语义。</p>
     */
    private static JobLifecycle projecting(Stage... phases) {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        // 作业建好即进入读世界阶段（与捕获侧同形：CREATED 不停留）
        lifecycle.advanceTo(BlueprintJobStage.SCANNING);
        for (Stage phase : phases) {
            BlueprintJobStage unified = phase.unified();
            if (lifecycle.stage() != unified) {
                lifecycle.advanceTo(unified);
            }
        }
        return lifecycle;
    }
}