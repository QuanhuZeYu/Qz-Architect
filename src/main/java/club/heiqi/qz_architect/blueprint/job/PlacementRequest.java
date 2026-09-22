package club.heiqi.qz_architect.blueprint.job;

import java.util.Objects;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/**
 * 放置提交的纯值请求：已校验蓝图的只读租约、目标锚点、正交变换、作用域及模式。
 * 来源必须是已校验租约——本类型不存在未校验入口；异步导入校验尚未完成的来源
 * 不能构建本请求，须先经独立导入操作。不含宿主绑定、操作者身份与权限上下文：
 * 那些由宿主授权入口持有，不相信请求自报的权限。
 */
public final class PlacementRequest {
    private final IndexedBlueprint source;
    private final int targetX;
    private final int targetY;
    private final int targetZ;
    private final OrthogonalTransform transform;
    private final PlacementScope scope;
    private final PlacementMode mode;

    public PlacementRequest(IndexedBlueprint source, int targetX, int targetY, int targetZ,
        OrthogonalTransform transform, PlacementScope scope, PlacementMode mode) {
        this.source = Objects.requireNonNull(source, "source");
        this.targetX = targetX;
        this.targetY = targetY;
        this.targetZ = targetZ;
        this.transform = Objects.requireNonNull(transform, "transform");
        this.scope = Objects.requireNonNull(scope, "scope");
        this.mode = Objects.requireNonNull(mode, "mode");
    }

    public IndexedBlueprint source() { return source; }
    public int targetX() { return targetX; }
    public int targetY() { return targetY; }
    public int targetZ() { return targetZ; }
    public OrthogonalTransform transform() { return transform; }
    public PlacementScope scope() { return scope; }
    public PlacementMode mode() { return mode; }
}
