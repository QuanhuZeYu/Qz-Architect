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

    /**
     * <b>真实消费方的迁移链必须合法</b>——捕获侧走的是 SCANNING -> ENCODING -> FINALIZING -> DONE，
     * 与上面那条「九态完整链」<b>不是同一条</b>。
     *
     * <p>为什么单列：S9-1 首版只测了完整链，真实链上的 ENCODING 直接跳 DONE 因此没被覆盖，结果成功路径
     * 100% 失败（异常被 step() 的 catch 吞成 CAPTURE_FAILED），325 个用例全绿也没发现——独立审查用真实
     * 生产类端到端复现。这条用例就是那次回归的定点防线。</p>
     */
    @Test
    public void captureConsumerChainIsLegalAndSkipsNothing() {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        lifecycle.advanceTo(BlueprintJobStage.SCANNING);
        lifecycle.advanceTo(BlueprintJobStage.ENCODING);
        assertThrows("捕获侧不得从 ENCODING 直接跳 DONE（必须先经过收口）", IllegalStateException.class,
            () -> lifecycle.advanceTo(BlueprintJobStage.DONE));
        lifecycle.advanceTo(BlueprintJobStage.FINALIZING);
        lifecycle.advanceTo(BlueprintJobStage.DONE);
        assertEquals("捕获成功路径必须能走到 DONE", BlueprintJobStage.DONE, lifecycle.stage());
    }

    /**
     * <b>所有非终态</b>都要能经状态机走到取消与失败（此前只断言矩阵 allowedNext，没走状态机）。
     *
     * <p>{@link BlueprintJobStage#CREATED} 也在内：作业还没开始也必须能被取消 / 失败（矩阵允许）。
     * 独立审查指出旧版只遍历 5 个态却叫「每个推进态」，名实不符。</p>
     */
    @Test
    public void everyActiveStageReachesCancelAndFailureThroughTheMachine() {
        BlueprintJobStage[] active = {
            BlueprintJobStage.CREATED, BlueprintJobStage.SCANNING, BlueprintJobStage.ENCODING,
            BlueprintJobStage.TRANSFERRING, BlueprintJobStage.FINALIZING, BlueprintJobStage.ROLLING_BACK,
            BlueprintJobStage.PAUSED };
        for (BlueprintJobStage stage : active) {
            JobLifecycle cancelled = lifecycleAt(stage);
            cancelled.advanceTo(BlueprintJobStage.CANCELLED);
            assertEquals(stage + " 必须能经状态机取消", BlueprintJobStage.CANCELLED, cancelled.stage());
            JobLifecycle failed = lifecycleAt(stage);
            failed.advanceTo(BlueprintJobStage.FAILED);
            assertEquals(stage + " 必须能经状态机失败", BlueprintJobStage.FAILED, failed.stage());
        }
    }

    /** 暂停的边界：收口阶段可暂停（放置的终局化跨 tick），尚未开始的 CREATED 不行且必须抛错。 */
    @Test
    public void pauseIsAllowedOnActiveStagesOnly() {
        JobLifecycle finalizing = lifecycleAt(BlueprintJobStage.FINALIZING);
        finalizing.pause();
        assertTrue("FINALIZING 也必须可以暂停", finalizing.isPaused());
        finalizing.resume();
        assertEquals("恢复必须回到 FINALIZING", BlueprintJobStage.FINALIZING, finalizing.stage());

        // 断言消息而不只是异常类型：CREATED 上「显式守卫」与「矩阵拒绝」抛的是同一种异常，
        // 只断言类型时把守卫删掉用例照样通过（独立审查实测 M4 存活）。消息是唯一能区分两者的可观测差异，
        JobLifecycle created = new JobLifecycle(BlueprintJobStage.CREATED);
        IllegalStateException paused = assertThrows("尚未开始的作业不允许暂停（抛错而不是静默忽略）",
            IllegalStateException.class, created::pause);
        assertTrue("必须是「该阶段不可暂停」而不是笼统的非法迁移：" + paused.getMessage(),
            paused.getMessage() != null && paused.getMessage().contains("cannot be paused"));
    }

    /**
     * 收尾规则：<b>成功必经 FINALIZING</b>、失败直接落 FAILED、已在收口阶段不重复收口、终态不得二次收尾。
     *
     * <p>这条用例才是 S9-1 回归的正面防线：那次回归的错在调用方（捕获侧自己从 ENCODING 跳 DONE），
     * 单测走理想化链路因此全绿。规则搬进状态机后，「漏掉收口这一跳」在本用例里会直接抛异常被杀死。</p>
     */
    @Test
    public void finishAlwaysCollectsBeforeDoneAndNeverTwice() {
        JobLifecycle encoding = lifecycleAt(BlueprintJobStage.ENCODING);
        encoding.finish(true);
        assertEquals("成功收尾必须走到 DONE", BlueprintJobStage.DONE, encoding.stage());

        JobLifecycle finalizing = lifecycleAt(BlueprintJobStage.FINALIZING);
        finalizing.finish(true);
        assertEquals("已在收口阶段时不得重复收口", BlueprintJobStage.DONE, finalizing.stage());

        JobLifecycle paused = lifecycleAt(BlueprintJobStage.PAUSED);
        paused.finish(true);
        assertEquals("暂停态也要能收尾到 DONE", BlueprintJobStage.DONE, paused.stage());

        JobLifecycle scanning = lifecycleAt(BlueprintJobStage.SCANNING);
        scanning.finish(false);
        assertEquals("失败直接落 FAILED", BlueprintJobStage.FAILED, scanning.stage());

        // 同 pause：删掉「已是终态」守卫后仍会经矩阵抛同类型异常，只有消息能区分（独立审查实测 M3 存活）
        IllegalStateException twice = assertThrows("已终态不得二次收尾", IllegalStateException.class,
            () -> encoding.finish(true));
        assertTrue("必须是「作业已收尾」而不是笼统的非法迁移：" + twice.getMessage(),
            twice.getMessage() != null && twice.getMessage().contains("already finished"));

        JobLifecycle created = new JobLifecycle(BlueprintJobStage.CREATED);
        assertThrows("尚未开始的作业不能成功收尾（无法收口）", IllegalStateException.class,
            () -> created.finish(true));
    }

    /** 把状态机推进到指定阶段（测试构造用；路径全部走矩阵，不绕过迁移检查）。 */
    private static JobLifecycle lifecycleAt(BlueprintJobStage target) {
        JobLifecycle lifecycle = new JobLifecycle(BlueprintJobStage.CREATED);
        switch (target) {
            case CREATED:
                break;
            case SCANNING:
                lifecycle.advanceTo(BlueprintJobStage.SCANNING);
                break;
            case ENCODING:
                lifecycle.advanceTo(BlueprintJobStage.SCANNING);
                lifecycle.advanceTo(BlueprintJobStage.ENCODING);
                break;
            case TRANSFERRING:
                lifecycle.advanceTo(BlueprintJobStage.SCANNING);
                lifecycle.advanceTo(BlueprintJobStage.ENCODING);
                lifecycle.advanceTo(BlueprintJobStage.TRANSFERRING);
                break;
            case FINALIZING:
                lifecycle.advanceTo(BlueprintJobStage.SCANNING);
                lifecycle.advanceTo(BlueprintJobStage.ENCODING);
                lifecycle.advanceTo(BlueprintJobStage.FINALIZING);
                break;
            case ROLLING_BACK:
                lifecycle.advanceTo(BlueprintJobStage.SCANNING);
                lifecycle.advanceTo(BlueprintJobStage.ENCODING);
                lifecycle.advanceTo(BlueprintJobStage.ROLLING_BACK);
                break;
            case PAUSED:
                lifecycle.advanceTo(BlueprintJobStage.SCANNING);
                lifecycle.pause();
                break;
            default:
                throw new IllegalArgumentException("Unsupported target for test helper: " + target);
        }
        return lifecycle;
    }
}
