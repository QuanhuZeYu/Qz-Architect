package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashSet;
import java.util.Set;

import org.junit.Test;

import club.heiqi.qz_architect.client.placement.WorldModeInputMap.Move;

/**
 * 世界内模式的输入映射（用户 2026-09-17 裁定：WASD = 屏幕平面上下左右、滚轮 = 视线进深）。
 *
 * <p>抽成纯函数的理由就是这里能穷举：方向映射在实机上要摆好若干朝向、低头抬头各试一遍才能核对，
 * 而其中"每个键都落在不同世界轴""俯仰到极限仍然确定""并列时不抖动"这几条都能离线验证。</p>
 */
public class WorldModeInputMapTest {

    private static final float[] YAWS = { 0.0F, 45.0F, 90.0F, 135.0F, 180.0F, 225.0F, 270.0F, 315.0F, 359.0F };

    @Test
    public void noKeyMeansNoMovement() {
        assertNull("没按键不该产生位移", WorldModeInputMap.wasd(false, false, false, false, 0.0F, 0.0F));
        assertNull("滚轮不动不该产生位移", WorldModeInputMap.wheel(0, 0.0F, 0.0F));
    }

    @Test
    public void wasdAlwaysProducesExactlyOneAxis() {
        for (float yaw : YAWS) {
            for (float pitch : new float[] { -90.0F, -45.0F, 0.0F, 45.0F, 90.0F }) {
                for (int key = 0; key < 4; key++) {
                    Move move = WorldModeInputMap.wasd(key == 0, key == 1, key == 2, key == 3, yaw, pitch);
                    assertNotNull("每个键都必须产生位移（yaw=" + yaw + " pitch=" + pitch + "）", move);
                    int unitAxes = Math.abs(move.getRight()) + Math.abs(move.getUp()) + Math.abs(move.getForward());
                    assertEquals("位移必须是单轴单位向量（yaw=" + yaw + " pitch=" + pitch + "）：" + move,
                        1, unitAxes);
                }
            }
        }
    }

    /**
     * 平视时（yaw=0，面向南 +Z）：
     * <ul>
     * <li>W/S = <b>屏幕</b>上下 ⇒ 平视时就是世界竖直轴 ±Y；</li>
     * <li>A/D = <b>屏幕</b>左右 ⇒ 面向南时屏幕右方是世界 -X（西）；</li>
     * <li>滚轮 = 视线进深 ⇒ +Z（见 {@link #wheelMovesAlongTheViewDirection}）。</li>
     * </ul>
     *
     * <p>注意 W 不是"朝视线前方"——那是<b>滚轮</b>的语义。用户裁定 WASD 是"屏幕平面上下左右"、
     * 滚轮才是"视线进深"，两者必须是不同的轴，否则三个自由度会塌成两个。</p>
     */
    @Test
    public void levelViewMapsWasdToTheScreenPlane() {
        Move up = WorldModeInputMap.wasd(true, false, false, false, 0.0F, 0.0F);
        Move down = WorldModeInputMap.wasd(false, true, false, false, 0.0F, 0.0F);
        Move left = WorldModeInputMap.wasd(false, false, true, false, 0.0F, 0.0F);
        Move right = WorldModeInputMap.wasd(false, false, false, true, 0.0F, 0.0F);

        assertEquals("平视时屏幕上方 = 世界 +Y", "+Y", up.getAxisLabel());
        assertEquals("-Y", down.getAxisLabel());
        // 面向南（+Z）时玩家的右手朝西（-X）
        assertEquals("屏幕右方 = 世界 -X", "-X", right.getAxisLabel());
        assertEquals("屏幕左方 = 世界 +X", "+X", left.getAxisLabel());
    }

    /** 四个键在同一朝向下必须落在<b>四个互不相同</b>的世界方向（否则某两个键会互相抵消/重复）。 */
    @Test
    public void theFourKeysNeverCollideAtAnyCardinalYaw() {
        for (float yaw : new float[] { 0.0F, 90.0F, 180.0F, 270.0F }) {
            Set<String> labels = new LinkedHashSet<String>();
            labels.add(WorldModeInputMap.wasd(true, false, false, false, yaw, 0.0F).getAxisLabel());
            labels.add(WorldModeInputMap.wasd(false, true, false, false, yaw, 0.0F).getAxisLabel());
            labels.add(WorldModeInputMap.wasd(false, false, true, false, yaw, 0.0F).getAxisLabel());
            labels.add(WorldModeInputMap.wasd(false, false, false, true, yaw, 0.0F).getAxisLabel());
            assertEquals("yaw=" + yaw + " 下四个键必须给出四个不同方向：" + labels, 4, labels.size());
        }
    }

    /**
     * 低头到极限时，屏幕上的"上"就是世界竖直向上——这是"按屏幕平面"而非"按玩家水平朝向"的判据。
     * 若实现退化成"忽略俯仰"，本用例会失败。
     */
    @Test
    public void lookingStraightDownTurnsScreenUpIntoTheWorldDepthAxis() {
        // 低头 90°（yaw=0，即面向 +Z 俯视）：屏幕上方退化成"退回身后的方向" = +Z
        Move lookingDown = WorldModeInputMap.wasd(true, false, false, false, 0.0F, 90.0F);
        assertEquals("低头 90° 时屏幕上方 = 世界 +Z", "+Z", lookingDown.getAxisLabel());

        // 仰视 90°：同理取反
        Move lookingUp = WorldModeInputMap.wasd(true, false, false, false, 0.0F, -90.0F);
        assertEquals("仰视 90° 时屏幕上方 = 世界 -Z", "-Z", lookingUp.getAxisLabel());
    }

    @Test
    public void wheelMovesAlongTheViewDirection() {
        // 平视朝南：推远 = +Z
        assertEquals("+Z", WorldModeInputMap.wheel(1, 0.0F, 0.0F).getAxisLabel());
        assertEquals("-Z", WorldModeInputMap.wheel(-1, 0.0F, 0.0F).getAxisLabel());
        // 俯视：推远 = 向下（-Y）
        assertEquals("-Y", WorldModeInputMap.wheel(1, 0.0F, 45.0F).getAxisLabel());
        // 仰视：推远 = 向上（+Y）
        assertEquals("+Y", WorldModeInputMap.wheel(1, 0.0F, -45.0F).getAxisLabel());
    }

    /** 方向相抵的两个键（W+S）意图为零 ⇒ 不产生位移；但再按一个有效方向时它仍应生效。 */
    @Test
    public void oppositeKeysCancelOutButAThirdKeyStillApplies() {
        assertNull("W+S 意图相抵，不该产生位移",
            WorldModeInputMap.wasd(true, true, false, false, 0.0F, 0.0F));

        Move withThird = WorldModeInputMap.wasd(true, true, false, true, 0.0F, 0.0F);
        assertNotNull("W+S 相抵后 D 仍应生效", withThird);
        assertEquals("-X", withThird.getAxisLabel());
    }

    @Test
    public void nonFiniteAnglesAreRejectedInsteadOfSilentlyProducingGarbage() {
        assertThrows(IllegalArgumentException.class,
            () -> WorldModeInputMap.wasd(true, false, false, false, Float.NaN, 0.0F));
        assertThrows(IllegalArgumentException.class,
            () -> WorldModeInputMap.wasd(true, false, false, false, 0.0F, Float.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> WorldModeInputMap.wheel(1, Float.NaN, 0.0F));
    }

    /** 同一输入必须给同一答案；浮点并列时不得抖动（判据必须是确定的）。 */
    @Test
    public void mappingIsDeterministicAcrossRepeatedCalls() {
        for (float yaw : YAWS) {
            for (float pitch : new float[] { -90.0F, -30.0F, 0.0F, 30.0F, 90.0F }) {
                String first = WorldModeInputMap.wasd(true, false, false, false, yaw, pitch).getAxisLabel();
                for (int repeat = 0; repeat < 5; repeat++) {
                    assertEquals("重复调用必须一致（yaw=" + yaw + " pitch=" + pitch + "）",
                        first, WorldModeInputMap.wasd(true, false, false, false, yaw, pitch).getAxisLabel());
                }
                assertTrue(first.startsWith("+") || first.startsWith("-"));
            }
        }
    }

    /**
     * <b>滚轮符号归一</b>：消费型 {@code Mouse.getDWheel()} 只能读一次，归一这一步必须落在纯函数里。
     *
     * <p>第 51 路审查 BLOCK-1：接线把 {@code getDWheel()} 读两次（第二次恒为 0）⇒ 任何方向都判成 -1。
     * 本用例钉住「原始值 → ±1/0」；「接线只读一次」由结构保证（唯一读取点
     * {@code ClientBlueprintPlacementController.readWheelStep()}）——**仓内 CI 的 test runtime 没有 LWJGL**
     * （实测 NoClassDefFoundError），那条纪律只能靠探针验证：把 LWJGL 加进 classpath、反射预置
     * {@code Mouse.dwheel} 再调读取点（第 51 路审查的复现方法，见批次台账）。</p>
     */
    @Test
    public void wheelDeltaNormalisesSign() {
        assertEquals(0, WorldModeInputMap.wheelDelta(0));
        assertEquals(1, WorldModeInputMap.wheelDelta(1));
        assertEquals(1, WorldModeInputMap.wheelDelta(120));
        assertEquals(-1, WorldModeInputMap.wheelDelta(-1));
        assertEquals(-1, WorldModeInputMap.wheelDelta(-120));
    }
}
