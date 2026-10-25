package club.heiqi.qz_architect.blueprint.interaction;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 已采纳投影事实的轻量空间实体；不持有世界、逐格观察或模型资源。 */
public final class ProjectionEntity {
    private final long id;
    private final int dimension;
    private final int originX;
    private final int originY;
    private final int originZ;
    private final RegionBounds bounds;
    private final OrthogonalTransform transform;
    private final ProjectionState state;

    public ProjectionEntity(long id, int dimension, int originX, int originY, int originZ,
        RegionBounds bounds, OrthogonalTransform transform, ProjectionState state) {
        if (id <= 0L) throw new IllegalArgumentException("Projection id must be positive");
        this.id = id;
        this.dimension = dimension;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.bounds = Objects.requireNonNull(bounds, "bounds");
        this.transform = Objects.requireNonNull(transform, "transform");
        this.state = Objects.requireNonNull(state, "state");
    }

    public long getId() { return id; }
    public int getDimension() { return dimension; }
    public int getOriginX() { return originX; }
    public int getOriginY() { return originY; }
    public int getOriginZ() { return originZ; }
    public RegionBounds getBounds() { return bounds; }
    public OrthogonalTransform getTransform() { return transform; }
    public ProjectionState getState() { return state; }

    /** 排队交互只绑定空间身份；进度读数刷新不应撤销同一目标，移动或变换则必须重新命中。 */
    public boolean sameTarget(ProjectionEntity other) {
        return other != null && id == other.id && dimension == other.dimension
            && originX == other.originX && originY == other.originY && originZ == other.originZ
            && bounds.minX() == other.bounds.minX() && bounds.minY() == other.bounds.minY()
            && bounds.minZ() == other.bounds.minZ() && bounds.maxX() == other.bounds.maxX()
            && bounds.maxY() == other.bounds.maxY() && bounds.maxZ() == other.bounds.maxZ()
            && transform.equals(other.transform);
    }

    double volume() { return (double) bounds.sizeX() * bounds.sizeY() * bounds.sizeZ(); }
}
