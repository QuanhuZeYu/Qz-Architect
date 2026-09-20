package club.heiqi.qz_architect.client;

/**
 * 玩家反馈的通道判定（纯函数）。
 *
 * <p>判定此前长在 {@code ClientBlueprintPlacementController.notifyFeedback} 的分支里，跑不进纯 JVM，
 * 于是「toast 路径也必须留痕」这条保证没有任何回归防线（第 73 路 R73-I3 的 9 条存活变异全部指向留痕代码）。
 * 抽成纯函数后，通道归属可被用例钉住；留痕本身由 {@link ClientFeedback} 承担。</p>
 */
public final class FeedbackChannel {

    private FeedbackChannel() {}

    /** 反馈落到哪里。 */
    public enum Kind {
        /** 放置界面在屏：走该界面的 toast。 */
        TOAST_PLACEMENT,
        /** 档案界面在屏：走该界面的 toast。 */
        TOAST_BROWSER,
        /** 投影面板在屏：走该界面的 toast。 */
        TOAST_PROJECTIONS,
        /** 退回聊天栏。 */
        CHAT
    }

    /**
     * @param showToasts       客户端是否启用浮层提示
     * @param placementScreen  放置界面是否在屏
     * @param browserScreen    档案界面是否在屏
     * @param projectionScreen 投影面板是否在屏
     * @return 该次反馈的通道
     */
    public static Kind resolve(
        boolean showToasts, boolean placementScreen, boolean browserScreen, boolean projectionScreen) {
        if (!showToasts) {
            return Kind.CHAT;
        }
        if (placementScreen) {
            return Kind.TOAST_PLACEMENT;
        }
        if (browserScreen) {
            return Kind.TOAST_BROWSER;
        }
        if (projectionScreen) {
            return Kind.TOAST_PROJECTIONS;
        }
        return Kind.CHAT;
    }

    /**
     * @return 该通道下反馈是否会进聊天栏；{@code false} 表示必须显式落日志才留痕。
     */
    public static boolean reachesChat(Kind kind) {
        return kind == Kind.CHAT;
    }
}
