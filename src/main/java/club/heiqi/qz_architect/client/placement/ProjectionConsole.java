package club.heiqi.qz_architect.client.placement;

import java.util.List;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;

/**
 * 投影控制台列表的判据：材料读数状态、缺口数、选中下标——<b>纯逻辑，不碰 I18n</b>。
 *
 * <p><b>为什么与文本分开</b>：{@code I18n.format} 需要客户端语言管理器，纯 JVM 里
 * {@code I18n.i18nLocale} 为 null 会直接抛 NPE（实测）。把"该显示什么"与"怎么措辞"分开之后，
 * 判据可以在仓内断言，措辞留给 UI 层与语言文件——与 {@link WorldModeReadout} 同一条分层。</p>
 */
public final class ProjectionConsole {

    /** 材料读数的三种状态。 */
    public enum MaterialState {
        /** 清单为空：这份投影还没有算过需求（还没填充过）。 */
        UNKNOWN,
        /** 每条需求都被容器覆盖。 */
        READY,
        /** 至少一种还缺。 */
        SHORT
    }

    private ProjectionConsole() {}

    /**
     * 材料读数状态。
     *
     * <p>只报"有材料"而不区分够不够，等于把判断推迟到玩家按下「填充建造」之后——那正是失败才
     * 知道缺什么的最差时点。</p>
     */
    public static MaterialState materialState(ProjectionReadout readout) {
        List<ProjectionReadout.MaterialLine> materials = readout.getMaterials();
        if (materials.isEmpty()) {
            return MaterialState.UNKNOWN;
        }
        for (ProjectionReadout.MaterialLine line : materials) {
            if (line.getHave() < line.getNeed()) {
                return MaterialState.SHORT;
            }
        }
        return MaterialState.READY;
    }

    /** @return 还缺几种物品身份（不是还缺多少个）；没有缺口时为 0 */
    public static int missingKinds(ProjectionReadout readout) {
        int missing = 0;
        for (ProjectionReadout.MaterialLine line : readout.getMaterials()) {
            if (line.getHave() < line.getNeed()) {
                missing++;
            }
        }
        return missing;
    }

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
