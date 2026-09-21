package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;

/**
 * 投影控制台列表的判据（{@link ProjectionConsole}）。
 *
 * <p>选择目标必须与有效视图同源；预算四态和迟到帧另由协议与客户端状态回归覆盖。</p>
 */
public class ProjectionConsoleTest {

    /** 下标必须与视图顺序一致：列表就是视图的投影。 */
    @Test
    public void selectedIndexFollowsTheViewOrder() {
        View view = new View(Arrays.asList(
            readout(7L, "Alice", ProjectionState.MARKED, 0L, 0L, none()),
            readout(9L, "Bob", ProjectionState.BUILDING, 128L, 4096L, none()),
            readout(11L, "Alice", ProjectionState.COMPLETE, 4096L, 4096L, none())), 1L);

        assertEquals(0, ProjectionConsole.selectedIndex(view, 7L));
        assertEquals(1, ProjectionConsole.selectedIndex(view, 9L));
        assertEquals(2, ProjectionConsole.selectedIndex(view, 11L));
    }

    /** 目标不在列表里（被取消 / 是别的服务端建的）与没有视图，都返回 -1 = 不高亮任何一行。 */
    @Test
    public void selectedIndexIsMinusOneWhenTheTargetIsAbsent() {
        View view = new View(Collections.singletonList(
            readout(7L, "Alice", ProjectionState.MARKED, 0L, 0L, none())), 1L);

        assertEquals(-1, ProjectionConsole.selectedIndex(view, 8L));
        assertEquals(-1, ProjectionConsole.selectedIndex(view, 0L));
        assertEquals(-1, ProjectionConsole.selectedIndex(null, 7L));
    }

    private static List<ProjectionReadout.MaterialLine> none() {
        return Collections.emptyList();
    }

    private static ProjectionReadout readout(
        long id, String owner, ProjectionState state, long done, long total,
        List<ProjectionReadout.MaterialLine> materials) {
        return new ProjectionReadout(id, owner, state, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), done, total, false, materials);
    }
}
