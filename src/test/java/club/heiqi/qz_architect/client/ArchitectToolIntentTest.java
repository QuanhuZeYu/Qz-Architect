package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import club.heiqi.qz_architect.client.ArchitectToolIntent.Action;

/**
 * 工具路由的优先级防线：世界内放置模式必须压过捕获状态机。
 *
 * <p>写反的后果是实机可感知的（在放置模式里右键方块会意外开始框选），而这条接线本身跑不进纯 JVM。</p>
 */
public class ArchitectToolIntentTest {

    @Test
    public void worldModeWinsOverEverythingElse() {
        assertEquals(Action.TOGGLE_WORLD_MODE, ArchitectToolIntent.of(true, false));
        assertEquals("世界内模式下即使潜行也不该走捕获取消", Action.TOGGLE_WORLD_MODE, ArchitectToolIntent.of(true, true));
    }

    @Test
    public void sneakingCancelsCaptureOutsideWorldMode() {
        assertEquals(Action.CANCEL_CAPTURE, ArchitectToolIntent.of(false, true));
    }

    @Test
    public void plainRightClickAdvancesCaptureOutsideWorldMode() {
        assertEquals(Action.ADVANCE_CAPTURE, ArchitectToolIntent.of(false, false));
    }
}
