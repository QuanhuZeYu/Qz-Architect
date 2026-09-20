package club.heiqi.qz_architect.blueprint.ghost;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.ContentId;

/**
 * 幽灵适配器日志的记账：同一方块只报一次，不同方块一个都不能被并掉。
 *
 * <p>两条边界各自对应一次真实的退化——只按内容 ID 会逐状态刷屏（实机 45 行），只按渲染类型会把
 * 同号的不同方块一并静音（流体 4 下面住着 lava / water / flowing_lava / flowing_water）。</p>
 */
public class UnsupportedGhostBlocksTest {

    private static final int FLUID = 4;
    private static final ContentId LAVA = ContentId.parse("minecraft:lava");
    private static final ContentId WATER = ContentId.parse("minecraft:water");

    @Test
    public void theSameBlockIsReportedOnceHoweverManyStatesItHas() {
        UnsupportedGhostBlocks reported = new UnsupportedGhostBlocks();

        assertTrue(reported.firstTime(FLUID, LAVA));
        // 其余 level / falling 状态是同一个方块，不该再报
        assertFalse(reported.firstTime(FLUID, LAVA));
        assertFalse(reported.firstTime(FLUID, LAVA));
    }

    @Test
    public void blocksSharingARenderTypeAreEachReported() {
        UnsupportedGhostBlocks reported = new UnsupportedGhostBlocks();

        assertTrue(reported.firstTime(FLUID, LAVA));
        assertTrue("流体共用一个渲染类型，按它去重会把 water 永久静音", reported.firstTime(FLUID, WATER));
    }

    @Test
    public void theSameBlockUnderAnotherRenderTypeIsItsOwnEntry() {
        UnsupportedGhostBlocks reported = new UnsupportedGhostBlocks();

        assertTrue(reported.firstTime(FLUID, LAVA));
        assertTrue(reported.firstTime(22, LAVA));
    }
}
