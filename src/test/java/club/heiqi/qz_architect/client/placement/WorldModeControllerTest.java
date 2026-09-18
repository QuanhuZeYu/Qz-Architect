package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.client.placement.WorldModeController.Decision;

/**
 * 世界内模式的开关与输入判定（用户 2026-09-17 裁定④）。
 *
 * <p>本类不含按键读取与渲染，因此这里能覆盖实机上要靠"摆朝向、低头抬头、边走边推"才能核对的部分：
 * 非模式态零干预、模式态抑制玩家移动、滚轮优先于 WASD、步长契约。</p>
 */
public class WorldModeControllerTest {

    private static WorldModeController.Snapshot snapshot(
        boolean forward, boolean back, boolean left, boolean right,
        int wheel, float yaw, float pitch) {
        return snapshot(forward, back, left, right, wheel, yaw, pitch, false);
    }

    private static WorldModeController.Snapshot snapshot(
        boolean forward,
        boolean back,
        boolean left,
        boolean right,
        int wheel,
        float yaw,
        float pitch,
        boolean layerModifier) {
        return new WorldModeController.Snapshot(forward, back, left, right, wheel, yaw, pitch, false,
            layerModifier);
    }

    @Test
    public void inactiveModeNeverIntervenes() {
        WorldModeController controller = new WorldModeController(1);

        assertFalse(controller.isActive());
        assertNull("未激活时不得给出任何判定（不位移、不抑制玩家移动）",
            controller.decide(snapshot(true, true, true, true, 5, 0.0F, 0.0F)));
    }

    @Test
    public void togglingFlipsTheModeAndReportsTheResult() {
        WorldModeController controller = new WorldModeController(1);

        assertTrue("切换进入", controller.toggle());
        assertTrue(controller.isActive());
        assertFalse("再切换退出", controller.toggle());
        assertFalse(controller.isActive());

        controller.enter();
        controller.exit();
        assertFalse(controller.isActive());
    }

    /**
     * 模式态下<b>任何</b>输入都必须抑制玩家移动——这是"WASD 借给蓝图"的前提：
     * 若只抑制有位移的那一帧，玩家会在空闲帧被 WASD 推着走。
     */
    @Test
    public void activeModeAlwaysSuppressesPlayerMovement() {
        WorldModeController controller = new WorldModeController(1);
        controller.enter();

        assertTrue("有位移时抑制", controller.decide(snapshot(true, false, false, false, 0, 0.0F, 0.0F))
            .isSuppressMovement());
        assertTrue("无任何输入时同样抑制（否则空闲帧会驱动玩家）",
            controller.decide(snapshot(false, false, false, false, 0, 0.0F, 0.0F)).isSuppressMovement());
    }

    @Test
    public void wasdProducesASingleAxisMoveWhileIdleProducesNone() {
        WorldModeController controller = new WorldModeController(1);
        controller.enter();

        Decision moving = controller.decide(snapshot(true, false, false, false, 0, 0.0F, 0.0F));
        assertNotNull(moving.getMove());
        assertEquals("平视按 W 应落在世界 +Y（屏幕上方）", "+Y", moving.getMove().getAxisLabel());

        assertNull("没有任何输入时不该有位移",
            controller.decide(snapshot(false, false, false, false, 0, 0.0F, 0.0F)).getMove());
    }

    /**
     * 滚轮优先于 WASD：滚轮是"移动一次"的离散事件，若被同时按下的 WASD 吃掉，
     * 玩家快速滚动时会看到"滚了但没动"。
     */
    @Test
    public void wheelTakesPriorityOverHeldWasdKeys() {
        WorldModeController controller = new WorldModeController(1);
        controller.enter();

        Decision decision = controller.decide(snapshot(true, false, false, false, 1, 0.0F, 0.0F));

        assertNotNull(decision.getMove());
        assertEquals("滚轮优先：平视推远 = 视线前方 +Z", "+Z", decision.getMove().getAxisLabel());
    }

    @Test
    public void wheelOnlyAppliesOnTheTickItChanges() {
        WorldModeController controller = new WorldModeController(1);
        controller.enter();

        assertEquals("+Z", controller.decide(snapshot(false, false, false, false, 1, 0.0F, 0.0F))
            .getMove().getAxisLabel());
        assertNull("下一 tick 增量为 0，不该继续位移", controller.decide(
            snapshot(false, false, false, false, 0, 0.0F, 0.0F)).getMove());
    }

    @Test
    public void moveStepIsPartOfTheContract() {
        assertThrows(IllegalArgumentException.class, () -> new WorldModeController(0));
        assertEquals(16, new WorldModeController(16).getMoveStep());
    }

    /**
     * <b>修饰键 + 滚轮调层高，不再移动蓝图</b>（P2-1 非模态化原型的「修饰键 + 滚轮」那一步）。
     *
     * <p>把修饰键分支删掉后，滚轮会退回「沿视线移动蓝图」⇒ 本条看到 layerStep=0 且 move 非空。</p>
     */
    @Test
    public void layerModifierWheelStepsTheLayerInsteadOfMovingTheBlueprint() {
        WorldModeController controller = new WorldModeController(1);
        controller.enter();

        WorldModeController.Decision up = controller.decide(snapshot(false, false, false, false, 1, 0F, 0F, true));
        assertEquals(1, up.getLayerStep());
        assertNull("调层时不得同时位移", up.getMove());

        WorldModeController.Decision down = controller.decide(snapshot(false, false, false, false, -1, 0F, 0F, true));
        assertEquals(-1, down.getLayerStep());
        assertNull(down.getMove());
    }

    /** 不按修饰键时滚轮仍是蓝图位移（既有语义不得被这次改动带走）。 */
    @Test
    public void plainWheelStillMovesTheBlueprint() {
        WorldModeController controller = new WorldModeController(1);
        controller.enter();

        WorldModeController.Decision decision = controller.decide(snapshot(false, false, false, false, 1, 0F, 0F));
        assertNotNull("普通滚轮必须仍然位移蓝图", decision.getMove());
        assertEquals("普通滚轮不得调层", 0, decision.getLayerStep());
    }

    /** 只按修饰键不滚轮：既不位移也不调层，但玩家移动仍被抑制（世界内模式语义一致）。 */
    @Test
    public void layerModifierWithoutWheelDoesNothing() {
        WorldModeController controller = new WorldModeController(1);
        controller.enter();

        WorldModeController.Decision decision = controller.decide(snapshot(false, false, false, false, 0, 0F, 0F, true));
        assertEquals(0, decision.getLayerStep());
        assertNull(decision.getMove());
        assertTrue("模式内仍应抑制玩家移动", decision.isSuppressMovement());
    }
}
