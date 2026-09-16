package club.heiqi.qz_architect.blueprint.placement;

/**
 * 取消受理判定：只在写入边界（APPLY 入口）之前受理取消。
 *
 * <p>写入边界由 {@code PlacementJob.writesStarted} 表达；本类是纯函数，便于回归测试。</p>
 */
public final class PlacementCancelPolicy {

    /** 被拒原因：作业已越过写入边界。 */
    public static final int REASON_WRITTEN = 1;

    /** 被拒原因：没有在途作业。 */
    public static final int REASON_NO_JOB = 2;

    /** 被拒原因：在途作业的 requestId 与来电不符。 */
    public static final int REASON_ID_MISMATCH = 3;

    private PlacementCancelPolicy() {}

    /**
     * @param writesStarted 作业是否已越过写入边界
     * @return true 表示受理取消
     */
    public static boolean accepts(boolean writesStarted) {
        return !writesStarted;
    }
}
