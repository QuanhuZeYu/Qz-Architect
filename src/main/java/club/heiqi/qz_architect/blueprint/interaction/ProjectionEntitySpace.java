package club.heiqi.qz_architect.blueprint.interaction;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 投影实体的独立空间，范围描边与交互查询的共同读模型。
 * 写入来自已采纳的服务端事实，不查询观察页、模型或渲染可见集合；调用由所属客户端线程串行化。
 */
public final class ProjectionEntitySpace {
    private static final double DISTANCE_EPSILON = 1e-9;
    private List<ProjectionEntity> entities = Collections.emptyList();

    public void replace(Collection<ProjectionEntity> next) {
        entities = Collections.unmodifiableList(new ArrayList<>(Objects.requireNonNull(next, "next")));
    }

    public List<ProjectionEntity> entities() { return entities; }
    public void clear() { entities = Collections.emptyList(); }

    /**
     * obstructionDistance 由平台沿同一射线提供，无遮挡为正无穷。
     * 优先最近前向候选，再回退到包含视点的最小实体；距离/体积相同按 ID 决胜。
     * 允许与实体方块表面重合的投影边界，不能用容差增加交互范围。
     */
    public ProjectionHit pick(int dimension, ProjectionRay ray, double obstructionDistance) {
        Objects.requireNonNull(ray, "ray");
        if (Double.isNaN(obstructionDistance) || obstructionDistance < 0.0) {
            throw new IllegalArgumentException("Obstruction distance must not be negative or NaN");
        }
        ProjectionEntity nearest = null;
        ProjectionEntity inside = null;
        double nearestDistance = Double.POSITIVE_INFINITY;
        for (ProjectionEntity entity : entities) {
            if (entity.getDimension() != dimension) continue;
            double distance = ray.intersect(entity.getBounds());
            if (distance < 0.0 || distance > obstructionDistance + DISTANCE_EPSILON) continue;
            if (distance == 0.0) {
                if (smaller(entity, inside)) inside = entity;
            } else if (distance < nearestDistance - DISTANCE_EPSILON
                || Math.abs(distance - nearestDistance) <= DISTANCE_EPSILON && smaller(entity, nearest)) {
                nearest = entity;
                nearestDistance = distance;
            }
        }
        if (nearest != null) return new ProjectionHit(nearest, ray, nearestDistance);
        return inside == null ? null : new ProjectionHit(inside, ray, 0.0);
    }

    private static boolean smaller(ProjectionEntity candidate, ProjectionEntity current) {
        return current == null || candidate.volume() < current.volume()
            || candidate.volume() == current.volume() && candidate.getId() < current.getId();
    }
}
