package club.heiqi.qz_architect.blueprint.library;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 蓝图库的权限判定（用户 2026-09-19 裁定 ②）。
 *
 * <p><b>三条硬语义</b>：① 服主与 OP 不受限——判定里对这两个角色<b>没有拒绝路径</b>；② 创建者永远能看到并
 * 下载自己的蓝图（不论公开与否）；③ 其余玩家只看得到公开蓝图。</p>
 *
 * <p>本类零平台依赖：调用方（服务端）把「是不是服主 / 是不是 OP」算好再注入，核心层不认 MC 的玩家对象。</p>
 */
public final class BlueprintAccess {

    /** 请求方身份：谁在看。 */
    public static final class Viewer {

        private final String playerId;
        private final boolean serverOwner;
        private final boolean operator;

        public Viewer(String playerId, boolean serverOwner, boolean operator) {
            this.playerId = Objects.requireNonNull(playerId, "playerId");
            this.serverOwner = serverOwner;
            this.operator = operator;
        }

        public String playerId() {
            return playerId;
        }

        public boolean serverOwner() {
            return serverOwner;
        }

        public boolean operator() {
            return operator;
        }

        /** @return 是否属于「不受限」角色（服主 / OP） */
        public boolean privileged() {
            return serverOwner || operator;
        }
    }

    private BlueprintAccess() {}

    /** @return 该请求方是否能看到并下载这条蓝图 */
    public static boolean canSee(BlueprintEntry entry, Viewer viewer) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(viewer, "viewer");
        if (viewer.privileged()) {
            return true;
        }
        if (viewer.playerId().equals(entry.metadata().ownerId())) {
            return true;
        }
        return entry.metadata().visibility() == Visibility.PUBLIC;
    }

    /**
     * @return 该请求方是否能把这条蓝图切成公开 / 私有。
     *
     * <p>「其余连接者可以编辑蓝图是否公开」按「创建者管自己的蓝图」实施：允许任何玩家切换他人的公开状态，
     * 等于任何人都能公开别人的作品（本轮推定，见设计裁定 §二）。</p>
     */
    public static boolean canChangeVisibility(BlueprintEntry entry, Viewer viewer) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(viewer, "viewer");
        return viewer.privileged() || viewer.playerId().equals(entry.metadata().ownerId());
    }

    /** @return 该请求方可见的条目（保持入参顺序） */
    public static List<BlueprintEntry> visibleTo(List<BlueprintEntry> entries, Viewer viewer) {
        Objects.requireNonNull(entries, "entries");
        List<BlueprintEntry> visible = new ArrayList<BlueprintEntry>();
        for (BlueprintEntry entry : entries) {
            if (canSee(entry, viewer)) {
                visible.add(entry);
            }
        }
        return visible;
    }
}
