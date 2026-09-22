package club.heiqi.qz_architect.blueprint.job;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;

/**
 * 捕获提交的纯值请求：选区、局部锚点与采集选项。
 * 不含宿主绑定、操作者身份与权限上下文——那些由宿主授权入口持有，不相信请求自报的权限；
 * 维度等宿主绑定属于绑定上下文。构造只固定值；结构合法性由提交面有界校验并按
 * {@link SubmissionResult.Reject#MALFORMED} 拒绝（锚点须落在选区内）。
 */
public final class CaptureRequest {
    private final RegionBounds bounds;
    private final long anchorX;
    private final long anchorY;
    private final long anchorZ;
    private final CaptureOptions options;

    public CaptureRequest(RegionBounds bounds, long anchorX, long anchorY, long anchorZ, CaptureOptions options) {
        this.bounds = Objects.requireNonNull(bounds, "bounds");
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.anchorZ = anchorZ;
        this.options = Objects.requireNonNull(options, "options");
    }

    public RegionBounds bounds() { return bounds; }
    /** 放置原点的局部 X（合法区间 [0, sizeX-1]，越界由提交面拒绝）。 */
    public long anchorX() { return anchorX; }
    public long anchorY() { return anchorY; }
    public long anchorZ() { return anchorZ; }
    public CaptureOptions options() { return options; }
}
