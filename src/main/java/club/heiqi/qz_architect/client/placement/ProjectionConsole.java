package club.heiqi.qz_architect.client.placement;

import java.util.List;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;

/**
 * 投影控制台的选择判据；列表顺序与服务端有效视图保持同源。
 *
 * <p>预算完整性由读模型明确给出，不再用 need/have 推导“已备齐”或本轮缺口。</p>
 */
public final class ProjectionConsole {

    private ProjectionConsole() {}

    /**
     * 当前操作目标在列表中的下标（受控高亮用）；不在列表里（或还没有视图）返回 -1。
     *
     * <p><b>为什么按列表顺序取下标</b>：列表是视图的投影，两者必须来自同一次快照——分开维护会在
     * 两次视图之间错位，高亮就落到别的投影上（而玩家会以为自己在操作高亮那一份）。</p>
     */
    public static int selectedIndex(View view, long currentProjectionId) {
        if (view == null) {
            return -1;
        }
        List<ProjectionReadout> projections = view.getProjections();
        for (int index = 0; index < projections.size(); index++) {
            if (projections.get(index).getId() == currentProjectionId) {
                return index;
            }
        }
        return -1;
    }
}
