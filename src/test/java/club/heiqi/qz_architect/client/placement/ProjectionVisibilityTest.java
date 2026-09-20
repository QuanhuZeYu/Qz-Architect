package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;

/** 投影框的可见性判据：半径换算是 16 格／区块，三个轴同一条判据。 */
public class ProjectionVisibilityTest {

    private static final double REACH = ProjectionVisibility.reachOf(16);

    @Test
    public void theReachIsSixteenBlocksPerChunk() {
        assertEquals(256.0D, REACH, 0.0D);
        assertEquals(0.0D, ProjectionVisibility.reachOf(0), 0.0D);
    }

    @Test
    public void aBoxTouchingTheReachIsVisible() {
        // 盒的最近角正好落在半径边界上：相接要算可见，否则框会在玩家走近时闪一下
        assertTrue(ProjectionVisibility.withinReach(box(REACH, 0, 0), 0.0D, 0.0D, 0.0D, REACH));
    }

    @Test
    public void aBoxJustBeyondTheReachIsHidden() {
        assertFalse(ProjectionVisibility.withinReach(box(REACH + 1.0D, 0, 0), 0.0D, 0.0D, 0.0D, REACH));
    }

    @Test
    public void theVerticalAxisUsesTheSameReach() {
        // 头顶正上方、水平距离为零的盒子：只按水平距离判会在这里漏掉它
        assertTrue(ProjectionVisibility.withinReach(box(0, REACH, 0), 0.0D, 0.0D, 0.0D, REACH));
        assertFalse(ProjectionVisibility.withinReach(box(0, REACH + 1.0D, 0), 0.0D, 0.0D, 0.0D, REACH));
    }

    /** 一个 1x1x1 的盒，最小角在给定偏移处。 */
    private static ProjectionBox box(double dx, double dy, double dz) {
        int x = (int) dx;
        int y = (int) dy;
        int z = (int) dz;
        return new ProjectionBox(x, y, z, x, y, z);
    }
}
