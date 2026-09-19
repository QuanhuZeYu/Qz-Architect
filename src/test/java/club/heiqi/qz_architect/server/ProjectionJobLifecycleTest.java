package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.job.BlueprintJobStage;
import club.heiqi.qz_architect.blueprint.job.JobLifecycle;

/**
 * 投影作业的统一生命周期接线（S9 覆盖缺口收口）。
 *
 * <p>此前批 B 的两个执行体（移除 / 移动）各自维护相位、不接 {@link JobLifecycle}——「生命周期枚举是
 * 流水线唯一控制面」在它们身上不成立。本类钉住两件事：</p>
 * <ol>
 * <li><b>映射表</b>：每个相位投影到哪个统一阶段，逐值断言；终态相位必须拒绝投影（它只说明"结束了"，
 * 以什么方式结束由 {@code Settlement} 表达）；</li>
 * <li><b>矩阵合法性</b>：按真实推进顺序走一遍（成功 / 未写世界即失败 / 回滚 / 接管与停机），
 * 任何一步非法迁移都会在这里当场炸。</li>
 * </ol>
 *
 * <p>第二条是批次 77 教训的直接产物：S9-1 把捕获侧接进统一生命周期后，成功路径跨过矩阵不允许的边，
 * {@code advanceTo} 抛错被吞成 CAPTURE_FAILED，<b>功能已死而 325 个用例全绿</b>。端到端的
 * "零非法边"由 {@code PlacementPlatformWiringTest} 的真实作业用例覆盖（读运行中作业的
 * {@code lifecycle} 字段，含清扫中途失败的失败码（入口对齐）、终态语义、回滚收口与受理跳）。</p>
 */
public class ProjectionJobLifecycleTest {

    /** 移除作业：清扫 = 写世界、交付 = 收口、回滚 = 回滚阶段。 */
    @Test
    public void removalPhasesProjectOntoTheUnifiedStages() {
        assertEquals(BlueprintJobStage.ENCODING, RemovalJob.Stage.SWEEP.unifiedProgress());
        assertEquals(BlueprintJobStage.FINALIZING, RemovalJob.Stage.DELIVER.unifiedProgress());
        assertEquals(BlueprintJobStage.ROLLING_BACK, RemovalJob.Stage.ROLLBACK.unifiedProgress());
        assertThrows("终态相位不得被当作推进阶段投影", IllegalStateException.class,
            () -> RemovalJob.Stage.DONE.unifiedProgress());
    }

    /** 移动作业：预检 = 读世界、搬运 = 写世界、回滚 = 回滚阶段。 */
    @Test
    public void movePhasesProjectOntoTheUnifiedStages() {
        assertEquals(BlueprintJobStage.SCANNING, MovingJob.Stage.CHECK.unifiedProgress());
        assertEquals(BlueprintJobStage.ENCODING, MovingJob.Stage.MOVE.unifiedProgress());
        assertEquals(BlueprintJobStage.ROLLING_BACK, MovingJob.Stage.ROLLBACK.unifiedProgress());
        assertThrows("终态相位不得被当作推进阶段投影", IllegalStateException.class,
            () -> MovingJob.Stage.DONE.unifiedProgress());
    }

    /** 成功路径（移除）：SCANNING → ENCODING → FINALIZING → DONE，零非法边。 */
    @Test
    public void theSuccessfulRemovalPathIsLegalOnTheTransitionMatrix() {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.SCANNING);
        lifecycle.advanceTo(RemovalJob.Stage.SWEEP.unifiedProgress());
        lifecycle.advanceTo(RemovalJob.Stage.DELIVER.unifiedProgress());
        lifecycle.finish(true);
        assertEquals(BlueprintJobStage.DONE, lifecycle.stage());
    }

    /** 成功路径（移动）：预检与初值同档（不迁移）→ ENCODING → DONE，零非法边。 */
    @Test
    public void theSuccessfulMovePathIsLegalOnTheTransitionMatrix() {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.SCANNING);
        // 矩阵不允许"同档重复迁移"，所以真实接线是"目标档不同才 advanceTo"（见 MovingJob.enterStage）；
        // 这里如实模拟那一步：预检相位的投影就是初值本身。
        assertEquals(BlueprintJobStage.SCANNING, MovingJob.Stage.CHECK.unifiedProgress());
        lifecycle.advanceTo(MovingJob.Stage.MOVE.unifiedProgress());
        lifecycle.finish(true);
        assertEquals(BlueprintJobStage.DONE, lifecycle.stage());
    }

    /** 回滚路径：写过世界之后失败 ⇒ ENCODING → ROLLING_BACK → FAILED，零非法边。 */
    @Test
    public void theRollbackPathIsLegalOnTheTransitionMatrix() {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.SCANNING);
        lifecycle.advanceTo(RemovalJob.Stage.SWEEP.unifiedProgress());
        lifecycle.advanceTo(RemovalJob.Stage.ROLLBACK.unifiedProgress());
        lifecycle.finish(false);
        assertEquals(BlueprintJobStage.FAILED, lifecycle.stage());
    }

    /** 未写世界就失败：直接落 FAILED（SCANNING → FAILED 合法）。 */
    @Test
    public void failingBeforeTouchingTheWorldLandsOnFailed() {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.SCANNING);
        lifecycle.finish(false);
        assertEquals(BlueprintJobStage.FAILED, lifecycle.stage());
    }

    /** 接管中止与停机放弃：未开始与在途两档都落 CANCELLED，且终态之后不再迁移。 */
    @Test
    public void takeoverAndServerStopLandOnCancelled() {
        BlueprintJobStage cancelled =
            ServerProjectionRegistry.terminalStage(ServerProjectionRegistry.Settlement.ABANDONED);
        assertEquals(BlueprintJobStage.CANCELLED, cancelled);

        JobLifecycle beforeWriting = new JobLifecycle(BlueprintJobStage.SCANNING);
        beforeWriting.advanceTo(cancelled);
        assertEquals(BlueprintJobStage.CANCELLED, beforeWriting.stage());

        JobLifecycle whileWriting = new JobLifecycle(BlueprintJobStage.SCANNING);
        whileWriting.advanceTo(RemovalJob.Stage.SWEEP.unifiedProgress());
        whileWriting.advanceTo(cancelled);
        assertEquals(BlueprintJobStage.CANCELLED, whileWriting.stage());
        assertTrue("终态之后不得再迁移", whileWriting.isTerminal());
    }
}
