package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;

/**
 * 服务端拒绝原因 → 玩家文案键。
 *
 * <p><b>为什么单独一个类</b>：控制器住在 MC 依赖里，纯判定埋在里面就永远测不到（第 78 路 F78-6：
 * 把四条新文案键全改成错的值，全仓 643 例零反应）。而这条映射正是裁定 ③「需要报告失败和原因」
 * 在玩家眼前的那一步——映射错一位，细分码就白做了。</p>
 *
 * <p><b>逐个列全而不是「default 兜底一类」</b>：新增状态码时编译器不会提醒，但这条 switch 会让
 * 审查与用例看得见；留一个笼统的 default 只会让新码静默退化成通用文案，正是实机那次
 * 「只能翻日志才知道是 CHUNK_UNLOADED」的成因。</p>
 */
public final class CaptureFailureText {

    private CaptureFailureText() {}

    /**
     * @param status 服务端回执的状态码
     * @return 语言键（带位置占位符的文案会在控制器里补三个整数参数）
     */
    public static String messageKey(Status status) {
        switch (status) {
            case CHUNK_UNLOADED:
                return "qz_architect.capture.chunk_unavailable";
            case CHUNK_LOAD_TIMEOUT:
                return "qz_architect.capture.chunk_load_timeout";
            case CHUNK_READ_FAILED:
                return "qz_architect.capture.chunk_read_failed";
            case CHUNK_BUDGET_EXCEEDED:
                return "qz_architect.capture.chunk_budget_exceeded";
            case WORLD_CHANGED:
                return "qz_architect.capture.world_changed";
            default:
                return "qz_architect.capture.server_failed";
        }
    }
}
