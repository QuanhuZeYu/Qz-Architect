package club.heiqi.qz_architect.client.placement;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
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
 * <p>这里只钉"该显示什么"：材料三态、缺口数、选中下标。具体措辞由 UI 层与语言文件承担
 *（{@code I18n} 在纯 JVM 里不可用，见类注释）。</p>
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

    /** 三态：清单为空 = 未统计；全部被覆盖 = 已备齐；任一不足 = 还缺。 */
    @Test
    public void materialStateDistinguishesTheThreeStates() {
        assertEquals("清单为空 ⇒ 未统计", ProjectionConsole.MaterialState.UNKNOWN,
            ProjectionConsole.materialState(readout(1L, "A", ProjectionState.MARKED, 0L, 0L, none())));
        assertEquals("全部满足 ⇒ 已备齐", ProjectionConsole.MaterialState.READY,
            ProjectionConsole.materialState(readout(1L, "A", ProjectionState.MARKED, 0L, 0L,
                lines(line("minecraft:stone", 64L, 64L), line("minecraft:dirt", 8L, 9L)))));
        assertEquals("任一不足 ⇒ 还缺", ProjectionConsole.MaterialState.SHORT,
            ProjectionConsole.materialState(readout(1L, "A", ProjectionState.MARKED, 0L, 0L,
                lines(line("minecraft:stone", 64L, 63L)))));
    }

    /** 缺口数按<b>身份数</b>算，不是按缺少的总量算（"缺 3 种"比"缺 128 个"更能指导玩家）。 */
    @Test
    public void missingKindsCountsIdentitiesNotAmounts() {
        ProjectionReadout readout = readout(1L, "A", ProjectionState.MARKED, 0L, 0L,
            lines(
                line("minecraft:stone", 64L, 0L),
                line("minecraft:dirt", 64L, 60L),
                line("minecraft:oak_log", 8L, 8L)));

        assertEquals(2, ProjectionConsole.missingKinds(readout));
        assertEquals(ProjectionConsole.MaterialState.SHORT, ProjectionConsole.materialState(readout));
        assertEquals("已备齐时缺口数为 0", 0, ProjectionConsole.missingKinds(
            readout(1L, "A", ProjectionState.MARKED, 0L, 0L, lines(line("minecraft:stone", 1L, 1L)))));
    }

    private static ProjectionReadout.MaterialLine line(String name, long need, long have) {
        return new ProjectionReadout.MaterialLine(name, 0, false, need, have);
    }

    private static List<ProjectionReadout.MaterialLine> none() {
        return Collections.emptyList();
    }

    private static List<ProjectionReadout.MaterialLine> lines(ProjectionReadout.MaterialLine... entries) {
        List<ProjectionReadout.MaterialLine> list = new ArrayList<ProjectionReadout.MaterialLine>();
        Collections.addAll(list, entries);
        return list;
    }

    private static ProjectionReadout readout(
        long id, String owner, ProjectionState state, long done, long total,
        List<ProjectionReadout.MaterialLine> materials) {
        return new ProjectionReadout(id, owner, state, 0, 0, 64, 0, null,
            OrthogonalTransform.identity(), null, done, total, false, materials);
    }
}
