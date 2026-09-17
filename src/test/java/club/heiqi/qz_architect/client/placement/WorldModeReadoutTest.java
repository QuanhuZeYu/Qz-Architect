package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 世界内模式读数文本：坐标 + 尺寸 + 层，以及"与语言无关"的边界。
 *
 * <p>世界内模式不打开面板，读数只此一处；这里固定它的形状，避免实机上"移了却不知道移到哪"。</p>
 */
public class WorldModeReadoutTest {

    @Test
    public void readoutCarriesOriginAndSizeInOneLine() {
        String text = WorldModeReadout.build(12, 70, -31, 16L, 8L, 32L, null);

        assertEquals("(12, 70, -31)  16x8x32", text);
    }

    @Test
    public void layerSegmentIsAppendedOnlyWhenProvided() {
        assertEquals("(0, 0, 0)  1x1x1  第 2 / 8 层",
            WorldModeReadout.build(0, 0, 0, 1L, 1L, 1L, "第 2 / 8 层"));
        assertEquals("空串不得留下多余分隔", "(0, 0, 0)  1x1x1",
            WorldModeReadout.build(0, 0, 0, 1L, 1L, 1L, ""));
    }

    /** 负坐标按原样写：读数的作用是与 F3 坐标对照，任何"美化"都会妨碍核对。 */
    @Test
    public void negativeCoordinatesAreKeptVerbatim() {
        assertTrue(WorldModeReadout.build(-1, -64, -300, 1L, 1L, 1L, null).startsWith("(-1, -64, -300)"));
    }

    @Test
    public void nonPositiveDimensionsAreRejected() {
        assertThrows(IllegalArgumentException.class,
            () -> WorldModeReadout.build(0, 0, 0, 0L, 1L, 1L, null));
        assertThrows(IllegalArgumentException.class,
            () -> WorldModeReadout.build(0, 0, 0, 1L, -1L, 1L, null));
    }

    @Test
    public void layerPairIsOneBasedAndBoundsChecked() {
        assertEquals("2/8", WorldModeReadout.layerPair(1, 8));
        assertEquals("1/1", WorldModeReadout.layerPair(0, 1));

        assertThrows(IllegalArgumentException.class, () -> WorldModeReadout.layerPair(0, 0));
        assertThrows(IllegalArgumentException.class, () -> WorldModeReadout.layerPair(-1, 8));
        assertThrows(IllegalArgumentException.class, () -> WorldModeReadout.layerPair(8, 8));
    }

    /**
     * 回归防线：本类<b>不得</b>产出面向用户的自然语言。
     *
     * <p>第一版里 layer 读数直接返回英文单词形式、提示返回英文句子——那会让中文用户看到英文
     * （本仓口径：所有面向用户的文本都走语言键）。这条用例把"只出数字"固定下来。</p>
     */
    @Test
    public void readoutProducesNoUserFacingProse() {
        String pair = WorldModeReadout.layerPair(2, 5);
        assertEquals("3/5", pair);
        assertTrue("层读数必须只是数字对，不能带单词：" + pair, pair.matches("[0-9]+/[0-9]+"));
    }
}
