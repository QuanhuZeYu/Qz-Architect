package club.heiqi.qz_architect.client.capture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyProgress;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyStage;

/**
 * 供给读数行的段序、参数序与省略规则。
 *
 * <p>为什么要用例钉住：四组读数与四个 {@code %s} 是<b>一一对应</b>的关系，写反一位在屏上只是数字
 * 看着「有点怪」——玩家不会报 bug，只会以为模组算错了。而这段代码住在 MC 依赖里就永远测不到
 * （第 78 路 F78-6 的同类教训：四条文案键全改成错的值，全仓 643 例零反应）。</p>
 */
public class CaptureSupplyReadoutTest {

    /** 记录每次 format 的键与参数：既能断言键，也能断言参数顺序。 */
    private static final class Recorder implements CaptureSupplyReadout.Text {

        private final List<String> keys = new ArrayList<String>();
        private final List<Object[]> arguments = new ArrayList<Object[]>();

        @Override
        public String format(String key, Object... args) {
            keys.add(key);
            arguments.add(args);
            StringBuilder text = new StringBuilder(key);
            for (Object argument : args) {
                text.append('|').append(argument);
            }
            return text.toString();
        }

        private Object[] argumentsOf(String key) {
            int index = keys.indexOf(key);
            return index < 0 ? null : arguments.get(index);
        }
    }

    @Test
    public void countsCarryReadyWaitingLoadingThenTotal() {
        Recorder text = new Recorder();
        String line = CaptureSupplyReadout.line(
            progress(SupplyStage.READING_EXISTING, 40L, 12L, 3L, 25L, 0L, 5L, 64L), 500L, text);

        assertTrue("行首必须是阶段读数：" + line, line.startsWith(CaptureSupplyReadout.stageKey(SupplyStage.READING_EXISTING)));
        Object[] counts = text.argumentsOf("qz_architect.hud.supply_counts");
        assertEquals("四个读数必须按 已加载→未加载→正在加载→共 的顺序传参", 4, counts.length);
        assertEquals(12L, counts[0]);
        assertEquals(25L, counts[1]);
        assertEquals(3L, counts[2]);
        assertEquals(40L, counts[3]);
    }

    @Test
    public void generationStageAndCountOnlyAppearWhenTerrainWasGenerated() {
        Recorder reading = new Recorder();
        String noGeneration = CaptureSupplyReadout.line(
            progress(SupplyStage.READING_EXISTING, 4L, 0L, 0L, 4L, 0L, 1L, 64L), 100L, reading);
        assertFalse("没有新生成地形时不得出现「已生成」段（读数行会白长一截）",
            reading.keys.contains("qz_architect.hud.supply_generated"));
        assertEquals("没有新生成地形时阶段是「读旧区域」",
            "qz_architect.hud.supply_stage.reading", reading.keys.get(0));
        assertTrue(noGeneration.contains("qz_architect.hud.supply_counts"));

        Recorder generating = new Recorder();
        CaptureSupplyReadout.line(
            progress(SupplyStage.GENERATING, 9L, 7L, 2L, 0L, 7L, 3L, 64L), 100L, generating);
        assertEquals("生成过地形时阶段必须切到「生成新地形」",
            "qz_architect.hud.supply_stage.generating", generating.keys.get(0));
        assertEquals("「已生成」段必须带上真实块数", 7L,
            generating.argumentsOf("qz_architect.hud.supply_generated")[0]);
    }

    /** 样本不足时整段省略：外推出来的错数比不给更糟。 */
    @Test
    public void etaIsOmittedUntilThereIsEnoughOfASample() {
        assertEquals("格数不足不给读数", -1L, CaptureSupplyReadout.etaSeconds(60_000L, 7L, 64L));
        assertEquals("耗时不足不给读数", -1L, CaptureSupplyReadout.etaSeconds(1_999L, 32L, 64L));
        assertEquals("已经读完不给读数", -1L, CaptureSupplyReadout.etaSeconds(60_000L, 64L, 64L));
        assertEquals("按已读格数的平均速率外推", 30L, CaptureSupplyReadout.etaSeconds(30_000L, 32L, 64L));

        // 不足一秒也省略：否则最后一格附近会连续几秒显示「预计剩余 0 秒」（第 79 路 F79-7 实测）
        assertEquals("剩余不足一秒不给读数", -1L, CaptureSupplyReadout.etaSeconds(2_000L, 8L, 9L));
        assertEquals("剩余不足一秒不给读数", -1L, CaptureSupplyReadout.etaSeconds(2_999L, 8L, 9L));
        assertEquals("满一秒才给读数", 1L, CaptureSupplyReadout.etaSeconds(8_000L, 8L, 9L));

        Recorder text = new Recorder();
        CaptureSupplyReadout.line(
            progress(SupplyStage.READING_EXISTING, 4L, 0L, 0L, 4L, 0L, 1L, 64L), 10L, text);
        assertFalse("样本不足时「预计剩余」整段消失，不得留一个占位符",
            text.keys.contains("qz_architect.hud.supply_eta"));
    }

    /** 段落分隔符不得落在行首或行尾。 */
    @Test
    public void separatorsNeverLeadOrTrailTheLine() {
        Recorder text = new Recorder();
        String line = CaptureSupplyReadout.line(
            progress(SupplyStage.GENERATING, 40L, 12L, 3L, 25L, 5L, 32L, 64L), 30_000L, text);
        assertFalse("行首不得有分隔符", line.startsWith(" · "));
        assertFalse("行尾不得有分隔符", line.endsWith(" · "));
        assertTrue("三段读数之间必须有分隔符：" + line, line.contains(" · "));
    }

    private static SupplyProgress progress(
        SupplyStage stage,
        long total,
        long ready,
        long loading,
        long waiting,
        long generated,
        long cellsDone,
        long cellsTotal) {
        return new SupplyProgress(7L, stage, total, ready, loading, waiting, generated, cellsDone, cellsTotal);
    }
}
