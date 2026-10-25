package club.heiqi.qz_architect.client.capture;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.interaction.ProjectionRay;
import club.heiqi.qz_architect.blueprint.interaction.ProjectionEntity;
import club.heiqi.qz_architect.blueprint.interaction.ProjectionEntitySpace;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import java.util.Collections;

/** 当前世界内的捕获草稿；复用空间实体命中，不生成会写入存档的原版 Entity。 */
public final class CaptureDraft {
    private final long id;
    private final int dimension;
    private final int anchorX, anchorY, anchorZ;
    private final ProjectionEntitySpace space = new ProjectionEntitySpace();
    private CaptureRegion region;
    private String name;

    public CaptureDraft(long id, int dimension, CaptureRegion region, String name, int anchorX, int anchorY, int anchorZ) {
        this.id = id;
        this.dimension = dimension;
        this.anchorX = anchorX;
        this.anchorY = anchorY;
        this.anchorZ = anchorZ;
        update(region, name);
    }

    public long getId() { return id; }
    public CaptureRegion getRegion() { return region; }
    public String getName() { return name; }

    public void update(CaptureRegion region, String name) {
        this.region = Objects.requireNonNull(region, "region");
        this.name = Objects.requireNonNull(name, "name");
        space.replace(Collections.singletonList(new ProjectionEntity(id, dimension, anchorX, anchorY, anchorZ,
            RegionBounds.at(region.minX(), region.minY(), region.minZ(), region.sizeX(), region.sizeY(), region.sizeZ()),
            OrthogonalTransform.identity(), ProjectionState.MARKED)));
    }

    public boolean hit(ProjectionRay ray, double obstructionDistance) {
        return space.pick(dimension, ray, obstructionDistance) != null;
    }

    // 精确编辑可以移走整个范围；原点保留原首点在新范围内的最近位置，始终满足 Header 原点约束。
    public long originX() { return (long) Math.max(region.minX(), Math.min(region.maxX(), anchorX)) - region.minX(); }
    public long originY() { return (long) Math.max(region.minY(), Math.min(region.maxY(), anchorY)) - region.minY(); }
    public long originZ() { return (long) Math.max(region.minZ(), Math.min(region.maxZ(), anchorZ)) - region.minZ(); }
}
