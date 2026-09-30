package club.heiqi.qz_architect.server;

import static org.junit.Assert.*;

import java.io.IOException;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprintTest;

/**
 * 观察面跨 tick 准备器的最小行为测试（任务 13 / 修复 C1）。
 *
 * <p><b>为什么必须有这条用例</b>：{@link IndexedBlueprint#getCell(long)} 在 ready 之前抛
 * {@link IllegalStateException}，而真实生产若在打开定义后立刻构造变换游标，第一次逐格规划就会捕获该
 * 异常并把整格错误归入不支持。这条缺陷的形态是"用例全绿而生产读数全错"，只断言 map 字段抓不到，必须
 * 直接驱动真实的 {@link ObservationPreparation} + {@link IndexedBlueprint} 租约。</p>
 *
 * <p>钉住两件事：① ready 之前租约不可消费，且每 tick 只按给定预算推进；② 失败（打开/推进）后
 * {@link ObservationPreparation#close()} 仍必须关闭租约——失败不 close 会泄漏文件句柄与索引临时文件。</p>
 */
public class ObservationPreparationTest {

    @Test
    public void leaseCannotBeConsumedBeforeReadyAndBecomesReadableAfterCrossTickAdvance() throws Exception {
        ObservationPreparation preparation = ObservationPreparation.open(
            IndexedBlueprintTest.encodedCells(5), BlueprintDecodePolicy.defaultPolicy());
        try {
            assertFalse(preparation.isReady());
            IndexedBlueprint lease = preparation.definition();
            assertNotNull(lease);
            assertFalse(lease.isReady());
            // 根因：ready 之前 getCell 抛 IllegalStateException；提前消费会被上层收敛成 UNSUPPORTED。
            assertThrows(IllegalStateException.class, () -> lease.getCell(0L));
            // 预算为 0 不推进；预算为 1 至多校验一个 cell。
            assertEquals(0, preparation.advance(0));
            assertEquals(1, preparation.advance(1));
            assertFalse(preparation.isReady());
            // 跨若干次 advance 推进到 ready：每次至多消耗 2 个单位，不因单次调用吃掉全量。
            int guard = 0;
            while (!preparation.isReady() && guard++ < 100) {
                assertTrue(preparation.advance(2) <= 2);
            }
            assertTrue("跨 tick 推进后必须 ready", preparation.isReady());
            assertNotNull(lease.getCell(0L));
            assertNotNull(lease.getCell(4L));
        } finally {
            preparation.close();
        }
    }

    @Test
    public void failedAdvanceStillClosesTheLease() throws Exception {
        // 复用既有 IndexedBlueprint 限额夹具：同一份合法档案在收紧的 totalStates 下推进必然失败。
        ObservationPreparation preparation = ObservationPreparation.open(
            IndexedBlueprintTest.encodedCells(3),
            IndexedBlueprintTest.policy(2L, Long.MAX_VALUE, Long.MAX_VALUE));
        boolean failed = false;
        try {
            for (int step = 0; step < 8 && !preparation.isReady(); step++) {
                preparation.advance(1);
            }
        } catch (IOException | RuntimeException | LinkageError failure) {
            failed = true;
        }
        assertTrue("超限的 QZBP 必须在推进索引时失败", failed);
        assertTrue(preparation.isFailed());
        // 失败后 close 必须真正关闭租约：否则文件句柄与索引临时文件泄漏。
        preparation.close();
        assertThrows(IllegalStateException.class, () -> preparation.definition().isReady());
    }
}
