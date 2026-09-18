package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * 滚轮手势累积器：把逐事件推送的增量收敛成"本 tick 的一步"，并保证取走即清零。
 *
 * <p>清零这条不是洁癖：第 52 路审查 F-3 指出残值会让下一次进入世界内模式的第一 tick 出现幽灵步进，
 * 而"退出模式"与"清会话"是两条不同路径（后者此前没有清）。清零语义集中在本类，就是为了让它可穷举。</p>
 */
public class WorldModeWheelGestureTest {

    @Test
    public void takesTheAccumulatedStepAndClearsIt() {
        WorldModeWheelGesture gesture = new WorldModeWheelGesture();
        assertEquals("没有事件时不该有步进", 0, gesture.takeStep());

        gesture.add(120);
        gesture.add(120);
        assertEquals("同 tick 多条事件收敛成一个符号（不叠加格数）", 1, gesture.takeStep());
        assertEquals("取走即清零（残留会变成下一 tick 的幽灵步进）", 0, gesture.takeStep());

        gesture.add(-120);
        assertEquals(-1, gesture.takeStep());
        assertEquals(0, gesture.takeStep());

        gesture.add(120);
        gesture.reset();
        assertEquals("reset 丢弃未消费的累积", 0, gesture.takeStep());
    }
}
