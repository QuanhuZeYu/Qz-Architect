package club.heiqi.qz_architect.blueprint.job;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 生命周期状态机的不变量：<b>沿矩阵前进、非法迁移当场抛错、终态不可再迁、暂停可原路恢复</b>。
 *
 * <p>为什么这几条值得测：捕获与放置都要靠它回答「现在能不能取消 / 失败 / 再推进」。这些判断一旦写错，
 * 表现出来是「作业卡住」或「失败之后又被推进」——异步流水线里最难查的两类症状，而它们在纯状态机上
 * 一句话就能钉死。测试只碰状态机，不碰任何平台对象。</p>
 */
public class JobLifecycleTest {

    @Test
    public void advancesAlongTheHappyPath() {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        lifecycle.advanceTo(BlueprintJobStage.SCANNING);
        lifecycle.advanceTo(BlueprintJobStage.ENCODING);
        lifecycle.advanceTo(BlueprintJobStage.TRANSFERRING);
        lifecycle.advanceTo(BlueprintJobStage.FINALIZING);
        lifecycle.advanceTo(BlueprintJobStage.DONE);
        assertTrue("走完整条链后必须处于终态", lifecycle.isTerminal());
    }

    @Test
    public void rejectsIllegalTransitions() {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        assertThrows("不得跳级（CREATED 直接到 DONE）", IllegalStateException.class,
            () -> lifecycle.advanceTo(BlueprintJobStage.DONE));
        lifecycle.advanceTo(BlueprintJobStage.SCANNING);
        assertThrows("不得回退（SCANNING 回 CREATED）", IllegalStateException.class,
            () -> lifecycle.advanceTo(BlueprintJobStage.CREATED));
        assertThrows("不得从 SCANNING 直接跳 DONE（必须先收口）", IllegalStateException.class,
            () -> lifecycle.advanceTo(BlueprintJobStage.DONE));
        lifecycle.advanceTo(BlueprintJobStage.FINALIZING);
        lifecycle.advanceTo(BlueprintJobStage.DONE);
        assertThrows("终态之后不得再迁移", IllegalStateException.class,
            () -> lifecycle.advanceTo(BlueprintJobStage.ENCODING));
        assertThrows("目标为 null 必须报错", IllegalArgumentException.class, () -> lifecycle.advanceTo(null));
    }

    @Test
    public void everyActiveStageCanBeCancelledOrFailed() {
        for (BlueprintJobStage stage : BlueprintJobStage.values()) {
            if (stage.isTerminal() || stage == BlueprintJobStage.PAUSED) {
                continue;
            }
            assertTrue(stage + " 必须可以取消", stage.allowedNext().contains(BlueprintJobStage.CANCELLED));
            assertTrue(stage + " 必须可以失败", stage.allowedNext().contains(BlueprintJobStage.FAILED));
        }
        assertTrue("暂停态也必须可以取消",
            BlueprintJobStage.PAUSED.allowedNext().contains(BlueprintJobStage.CANCELLED));
    }

    @Test
    public void pauseAndResumeReturnToTheSameStage() {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.SCANNING);
        lifecycle.advanceTo(BlueprintJobStage.ENCODING);
        lifecycle.pause();
        assertTrue("pause 之后必须处于暂停", lifecycle.isPaused());
        lifecycle.pause();
        assertTrue("pause 必须幂等", lifecycle.isPaused());
        lifecycle.resume();
        assertEquals("恢复必须回到暂停前的阶段", BlueprintJobStage.ENCODING, lifecycle.stage());
        assertThrows("未暂停时恢复必须报错", IllegalStateException.class, lifecycle::resume);
    }

    @Test
    public void terminalStagesStayTerminal() {
        BlueprintJobStage[] terminal = {
            BlueprintJobStage.DONE, BlueprintJobStage.CANCELLED, BlueprintJobStage.FAILED };
        for (BlueprintJobStage stage : terminal) {
            assertTrue(stage + " 必须是终态", stage.isTerminal());
            assertTrue(stage + " 的允许目标必须为空", stage.allowedNext().isEmpty());
            JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.SCANNING);
            if (stage == BlueprintJobStage.DONE) {
                lifecycle.advanceTo(BlueprintJobStage.FINALIZING);
            }
            lifecycle.advanceTo(stage);
            lifecycle.pause();
            assertEquals("终态上的 pause 必须是 no-op", stage, lifecycle.stage());
            assertThrows("终态之后不得再迁移", IllegalStateException.class,
                () -> lifecycle.advanceTo(BlueprintJobStage.ENCODING));
        }
        assertThrows("不得用终态做初始值", IllegalArgumentException.class,
            () -> new JobLifecycle(BlueprintJobStage.DONE));
        assertThrows("不得用暂停做初始值", IllegalArgumentException.class,
            () -> new JobLifecycle(BlueprintJobStage.PAUSED));
    }
}
