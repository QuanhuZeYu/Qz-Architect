package club.heiqi.qz_architect.client.placement;

import java.util.Collection;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import net.minecraft.util.Vec3;

/**
 * 世界内投影拾取：把准星射线落成"哪一份投影"，供投影工具直接开面板。
 *
 * <p>规则写死在这里，避免右键归属散在控制器里：先取视线方向上的最近正面命中；
 * 没有正面命中时（玩家站在投影内部），退化为包含视点的最小投影——站在大投影里看远处的小投影，
 * 选的是远处那份，而不是永远选包住自己的那份。</p>
 *
 * <p>范围从 {@link ProjectionTargetView#getPickBox()} 取原始包围盒，而不是逐格视图的
 * {@code sizeX/Y/Z}：超大投影会走 coarseFallback 把尺寸归零，用尺寸当判据会让它永远无法被拾取。</p>
 */
public final class ProjectionPicking {

    /** 最大拾取距离：调用方还会再按方块命中点收窄（墙后的投影不该被穿墙选中）。 */
    public static final double MAX_DISTANCE = 64.0;

    private ProjectionPicking() {
    }

    /**
     * @param views       当前可见投影
     * @param eye         视点
     * @param look        单位视线方向
     * @param maxDistance 本次允许的最远距离
     * @return 命中的投影 id；没有命中返回 0
     */
    public static long pick(Collection<ProjectionTargetView> views, Vec3 eye, Vec3 look, double maxDistance) {
        if (views == null || eye == null || look == null || !(maxDistance > 0.0)) {
            return 0L;
        }
        long bestId = 0L;
        double bestT = Double.POSITIVE_INFINITY;
        double bestVolume = Double.POSITIVE_INFINITY;
        long insideId = 0L;
        double insideVolume = Double.POSITIVE_INFINITY;
        for (ProjectionTargetView view : views) {
            if (view == null) {
                continue;
            }
            ProjectionBox box = view.getPickBox();
            if (box == null) {
                continue;
            }
            double width = (double) box.getMaxX() - box.getMinX() + 1.0;
            double height = (double) box.getMaxY() - box.getMinY() + 1.0;
            double depth = (double) box.getMaxZ() - box.getMinZ() + 1.0;
            if (!(width > 0.0) || !(height > 0.0) || !(depth > 0.0)) {
                continue;
            }
            double t = rayBox(eye, look, box);
            if (t < 0.0 || t > maxDistance) {
                continue;
            }
            double volume = width * height * depth;
            if (t <= 1e-9) {
                if (volume < insideVolume) {
                    insideVolume = volume;
                    insideId = view.getProjectionId();
                }
                continue;
            }
            if (t < bestT - 1e-9 || (Math.abs(t - bestT) <= 1e-9 && volume < bestVolume)) {
                bestT = t;
                bestVolume = volume;
                bestId = view.getProjectionId();
            }
        }
        return bestId != 0L ? bestId : insideId;
    }

    /** slab 求交；命中返回距离，未命中返回 -1。包围盒按末格包含处理。 */
    private static double rayBox(Vec3 eye, Vec3 look, ProjectionBox box) {
        double tMin = 0.0;
        double tMax = Double.POSITIVE_INFINITY;
        double[] mins = { box.getMinX(), box.getMinY(), box.getMinZ() };
        double[] maxs = { (double) box.getMaxX() + 1.0, (double) box.getMaxY() + 1.0, (double) box.getMaxZ() + 1.0 };
        double[] origins = { eye.xCoord, eye.yCoord, eye.zCoord };
        double[] dirs = { look.xCoord, look.yCoord, look.zCoord };
        for (int axis = 0; axis < 3; axis++) {
            if (Math.abs(dirs[axis]) < 1e-12) {
                if (origins[axis] < mins[axis] || origins[axis] > maxs[axis]) {
                    return -1.0;
                }
                continue;
            }
            double t1 = (mins[axis] - origins[axis]) / dirs[axis];
            double t2 = (maxs[axis] - origins[axis]) / dirs[axis];
            if (t1 > t2) {
                double swap = t1;
                t1 = t2;
                t2 = swap;
            }
            if (t1 > tMin) {
                tMin = t1;
            }
            if (t2 < tMax) {
                tMax = t2;
            }
            if (tMin > tMax) {
                return -1.0;
            }
        }
        return tMin;
    }
}
