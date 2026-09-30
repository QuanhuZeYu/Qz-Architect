package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.network.ConnectionEpoch;

/**
 * 观察代水位的回退防线：观察面卸载 / 重装或 MOVE 后，新代必须严格前滚。
 *
 * <p><b>为什么需要</b>：区块 / 单格 / 规则 / 连接换代都直接推进当前代，不经过安装路径。若只在安装时
 * 读水位，卸载路径上的推进就会丢失，重装回到 {@code initial} 后旧回包会被新代 {@code accepts} 重新接受。
 * 这里钉住两条语义：重装的新代拒绝旧代；observation / chunk / batch 一律不回退。</p>
 */
public class ObservationGenerationSeedsTest {

    private static final long PROJECTION = 7L;

    @Test
    public void firstInstallStartsAtInitial() {
        ObservationGenerationSeeds seeds = new ObservationGenerationSeeds();

        assertEquals(ObservationGeneration.initial(1L, 3L, ConnectionEpoch.of(4L)),
            seeds.next(PROJECTION, 3L, ConnectionEpoch.of(4L)));
    }

    @Test
    public void reinstallAdvancesEveryWatermarkAndRejectsTheOldGeneration() {
        ObservationGenerationSeeds seeds = new ObservationGenerationSeeds();
        ObservationGeneration installed = seeds.next(PROJECTION, 3L, ConnectionEpoch.of(4L));
        seeds.record(PROJECTION, installed);

        // 运行期推进：区块 / 单格换代不经过安装路径，卸载前必须已记入水位。
        ObservationGeneration advanced = installed.nextChunk().nextObservation();
        seeds.record(PROJECTION, advanced);

        ObservationGeneration reinstalled = seeds.next(PROJECTION, 3L, ConnectionEpoch.of(9L));

        assertFalse("旧代不得被重装的新代接受", reinstalled.accepts(advanced));
        assertFalse("旧回包不能借旧代混入", advanced.accepts(reinstalled));
        assertTrue("target 代不得回退", reinstalled.targetGeneration() > advanced.targetGeneration());
        assertTrue("observation 代不得回退",
            reinstalled.observationGeneration() > advanced.observationGeneration());
        assertTrue("chunk 代不得回退", reinstalled.chunkEpoch() > advanced.chunkEpoch());
        assertTrue("batch 不得回退", reinstalled.batch() > advanced.batch());
        assertEquals(3L, reinstalled.ruleGeneration());
        assertEquals(ConnectionEpoch.of(9L), reinstalled.connectionEpoch());
    }

    @Test
    public void recordOnlyMovesForwardAndClearStartsANewWorldSession() {
        ObservationGenerationSeeds seeds = new ObservationGenerationSeeds();
        ObservationGeneration high = seeds.next(PROJECTION, 2L, ConnectionEpoch.of(1L)).nextChunk();
        seeds.record(PROJECTION, high);
        seeds.record(PROJECTION, high.nextTarget());
        // 回退记录必须被忽略：水位只前进。
        seeds.record(PROJECTION, ObservationGeneration.initial(1L, 2L, ConnectionEpoch.of(1L)));

        ObservationGeneration next = seeds.next(PROJECTION, 2L, ConnectionEpoch.of(2L));
        ObservationGeneration recorded = high.nextTarget();
        assertTrue(next.targetGeneration() > recorded.targetGeneration());
        assertTrue(next.observationGeneration() > recorded.observationGeneration());
        assertTrue(next.chunkEpoch() > recorded.chunkEpoch());
        assertTrue(next.batch() > recorded.batch());

        seeds.clear();
        assertEquals("换世界后新会话不得继承旧世界的水位",
            ObservationGeneration.initial(1L, 2L, ConnectionEpoch.of(3L)),
            seeds.next(PROJECTION, 2L, ConnectionEpoch.of(3L)));
    }

    @Test
    public void changedRuleRevisionAdvancesRuleGenerationOnReinstall() {
        ObservationGenerationSeeds seeds = new ObservationGenerationSeeds();
        seeds.record(PROJECTION, seeds.next(PROJECTION, 2L, ConnectionEpoch.of(1L)));

        ObservationGeneration reinstalled = seeds.next(PROJECTION, 3L, ConnectionEpoch.of(1L));

        assertEquals("规则修订号变化必须抬升规则代", 3L, reinstalled.ruleGeneration());
        assertFalse(reinstalled.accepts(ObservationGeneration.initial(1L, 2L, ConnectionEpoch.of(1L))));
    }
}
