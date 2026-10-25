package club.heiqi.qz_architect.blueprint.interaction;

import club.heiqi.qz_architect.blueprint.placement.RegionBounds;

/** 规范化世界射线；距离和命中位置使用同一坐标系。 */
public final class ProjectionRay {
    private final double x;
    private final double y;
    private final double z;
    private final double dx;
    private final double dy;
    private final double dz;
    private final double reach;

    public ProjectionRay(double x, double y, double z, double dx, double dy, double dz, double reach) {
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Double.isFinite(length) || length <= 0.0 || !Double.isFinite(reach) || reach <= 0.0) {
            throw new IllegalArgumentException("Ray must have finite coordinates, direction and positive reach");
        }
        this.x = x;
        this.y = y;
        this.z = z;
        this.dx = dx / length;
        this.dy = dy / length;
        this.dz = dz / length;
        this.reach = reach;
    }

    public double getReach() { return reach; }
    public double xAt(double distance) { return x + dx * distance; }
    public double yAt(double distance) { return y + dy * distance; }
    public double zAt(double distance) { return z + dz * distance; }

    /** slab 求交；末格包含，内部返回视点距离，未命中返回 -1。每个候选不分配临时数组。 */
    double intersect(RegionBounds box) {
        double near = 0.0;
        double far = reach;
        for (int axis = 0; axis < 3; axis++) {
            double origin = axis == 0 ? x : axis == 1 ? y : z;
            double direction = axis == 0 ? dx : axis == 1 ? dy : dz;
            double min = axis == 0 ? box.minX() : axis == 1 ? box.minY() : box.minZ();
            double max = (axis == 0 ? (double) box.maxX() : axis == 1 ? (double) box.maxY() : box.maxZ()) + 1.0;
            if (direction == 0.0) {
                if (origin < min || origin > max) return -1.0;
                continue;
            }
            double first = (min - origin) / direction;
            double last = (max - origin) / direction;
            near = Math.max(near, Math.min(first, last));
            far = Math.min(far, Math.max(first, last));
            if (near > far) return -1.0;
        }
        return near;
    }
}
