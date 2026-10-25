package club.heiqi.qz_architect.blueprint.interaction;

/** 一次空间查询的结果；只表示客户端选中事实，不表示服务端操作授权。 */
public final class ProjectionHit {
    private final ProjectionEntity entity;
    private final double distance;
    private final double x;
    private final double y;
    private final double z;

    ProjectionHit(ProjectionEntity entity, ProjectionRay ray, double distance) {
        this.entity = entity;
        this.distance = distance;
        x = ray.xAt(distance);
        y = ray.yAt(distance);
        z = ray.zAt(distance);
    }

    public ProjectionEntity getEntity() { return entity; }
    public double getDistance() { return distance; }
    public double getX() { return x; }
    public double getY() { return y; }
    public double getZ() { return z; }
}
