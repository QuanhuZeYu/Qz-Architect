package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 变换与尺寸稳定时复用世界包围盒，供距离判断、扫描范围与实例体积绘制使用。 */
final class PreviewBounds {

    private final double[] minimum = new double[3], maximum = new double[3];
    private final RegionOverlayRenderer.Geometry geometry = new RegionOverlayRenderer.Geometry(
        // 实例以面色和淡遮挡面表达体积；捕获框选使用可见面与遮挡虚线。
        new RegionOverlayRenderer.Style(.3f, .8f, 1f, .14f, .025f, (short) 0xFFFF));
    final RegionOverlayRenderer overlay = new RegionOverlayRenderer(geometry);
    private SpatialTransform transform;
    private long sx, sy, sz;

    void update(SpatialTransform next, long sizeX, long sizeY, long sizeZ) {
        if (transform == next && sx == sizeX && sy == sizeY && sz == sizeZ) return;
        transform = next;
        sx = sizeX;
        sy = sizeY;
        sz = sizeZ;
        for (int axis = 0; axis < 3; axis++) {
            minimum[axis] = Double.POSITIVE_INFINITY;
            maximum[axis] = Double.NEGATIVE_INFINITY;
        }
        for (int corner = 0; corner < 8; corner++) {
            double[] point = next
                .point((corner & 1) == 0 ? 0 : sx, (corner & 2) == 0 ? 0 : sy, (corner & 4) == 0 ? 0 : sz);
            for (int axis = 0; axis < 3; axis++) {
                minimum[axis] = Math.min(minimum[axis], point[axis]);
                maximum[axis] = Math.max(maximum[axis], point[axis]);
            }
        }
        double extentX = maximum[0] - minimum[0], extentY = maximum[1] - minimum[1], extentZ = maximum[2] - minimum[2];
        geometry.box(extentX, extentY, extentZ);
        // 格网与包围盒共用变换、尺寸失效条件，稳定 render 只读已完成的缓冲。
        geometry.surfaceGrid(extentX, extentY, extentZ);
        overlay.origin(minimum[0], minimum[1], minimum[2]);
    }

    double scanPosition(int axis, boolean reverse, double phase) {
        double lower = minimum[axis] - PreviewVertexBatch.SCAN_BAND,
            upper = maximum[axis] + PreviewVertexBatch.SCAN_BAND;
        return reverse ? upper - (upper - lower) * phase : lower + (upper - lower) * phase;
    }

    double distanceSquared(double x, double y, double z) {
        double dx = Math.max(0, Math.max(minimum[0] - x, x - maximum[0]));
        double dy = Math.max(0, Math.max(minimum[1] - y, y - maximum[1]));
        double dz = Math.max(0, Math.max(minimum[2] - z, z - maximum[2]));
        return dx * dx + dy * dy + dz * dz;
    }
}
