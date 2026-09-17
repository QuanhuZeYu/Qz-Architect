package club.heiqi.qz_architect.blueprint.capture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;

/**
 * 捕获选区的受理期预检。
 *
 * <p>期望值按 16³ 单元口径算过：{@code cells(512) = 32}、{@code cells(256) = 16}、{@code cells(17) = 2}，
 * 因此 {@code 512×512×256} 是 16384 个单元——每条边都在 512 以内，却远超默认单元上限 4096。这类
 * 「边长合法、总量爆表」的选区正是本类要拦住的。</p>
 */
public class CaptureSelectionLimitsTest {

    private static final BlueprintDecodePolicy STRICT = BlueprintDecodePolicy.strictDefaults();

    @Test
    public void acceptsSelectionsWithinBothLimits() {
        // 取等号不算超限：单轴正好 512、只有 32 个单元。
        assertEquals(CaptureSelectionLimits.Verdict.ACCEPTED,
            CaptureSelectionLimits.check(512, 1, 1, STRICT));
        assertEquals(CaptureSelectionLimits.Verdict.ACCEPTED,
            CaptureSelectionLimits.check(16, 16, 16, STRICT));
        assertEquals(1L, CaptureSelectionLimits.cellCount(1, 1, 1));
        assertEquals(8L, CaptureSelectionLimits.cellCount(17, 17, 17));
    }

    @Test
    public void rejectsTooLargeEdgesBeforeCellCount() {
        assertEquals(CaptureSelectionLimits.Verdict.TOO_LARGE_DIMENSION,
            CaptureSelectionLimits.check(513, 1, 1, STRICT));
        // 三轴都爆表时同样先报尺寸（对用户更直观）。
        assertEquals(CaptureSelectionLimits.Verdict.TOO_LARGE_DIMENSION,
            CaptureSelectionLimits.check(4096, 4096, 4096, STRICT));
        assertEquals(513L, CaptureSelectionLimits.largestDimension(513, 1, 200));
    }

    @Test
    public void rejectsTooManyCellsWhenEveryEdgeFits() {
        assertEquals(CaptureSelectionLimits.Verdict.TOO_MANY_CELLS,
            CaptureSelectionLimits.check(512, 512, 256, STRICT));
        assertEquals(16384L, CaptureSelectionLimits.cellCount(512, 512, 256));
    }

    @Test
    public void cellCountSaturatesInsteadOfOverflowing() {
        // 放宽上限后尺寸可达 long 域，单元数会溢出；必须饱和成 Long.MAX_VALUE 而不是翻转成负数
        // （负数会被判成「没超限」，把一个必然无法放置的选区放过去）。
        assertEquals(Long.MAX_VALUE, CaptureSelectionLimits.cellCount(Long.MAX_VALUE, Long.MAX_VALUE, 1));
        // permissive 策略连上限都不设，饱和值不构成超限——不误报。
        assertEquals(CaptureSelectionLimits.Verdict.ACCEPTED,
            CaptureSelectionLimits.check(Long.MAX_VALUE, Long.MAX_VALUE, 1, BlueprintDecodePolicy.permissive()));
    }

    @Test
    public void rejectsNonPositiveDimensionsAndNullPolicy() {
        assertThrows(IllegalArgumentException.class,
            () -> CaptureSelectionLimits.check(0, 1, 1, STRICT));
        assertThrows(NullPointerException.class,
            () -> CaptureSelectionLimits.check(1, 1, 1, null));
    }
}
